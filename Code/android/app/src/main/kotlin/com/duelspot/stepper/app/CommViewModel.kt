package com.duelspot.stepper.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.duelspot.stepper.core.modbus.ModbusEvent
import com.duelspot.stepper.core.modbus.ModbusMaster
import com.duelspot.stepper.core.modbus.SerialConfig
import com.duelspot.stepper.core.modbus.SerialParity
import com.duelspot.stepper.driver.cl257r.Cl257rDriver
import com.duelspot.stepper.driver.cl257r.Cl257rRegisters
import com.duelspot.stepper.driver.cl257r.CommErrors
import com.duelspot.stepper.driver.cl257r.Cl257rCodec
import com.duelspot.stepper.driver.resistance.ResistanceModuleDriver
import com.duelspot.stepper.driver.y201.Y201Driver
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

/**
 * 通信与工装控制的状态机（对应 Web 版 app.js）。
 *
 * - 一条 485 总线三台从机：重量 1 / 电阻 2 / 步进 3
 * - 连接时逐台探测，失联给出处置（重连 / 忽略 / 看日志）
 * - 运动控制（归零 / 步进 / 长按连续 / 停止）与测试流程（压接/保压/判定/复位/记录）
 */
class CommViewModel(app: Application) : AndroidViewModel(app) {

    private val recordsStore = RecordsStore(app)

    private val _state = MutableStateFlow(
        UiState(
            process = recordsStore.loadProcess(),
            records = recordsStore.load(),
            calibration = recordsStore.loadCalibration(),
        ),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var transport: TtySerialTransport? = null
    private var master: ModbusMaster? = null
    private var stepper: Cl257rDriver? = null
    private var resistance: ResistanceModuleDriver? = null
    private var weight: Y201Driver? = null

    private var pollJob: Job? = null
    private var logJob: Job? = null
    private var jogTimer: Job? = null
    private var safetyJob: Job? = null
    private var testJob: Job? = null

    @Volatile
    private var appVisible = true
    private var motionBusy = false
    private var jogActive = false
    private val failures = mutableMapOf<DeviceKey, Int>()
    private val skipUntil = mutableMapOf<DeviceKey, Long>()
    private val logRing = ArrayDeque<LogEntry>()
    private val logEntriesFlow = MutableStateFlow<List<LogEntry>>(emptyList())
    /** 界面日志流：单独限流刷新(约4Hz)，避免每帧串口数据都整页重组 */
    val logEntries: StateFlow<List<LogEntry>> = logEntriesFlow.asStateFlow()
    private val logFlushLock = Any()
    private var logFlushJob: Job? = null

    init {
        refreshPorts()
        appendLog("INFO", "", "界面已启动；参数固定 9600 8N1，站号 重量1/电阻2/步进3")
    }

    /* ------------------------------ 串口与连接 ------------------------------ */

    fun refreshPorts() {
        val available = SerialPortFinder.available()
        val denied = SerialPortFinder.existingWithoutPermission()
        val current = _state.value.serialConfig.portPath
            .ifBlank { available.firstOrNull() ?: "" }
        _state.update {
            it.copy(serialConfig = SerialConfigView(portPath = current, portOptions = available))
        }
        if (available.isEmpty()) {
            appendLog(
                "INFO", "",
                if (denied.isEmpty()) "未找到可读写的串口节点"
                else "串口节点存在但无权限：${denied.joinToString()}（需系统放开权限或 root 后 chmod 666）",
            )
        } else {
            appendLog("INFO", "", "可用串口：${available.joinToString()}")
        }
    }

    fun selectPort(path: String) {
        _state.update { it.copy(serialConfig = it.serialConfig.copy(portPath = path)) }
    }

    fun connect() {
        if (_state.value.connection == ConnStatus.CONNECTED || _state.value.connection == ConnStatus.CONNECTING) return
        viewModelScope.launch { doConnect() }
    }

    private suspend fun doConnect() {
        val path = _state.value.serialConfig.portPath
        if (path.isBlank()) {
            _state.update { it.copy(error = "请先选择串口节点（/dev/ttyS*）") }
            return
        }
        _state.update { it.copy(connection = ConnStatus.CONNECTING, connText = "连接中…", error = null) }
        appendLog("INFO", "", "开始连接：$path，帧间隔 ${AppConfig.FRAME_GAP_MS} ms")

        try {
            val t = TtySerialTransport(path)
            val m = ModbusMaster(
                transport = t,
                timeoutMs = AppConfig.TIMEOUT_MS,
                retries = AppConfig.RETRIES,
                interFrameGapMs = AppConfig.FRAME_GAP_MS,
            )
            m.attach()
            bindLog(m)
            t.open(
                SerialConfig(
                    baudRate = AppConfig.BAUD_RATE,
                    dataBits = AppConfig.DATA_BITS,
                    parity = SerialParity.NONE,
                    stopBits = 1,
                    nodePath = path,
                ),
            )
            transport = t
            master = m
            stepper = Cl257rDriver(
                master = m,
                slaveId = AppConfig.STEPPER_SLAVE,
                pulsesPerRev = _state.value.calibration.pulsesPerRev,
                leadMm = _state.value.calibration.leadMm,
            )
            resistance = ResistanceModuleDriver(
                master = m,
                slaveId = AppConfig.RESISTANCE_SLAVE,
                modelChannels = AppConfig.RESISTANCE_CHANNELS,
            )
            weight = Y201Driver(master = m, slaveId = AppConfig.WEIGHT_SLAVE, weightSign = AppConfig.WEIGHT_SIGN)

            failures.clear()
            skipUntil.clear()
            resetDeviceStates()
            val results = probeAll()
            val online = results.count { it.second }
            if (online == 0) {
                closeTransport()
                _state.update {
                    it.copy(connection = ConnStatus.ERROR, connText = "通信异常", error = "串口已打开，但三台从机均无响应")
                }
                appendLog("ERR", "", "三台从机均无响应")
                return
            }

            _state.update {
                it.copy(connection = ConnStatus.CONNECTED, connText = "通信在线", error = null)
            }
            runCatching { weight?.readSettings() }.getOrNull()?.let { s ->
                appendLog("INFO", "", "Y201 设置：分度码 ${s.divisionCode}（步进 ${s.divisionStep} kg），量程 ${s.sensorRange}，最大称量 ${s.maxCapacity}")
            }
            pollOnce()
            startPolling()
            val offline = results.filter { !it.second }.map { it.first }
            if (offline.isNotEmpty()) {
                showOfflineAlert(offline, "有从机未响应", "其余设备已开始工作；可重试失联设备，或仅使用在线设备继续。")
            }
        } catch (e: Exception) {
            closeTransport()
            val message = CommErrors.describe(e)
            _state.update { it.copy(connection = ConnStatus.ERROR, connText = "连接失败", error = message) }
            appendLog("ERR", "", "连接失败：$message")
        }
    }

    fun disconnect() {
        viewModelScope.launch {
            pollJob?.cancel()
            pollJob = null
            jogTimer?.cancel()
            motionBusy = false
            jogActive = false
            testJob?.cancel()
            closeTransport()
            _state.update {
                it.copy(
                    connection = ConnStatus.DISCONNECTED,
                    connText = "未连接",
                    error = null,
                    monitor = null,
                    snapshot = DeviceSnapshot(),
                    test = TestRun(),
                    stats = StatsView(),
                    devices = DeviceKey.entries.associateWith { key -> DeviceStatus(key) },
                    offlineAlert = emptyList(),
                )
            }
            appendLog("INFO", "", "已断开连接")
        }
    }

    private suspend fun closeTransport() {
        logJob?.cancel()
        logJob = null
        runCatching { transport?.close() }
        transport = null
        master = null
        stepper = null
        resistance = null
        weight = null
    }

    /* ------------------------------ 设备状态 ------------------------------ */

    private suspend fun probeAll(): List<Pair<DeviceKey, Boolean>> {
        val results = mutableListOf<Pair<DeviceKey, Boolean>>()
        results += DeviceKey.STEPPER to probeOne(DeviceKey.STEPPER)
        results += DeviceKey.RESISTANCE to probeOne(DeviceKey.RESISTANCE)
        results += DeviceKey.WEIGHT to probeOne(DeviceKey.WEIGHT)
        return results
    }

    private suspend fun probeOne(key: DeviceKey): Boolean = try {
        val detail = when (key) {
            DeviceKey.STEPPER -> {
                val status = requireStepper().readStatus(timeoutMs = 250, retries = 1)
                "状态字 0x%04X（%s）".format(status.raw, status.text)
            }
            DeviceKey.RESISTANCE -> {
                val snapshot = requireResistance().readChannels(timeoutMs = 250, retries = 1)
                snapshot.summary
            }
            DeviceKey.WEIGHT -> requireWeight().readWeight(timeoutMs = 250, retries = 1).text
        }
        setDevice(key, DeviceState.ONLINE, detail, "")
        failures[key] = 0
        true
    } catch (e: Exception) {
        setDevice(key, DeviceState.OFFLINE, "", CommErrors.describe(e))
        false
    }

    fun reconnectAll() {
        if (master == null) return
        viewModelScope.launch {
            val results = probeAll()
            val offline = results.filter { !it.second }.map { it.first }
            if (offline.isEmpty()) {
                pollOnce()
                appendLog("INFO", "", "三台从机均已在线")
            } else {
                showOfflineAlert(offline, "仍有从机无响应", "请检查对应设备的供电与 485 接线后重试。")
            }
        }
    }

    fun reconnectDevice(key: DeviceKey) {
        if (master == null) return
        viewModelScope.launch {
            if (probeOne(key)) {
                appendLog("INFO", "", "${key.short} 重连成功")
                pollOnce()
            } else {
                showOfflineAlert(listOf(key), "${key.short} 仍未响应", "可检查接线后重试，或忽略该设备只用其余设备工作。")
            }
        }
    }

    fun toggleIgnore(key: DeviceKey) {
        val current = _state.value.devices[key]
        if (current?.state == DeviceState.IGNORED) {
            setDevice(key, DeviceState.OFFLINE, "", "已重新启用，等待重连")
            reconnectDevice(key)
        } else {
            setDevice(key, DeviceState.IGNORED, "已忽略（不参与轮询）", "")
            appendLog("INFO", "", "${key.short} 已忽略")
        }
    }

    fun dismissOfflineAlert() {
        _state.update { it.copy(offlineAlert = emptyList()) }
    }

    fun ignoreOfflineDevices() {
        _state.value.offlineAlert.forEach { status ->
            if (_state.value.devices[status.key]?.state == DeviceState.OFFLINE) {
                setDevice(status.key, DeviceState.IGNORED, "已忽略（不参与轮询）", "")
            }
        }
        _state.update { it.copy(offlineAlert = emptyList()) }
    }

    private fun showOfflineAlert(keys: List<DeviceKey>, title: String, message: String) {
        val items = keys.map { key ->
            DeviceStatus(
                key = key,
                state = DeviceState.OFFLINE,
                error = _state.value.devices[key]?.error?.ifBlank { title } ?: title,
                detail = message,
            )
        }
        _state.update { it.copy(offlineAlert = items) }
    }

    private fun resetDeviceStates() {
        _state.update { it.copy(devices = DeviceKey.entries.associateWith { key -> DeviceStatus(key) }) }
    }

    private fun setDevice(key: DeviceKey, state: DeviceState, detail: String, error: String) {
        _state.update {
            it.copy(
                devices = it.devices + (key to DeviceStatus(key, state, detail, error, System.currentTimeMillis())),
            )
        }
    }

    /* ------------------------------ 轮询 ------------------------------ */

    /** 界面可见性：后台且没有运动/测试时暂停空闲轮询，降低 CPU/总线占用 */
    fun setAppVisible(visible: Boolean) {
        appVisible = visible
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            while (isActive) {
                if (!appVisible && !motionBusy && testJob?.isActive != true) {
                    delay(500)
                    continue
                }
                val started = System.currentTimeMillis()
                pollOnce()
                val elapsed = System.currentTimeMillis() - started
                delay((AppConfig.POLL_INTERVAL_MS - elapsed).coerceAtLeast(50))
            }
        }
    }

    private suspend fun pollOnce() {
        if (motionBusy) {
            // 运动期间也刷新测力：测试循环自己会读测力，点动/长按则由这里读，避免力值冻结
            if (testJob?.isActive != true) pollWeight()
        } else {
            pollStepper()
            pollWeight()
            pollResistance()
        }
        master?.let { m ->
            _state.update {
                it.copy(
                    stats = StatsView(
                        requests = m.stats.requests,
                        responses = m.stats.responses,
                        timeouts = m.stats.timeouts,
                        crcErrors = m.stats.crcErrors,
                        lastRttMs = m.stats.lastRttMs,
                    ),
                )
            }
        }
    }

    private suspend fun pollStepper() {
        val s = stepper ?: return
        val stateNow = _state.value.devices[DeviceKey.STEPPER]?.state
        if (stateNow == DeviceState.IGNORED) return
        if (stateNow == DeviceState.OFFLINE && System.currentTimeMillis() < (skipUntil[DeviceKey.STEPPER] ?: 0L)) return
        try {
            val monitor = s.readMonitor()
            failures[DeviceKey.STEPPER] = 0
            setDevice(
                DeviceKey.STEPPER,
                DeviceState.ONLINE,
                "状态字 0x%04X（%s）".format(monitor.status.raw, monitor.status.text),
                "",
            )
            _state.update {
                it.copy(
                    monitor = MonitorSnapshotView(
                        statusWord = monitor.status.raw,
                        statusText = monitor.status.text,
                        givenPosition = monitor.givenPosition,
                        feedbackPosition = monitor.feedbackPosition,
                        positionMm = monitor.positionMm,
                        busVoltage = monitor.busVoltage,
                        errorCode = monitor.errorCode,
                    ),
                    snapshot = it.snapshot.copy(
                        stepperStatus = monitor.status.raw,
                        positionMm = monitor.positionMm,
                    ),
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFailure(DeviceKey.STEPPER, e)
        }
    }

    private suspend fun pollWeight() {
        val w = weight ?: return
        val stateNow = _state.value.devices[DeviceKey.WEIGHT]?.state
        if (stateNow == DeviceState.IGNORED) return
        if (stateNow == DeviceState.OFFLINE && System.currentTimeMillis() < (skipUntil[DeviceKey.WEIGHT] ?: 0L)) return
        try {
            val wasOffline = _state.value.devices[DeviceKey.WEIGHT]?.state == DeviceState.OFFLINE
            val reading = w.readWeight(timeoutMs = 400, retries = 1)
            if (wasOffline) appendLog("INFO", "", "重量变送器已恢复在线")
            failures[DeviceKey.WEIGHT] = 0
            setDevice(DeviceKey.WEIGHT, DeviceState.ONLINE, reading.text, "")
            _state.update {
                it.copy(snapshot = it.snapshot.copy(weightKg = reading.kg, weightRaw = reading.raw))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFailure(DeviceKey.WEIGHT, e)
        }
    }

    private suspend fun pollResistance() {
        val r = resistance ?: return
        val stateNow = _state.value.devices[DeviceKey.RESISTANCE]?.state
        if (stateNow == DeviceState.IGNORED) return
        if (stateNow == DeviceState.OFFLINE && System.currentTimeMillis() < (skipUntil[DeviceKey.RESISTANCE] ?: 0L)) return
        try {
            val wasOffline = _state.value.devices[DeviceKey.RESISTANCE]?.state == DeviceState.OFFLINE
            val snapshot = r.readChannels(timeoutMs = 600, retries = 2)
            if (wasOffline) appendLog("INFO", "", "电阻模块已恢复在线")
            failures[DeviceKey.RESISTANCE] = 0
            setDevice(DeviceKey.RESISTANCE, DeviceState.ONLINE, snapshot.summary, "")
            _state.update {
                it.copy(snapshot = it.snapshot.copy(resistanceOhm = snapshot.channels.firstOrNull()?.ohms))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFailure(DeviceKey.RESISTANCE, e)
        }
    }

    private fun handleFailure(key: DeviceKey, error: Throwable) {
        val count = (failures[key] ?: 0) + 1
        failures[key] = count
        val message = CommErrors.describe(error)
        if (count == 1) appendLog("ERR", "", "${key.short} 通信失败 1 次：$message")
        if (count < 3) return

        val wasOnline = _state.value.devices[key]?.state == DeviceState.ONLINE
        skipUntil[key] = System.currentTimeMillis() + 3000L
        setDevice(key, DeviceState.OFFLINE, "", message)
        if (wasOnline) {
            appendLog("ERR", "", "${key.short} 失联：$message")
            showOfflineAlert(listOf(key), "${key.short} 失联", "运行中该设备不再应答，可重试或忽略后继续。")
            uploadLogSilent()
        }
    }

    /* ------------------------------ 运动控制 ------------------------------ */

    fun jogStep(direction: Int) {
        if (!motionReady()) return
        val step = _state.value.process.stepMm.coerceIn(0.01, AppConfig.STEP_OPTIONS_MM.last())
        viewModelScope.launch {
            motionBusy = true
            _state.update {
                it.copy(
                    motionBusy = true,
                    lastMotionNote = (if (direction > 0) "上升 " else "下降 ") + "%.2f mm".format(step),
                )
            }
            try {
                // 手动下降前先实时读一次测力：压力 ≥ 5 kg 时禁止继续下移
                if (direction < 0 && refuseDownIfPressureHigh()) return@launch
                requireStepper().startRelativeMove(
                    mmToCounts(step * direction),
                    speedRpmForStep(step),
                    AppConfig.ACCEL_MS,
                    AppConfig.DECEL_MS,
                )
                if (direction < 0) startDownSafetyWatch(isLongPress = false)
                requireStepper().waitInPosition(AppConfig.MOVE_TIMEOUT_MS)
                pollOnce()
            } catch (e: Exception) {
                appendLog("ERR", "", "点动失败：${CommErrors.describe(e)}")
            } finally {
                if (direction < 0) stopDownSafetyWatch()
                motionBusy = false
                _state.update { it.copy(motionBusy = false) }
            }
        }
    }

    /** 手动下降前检查：压力 ≥ 5 kg 时拒绝下降，返回 true 表示已拒绝 */
    private suspend fun refuseDownIfPressureHigh(): Boolean {
        pollWeight()
        val force = _state.value.snapshot.weightKg ?: 0.0
        if (force < AppConfig.COLLISION_FORCE_KG) return false
        val message = "压力 %.2f kg ≥ %.1f kg，禁止继续下降".format(force, AppConfig.COLLISION_FORCE_KG)
        appendLog("ERR", "", "防撞保护：$message")
        _state.update { it.copy(error = message) }
        return true
    }

    /**
     * 手动下降过程中的实时防撞保护：每 50ms 读一次测力，
     * 压力 ≥ 5 kg 立即停止下降（保护工件/工装，防止撞机）。
     */
    private fun startDownSafetyWatch(isLongPress: Boolean) {
        stopDownSafetyWatch()
        safetyJob = viewModelScope.launch {
            while (isActive) {
                pollWeight()
                val force = _state.value.snapshot.weightKg ?: 0.0
                if (force >= AppConfig.COLLISION_FORCE_KG) {
                    runCatching { requireStepper().stopMotion() }
                    val message = "压力 %.2f kg ≥ %.1f kg，已停止下降".format(force, AppConfig.COLLISION_FORCE_KG)
                    appendLog("ERR", "", "防撞保护：$message")
                    _state.update { it.copy(error = message) }
                    if (isLongPress) {
                        // 长按流程：停止后解除运动状态，避免卡在“运动忙”
                        jogActive = false
                        jogTimer?.cancel()
                        jogTimer = null
                        motionBusy = false
                        _state.update { it.copy(motionBusy = false, lastMotionNote = "") }
                    }
                    return@launch
                }
                delay(AppConfig.COLLISION_POLL_MS)
            }
        }
    }

    private fun stopDownSafetyWatch() {
        safetyJob?.cancel()
        safetyJob = null
    }

    /** 压接停止：缩短减速并发送停止（Bit5+Bit2），运动中也能立即生效 */
    private suspend fun stopPressMotion() {
        runCatching {
            withStepper { stopMotion() }
        }
    }

    /** 等电机停稳，期间持续读测力并检查安全限值/驱动器故障 */
    private suspend fun waitForMotionStop(safetyLimitKg: Double, timeoutMs: Long = 2000) {
        var waited = 0L
        while (waited < timeoutMs) {
            pollWeight()
            pollStepper()
            val force = _state.value.snapshot.weightKg ?: 0.0
            if (force >= safetyLimitKg) {
                runCatching { withStepper { emergencyStop() } }
                throw IllegalStateException("受力超限 %.3f kg（安全限值 %.3f kg），已急停".format(force, safetyLimitKg))
            }
            val word = _state.value.monitor?.statusWord
            if (word != null && (word shr 3) and 1 == 1) {
                throw IllegalStateException("驱动器报故障，请检查 P0B-08")
            }
            if (word == null || ((word shr 2) and 1) == 0) return
            delay(50)
            waited += 50
        }
    }

    /** 长按：一次下发到最大行程（速度 = 步长 mm/s），松开立即停止 */
    fun jogStart(direction: Int) {
        if (!motionReady()) return
        val step = _state.value.process.stepMm.coerceIn(0.01, 5.0)
        viewModelScope.launch {
            motionBusy = true
            jogActive = true
            _state.update {
                it.copy(
                    motionBusy = true,
                    lastMotionNote = if (direction > 0) "上升中…（松开立即停止）" else "下降中…（松开立即停止）",
                )
            }
            try {
                // 手动下降前先实时读一次测力：压力 ≥ 5 kg 时禁止继续下移
                if (direction < 0) {
                    if (refuseDownIfPressureHigh()) {
                        jogActive = false
                        motionBusy = false
                        _state.update { it.copy(motionBusy = false, lastMotionNote = "") }
                        return@launch
                    }
                    startDownSafetyWatch(isLongPress = true)
                }
                val rpmExact = step * 60.0 / leadMm()
                if (rpmExact < 1.0) {
                    // 目标速度低于 1 rpm：改为每秒走一个步长
                    while (jogActive) {
                        val cycleStart = System.currentTimeMillis()
                        requireStepper().startRelativeMove(
                            mmToCounts(step * direction),
                            1,
                            AppConfig.ACCEL_MS,
                            AppConfig.DECEL_MS,
                        )
                        requireStepper().waitInPosition(AppConfig.MOVE_TIMEOUT_MS)
                        val elapsed = System.currentTimeMillis() - cycleStart
                        if (elapsed < 1000) delay(1000 - elapsed)
                    }
                } else {
                    requireStepper().startRelativeMove(
                        mmToCounts(AppConfig.JOG_TRAVEL_MM * direction),
                        rpmExact.toInt().coerceAtLeast(1),
                        AppConfig.ACCEL_MS,
                        AppConfig.DECEL_MS,
                    )
                    jogTimer?.cancel()
                    jogTimer = viewModelScope.launch {
                        delay(AppConfig.JOG_MAX_HOLD_MS)
                        jogStop()
                    }
                }
            } catch (e: Exception) {
                stopDownSafetyWatch()
                jogActive = false
                motionBusy = false
                _state.update { it.copy(motionBusy = false) }
                appendLog("ERR", "", "连续运动失败：${CommErrors.describe(e)}")
            }
        }
    }

    fun jogStop() {
        stopDownSafetyWatch()
        jogTimer?.cancel()
        jogTimer = null
        if (!jogActive) return
        jogActive = false
        viewModelScope.launch {
            runCatching { requireStepper().stopMotion() }
            delay(150)
            motionBusy = false
            _state.update { it.copy(motionBusy = false, lastMotionNote = "") }
            pollOnce()
        }
    }

    private fun speedRpmForStep(step: Double): Int =
        (step * 60.0 / leadMm()).toInt().coerceAtLeast(1)

    fun zeroAxis() {
        if (!motionReady()) return
        viewModelScope.launch {
            motionBusy = true
            _state.update { it.copy(motionBusy = true, lastMotionNote = "回零中…") }
            try {
                withStepper {
                    home()
                    waitHomingDone(AppConfig.HOMING_TIMEOUT_MS)
                    clearPosition()
                }
                adjustTravelTo(0.0)
                pollOnce()
                appendLog("INFO", "", "回零完成，位置已清零")
            } catch (e: Exception) {
                appendLog("ERR", "", "回零失败：${CommErrors.describe(e)}")
            } finally {
                motionBusy = false
                _state.update { it.copy(motionBusy = false, lastMotionNote = "") }
            }
        }
    }

    /** 急停：控制字 Bit6，立即执行（不做二次确认） */
    fun emergencyStop() {
        jogTimer?.cancel()
        jogActive = false
        viewModelScope.launch {
            runCatching { requireStepper().emergencyStop() }
            motionBusy = false
            _state.update { it.copy(motionBusy = false, lastMotionNote = "已急停") }
            appendLog("INFO", "", "已发送急停指令（控制字 Bit6）")
        }
    }

    fun stopAll() {
        jogTimer?.cancel()
        jogActive = false
        viewModelScope.launch {
            runCatching { requireStepper().stopMotion() }
            motionBusy = false
            _state.update { it.copy(motionBusy = false, lastMotionNote = "已停止") }
            appendLog("INFO", "", "已发送停止指令（控制字 Bit5）")
        }
    }

    private fun motionReady(): Boolean {
        if (master == null || stepper == null) {
            _state.update { it.copy(error = "请先连接串口") }
            return false
        }
        if (_state.value.devices[DeviceKey.STEPPER]?.state != DeviceState.ONLINE) {
            _state.update { it.copy(error = "步进驱动器不在线，无法运动") }
            return false
        }
        if (motionBusy) return false
        return true
    }

    /* ------------------------------ 工艺参数 ------------------------------ */

    fun adjustTravel(delta: Double) {
        val next = (_state.value.process.travelMm + delta).coerceIn(0.0, AppConfig.MAX_TRAVEL_MM)
        adjustTravelTo(Math.round(next * 100.0) / 100.0)
    }

    /** 键盘直接设定行程（0~30 mm，2 位小数） */
    fun setTravelMm(value: Double) {
        adjustTravelTo(Math.round(value.coerceIn(0.0, AppConfig.MAX_TRAVEL_MM) * 100.0) / 100.0)
    }

    /** 键盘直接设定受力（0~50 kg，2 位小数） */
    fun setForceKg(value: Double) {
        val forceKg = Math.round(value.coerceIn(0.0, 50.0) * 100.0) / 100.0
        _state.update { it.copy(process = it.process.copy(forceKg = forceKg)) }
        recordsStore.saveProcess(_state.value.process)
    }

    /** 键盘直接设定保持时间（0~99.9 s，1 位小数） */
    fun setHoldSec(value: Double) {
        val holdSec = Math.round(value.coerceIn(0.0, 99.9) * 10.0) / 10.0
        _state.update { it.copy(process = it.process.copy(holdSec = holdSec)) }
        recordsStore.saveProcess(_state.value.process)
    }
    /** 归零：只清零行程设定值，不驱动电机 */
    fun clearTravel() = adjustTravelTo(0.0)

    /** 受力归零 */
    fun clearForce() {
        _state.update { it.copy(process = it.process.copy(forceKg = 0.0)) }
        recordsStore.saveProcess(_state.value.process)
    }

    /** 保持时间归零 */
    fun clearHold() {
        _state.update { it.copy(process = it.process.copy(holdSec = 0.0)) }
        recordsStore.saveProcess(_state.value.process)
    }

    /** 当前导程（mm） */
    private fun leadMm(): Double {
        val value = _state.value.calibration.leadMm
        return if (value > 0.0) value else 4.0
    }

    /** mm → 指令数（按当前标定） */
    private fun mmToCounts(mm: Double): Int {
        val cal = _state.value.calibration
        val pulses = if (cal.pulsesPerRev > 0) cal.pulsesPerRev else 1000
        return Math.round(mm / leadMm() * pulses).toInt()
    }

    /** 指令数 → mm（按当前标定） */
    private fun countsToMm(counts: Int): Double {
        val cal = _state.value.calibration
        val pulses = if (cal.pulsesPerRev > 0) cal.pulsesPerRev else 1000
        return counts.toDouble() / pulses * leadMm()
    }

    /** 保存运动标定（每圈指令数 / 导程），并重建驱动实例 */
    fun setCalibration(pulsesPerRev: Int, lead: Double) {
        val calibration = CalibrationView(
            pulsesPerRev = pulsesPerRev.coerceIn(100, 1_000_000),
            leadMm = lead.coerceIn(0.1, 100.0),
        )
        _state.update { it.copy(calibration = calibration) }
        recordsStore.saveCalibration(calibration)
        master?.let { m ->
            stepper = Cl257rDriver(
                master = m,
                slaveId = AppConfig.STEPPER_SLAVE,
                pulsesPerRev = calibration.pulsesPerRev,
                leadMm = calibration.leadMm,
            )
        }
        appendLog(
            "INFO", "",
            "标定已保存：每圈指令数 ${calibration.pulsesPerRev}，导程 ${calibration.leadMm} mm",
        )
        _state.update { it.copy(error = "标定已保存：每圈指令数 ${calibration.pulsesPerRev}，导程 ${calibration.leadMm} mm") }
    }
    /** 点动步长（0.01 ~ 5 mm） */
    fun setStepMm(value: Double) {
        val step = value.coerceIn(AppConfig.STEP_OPTIONS_MM.first(), AppConfig.STEP_OPTIONS_MM.last())
        _state.update { it.copy(process = it.process.copy(stepMm = step)) }
        recordsStore.saveProcess(_state.value.process)
    }

    private fun adjustTravelTo(value: Double) {
        val next = value.coerceIn(0.0, AppConfig.MAX_TRAVEL_MM)
        _state.update { it.copy(process = it.process.copy(travelMm = next)) }
    }

    fun adjustForce(delta: Double) {
        val next = ((_state.value.process.forceKg + delta).coerceIn(0.0, 50.0) * 1000).toInt() / 1000.0
        _state.update { it.copy(process = it.process.copy(forceKg = next)) }
    }

    fun adjustHold(delta: Double) {
        val next = ((_state.value.process.holdSec + delta).coerceIn(0.0, 99.9) * 10).toInt() / 10.0
        _state.update { it.copy(process = it.process.copy(holdSec = next)) }
    }

    fun saveConditions() {
        recordsStore.saveProcess(_state.value.process)
        appendLog("INFO", "", "工艺参数已保存")
    }

    /* ------------------------------ 测试流程 ------------------------------ */

    fun startTest() {
        val s = _state.value
        if (motionBusy || testJob?.isActive == true) return
        if (s.devices[DeviceKey.STEPPER]?.state != DeviceState.ONLINE ||
            s.devices[DeviceKey.WEIGHT]?.state != DeviceState.ONLINE ||
            s.devices[DeviceKey.RESISTANCE]?.state != DeviceState.ONLINE
        ) {
            _state.update { it.copy(error = "三台设备需全部在线才能开始测试") }
            return
        }
        val process = s.process
        if (process.travelMm <= 0.0) {
            _state.update { it.copy(error = "请先设置行程") }
            return
        }
        if (process.forceKg <= 0.0) {
            _state.update { it.copy(error = "请先设置受力值") }
            return
        }
        if (process.travelMm > AppConfig.MAX_TRAVEL_MM - AppConfig.SAFE_MARGIN_MM) {
            _state.update { it.copy(error = "行程超出安全上限") }
            return
        }

        testJob = viewModelScope.launch {
            motionBusy = true
            _state.update {
                it.copy(
                    motionBusy = true,
                    error = null,
                    test = TestRun(
                        TestPhase.MOVING,
                        "压接中…（%.2f mm / %.1f s / 受力 %.2f kg）".format(
                            process.travelMm,
                            AppConfig.PRESS_PROFILE_MS / 1000.0,
                            process.forceKg,
                        ),
                    ),
                )
            }
            appendLog(
                "INFO", "",
                "开始测试：行程 %.2f mm，受力 %.3f kg，保持 %.1f 秒".format(process.travelMm, process.forceKg, process.holdSec),
            )
            var pressure = 0.0
            var resistance: Double? = null
            var startCounts = 0
            var axisDown = false
            var recordWritten = false
            try {
                val profileSec = AppConfig.PRESS_PROFILE_MS / 1000.0
                val rampMs = (AppConfig.PRESS_PROFILE_MS / 2).toInt()
                startCounts = withStepper { readI32(Cl257rRegisters.FEEDBACK_POSITION) }
                // 驱动器在启动定位时锁定加速/减速时间，途中改 P10-34 不生效。
                // 压接移动一开始就用「加速 1s + 减速 100ms」，并降低峰值速度，
                // 保证总时长仍约 2s；受力达标时 Bit5 停止才能立即停住。
                val fastDecelMs = AppConfig.FAST_STOP_DECEL_MS
                val cruiseMs = (AppConfig.PRESS_PROFILE_MS - rampMs - fastDecelMs).coerceAtLeast(0)
                val effectiveSec = (0.5 * rampMs + cruiseMs + 0.5 * fastDecelMs) / 1000.0
                val peakMmPerSec = process.travelMm / effectiveSec
                val speedRpm = (peakMmPerSec * 60.0 / leadMm()).toInt().coerceAtLeast(1)

                val travelCounts = mmToCounts(process.travelMm)
                // 超出设定受力太多的安全限值：兜底急停，防止压坏工件
                val safetyLimitKg = process.forceKg * 1.5 + 1.0

                // 空载基线：快速接近阶段用「基线 + 0.3 kg」判定接触
                pollWeight()
                val baselineForce = _state.value.snapshot.weightKg ?: 0.0
                val contactThreshold = baselineForce + AppConfig.CONTACT_DELTA_KG
                appendLog("INFO", "", "测力基线 %.3f kg，接触判定阈值 %.3f kg".format(baselineForce, contactThreshold))

                // 第一段：快速接近（约 2 s 梯形曲线）
                withStepper {
                    setPositioningParams(speedRpm, rampMs, fastDecelMs)
                    startRelativeMove(-travelCounts)
                }
                axisDown = true

                var forceReached = false
                var contactDetected = false
                val moveStart = System.currentTimeMillis()
                val expectedEnd = moveStart + AppConfig.PRESS_PROFILE_MS + 150
                val deadline = moveStart + AppConfig.PRESS_PROFILE_MS + 1500
                // 快速接近阶段只读测力（不穿插读驱动器状态），采样约 40 ms/次
                while (System.currentTimeMillis() < deadline) {
                    pollWeight()
                    val force = _state.value.snapshot.weightKg ?: 0.0
                    if (force >= safetyLimitKg) {
                        runCatching { withStepper { emergencyStop() } }
                        throw IllegalStateException("受力超限 %.3f kg（安全限值 %.3f kg），已急停".format(force, safetyLimitKg))
                    }
                    if (force >= process.forceKg) {
                        forceReached = true
                        appendLog("INFO", "", "受力达标：%.3f kg（设定 %.3f kg）".format(force, process.forceKg))
                        stopPressMotion()
                        break
                    }
                    if (force >= contactThreshold) {
                        contactDetected = true
                        appendLog("INFO", "", "检测到接触：%.3f kg，切换慢速压接".format(force))
                        stopPressMotion()
                        break
                    }
                    if (System.currentTimeMillis() >= expectedEnd) {
                        pollStepper()
                        val word = _state.value.monitor?.statusWord
                        if (word != null && (word shr 3) and 1 == 1) throw IllegalStateException("驱动器报故障，请检查 P0B-08")
                        if (word == null || ((word shr 2) and 1) == 0) break
                    }
                    delay(AppConfig.FORCE_POLL_MS)
                }
                waitForMotionStop(safetyLimitKg)
                if (!forceReached) {
                    val settledForce = _state.value.snapshot.weightKg ?: 0.0
                    if (settledForce >= process.forceKg) {
                        forceReached = true
                        appendLog("INFO", "", "停止后受力达标：%.3f kg（设定 %.3f kg）".format(settledForce, process.forceKg))
                    }
                }

                // 第二段：接触后慢速压到设定受力，减小停止过冲
                if (contactDetected && !forceReached) {
                    val posAfterFast = withStepper { readI32(Cl257rRegisters.FEEDBACK_POSITION) }
                    val remaining = travelCounts - kotlin.math.abs(posAfterFast - startCounts)
                    if (remaining > 5) {
                        val creepRpm = ((AppConfig.CREEP_SPEED_MM_PER_SEC * 60.0) / leadMm()).toInt().coerceAtLeast(1)
                        withStepper {
                            setPositioningParams(creepRpm, AppConfig.ACCEL_MS, AppConfig.FAST_STOP_DECEL_MS)
                            startRelativeMove(-remaining)
                        }
                        val creepSpeedMmPerSec = creepRpm * leadMm() / 60.0
                        val creepMm = countsToMm(remaining)
                        val creepExpectedMs = (0.5 * AppConfig.ACCEL_MS + 0.5 * AppConfig.FAST_STOP_DECEL_MS +
                            creepMm / creepSpeedMmPerSec * 1000.0).toLong()
                        val creepStart = System.currentTimeMillis()
                        val creepExpectedEnd = creepStart + creepExpectedMs + 200
                        val creepDeadline = creepStart + creepExpectedMs + 1500
                        while (System.currentTimeMillis() < creepDeadline) {
                            pollWeight()
                            val force = _state.value.snapshot.weightKg ?: 0.0
                            if (force >= safetyLimitKg) {
                                runCatching { withStepper { emergencyStop() } }
                                throw IllegalStateException("受力超限 %.3f kg（安全限值 %.3f kg），已急停".format(force, safetyLimitKg))
                            }
                            if (force >= process.forceKg) {
                                forceReached = true
                                appendLog("INFO", "", "受力达标：%.3f kg（设定 %.3f kg）".format(force, process.forceKg))
                                stopPressMotion()
                                break
                            }
                            if (System.currentTimeMillis() >= creepExpectedEnd) {
                                pollStepper()
                                val word = _state.value.monitor?.statusWord
                                if (word != null && (word shr 3) and 1 == 1) throw IllegalStateException("驱动器报故障，请检查 P0B-08")
                                if (word == null || ((word shr 2) and 1) == 0) break
                            }
                            delay(AppConfig.CREEP_POLL_MS)
                        }
                        waitForMotionStop(safetyLimitKg)
                    }
                }

                val stopCounts = withStepper { readI32(Cl257rRegisters.FEEDBACK_POSITION) }
                val movedCounts = kotlin.math.abs(stopCounts - startCounts)
                val movedMm = countsToMm(movedCounts)
                appendLog(
                    "INFO", "",
                    "压接到位：命令 %.2f mm，实际 %.2f mm%s，停稳测力 %.3f kg".format(
                        process.travelMm, movedMm, if (forceReached) "（受力达标停止）" else "（走满行程）",
                        _state.value.snapshot.weightKg ?: 0.0,
                    ),
                )

                // 复位参数在保压前写好，保压结束只发目标+控制字；回升用固定较快速度，不慢速回升
                if (movedCounts > 0) {
                    val returnRpm = (AppConfig.RETURN_SPEED_MM_PER_SEC * 60.0 / leadMm()).toInt().coerceAtLeast(1)
                    withStepper { setPositioningParams(returnRpm, AppConfig.ACCEL_MS, AppConfig.DECEL_MS) }
                }

                // 保压
                // 保压：严格按真实时间计时；测力/电阻在后台子协程采样，不拖长保压时间
                val total = process.holdSec.coerceAtLeast(0.1)
                val holdEnd = System.currentTimeMillis() + (total * 1000).toLong()
                val sampleJob = launch {
                    while (isActive && System.currentTimeMillis() < holdEnd) {
                        pollWeight()
                        pollResistance()
                    }
                }
                try {
                    while (System.currentTimeMillis() < holdEnd) {
                        val holdForce = _state.value.snapshot.weightKg ?: 0.0
                        if (holdForce >= safetyLimitKg) {
                            runCatching { withStepper { emergencyStop() } }
                            throw IllegalStateException("保压时受力超限 %.3f kg，已急停".format(holdForce))
                        }
                        val remaining = ((holdEnd - System.currentTimeMillis()) / 1000.0).coerceAtLeast(0.0)
                        _state.update {
                            it.copy(
                                test = it.test.copy(
                                    phase = TestPhase.HOLDING,
                                    message = "保压中…剩余 %.1f 秒".format(remaining),
                                ),
                            )
                        }
                        delay(50)
                    }
                } finally {
                    sampleJob.cancel()
                }
                pollWeight()
                pollResistance()

                // 判定
                pressure = _state.value.snapshot.weightKg ?: 0.0
                resistance = _state.value.snapshot.resistanceOhm
                val forceOk = pressure >= process.forceKg - AppConfig.FORCE_TOLERANCE_KG
                val resistanceOk = resistance != null &&
                    resistance >= AppConfig.RESISTANCE_MIN_OHM &&
                    resistance <= AppConfig.RESISTANCE_MAX_OHM
                val pass = forceOk && resistanceOk

                // 复位：按实际走过的距离相对退回起点
                if (movedCounts > 0) {
                    _state.update { it.copy(test = it.test.copy(phase = TestPhase.RETURNING, message = "复位中…")) }
                    withStepper {
                        startRelativeMove(movedCounts)
                        waitInPosition(AppConfig.MOVE_TIMEOUT_MS)
                    }
                    axisDown = false
                    pollOnce()
                }

                // 记录
                val record = TestRecord(
                    seq = recordsStore.nextSeq(_state.value.records),
                    time = recordsStore.nowText(),
                    travelMm = process.travelMm,
                    forceKg = process.forceKg,
                    holdSec = process.holdSec,
                    pressureKg = pressure,
                    resistanceOhm = resistance ?: 0.0,
                    pass = pass,
                )
                val records = recordsStore.append(record)
                recordWritten = true
                _state.update {
                    it.copy(
                        records = records,
                        test = it.test.copy(
                            phase = TestPhase.DONE,
                            message = if (pass) "测试完成：合格" else "测试完成：不合格",
                            pass = pass,
                            pressureKg = pressure,
                            resistanceOhm = resistance,
                        ),
                    )
                }
                appendLog("INFO", "", "测试完成 #${record.seq}：压力 %.3f kg，电阻 %s，%s".format(
                    pressure, resistance?.let { "%.1f Ω".format(it) } ?: "-", if (pass) "合格" else "不合格"))
            } catch (e: Exception) {
                // 任何中断（含安全保护）都先尝试把轴退回起点，避免停在压紧位置
                if (axisDown) {
                    val recovered = runCatching {
                        val nowCounts = withStepper { readI32(Cl257rRegisters.FEEDBACK_POSITION) }
                        val back = startCounts - nowCounts
                        if (back != 0) {
                            val backRpm = (AppConfig.RETURN_SPEED_MM_PER_SEC * 60.0 / leadMm()).toInt().coerceAtLeast(1)
                            withStepper {
                                setPositioningParams(backRpm, AppConfig.ACCEL_MS, AppConfig.DECEL_MS)
                                startRelativeMove(back)
                                waitInPosition(AppConfig.MOVE_TIMEOUT_MS)
                            }
                        }
                        axisDown = false
                        back
                    }.getOrNull()
                    if (recovered != null) {
                        appendLog("INFO", "", "测试中断，已回升复位到起点")
                    } else {
                        appendLog("ERR", "", "测试中断，自动回升失败，请手动处理")
                    }
                }
                val message = CommErrors.describe(e)
                // 不论测试结果如何，都要把这次测试记录到右侧列表（中断按不合格记录）
                if (!recordWritten) {
                    val failPressure = _state.value.snapshot.weightKg ?: pressure
                    val failResistance = _state.value.snapshot.resistanceOhm ?: resistance
                    val record = TestRecord(
                        seq = recordsStore.nextSeq(_state.value.records),
                        time = recordsStore.nowText(),
                        travelMm = process.travelMm,
                        forceKg = process.forceKg,
                        holdSec = process.holdSec,
                        pressureKg = failPressure,
                        resistanceOhm = failResistance ?: 0.0,
                        pass = false,
                    )
                    val records = recordsStore.append(record)
                    recordWritten = true
                    _state.update { it.copy(records = records) }
                    appendLog("ERR", "", "测试中断 #${record.seq} 已记录：压力 %.3f kg，电阻 %s".format(
                        failPressure, failResistance?.let { "%.1f Ω".format(it) } ?: "-"))
                }
                _state.update { it.copy(test = TestRun(TestPhase.ERROR, "测试中断：$message")) }
                appendLog("ERR", "", "测试中断：$message")
            } finally {
                motionBusy = false
                _state.update { it.copy(motionBusy = false) }
            }
        }
    }

    /* ------------------------------ 记录与日志 ------------------------------ */

    fun exportRecords() {
        val records = _state.value.records
        if (records.isEmpty()) {
            _state.update { it.copy(lastExport = "暂无记录可导出") }
            return
        }
        val path = runCatching { recordsStore.exportCsv(records).absolutePath }.getOrNull()
        _state.update { it.copy(lastExport = path ?: "导出失败") }
    }

    fun clearExportNote() {
        _state.update { it.copy(lastExport = null) }
    }

    private fun bindLog(master: ModbusMaster) {
        logJob?.cancel()
        logJob = viewModelScope.launch {
            master.events.collect { event ->
                when (event) {
                    is ModbusEvent.Tx -> appendLog("TX", event.frame.toHex(), "发送")
                    is ModbusEvent.Rx -> appendLog("RX", event.frame.toHex(), "应答 %.1f ms".format(event.rttMs))
                    is ModbusEvent.Retry -> appendLog("INFO", "", "第 ${event.attempt} 次重试（${event.reason ?: ""}）")
                    is ModbusEvent.BadFrame -> appendLog("ERR", event.frame.toHex(), "CRC 校验失败")
                    is ModbusEvent.Failure -> appendLog("ERR", "", event.error.message ?: "通信错误")
                    is ModbusEvent.Unsolicited -> appendLog("INFO", event.bytes.toHex(), "未请求的数据")
                    is ModbusEvent.Discarded -> appendLog("INFO", event.bytes.toHex(), "超时后的迟到数据（已丢弃）")
                }
            }
        }
    }

    private fun appendLog(direction: String, hex: String, note: String) {
        val entry = LogEntry(
            time = SimpleDateFormat("HH:mm:ss.SSS", Locale.CHINA).format(Date()),
            direction = direction,
            hex = hex,
            note = note,
        )
        synchronized(logRing) {
            logRing.addFirst(entry)
            while (logRing.size > 3000) logRing.removeLast()
        }
        // 限流刷新界面日志（显示最近 500 条；上传日志仍使用完整 3000 条缓冲）
        synchronized(logFlushLock) {
            if (logFlushJob?.isActive != true) {
                logFlushJob = viewModelScope.launch {
                    delay(250)
                    synchronized(logFlushLock) { logFlushJob = null }
                    logEntriesFlow.value = synchronized(logRing) { logRing.take(500) }
                }
            }
        }
    }

    fun clearLog() {
        synchronized(logRing) { logRing.clear() }
        synchronized(logFlushLock) {
            logFlushJob?.cancel()
            logFlushJob = null
        }
        logEntriesFlow.value = emptyList()
    }

    /** 当前完整日志快照（上传用） */
    private fun logSnapshot(): List<LogEntry> = synchronized(logRing) { logRing.toList() }

    /** 检查并安装 VPS 上的新版本 */
    private var updateJob: Job? = null

    fun checkUpdate() {
        // 防止连点/重复触发导致并发下载
        if (updateJob?.isActive == true) return
        updateJob = viewModelScope.launch {
            _state.update { it.copy(updateText = "检查中…") }
            try {
                val pkg = getApplication<android.app.Application>().packageManager
                    .getPackageInfo(getApplication<android.app.Application>().packageName, 0)
                val currentCode = if (android.os.Build.VERSION.SDK_INT >= 28) pkg.longVersionCode.toInt() else @Suppress("DEPRECATION") pkg.versionCode
                val currentName = pkg.versionName ?: ""
                val info = UpdateManager.check(currentCode)
                if (info == null) {
                    _state.update { it.copy(error = "已是最新版本 $currentName") }
                    return@launch
                }
                _state.update { it.copy(updateText = "下载 ${info.versionName}…") }
                val apk = UpdateManager.download(getApplication(), info) { percent ->
                    _state.update { it.copy(updateText = "下载 ${info.versionName} $percent%") }
                }
                UpdateManager.install(getApplication(), apk)
                _state.update { it.copy(error = "下载完成，请按系统提示安装") }
                appendLog("INFO", "", "已下载更新 ${info.versionName}，等待安装")
            } catch (e: Exception) {
                val message = CommErrors.describe(e)
                _state.update { it.copy(error = "检查更新失败：$message") }
                appendLog("ERR", "", "检查更新失败：$message")
            } finally {
                _state.update { it.copy(updateText = null) }
            }
        }
    }
    /** 上传当前操作日志到 VPS（/upload），便于远程排查 */
    fun uploadLog() {
        val entries = logSnapshot()
        val text = buildString {
            appendLine("DuelSpotStepper 日志 ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())}")
            entries.forEach { appendLine("${it.time} [${it.direction}] ${it.hex} ${it.note}") }
        }
        val name = "applog-${SimpleDateFormat("MMdd-HHmmss", Locale.CHINA).format(Date())}.txt"
        viewModelScope.launch {
            _state.update { it.copy(error = "正在上传日志…") }
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { uploadBytes(text.toByteArray(Charsets.UTF_8), name) }.getOrDefault(false)
            }
            if (ok) {
                appendLog("INFO", "", "日志已上传：$name")
                _state.update { it.copy(error = "日志已上传：$name") }
            } else {
                appendLog("ERR", "", "日志上传失败")
                _state.update { it.copy(error = "日志上传失败，请检查网络") }
            }
        }
    }

    /** 失联时静默上传一份日志，不打扰界面 */
    private fun uploadLogSilent() {
        val entries = logSnapshot()
        val text = buildString {
            appendLine("DuelSpotStepper 日志 ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())}")
            entries.forEach { appendLine("${it.time} [${it.direction}] ${it.hex} ${it.note}") }
        }
        val name = "applog-${SimpleDateFormat("MMdd-HHmmss", Locale.CHINA).format(Date())}.txt"
        viewModelScope.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { uploadBytes(text.toByteArray(Charsets.UTF_8), name) }
            }
        }
    }

    private fun uploadBytes(bytes: ByteArray, name: String): Boolean {
        val connection = (java.net.URL("http://16.179.188.205:7001/upload").openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 10_000
            readTimeout = 20_000
            setRequestProperty("Content-Type", "application/octet-stream")
            setRequestProperty("X-Filename", name)
        }
        connection.outputStream.use { it.write(bytes) }
        val code = connection.responseCode
        connection.disconnect()
        return code == 200
    }
    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    /* ------------------------------ 辅助 ------------------------------ */

    private fun requireStepper(): Cl257rDriver = stepper ?: throw IllegalStateException("串口未连接")
    private fun requireResistance(): ResistanceModuleDriver = resistance ?: throw IllegalStateException("串口未连接")
    private fun requireWeight(): Y201Driver = weight ?: throw IllegalStateException("串口未连接")

    private suspend fun <T> withStepper(block: suspend Cl257rDriver.() -> T): T =
        requireStepper().block()

    private fun ByteArray.toHex(): String =
        joinToString(" ") { "%02X".format(it) }
}
