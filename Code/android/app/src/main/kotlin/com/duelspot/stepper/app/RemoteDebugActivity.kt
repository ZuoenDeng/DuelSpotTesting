package com.duelspot.stepper.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duelspot.stepper.app.ui.AppTheme
import com.duelspot.stepper.app.ui.BrandBlue
import com.duelspot.stepper.app.ui.ErrorRed
import com.duelspot.stepper.app.ui.FieldBackground
import com.duelspot.stepper.app.ui.PageBackground
import com.duelspot.stepper.app.ui.SuccessGreen
import com.duelspot.stepper.app.ui.TextMuted
import com.duelspot.stepper.app.ui.TextPrimary

/** 远程调试通道页：平板主动连 VPS 中继，接受服务器端下发的串口命令 */
class RemoteDebugActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AppTheme { RemoteDebugScreen() } }
    }
}

@Composable
private fun RemoteDebugScreen() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("remote", android.content.Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()

    var host by remember { mutableStateOf(prefs.getString("host", "16.179.188.205") ?: "") }
    var port by remember { mutableStateOf(prefs.getString("port", "7001") ?: "7001") }
    var token by remember { mutableStateOf(prefs.getString("token", "duelspot2026") ?: "") }
    var status by remember { mutableStateOf("未连接") }
    var connected by remember { mutableStateOf(false) }
    var logText by remember { mutableStateOf("") }

    val channel = remember {
        RemoteChannel { line ->
            logText = (logText + "\n" + line).takeLast(8000)
        }
    }

    fun append(text: String) {
        logText = (logText + "\n" + text).takeLast(8000)
    }

    Column(Modifier.fillMaxSize().background(PageBackground).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("远程调试通道", fontSize = 20.sp, color = TextPrimary)
            Spacer(Modifier.width(12.dp))
            Text(status, fontSize = 12.sp, color = if (connected) SuccessGreen else TextMuted)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { (context as? android.app.Activity)?.finish() }) { Text("返回") }
        }
        Spacer(Modifier.height(8.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = host,
                onValueChange = { host = it.trim() },
                label = { Text("服务器 IP") },
                modifier = Modifier.width(200.dp),
            )
            OutlinedTextField(
                value = port,
                onValueChange = { port = it.filter { c -> c.isDigit() } },
                label = { Text("端口") },
                modifier = Modifier.width(100.dp),
            )
            OutlinedTextField(
                value = token,
                onValueChange = { token = it.trim() },
                label = { Text("令牌") },
                modifier = Modifier.width(160.dp),
            )
            Button(
                onClick = {
                    if (connected) {
                        channel.disconnect()
                        connected = false
                        status = "已断开"
                        append("已断开")
                    } else {
                        prefs.edit().putString("host", host).putString("port", port).putString("token", token).apply()
                        channel.connect(scope, host, port.toIntOrNull() ?: 7001, token)
                        connected = true
                        status = "连接中…"
                        append("开始连接 $host:$port")
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = if (connected) ErrorRed else BrandBlue),
            ) { Text(if (connected) "断开" else "连接") }

            OutlinedButton(onClick = { logText = "" }) { Text("清空日志") }
        }

        Spacer(Modifier.height(10.dp))
        Column(
            Modifier.fillMaxSize().background(Color.White, RoundedCornerShape(10.dp)).padding(10.dp),
        ) {
            Text("通道日志（服务器下发命令会显示在这里）", fontSize = 11.sp, color = TextMuted)
            Spacer(Modifier.height(6.dp))
            Column(
                Modifier.fillMaxSize().background(FieldBackground, RoundedCornerShape(8.dp))
                    .padding(8.dp).verticalScroll(rememberScrollState()),
            ) {
                Text(
                    logText.ifBlank { "（尚未连接）" },
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = if (logText.isBlank()) TextMuted else TextPrimary,
                )
            }
        }
    }
}
