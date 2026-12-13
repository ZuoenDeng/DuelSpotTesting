package com.duelspot.stepper.app

import android.os.Build
import com.duelspot.stepper.transport.serial.SerialDiagnostics
import com.duelspot.stepper.transport.serial.SerialToolPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket

/**
 * 远程调试通道：平板主动连 VPS 中继（7001），按行收发命令。
 *
 * 命令：
 *   PING / PORTS / OPEN <path> <baud> <parity> <stop> <rs485> / CLOSE
 *   TX <hex> / RX <ms> / MON ON|OFF / LOOP <ms> <hex> / STOP
 *   DIAG / QUIT
 * 每条命令的应答以 #END 结尾；MON/LOOP 期间会主动推送 RX 行。
 */
class RemoteChannel(private val log: (String) -> Unit) {

    private var socket: Socket? = null
    private var reader: BufferedReader? = null
    private var writer: BufferedWriter? = null
    private var job: Job? = null
    private var loopJob: Job? = null
    private var readJob: Job? = null

    private val serial = SerialToolPort()
    private val rxBuffer = ArrayList<Byte>()

    @Volatile
    private var monitoring = false

    val isConnected: Boolean get() = socket?.isConnected == true

    fun connect(scope: CoroutineScope, host: String, port: Int, token: String) {
        disconnect()
        job = scope.launch(Dispatchers.IO) {
            try {
                log("连接 $host:$port …")
                val s = Socket()
                s.connect(InetSocketAddress(host, port), 8000)
                socket = s
                reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                writer = BufferedWriter(OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8))
                writeLine("HELLO $token ${Build.MODEL} Android${Build.VERSION.RELEASE}")
                log("已连接中继，等待命令")
                while (isActive) {
                    val line = reader?.readLine() ?: break
                    log("← $line")
                    handle(line)
                }
                log("中继连接已断开")
            } catch (error: Throwable) {
                log("连接失败：${error.message ?: error.javaClass.simpleName}")
            } finally {
                closeQuietly()
            }
        }
    }

    fun disconnect() {
        loopJob?.cancel()
        readJob?.cancel()
        job?.cancel()
        job = null
        closeQuietly()
    }

    private fun closeQuietly() {
        monitoring = false
        runCatching { serial.close() }
        runCatching { socket?.close() }
        socket = null
        reader = null
        writer = null
    }

    private fun writeLine(text: String) {
        runCatching {
            writer?.write(text + "\n")
            writer?.flush()
        }
    }

    private fun reply(vararg lines: String) {
        lines.forEach { writeLine(it) }
        writeLine("#END")
    }

    private suspend fun handle(raw: String) {
        val line = raw.trim()
        if (line.isEmpty()) return
        val parts = line.split(" ", limit = 2)
        when (parts[0].uppercase()) {
            "PING" -> reply("PONG")
            "PORTS" -> reply("PORTS " + SerialDiagnostics.listNodes().joinToString(";"))
            "USBINFO" -> {
                reply(*usbInfo().toTypedArray())
            }
            "OPEN" -> handleOpen(parts.getOrNull(1) ?: "")
            "CLOSE" -> {
                readJob?.cancel()
                loopJob?.cancel()
                serial.close()
                reply("OK closed")
            }
            "TX" -> {
                val bytes = parseHex(parts.getOrNull(1) ?: "")
                if (bytes == null) reply("ERR HEX 不合法")
                else {
                    val n = serial.write(bytes)
                    reply(if (n >= 0) "OK tx $n" else "ERR 发送失败")
                }
            }
            "RX" -> {
                val ms = parts.getOrNull(1)?.toIntOrNull() ?: 300
                delay(ms.toLong())
                reply("RX " + takeRxHex())
            }
            "MON" -> {
                monitoring = parts.getOrNull(1)?.uppercase() == "ON"
                reply("OK mon ${if (monitoring) "on" else "off"}")
            }
            "LOOP" -> handleLoop(parts.getOrNull(1) ?: "")
            "STOP" -> {
                loopJob?.cancel()
                loopJob = null
                reply("OK stopped")
            }
            "DIAG" -> handleDiag()
            "QUIT" -> {
                reply("OK bye")
                disconnect()
            }
            else -> reply("ERR 未知命令：${parts[0]}")
        }
    }

    private fun handleOpen(rest: String) {
        val args = rest.split(" ")
        if (args.size < 5) {
            reply("ERR 用法：OPEN <path> <baud> <parity> <stop> <rs485>")
            return
        }
        val path = args[0]
        val baud = args[1].toIntOrNull() ?: 9600
        val parity = args[2].toIntOrNull() ?: 0
        val stop = args[3].toIntOrNull() ?: 1
        val mode = args[4].toIntOrNull() ?: 0
        val error = serial.open(path, baud, 8, parity, stop, mode)
        if (error != null) {
            reply("ERR $error")
            return
        }
        rxBuffer.clear()
        readJob?.cancel()
        readJob = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            val buffer = ByteArray(1024)
            while (isActive && serial.isOpen) {
                val n = serial.read(buffer, 40)
                if (n > 0) {
                    val chunk = buffer.copyOf(n)
                    synchronized(rxBuffer) { chunk.forEach { rxBuffer.add(it) } }
                    if (monitoring) writeLine("RX " + chunk.joinToString(" ") { "%02X".format(it) })
                }
            }
        }
        reply("OK open $path flags=${serial.rs485Flags()}")
    }

    private fun handleLoop(rest: String) {
        val args = rest.split(" ", limit = 2)
        val period = args.getOrNull(0)?.toLongOrNull() ?: 500L
        val bytes = parseHex(args.getOrNull(1) ?: "")
        if (bytes == null || bytes.isEmpty()) {
            reply("ERR 用法：LOOP <ms> <hex>")
            return
        }
        loopJob?.cancel()
        loopJob = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            while (isActive) {
                serial.write(bytes)
                delay(period.coerceAtLeast(50))
            }
        }
        reply("OK loop ${period}ms ${bytes.size}B")
    }

    private suspend fun handleDiag() {
        val nodes = SerialDiagnostics.listNodes()
        val modes = listOf(0, 1, 2, -1, SerialDiagnostics.MODE_MANUAL_RTS)
        writeLine("DIAG nodes=${nodes.joinToString(";")}")
        for (path in nodes) {
            if (path.endsWith("/tty") || path.contains("FIQ") || path.contains("ttyS7")) continue
            for (mode in modes) {
                withContext(Dispatchers.IO) {
                    val result = SerialDiagnostics.probe(
                        path = path,
                        slaveId = 3,
                        startAddress = 0x0B07,
                        quantity = 1,
                        rs485Mode = mode,
                        timeoutMs = 250,
                    )
                    val text = buildString {
                        append("DIAG $path [${SerialDiagnostics.describeMode(mode)}] ")
                        when {
                            !result.opened -> append("open-fail ${result.error}")
                            result.responseHex.isNotBlank() -> append("OK ${result.responseHex}")
                            result.echoSeen -> append("echo-only ${result.rawHex}")
                            else -> append("no-byte flags=${SerialDiagnostics.describeFlags(result.rs485Flags)}")
                        }
                    }
                    writeLine(text)
                }
            }
        }
        writeLine("#END")
    }

    /** USB 总线枚举 + 相关内核模块，判断 USB-485 是否被系统识别 */
    private fun usbInfo(): List<String> {
        val lines = mutableListOf<String>()
        val base = java.io.File("/sys/bus/usb/devices")
        runCatching {
            base.listFiles()?.sortedBy { it.name }?.forEach { device ->
                val idVendor = runCatching { java.io.File(device, "idVendor").readText().trim() }.getOrDefault("")
                val idProduct = runCatching { java.io.File(device, "idProduct").readText().trim() }.getOrDefault("")
                if (idVendor.isBlank()) return@forEach
                val product = runCatching { java.io.File(device, "product").readText().trim() }.getOrDefault("")
                val manufacturer = runCatching { java.io.File(device, "manufacturer").readText().trim() }.getOrDefault("")
                lines += "USB ${device.name} ${idVendor}:${idProduct} $manufacturer $product"
            }
        }
        if (lines.isEmpty()) lines += "USB (无设备信息或 /sys 不可读)"
        val modules = runCatching { java.io.File("/proc/modules").readText() }.getOrDefault("")
        val serialModules = modules.lineSequence()
            .filter { it.contains("usbserial") || it.contains("ftdi") || it.contains("ch34") || it.contains("pl2303") || it.contains("cp210") }
            .map { it.substringBefore(" ") }
            .toList()
        lines += "MODULES " + (if (serialModules.isEmpty()) "无 usb-serial 驱动模块" else serialModules.joinToString(";"))
        return lines
    }

    private fun takeRxHex(): String {
        synchronized(rxBuffer) {
            if (rxBuffer.isEmpty()) return ""
            val text = rxBuffer.joinToString(" ") { "%02X".format(it) }
            rxBuffer.clear()
            return text
        }
    }

    private fun parseHex(text: String): ByteArray? {
        val cleaned = text.replace(" ", "").replace(",", "")
        if (cleaned.isEmpty() || cleaned.length % 2 != 0) return null
        return runCatching {
            ByteArray(cleaned.length / 2) { index ->
                cleaned.substring(index * 2, index * 2 + 2).toInt(16).toByte()
            }
        }.getOrNull()
    }
}
