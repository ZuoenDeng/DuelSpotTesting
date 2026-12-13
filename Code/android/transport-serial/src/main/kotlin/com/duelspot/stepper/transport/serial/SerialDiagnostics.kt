package com.duelspot.stepper.transport.serial

import com.duelspot.stepper.core.modbus.Crc16
import com.duelspot.stepper.core.modbus.ModbusRtu
import java.io.File
import java.io.FileDescriptor

/** 一次端口探测的结果 */
data class PortProbeResult(
    val path: String,
    val rs485Mode: Int,
    val opened: Boolean,
    val rs485Flags: Int,
    val requestHex: String,
    val responseHex: String,
    val rawHex: String,
    val echoSeen: Boolean,
    val rttMs: Double,
    val error: String,
)

/**
 * 串口诊断：不依赖主程序状态，直接打开节点、发一帧、收一段，
 * 用“回显”判断发送通路是否真的通了。
 */
object SerialDiagnostics {

    /** 现场常见的串口节点 + /dev 下所有 tty* */
    fun listNodes(): List<String> {
        val found = linkedSetOf<String>()
        SerialPortFinder.candidates.forEach { if (File(it).exists()) found += it }
        runCatching {
            File("/dev").listFiles()?.forEach { file ->
                if (file.name.startsWith("tty")) found += file.absolutePath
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
     * 在指定节点、指定方向控制方式下读一次从站寄存器。
     * @param rs485Mode -1 自动 / 0 关 / 1 ENABLED / 2 ENABLED|RTS_ON_SEND / 4 手动 RTS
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
            val effectiveMode = if (rs485Mode == MODE_MANUAL_RTS) 0 else rs485Mode
            descriptor = NativeSerialPort.open(path, 9600, 8, 0, 1, effectiveMode)
                ?: return PortProbeResult(path, rs485Mode, false, -1, requestHex, "", "", false, 0.0,
                    "打开失败（权限或节点不可用）")
            flags = NativeSerialPort.queryRs485(descriptor)

            if (rs485Mode == MODE_MANUAL_RTS) NativeSerialPort.setRts(descriptor, 1)
            NativeSerialPort.write(descriptor, request, request.size)
            if (rs485Mode == MODE_MANUAL_RTS) NativeSerialPort.setRts(descriptor, 0)

            val startedAt = System.nanoTime()
            val deadline = System.currentTimeMillis() + timeoutMs
            val buffer = ByteArray(256)
            val received = ArrayList<Byte>()
            while (System.currentTimeMillis() < deadline) {
                val count = NativeSerialPort.read(descriptor, buffer, 25)
                if (count < 0) break
                if (count > 0) {
                    for (i in 0 until count) received.add(buffer[i])
                    if (received.size >= 5 && (received[1].toInt() and 0xFF) == 0x03) {
                        val expected = 3 + (received[2].toInt() and 0xFF) + 2
                        if (received.size >= expected) break
                    }
                }
            }
            val rtt = (System.nanoTime() - startedAt) / 1_000_000.0
            val bytes = received.toByteArray()
            val rawHex = if (bytes.isEmpty()) "" else bytes.joinToString(" ") { "%02X".format(it) }
            val echo = bytes.size >= 4 && request.copyOfRange(0, 4).contentEquals(bytes.copyOfRange(0, 4))

            // 找一个合法应答帧（站号 + 0x03 + CRC 正确）
            var responseHex = ""
            var index = 0
            while (index + 5 <= bytes.size) {
                if ((bytes[index].toInt() and 0xFF) == slaveId &&
                    (bytes[index + 1].toInt() and 0xFF) == 0x03
                ) {
                    val count = bytes[index + 2].toInt() and 0xFF
                    val end = index + 3 + count + 2
                    if (end <= bytes.size) {
                        val frame = bytes.copyOfRange(index, end)
                        if (Crc16.isValid(frame)) {
                            responseHex = frame.joinToString(" ") { "%02X".format(it) }
                            break
                        }
                    }
                }
                index += 1
            }

            PortProbeResult(path, rs485Mode, true, flags, requestHex, responseHex, rawHex, echo, rtt, "")
        } catch (error: Throwable) {
            PortProbeResult(path, rs485Mode, descriptor != null, flags, requestHex, "", "", false, 0.0,
                error.message ?: error.javaClass.simpleName)
        } finally {
            runCatching { descriptor?.let { NativeSerialPort.close(it) } }
        }
    }

    /** 执行 shell 命令并返回输出（用于 dump 设备树 / sysfs） */
    private fun sh(command: String, timeoutMs: Long = 1500): String = runCatching {
        val process = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText().trim()
        process.waitFor()
        output
    }.getOrDefault("(不可用)")

    /**
     * 板级信息：设备树里串口节点、GPIO、cmdline。
     * 用于确认“哪个 ttyS 是 485、方向脚由谁控制”。
     */
    fun boardInfo(): String = buildString {
        appendLine("== 板级信息 ==")
        appendLine("[model] " + sh("cat /proc/device-tree/model"))
        appendLine("[compatible] " + sh("cat /proc/device-tree/compatible"))
        appendLine("[cmdline] " + sh("cat /proc/cmdline"))
        appendLine()
        appendLine("[/proc/device-tree 顶层]")
        appendLine(sh("ls /proc/device-tree"))
        appendLine()
        appendLine("[串口节点]")
        appendLine(sh("ls -d /proc/device-tree/serial@* /proc/device-tree/soc*/serial@* 2>/dev/null"))
        appendLine()
        appendLine("[各串口节点属性]")
        appendLine(
            sh(
                "for d in /proc/device-tree/serial@* /proc/device-tree/soc*/serial@*; do " +
                    "[ -d \"\$d\" ] || continue; echo \"--- \$d\"; " +
                    "for f in status linux,rs485-enabled-at-boot-time rs485-rts-delay pinctrl-names " +
                    "linux,rs485-rx-during-tx dma-names; do " +
                    "if [ -f \"\$d/\$f\" ]; then echo \"  \$f = $(tr -d '\\0' < \"\$d/\$f\")\"; fi; done; done",
            ),
        )
        appendLine()
        appendLine("[/sys/class/tty 设备链接]")
        appendLine(sh("ls -l /sys/class/tty | grep -i 'ttyS\\|ttyHSL\\|ttyMSM' | head -20"))
        appendLine()
        appendLine("[/sys/class/gpio]")
        appendLine(sh("ls /sys/class/gpio 2>/dev/null | head -40"))
        appendLine()
        appendLine("[/sys/class/tty/ttyS*/device/of_node 状态]")
        appendLine(
            sh(
                "for n in /sys/class/tty/ttyS*; do [ -e \"\$n\" ] || continue; " +
                    "echo -n \"\$n -> \"; readlink \"\$n/device/of_node\" 2>/dev/null || echo '(无 of_node)'; done",
            ),
        )
        appendLine()
    }
    const val MODE_MANUAL_RTS = 4

    fun describeMode(mode: Int): String = when (mode) {
        -1 -> "自动(RTS_ON_SEND→ENABLED)"
        0 -> "普通串口(不开 RS485)"
        1 -> "RS485 ENABLED"
        2 -> "RS485 ENABLED|RTS_ON_SEND"
        MODE_MANUAL_RTS -> "手动 RTS 方向"
        else -> "未知($mode)"
    }

    fun describeFlags(flags: Int): String = when {
        flags < 0 -> "内核不支持/未知"
        flags == 0 -> "0x0000（未启用）"
        else -> "0x%04X".format(flags)
    }
}
