package com.duelspot.stepper.transport.serial

import com.duelspot.stepper.core.modbus.ModbusRtu
import java.io.File
import java.io.FileDescriptor

/**
 * 串口诊断：不依赖主程序状态，直接打开节点、发一帧、收一帧，
 * 用于现场确认「哪个 /dev/ttyS* 才是 485、是否需要 RS485 模式」。
 */
data class PortProbeResult(
    val path: String,
    val rs485Mode: Int,
    val opened: Boolean,
    val rs485Flags: Int,
    val requestHex: String,
    val responseHex: String,
    val rttMs: Double,
    val error: String,
)

object SerialDiagnostics {

    /** 现场常见的串口节点 + /dev 下所有 tty* */
    fun listNodes(): List<String> {
        val found = linkedSetOf<String>()
        SerialPortFinder.candidates.forEach { if (File(it).exists()) found += it }
        runCatching {
            File("/dev").listFiles()?.forEach { file ->
                val name = file.name
                if (name.startsWith("tty")) found += file.absolutePath
            }
        }
        return found.sorted()
    }

    fun nodeAccess(path: String): String {
        val file = File(path)
        if (!file.exists()) return "不存在"
        val read = if (file.canRead()) "可读" else "不可读"
        val write = if (file.canWrite()) "可写" else "不可写"
        return "存在，$read，$write"
    }

    fun lsLine(path: String): String = runCatching {
        val process = ProcessBuilder("ls", "-l", path).redirectErrorStream(true).start()
        process.inputStream.bufferedReader().readText().trim()
    }.getOrDefault("(ls 不可用)")

    fun procSerial(): String = runCatching {
        File("/proc/tty/driver/serial").readText().trim()
    }.getOrDefault("(无权限或不存在)")

    fun buildReportHeader(): String = buildString {
        appendLine("双点毛细管压接工装 · 串口诊断报告")
        appendLine("时间：${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA).format(java.util.Date())}")
        appendLine("机型：${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
        appendLine("系统：Android ${android.os.Build.VERSION.RELEASE}（API ${android.os.Build.VERSION.SDK_INT}）")
        appendLine("ABI：${android.os.Build.SUPPORTED_ABIS.joinToString()}")
        appendLine()
    }

    /**
     * 在指定节点、指定 RS485 模式下读一次从站寄存器。
     * @param rs485Mode -1 自动 / 0 关 / 1 ENABLED / 2 ENABLED|RTS_ON_SEND
     */
    fun probe(
        path: String,
        slaveId: Int,
        startAddress: Int,
        quantity: Int,
        rs485Mode: Int,
        timeoutMs: Int = 300,
    ): PortProbeResult {
        val request = ModbusRtu.readHoldingRequest(slaveId, startAddress, quantity)
        val requestHex = request.joinToString(" ") { "%02X".format(it) }

        var descriptor: FileDescriptor? = null
        var flags = -1
        return try {
            descriptor = NativeSerialPort.open(path, 9600, 8, 0, 1, rs485Mode)
                ?: return PortProbeResult(path, rs485Mode, false, -1, requestHex, "", 0.0, "打开失败（权限或节点不可用）")
            flags = NativeSerialPort.queryRs485(descriptor)
            NativeSerialPort.write(descriptor, request, request.size)

            val startedAt = System.nanoTime()
            val deadline = System.currentTimeMillis() + timeoutMs
            val buffer = ByteArray(256)
            val received = ArrayList<Byte>()
            while (System.currentTimeMillis() < deadline) {
                val count = NativeSerialPort.read(descriptor, buffer, 30)
                if (count < 0) break
                if (count > 0) {
                    for (i in 0 until count) received.add(buffer[i])
                    // 0x03 应答：站号 功能码 字节数 数据 CRC(2)
                    if (received.size >= 5 && (received[1].toInt() and 0xFF) == 0x03) {
                        val expected = 3 + (received[2].toInt() and 0xFF) + 2
                        if (received.size >= expected) break
                    }
                }
            }
            val rtt = (System.nanoTime() - startedAt) / 1_000_000.0
            val responseHex = if (received.isEmpty()) "" else received.joinToString(" ") { "%02X".format(it) }
            PortProbeResult(path, rs485Mode, true, flags, requestHex, responseHex, rtt, "")
        } catch (error: Throwable) {
            PortProbeResult(path, rs485Mode, descriptor != null, flags, requestHex, "", 0.0,
                error.message ?: error.javaClass.simpleName)
        } finally {
            runCatching { descriptor?.let { NativeSerialPort.close(it) } }
        }
    }

    fun describeMode(mode: Int): String = when (mode) {
        -1 -> "自动(RTS_ON_SEND→ENABLED)"
        0 -> "普通串口(不开 RS485)"
        1 -> "RS485 ENABLED"
        2 -> "RS485 ENABLED|RTS_ON_SEND"
        else -> "未知($mode)"
    }

    fun describeFlags(flags: Int): String = when {
        flags < 0 -> "不支持/未知"
        flags == 0 -> "0x0000（未启用）"
        else -> "0x%04X".format(flags)
    }
}
