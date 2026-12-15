package com.duelspot.stepper.transport.serial

import com.duelspot.stepper.core.modbus.SerialConfig
import com.duelspot.stepper.core.modbus.SerialTransport
import com.duelspot.stepper.core.modbus.TransportException
import com.duelspot.stepper.core.modbus.TransportInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileDescriptor

/**
 * Android 自带 RS485 串口（/dev/ttyS*）传输层实现。
 *
 * 工业平板/一体机的 485 口通常挂在 /dev/ttyS1、ttyS3、ttyHSL0、ttyMSM0 等节点，
 * 需要该节点对 App 可读写（常见做法：系统镜像里放开节点权限，或设备已 root 后 chmod 666）。
 */
class TtySerialTransport(
    private val nodePath: String = "",
    /** RS485 模式：-1 自动 / 0 关闭 / 1 ENABLED / 2 ENABLED|RTS_ON_SEND */
    var rs485Mode: Int = -1,
) : SerialTransport {

    private var fileDescriptor: FileDescriptor? = null
    private var scope: CoroutineScope? = null
    private var readJob: Job? = null
    private var dataCallback: ((ByteArray) -> Unit)? = null
    private var errorCallback: ((Throwable) -> Unit)? = null

    override var isOpen: Boolean = false
        private set

    override val info: TransportInfo
        get() = TransportInfo("tty", "系统串口 ${nodePath.ifBlank { "未指定" }}")

    override fun setDataCallback(callback: (ByteArray) -> Unit) {
        dataCallback = callback
    }

    override fun setErrorCallback(callback: (Throwable) -> Unit) {
        errorCallback = callback
    }

    override suspend fun open(config: SerialConfig) = withContext(Dispatchers.IO) {
        val path = config.nodePath.ifBlank { nodePath }
        if (path.isBlank()) throw TransportException("未指定串口节点，例如 /dev/ttyS1")
        ensureAccessible(path)

        val descriptor = NativeSerialPort.open(
            path,
            config.baudRate,
            config.dataBits,
            when (config.parity) {
                com.duelspot.stepper.core.modbus.SerialParity.NONE -> 0
                com.duelspot.stepper.core.modbus.SerialParity.EVEN -> 1
                com.duelspot.stepper.core.modbus.SerialParity.ODD -> 2
            },
            config.stopBits,
            rs485Mode,
        ) ?: throw TransportException(
            "打开串口失败：$path（请确认节点存在且已 chmod 666，可用 adb shell ls -l $path 检查）",
        )

        fileDescriptor = descriptor
        isOpen = true
        startReadLoop()
    }

    override suspend fun close() = withContext(Dispatchers.IO) {
        isOpen = false
        readJob?.cancel()
        readJob = null
        scope?.cancel()
        scope = null
        fileDescriptor?.let { descriptor ->
            runCatching { NativeSerialPort.close(descriptor) }
        }
        fileDescriptor = null
    }

    override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
        val descriptor = fileDescriptor ?: throw TransportException("串口未打开")
        val written = NativeSerialPort.write(descriptor, bytes, bytes.size)
        if (written < 0) throw TransportException("串口写入失败：$nodePath")
    }

    private fun startReadLoop() {
        val readScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = readScope
        readJob = readScope.launch {
            val buffer = ByteArray(1024)
            while (isActive && isOpen) {
                val descriptor = fileDescriptor ?: break
                val count = try {
                    NativeSerialPort.read(descriptor, buffer, READ_TIMEOUT_MS)
                } catch (error: Throwable) {
                    if (isActive) errorCallback?.invoke(TransportException("串口读取异常：${error.message}", error))
                    break
                }
                when {
                    count > 0 -> dataCallback?.invoke(buffer.copyOf(count))
                    count == 0 -> Unit // 超时无数据，继续轮询
                    else -> {
                        if (isActive) errorCallback?.invoke(TransportException("串口读取失败：$nodePath"))
                        break
                    }
                }
                if (count == 0) delay(2)
            }
        }
    }

    private fun ensureAccessible(path: String) {
        val file = File(path)
        if (!file.exists()) {
            throw TransportException("串口节点不存在：$path，可用候选：${SerialPortFinder.candidates.take(6).joinToString()}")
        }
        if (!file.canRead() || !file.canWrite()) {
            throw TransportException("串口节点无读写权限：$path（需系统放开权限或 root 后 chmod 666 $path）")
        }
    }

    companion object {
        private const val READ_TIMEOUT_MS = 50
    }
}
