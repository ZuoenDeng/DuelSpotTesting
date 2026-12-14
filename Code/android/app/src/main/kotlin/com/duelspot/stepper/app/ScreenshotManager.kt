package com.duelspot.stepper.app

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 界面截图：抓取当前 Activity 的 decorView，保存到应用目录并自动上传到 VPS，
 * 方便远程查看各界面实际效果。
 */
object ScreenshotManager {

    private const val UPLOAD_URL = "http://16.179.188.205:7001/upload"

    fun captureAndUpload(activity: Activity) {
        val view = activity.window.decorView
        if (view.width <= 0 || view.height <= 0) {
            Toast.makeText(activity, "截图失败：界面尚未布局完成", Toast.LENGTH_SHORT).show()
            return
        }
        // decorView 绘制必须在主线程完成
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val name = "shot-${System.currentTimeMillis()}.png"

        CoroutineScope(Dispatchers.IO).launch {
            val bytes = ByteArrayOutputStream().use { output ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
                output.toByteArray()
            }
            val dir = File(activity.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
            val local = File(dir, name)
            runCatching { local.writeBytes(bytes) }
            val uploaded = runCatching { upload(bytes, name) }.getOrDefault(false)
            withContext(Dispatchers.Main) {
                val text = if (uploaded) {
                    "截图已上传"
                } else {
                    "截图已保存（上传失败）：${local.absolutePath}"
                }
                Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun upload(bytes: ByteArray, name: String): Boolean {
        val connection = (URL(UPLOAD_URL).openConnection() as HttpURLConnection).apply {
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
}

/** 从 Compose 的 Context 里取当前 Activity */
fun Context.findActivity(): Activity? {
    var context: Context = this
    while (context is ContextWrapper) {
        if (context is Activity) return context
        context = context.baseContext
    }
    return null
}
