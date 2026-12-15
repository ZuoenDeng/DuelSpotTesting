package com.duelspot.stepper.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LogUploadResult(val ok: Boolean, val name: String)

/**
 * 通信/操作日志仓库：
 * - 内存循环缓冲最多 3000 条（诊断/上传用）；
 * - 界面日志流最多显示最近 500 条，并以 250 ms 限流刷新，避免每帧串口数据都刷新界面；
 * - 上传走 VPS /upload 接口。
 * 与 CommViewModel 解耦，线程安全。
 */
class LogRepository(private val scope: CoroutineScope) {

    private val ring = ArrayDeque<LogEntry>()
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    private val flushLock = Any()
    private var flushJob: Job? = null

    fun append(direction: String, hex: String, note: String) {
        val entry = LogEntry(
            time = SimpleDateFormat("HH:mm:ss.SSS", Locale.CHINA).format(Date()),
            direction = direction,
            hex = hex,
            note = note,
        )
        synchronized(ring) {
            ring.addFirst(entry)
            while (ring.size > MAX_RING) ring.removeLast()
        }
        synchronized(flushLock) {
            if (flushJob?.isActive != true) {
                flushJob = scope.launch {
                    delay(FLUSH_MS)
                    synchronized(flushLock) { flushJob = null }
                    _entries.value = synchronized(ring) { ring.take(UI_LIMIT) }
                }
            }
        }
    }

    fun clear() {
        synchronized(ring) { ring.clear() }
        synchronized(flushLock) {
            flushJob?.cancel()
            flushJob = null
        }
        _entries.value = emptyList()
    }

    /** 完整日志快照（上传用，最新在前） */
    fun snapshot(): List<LogEntry> = synchronized(ring) { ring.toList() }

    fun formatText(entries: List<LogEntry> = snapshot()): String = buildString {
        appendLine("DuelSpotStepper 日志 ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())}")
        entries.forEach { appendLine("${it.time} [${it.direction}] ${it.hex} ${it.note}") }
    }

    /** 上传当前完整日志到 VPS；网络读取放到 IO 线程 */
    suspend fun upload(): LogUploadResult {
        val name = "applog-${SimpleDateFormat("MMdd-HHmmss", Locale.CHINA).format(Date())}.txt"
        val text = formatText()
        val ok = withContext(Dispatchers.IO) {
            runCatching { post(text.toByteArray(Charsets.UTF_8), name) }.getOrDefault(false)
        }
        return LogUploadResult(ok, name)
    }

    private fun post(bytes: ByteArray, name: String): Boolean {
        val connection = (URL(UPLOAD_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 10_000
            readTimeout = 20_000
            setRequestProperty("Content-Type", "application/octet-stream")
            setRequestProperty("X-Filename", name)
        }
        try {
            connection.outputStream.use { it.write(bytes) }
            return connection.responseCode == 200
        } catch (e: IOException) {
            return false
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val MAX_RING = 3000
        private const val UI_LIMIT = 500
        private const val FLUSH_MS = 250L
        private const val UPLOAD_URL = "http://16.179.188.205:7001/upload"
    }
}
