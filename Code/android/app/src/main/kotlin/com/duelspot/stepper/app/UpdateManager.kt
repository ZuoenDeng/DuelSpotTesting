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

    suspend fun download(context: Context, info: UpdateInfo, onProgress: (Int) -> Unit = {}): File =
        withContext(Dispatchers.IO) {
            val target = File(context.cacheDir, "update-${info.versionCode}.apk")
            if (target.exists()) target.delete()
            val connection = (URL(info.url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 60_000
                instanceFollowRedirects = true
            }
            connection.inputStream.use { input ->
                val total = connection.contentLengthLong.coerceAtLeast(-1)
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var written = 0L
                    var lastPercent = -1
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        written += read
                        if (total > 0) {
                            val percent = (written * 100 / total).toInt()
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
                val actual = sha256(target)
                require(actual.equals(expected, ignoreCase = true)) { "安装包校验失败" }
            }
            target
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
