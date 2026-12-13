package com.duelspot.stepper.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duelspot.stepper.app.ui.AppTheme
import com.duelspot.stepper.app.ui.BrandBlue
import com.duelspot.stepper.app.ui.BrandBlueSoft
import com.duelspot.stepper.app.ui.PageBackground
import com.duelspot.stepper.app.ui.TextPrimary
import com.duelspot.stepper.app.ui.TextSecondary
import com.duelspot.stepper.transport.serial.SerialDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 串口诊断页：枚举 /dev/tty*、检查权限与 RS485 支持，
 * 并逐个「端口 × RS485 模式 × 从站」发帧测试，生成可导出的报告。
 */
class DiagActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AppTheme { DiagScreen() } }
    }
}

@Composable
private fun DiagScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("点「开始诊断」后会把每个串口、每种 RS485 模式都试一遍（约 20~60 秒）") }
    var report by remember { mutableStateOf("") }
    var savedPath by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().background(PageBackground).padding(16.dp)) {
        Text("串口诊断", fontSize = 22.sp, color = TextPrimary)
        Spacer(Modifier.height(6.dp))
        Text(status, fontSize = 12.sp, color = TextSecondary)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = {
                    running = true
                    report = ""
                    savedPath = null
                    scope.launch {
                        val text = runDiagnostics { line ->
                            status = line
                        }
                        report = text
                        running = false
                        status = "诊断完成，可保存或复制报告"
                    }
                },
                enabled = !running,
                colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
            ) { Text(if (running) "诊断中…" else "开始诊断") }

            OutlinedButton(
                onClick = {
                    val path = saveReport(context, report)
                    savedPath = path
                    status = if (path != null) "已保存：$path" else "保存失败"
                },
                enabled = report.isNotBlank(),
            ) { Text("保存为 txt") }

            OutlinedButton(
                onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("串口诊断", report))
                    status = "报告已复制到剪贴板"
                },
                enabled = report.isNotBlank(),
            ) { Text("复制") }
        }
        savedPath?.let {
            Spacer(Modifier.height(6.dp))
            Text("文件：$it", fontSize = 11.sp, color = BrandBlue)
        }
        Spacer(Modifier.height(10.dp))
        Column(
            Modifier
                .fillMaxSize()
                .background(androidx.compose.ui.graphics.Color.White, RoundedCornerShape(10.dp))
                .padding(12.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                report.ifBlank { "（报告会显示在这里）" },
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = if (report.isBlank()) TextSecondary else TextPrimary,
            )
        }
    }
}

/** 后台执行诊断，返回完整报告文本 */
private suspend fun runDiagnostics(onProgress: (String) -> Unit): String = withContext(Dispatchers.IO) {
    val builder = StringBuilder()
    builder.append(SerialDiagnostics.buildReportHeader())
    onProgress("枚举串口节点…")

    val nodes = SerialDiagnostics.listNodes()
    builder.appendLine("== 串口节点（共 ${nodes.size} 个）==")
    if (nodes.isEmpty()) builder.appendLine("(未找到 /dev/tty*)")
    nodes.forEach { path ->
        builder.appendLine("$path  ${SerialDiagnostics.nodeAccess(path)}")
        builder.appendLine("    ${SerialDiagnostics.lsLine(path)}")
    }
    builder.appendLine()

    builder.appendLine("== /proc/tty/driver/serial ==")
    builder.appendLine(SerialDiagnostics.procSerial())
    builder.appendLine()

    // 端口 × RS485 模式 × 从站
    val modes = listOf(0, 1, 2, -1, SerialDiagnostics.MODE_MANUAL_RTS)
    val slaves = listOf(3, 2, 1)
    var anyResponse = false
    var anyEcho = false
    for (path in nodes) {
        builder.appendLine("== $path ==")
        for (mode in modes) {
            onProgress("测试 $path / ${SerialDiagnostics.describeMode(mode)} …")
            val lines = StringBuilder()
            var modeHasResponse = false
            for (slave in slaves) {
                val result = SerialDiagnostics.probe(
                    path = path,
                    slaveId = slave,
                    startAddress = if (slave == 1) 0x0050 else 0x0B07,
                    quantity = if (slave == 1) 2 else 1,
                    rs485Mode = mode,
                    timeoutMs = 250,
                )
                val head = "  [${SerialDiagnostics.describeMode(mode)}] 站号 $slave"
                if (result.echoSeen) anyEcho = true
                when {
                    !result.opened -> lines.appendLine("$head → 打开失败：${result.error}")
                    result.responseHex.isNotBlank() -> {
                        modeHasResponse = true
                        anyResponse = true
                        lines.appendLine(
                            "$head → 收到应答 ${result.responseHex}（${"%.1f".format(result.rttMs)} ms，flags=${SerialDiagnostics.describeFlags(result.rs485Flags)}）",
                        )
                    }
                    result.echoSeen -> lines.appendLine(
                        "$head → 无应答，但收到本机回显（发送通路正常；flags=${SerialDiagnostics.describeFlags(result.rs485Flags)}）" +
                            "RX=${result.rawHex}",
                    )
                    result.rawHex.isNotBlank() -> lines.appendLine(
                        "$head → 无有效应答（flags=${SerialDiagnostics.describeFlags(result.rs485Flags)}）RX=${result.rawHex}" +
                            (if (result.error.isNotBlank()) " 错误：${result.error}" else ""),
                    )
                    else -> lines.appendLine(
                        "$head → 无任何字节（flags=${SerialDiagnostics.describeFlags(result.rs485Flags)}；TX=${result.requestHex}）" +
                            (if (result.error.isNotBlank()) " 错误：${result.error}" else ""),
                    )
                }
            }
            if (modeHasResponse || lines.contains("打开失败")) {
                builder.append(lines)
            } else {
                builder.appendLine("  [${SerialDiagnostics.describeMode(mode)}] 三站号均无应答")
            }
        }
        builder.appendLine()
    }

    builder.appendLine("== 结论 ==")
    when {
        anyResponse -> builder.appendLine("✅ 有端口/模式收到应答，请优先使用该端口与模式连接。")
        anyEcho -> {
            builder.appendLine("⚠ 有端口能收到本机回显：发送通路正常，但设备没有应答。")
            builder.appendLine("   请检查：A/B 是否接反、设备是否上电、站号/波特率是否与设备一致、总线是否接了终端电阻。")
        }
        else -> {
            builder.appendLine("❌ 所有端口都没有任何回显字节：发送通路未打通。")
            builder.appendLine("   常见原因：")
            builder.appendLine("   1) 该组 ttyS 不是 485 口（板上可能另有 485 端子/拨码开关，切到 485）")
            builder.appendLine("   2) 485 方向脚由 GPIO 控制，内核不支持 TIOCSRS485 且 RTS 也不是方向脚")
            builder.appendLine("   3) 端口被配置成 RS232（电平不同，485 设备收不到）")
            builder.appendLine("   4) 线接错端子（A/B 接在 232 的 TX/RX 上）")
        }
    }
    builder.toString()
}

private fun saveReport(context: Context, report: String): String? {
    if (report.isBlank()) return null
    return runCatching {
        val dir = context.getExternalFilesDir("diag") ?: context.filesDir
        if (!dir.exists()) dir.mkdirs()
        val name = "串口诊断_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.CHINA).format(Date())}.txt"
        val file = File(dir, name)
        file.writeText(report, Charsets.UTF_8)
        file.absolutePath
    }.getOrNull()
}
