package com.duelspot.stepper.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.duelspot.stepper.core.modbus.ModbusEvent
import com.duelspot.stepper.core.modbus.ModbusMaster
import com.duelspot.stepper.core.modbus.ModbusRtu
import com.duelspot.stepper.core.modbus.ModbusStats
import com.duelspot.stepper.core.modbus.SerialConfig
import com.duelspot.stepper.core.modbus.SerialParity
import com.duelspot.stepper.core.modbus.SerialTransport
import com.duelspot.stepper.core.modbus.toHexString
import com.duelspot.stepper.driver.cl257r.Cl257rDriver
import com.duelspot.stepper.driver.cl257r.CommErrors
import com.duelspot.stepper.driver.cl257r.DeviceInfo
import com.duelspot.stepper.driver.cl257r.MockCl257rTransport
import com.duelspot.stepper.driver.cl257r.MonitorSnapshot
import com.duelspot.stepper.driver.cl257r.ParamReadResult
import com.duelspot.stepper.driver.cl257r.ScanHit
import com.duelspot.stepper.driver.cl257r.WordOrder
import com.duelspot.stepper.transport.serial.SerialPortFinder
import com.duelspot.stepper.transport.serial.TtySerialTransport
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ConnectionStatus { DISCONNECTED, CONNECTING, CONNECTED, ERROR }

enum class TransportMode { SERIAL, MOCK }

enum class LogDirection { TX, RX, ERROR, INFO }

data class ConnectionState(
    val status: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    val mode: TransportMode = TransportMode.SERIAL,
    val nodePath: String = "/dev/ttyS1",
    val slaveId: Int = 3,
    val baudRate: Int = 9600,
    val parity: SerialParity = SerialParity.NONE,
    val stopBits: Int = 1,
    val timeoutMs: Long = 300,
    val retries: Int = 1,
    val error: String? = null,
    val availableNodes: List<String> = emptyList(),
    val inaccessibleNodes: List<String> = emptyList(),
) {
    val serialConfig: SerialConfig
        get() = SerialConfig(baudRate, 8, parity, stopBits, nodePath)
}

data class ScanState(
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val message: String = "未开始扫描",
    val hits: List<ScanHit> = emptyList(),
)

data class PollingState(
    val enabled: Boolean = true,
    val intervalMs: Long = 500,
    val failures: Int = 0,
)

data class CalibrationState(
    val pulsesPerRev: Int = 1000,
    val leadMm: Double = 4.0,
)

data class LogEntry(
    val time: String,
    val direction: LogDirection,
    val hex: String,
    val note: String,
)

data class UiState(
    val connection: ConnectionState = ConnectionState(),
    val monitor: MonitorSnapshot? = null,
    val deviceInfo: DeviceInfo? = null,
    val stats: ModbusStats = ModbusStats(),
    val scan: ScanState = ScanState(),
    val polling: PollingState = PollingState(),
    val calibration: CalibrationState = CalibrationState(),
    val logs: List<LogEntry> = emptyList(),
    val toast: String? = null,
    val paramResult: ParamReadResult? = null,
    val paramError: String? = null,
)

/**
 * 通信界面 ViewModel：对应 Web 版的 AppController。
 * 界面只读取 UiState、调用动作方法，不直接接触传输层。
 */
class CommViewModel(application: Application) : AndroidViewModel(application) {

    private val settings = SettingsStore(application)
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.CHINA)

    private val _state = MutableStateFlow(
        UiState(
            connection = ConnectionState(
                mode = if (settings.useMockDevice) TransportMode.MOCK else TransportMode.SERIAL,
                nodePath = settings.nodePath,
                slaveId = settings.slaveId,
                baudRate = settings.baudRate,
                parity = settings.parity,
                stopBits = settings.stopBits,
                timeoutMs = settings.timeoutMs,
                retries = settings.retries,
            ),
            polling = PollingState(settings.pollingEnabled, settings.pollingIntervalMs),
            calibration = CalibrationState(settings.pulsesPerRev, settings.leadMm.toDouble()),
        ),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var transport: SerialTransport? = null
    private var master: ModbusMaster? = null
    private var driver: Cl257rDriver? = null
    private var pollJob: Job? = null
    private var eventJob: Job? = null
    private var isScanning = false

    init {
        refreshNodes()
    }

    // ---------------------------------------------------------------------
    // 配置
    // ---------------------------------------------------------------------

    fun refreshNodes() {
        val available = SerialPortFinder.available()
        val inaccessible = SerialPortFinder.existingWithoutPermission()
        _state.update { current ->
            current.copy(
                connection = current.connection.copy(
                    availableNodes = available,
                    inaccessibleNodes = inaccessible,
                    nodePath = if (current.connection.nodePath.isBlank() && available.isNotEmpty()) {
                        available.first()
                    } else {
                        current.connection.nodePath
                    },
                ),
            )
        }
    }

    fun setMode(mode: TransportMode) {
        if (_state.value.connection.status == ConnectionStatus.CONNECTED) {
            showToast("请先断开连接再切换传输方式")
            return
        }
        settings.useMockDevice = mode == TransportMode.MOCK
        _state.update { it.copy(connection = it.connection.copy(mode = mode)) }
    }

    fun setNodePath(path: String) {
        settings.nodePath = path
        _state.update { it.copy(connection = it.connection.copy(nodePath = path)) }
    }

    fun setSlaveId(id: Int) {
        settings.slaveId = id
        _state.update { it.copy(connection = it.connection.copy(slaveId = id)) }
        driver?.slaveId = id
    }

    fun setBaudRate(baudRate: Int) {
        settings.baudRate = baudRate
        _state.update { it.copy(connection = it.connection.copy(baudRate = baudRate)) }
    }

    fun setParity(parity: SerialParity) {
        settings.parity = parity
        _state.update { it.copy(connection = it.connection.copy(parity = parity)) }
    }

    fun setStopBits(stopBits: Int) {
        settings.stopBits = stopBits
        _state.update { it.copy(connection = it.connection.copy(stopBits = stopBits)) }
    }

    fun setRetries(retries: Int) {
        settings.retries = retries
        _state.update { it.copy(connection = it.connection.copy(retries = retries)) }
        master?.retries = retries
    }

    fun setTimeoutMs(timeoutMs: Long) {
        settings.timeoutMs = timeoutMs
        _state.update { it.copy(connection = it.connection.copy(timeoutMs = timeoutMs)) }
        master?.timeoutMs = timeoutMs
    }

    fun setCalibration(pulsesPerRev: Int? = null, leadMm: Double? = null) {
        val current = _state.value.calibration
        val next = current.copy(
            pulsesPerRev = (pulsesPerRev ?: current.pulsesPerRev).coerceAtLeast(1),
            leadMm = (leadMm ?: current.leadMm).takeIf { it > 0 } ?: 4.0,
        )
        settings.pulsesPerRev = next.pulsesPerRev
        settings.leadMm = next.leadMm.toFloat()
        _state.update { it.copy(calibration = next) }
        driver?.apply {
            this.pulsesPerRev = next.pulsesPerRev
            this.leadMm = next.leadMm
        }
    }

    fun setPolling(enabled: Boolean) {
        settings.pollingEnabled = enabled
        _state.update { it.copy(polling = it.polling.copy(enabled = enabled, failures = 0)) }
        if (_state.value.connection.status == ConnectionStatus.CONNECTED) {
            if (enabled) startPolling() else pollJob?.cancel()
        }
    }

    fun setPollInterval(intervalMs: Long) {
        settings.pollingIntervalMs = intervalMs
        _state.update { it.copy(polling = it.polling.copy(intervalMs = intervalMs)) }
        if (_state.value.connection.status == ConnectionStatus.CONNECTED) startPolling()
    }

    // ---------------------------------------------------------------------
    // 连接
    // ---------------------------------------------------------------------

    fun connect() {
        val connection = _state.value.connection
        if (connection.status == ConnectionStatus.CONNECTING || connection.status == ConnectionStatus.CONNECTED) return

        _state.update { it.copy(connection = it.connection.copy(status = ConnectionStatus.CONNECTING, error = null)) }
        appendLog(LogDirection.INFO, "", "开始连接：${if (connection.mode == TransportMode.MOCK) "模拟设备" else connection.nodePath}，" +
            "站号 ${connection.slaveId}，${connection.serialConfig.displayText}")

        viewModelScope.launch {
            try {
                val newTransport: SerialTransport = when (connection.mode) {
                    TransportMode.MOCK -> MockCl257rTransport(connection.slaveId)
                    TransportMode.SERIAL -> TtySerialTransport(connection.nodePath)
                }
                val newMaster = ModbusMaster(newTransport, connection.timeoutMs, connection.retries)
                newMaster.attach()
                collectEvents(newMaster)
                newTransport.open(connection.serialConfig)

                transport = newTransport
                master = newMaster
                val calibration = _state.value.calibration
                driver = Cl257rDriver(
                    master = newMaster,
                    slaveId = connection.slaveId,
                    wordOrder = WordOrder.LOW_FIRST,
                    pulsesPerRev = calibration.pulsesPerRev,
                    leadMm = calibration.leadMm,
                )

                val status = driver!!.readStatus()
                _state.update {
                    it.copy(
                        connection = it.connection.copy(status = ConnectionStatus.CONNECTED, error = null),
                        stats = newMaster.stats,
                    )
                }
                appendLog(LogDirection.INFO, "", "连接成功，状态字 0x${status.raw.toString(16).uppercase()}（${status.text}）")
                refreshMonitor()
                startPolling()
                selfTest()
            } catch (error: Throwable) {
                closeTransport()
                val message = CommErrors.describe(error)
                _state.update { it.copy(connection = it.connection.copy(status = ConnectionStatus.ERROR, error = message)) }
                appendLog(LogDirection.ERROR, "", "连接失败：$message")
                showToast("连接失败：$message")
            }
        }
    }

    fun disconnect() {
        pollJob?.cancel()
        viewModelScope.launch {
            closeTransport()
            _state.update {
                it.copy(
                    connection = it.connection.copy(status = ConnectionStatus.DISCONNECTED, error = null),
                    monitor = null,
                    deviceInfo = null,
                    stats = ModbusStats(),
                    polling = it.polling.copy(failures = 0),
                )
            }
            appendLog(LogDirection.INFO, "", "已断开连接")
        }
    }

    private suspend fun closeTransport() {
        eventJob?.cancel()
        eventJob = null
        master = null
        driver = null
        transport?.let { runCatching { it.close() } }
        transport = null
    }

    // ---------------------------------------------------------------------
    // 自检 / 参数
    // ---------------------------------------------------------------------

    fun selfTest() {
        val currentDriver = driver ?: run {
            showToast("请先连接驱动器")
            return
        }
        viewModelScope.launch {
            try {
                val info = currentDriver.readDeviceInfo()
                _state.update { it.copy(deviceInfo = info, stats = master?.stats ?: it.stats) }
                appendLog(LogDirection.INFO, "", "自检通过：每圈指令数 ${info.pulsesPerRev}，编码器线数 ${info.encoderLines}，母线 ${info.busVoltage} V")
                showToast("自检完成")
            } catch (error: Throwable) {
                val message = CommErrors.describe(error)
                _state.update { it.copy(stats = master?.stats ?: it.stats) }
                appendLog(LogDirection.ERROR, "", "自检失败：$message")
                showToast("自检失败：$message")
            }
        }
    }

    fun readParam(code: String) {
        val currentDriver = driver ?: run {
            _state.update { it.copy(paramError = "请先连接驱动器") }
            return
        }
        viewModelScope.launch {
            try {
                val result = currentDriver.readParam(code)
                _state.update { it.copy(paramResult = result, paramError = null) }
                appendLog(LogDirection.INFO, "", "读取 ${result.code}（${result.addressText}）= ${result.value}")
            } catch (error: Throwable) {
                _state.update { it.copy(paramError = CommErrors.describe(error), paramResult = null) }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 扫描
    // ---------------------------------------------------------------------

    fun scanSlaves() {
        if (isScanning) return
        val connection = _state.value.connection
        isScanning = true
        viewModelScope.launch {
            try {
                closeTransport()
                _state.update {
                    it.copy(
                        connection = it.connection.copy(status = ConnectionStatus.DISCONNECTED, error = null),
                        scan = ScanState(running = true, done = 0, total = 31, message = "扫描站号 1~31（${connection.serialConfig.displayText}）…"),
                    )
                }
                val scanTransport: SerialTransport = when (connection.mode) {
                    TransportMode.MOCK -> MockCl257rTransport(1)
                    TransportMode.SERIAL -> TtySerialTransport(connection.nodePath)
                }
                val scanMaster = ModbusMaster(scanTransport, timeoutMs = 60, retries = 0)
                scanMaster.attach()
                scanTransport.open(connection.serialConfig)
                try {
                    val scanDriver = Cl257rDriver(scanMaster, slaveId = 1)
                    val hits = scanDriver.scanSlaves(
                        from = 1,
                        to = 31,
                        timeoutMs = 60,
                        onProgress = { progress ->
                            _state.update { it.copy(scan = it.scan.copy(done = progress.done, total = progress.total)) }
                        },
                        shouldStop = { !isScanning },
                    )
                    _state.update {
                        it.copy(
                            scan = it.scan.copy(
                                running = false,
                                done = 31,
                                total = 31,
                                hits = hits,
                                message = if (hits.isEmpty()) {
                                    "未找到从站：请检查 A/B 接线、站号拨码与波特率"
                                } else {
                                    "找到 ${hits.size} 个从站：" + hits.joinToString("、") { hit -> hit.slaveId.toString() }
                                },
                            ),
                        )
                    }
                } finally {
                    runCatching { scanTransport.close() }
                }
            } catch (error: Throwable) {
                val message = CommErrors.describe(error)
                _state.update { it.copy(scan = it.scan.copy(running = false, message = message)) }
                showToast("扫描失败：$message")
            } finally {
                isScanning = false
            }
        }
    }

    fun cancelScan() {
        isScanning = false
    }

    fun applyScanHit(hit: ScanHit) {
        setSlaveId(hit.slaveId)
        showToast("已应用站号 ${hit.slaveId}")
        connect()
    }

    // ---------------------------------------------------------------------
    // 监控轮询
    // ---------------------------------------------------------------------

    private fun startPolling() {
        pollJob?.cancel()
        if (!_state.value.polling.enabled) return
        pollJob = viewModelScope.launch {
            while (isActive) {
                delay(_state.value.polling.intervalMs)
                if (_state.value.connection.status == ConnectionStatus.CONNECTED) refreshMonitor()
            }
        }
    }

    private suspend fun refreshMonitor() {
        val currentDriver = driver ?: return
        try {
            val snapshot = currentDriver.readMonitor()
            _state.update {
                it.copy(
                    monitor = snapshot,
                    stats = master?.stats ?: it.stats,
                    polling = it.polling.copy(failures = 0),
                )
            }
        } catch (error: Throwable) {
            val failures = _state.value.polling.failures + 1
            _state.update {
                it.copy(polling = it.polling.copy(failures = failures), stats = master?.stats ?: it.stats)
            }
            if (failures == 3) {
                val message = CommErrors.describe(error)
                appendLog(LogDirection.ERROR, "", "监控读取连续失败：$message")
                showToast("通信异常：$message")
            }
        }
    }

    // ---------------------------------------------------------------------
    // 日志与提示
    // ---------------------------------------------------------------------

    private fun collectEvents(currentMaster: ModbusMaster) {
        eventJob?.cancel()
        eventJob = viewModelScope.launch {
            currentMaster.events.collect { event ->
                when (event) {
                    is ModbusEvent.Tx -> appendLog(LogDirection.TX, event.frame.toHexString(), ModbusRtu.describe(event.frame, true))
                    is ModbusEvent.Rx -> appendLog(
                        LogDirection.RX,
                        event.frame.toHexString(),
                        ModbusRtu.describe(event.frame, false) + "　" + String.format(Locale.CHINA, "%.1f ms", event.rttMs),
                    )
                    is ModbusEvent.Retry -> appendLog(LogDirection.INFO, "", "第 ${event.attempt} 次重试（${event.reason ?: "原因未知"}）")
                    is ModbusEvent.Failure -> appendLog(LogDirection.ERROR, "", event.error.message ?: event.error::class.simpleName ?: "通信错误")
                    is ModbusEvent.BadFrame -> appendLog(LogDirection.ERROR, event.frame.toHexString(), "收到 CRC 校验错误的帧")
                    is ModbusEvent.Unsolicited -> appendLog(LogDirection.INFO, event.bytes.toHexString(), "收到未请求的数据（已忽略）")
                }
                _state.update { it.copy(stats = currentMaster.stats) }
            }
        }
    }

    private fun appendLog(direction: LogDirection, hex: String, note: String) {
        val entry = LogEntry(timeFormat.format(Date()), direction, hex, note)
        _state.update { current ->
            val next = (current.logs + entry).takeLast(LOG_CAPACITY)
            current.copy(logs = next)
        }
    }

    fun clearLogs() {
        _state.update { it.copy(logs = emptyList()) }
    }

    fun showToast(message: String) {
        _state.update { it.copy(toast = message) }
    }

    fun clearToast() {
        _state.update { it.copy(toast = null) }
    }

    fun clearParamResult() {
        _state.update { it.copy(paramResult = null, paramError = null) }
    }

    companion object {
        private const val LOG_CAPACITY = 400
    }
}
