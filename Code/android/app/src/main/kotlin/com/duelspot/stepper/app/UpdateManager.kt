package com.duelspot.stepper.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** VPS 上的版本清单：version.json */
data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val url: String,
    val sha256: String? = null,
    val notes: String? = null,
)

/**
 * 在线升级：从 VPS 拉取 version.json，比较 versionCode，
 * 下载 APK 并用 FileProvider 触发系统安装器。
 */
object UpdateManager {

    /** 版本清单地址（部署在 VPS 上，见 tools/update-server 说明） */
    const val MANIFEST_URL = "http://16.179.188.205:7001/version.json"

    suspend fun check(currentVersionCode: Int): UpdateInfo? = withContext(Dispatchers.IO) {
        val text = httpGet(MANIFEST_URL).toString(Charsets.UTF_8)
        val json = JSONObject(text)
        val info = UpdateInfo(
            versionCode = json.optInt("versionCode", 0),
            versionName = json.optString("versionName", ""),
            url = json.optString("url", ""),
            sha256 = json.optString("sha256", "").takeIf { it.isNotBlank() },
            notes = json.optString("notes", "").takeIf { it.isNotBlank() },
        )
        if (info.versionCode <= currentVersionCode) null else info
    }

    /**
     * 断点续传下载：
     * - 进度保存在 .part 文件里，异常/断线后带 Range: bytes=N- 继续
     * - 服务端回 206 则追加；回 200（不支持 Range）则从头开始
     * - 最多重试 8 次；完成后校验 sha256
     */
    suspend fun download(context: Context, info: UpdateInfo, onProgress: (Int) -> Unit = {}): File =
        withContext(Dispatchers.IO) {
            val target = File(context.cacheDir, "update-${info.versionCode}.apk")
            val part = File(context.cacheDir, "update-${info.versionCode}.apk.part")
            // 已下载且校验通过：直接复用，避免重复点击/安装取消后再次从头下载
            if (target.exists() && info.sha256 != null) {
                val existingSha = runCatching { sha256(target) }.getOrNull()
                if (existingSha.equals(info.sha256, ignoreCase = true)) return@withContext target
            }
            var lastError: Exception? = null
            for (attempt in 1..8) {
                try {
                    val existing = if (part.exists()) part.length() else 0L
                    val connection = (URL(info.url).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 15_000
                        readTimeout = 60_000
                        instanceFollowRedirects = true
                        if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
                    }
                    val code = connection.responseCode
                    if (code != 200 && code != 206) {
                        connection.disconnect()
                        throw java.io.IOException("HTTP $code")
                    }
                    val append = code == 206 && existing > 0
                    if (!append) part.delete()

                    val total = if (code == 206) {
                        connection.getHeaderField("Content-Range")
                            ?.substringAfter('/', "")?.toLongOrNull() ?: -1L
                    } else {
                        connection.contentLengthLong
                    }
                    var written = if (append) existing else 0L
                    var lastPercent = -1
                    if (total > 0) {
                        lastPercent = ((written * 100) / total).toInt()
                        onProgress(lastPercent)
                    }
                    connection.inputStream.use { input ->
                        java.io.FileOutputStream(part, append).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                written += read
                                if (total > 0) {
                                    val percent = ((written * 100) / total).toInt()
                                    if (percent != lastPercent) {
                                        lastPercent = percent
                                        onProgress(percent)
                                    }
                                }
                            }
                        }
                    }
                    connection.disconnect()

                    info.sha256?.let { expected ->
                        val actual = sha256(part)
                        if (!actual.equals(expected, ignoreCase = true)) {
                            part.delete()
                            throw java.io.IOException("安装包校验失败")
                        }
                    }
                    if (info.sha256 == null && total > 0 && written != total) {
                        throw java.io.IOException("下载不完整（$written/$total）")
                    }
                    if (target.exists()) target.delete()
                    if (!part.renameTo(target)) throw java.io.IOException("保存安装包失败")
                    return@withContext target
                } catch (e: Exception) {
                    lastError = e
                    // 保留 .part，下一轮从断点继续
                    kotlinx.coroutines.delay(500L * attempt)
                }
            }
            throw java.io.IOException("下载失败（已重试 8 次）：${lastError?.message ?: "未知错误"}")
        }

    /** 触发系统安装器；需要用户允许「安装未知来源应用」 */
    fun install(context: Context, apk: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            // 引导用户开启本应用的安装权限
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun httpGet(url: String): ByteArray {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
        }
        return connection.inputStream.use { it.readBytes() }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
