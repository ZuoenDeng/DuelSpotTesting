package com.duelspot.stepper.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duelspot.stepper.app.ui.AppTheme
import com.duelspot.stepper.app.ui.BrandBlue
import com.duelspot.stepper.app.ui.BrandBlueSoft
import com.duelspot.stepper.app.ui.ErrorRed
import com.duelspot.stepper.app.ui.FieldBackground
import com.duelspot.stepper.app.ui.PageBackground
import com.duelspot.stepper.app.ui.SuccessGreen
import com.duelspot.stepper.app.ui.TextMuted
import com.duelspot.stepper.app.ui.TextPrimary
import com.duelspot.stepper.transport.serial.SerialDiagnostics
import com.duelspot.stepper.transport.serial.SerialToolPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 串口收发测试工具：选串口/波特率打开，显示接收（HEX+文本），支持单次与定时发送。
 * 用于和平板外接设备（或电脑 USB-485）对测收发。
 */
class SerialToolActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AppTheme { SerialToolScreen() } }
    }
}

private val BAUD_LIST = listOf(9600, 19200, 38400, 57600, 115200, 4800, 230400)
private val RS485_MODES = listOf(
    -1 to "自动",
    0 to "普通串口",
    1 to "ENABLED",
    2 to "ENABLED|RTS_ON_SEND",
    4 to "手动 RTS",
)

@Composable
private fun SerialToolScreen() {
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val context = LocalContext.current
    val port = remember { SerialToolPort() }

    val ports = remember { SerialDiagnostics.listNodes() }
    var selectedPort by remember { mutableStateOf(ports.firstOrNull { it.contains("ttyS4") } ?: ports.firstOrNull() ?: "") }
    var baud by remember { mutableStateOf(9600) }
    var parity by remember { mutableStateOf(0) }
    var stopBits by remember { mutableStateOf(1) }
    var rs485Mode by remember { mutableStateOf(0) }
    var opened by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("选择串口后点「打开」") }
    var rxText by remember { mutableStateOf("") }
    var rxBytes by remember { mutableStateOf(0) }
    var txHex by remember { mutableStateOf("01 03 00 50 00 02 C4 1A") }
    var txIsHex by remember { mutableStateOf(true) }
    var intervalMs by remember { mutableStateOf("500") }
    var timerOn by remember { mutableStateOf(false) }
    var sentCount by remember { mutableStateOf(0) }
    var readJob by remember { mutableStateOf<Job?>(null) }
    var timerJob by remember { mutableStateOf<Job?>(null) }

    fun appendRx(chunk: ByteArray) {
        val hex = chunk.joinToString(" ") { "%02X".format(it) }
        val ascii = chunk.joinToString("") { if (it in 32..126) it.toInt().toChar().toString() else "." }
        rxBytes += chunk.size
        rxText = buildString {
            append(rxText)
            if (rxText.isNotEmpty()) append("\n")
            append("[RX ${rxBytes - chunk.size + 1}~$rxBytes] $hex")
            append("  |$ascii|")
        }.takeLast(20000)
    }

    fun parseTx(): ByteArray? = if (txIsHex) {
        val cleaned = txHex.replace(" ", "").replace("\n", "").replace(",", "")
        if (cleaned.length % 2 != 0) null
        else runCatching {
            ByteArray(cleaned.length / 2) { index ->
                cleaned.substring(index * 2, index * 2 + 2).toInt(16).toByte()
            }
        }.getOrNull()
    } else {
        txHex.toByteArray(Charsets.UTF_8)
    }

    fun sendOnce() {
        if (!port.isOpen) {
            status = "请先打开串口"
            return
        }
        val bytes = parseTx()
        if (bytes == null || bytes.isEmpty()) {
            status = "发送内容不合法（HEX 需偶数位）"
            return
        }
        val written = port.write(bytes)
        status = if (written >= 0) "已发送 ${bytes.size} 字节：${bytes.joinToString(" ") { "%02X".format(it) }}" else "发送失败"
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(PageBackground)
            .padding(12.dp)
            .pointerInput(Unit) { detectTapGestures(onTap = { focusManager.clearFocus() }) },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("串口收发测试", fontSize = 20.sp, color = TextPrimary)
            Spacer(Modifier.width(12.dp))
            Text(status, fontSize = 12.sp, color = TextMuted)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { (context as? android.app.Activity)?.let { ScreenshotManager.captureAndUpload(it) } }) { Text("截图") }
            TextButton(onClick = { (context as? android.app.Activity)?.finish() }) { Text("返回") }
        }
        Spacer(Modifier.height(8.dp))

        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // 左：参数
            Column(
                Modifier.width(380.dp).fillMaxHeight()
                    .background(Color.White, RoundedCornerShape(10.dp)).padding(12.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Picker("串口", selectedPort.ifBlank { "（无可用串口）" }, ports) { selectedPort = it }
                Picker("波特率", baud.toString(), BAUD_LIST.map { it.toString() }) { baud = it.toInt() }
                Picker("校验位", parityName(parity), listOf("无校验", "偶校验", "奇校验")) {
                    parity = when (it) { "偶校验" -> 1; "奇校验" -> 2; else -> 0 }
                }
                Picker("停止位", "$stopBits", listOf("1", "2")) { stopBits = it.toInt() }
                Picker("RS485 模式", RS485_MODES.first { it.first == rs485Mode }.second, RS485_MODES.map { it.second }) { label ->
                    rs485Mode = RS485_MODES.first { it.second == label }.first
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            if (opened) {
                                readJob?.cancel(); timerJob?.cancel(); timerOn = false
                                port.close(); opened = false; status = "已关闭"
                            } else {
                                val error = port.open(selectedPort, baud, 8, parity, stopBits, rs485Mode)
                                if (error != null) {
                                    status = error
                                } else {
                                    opened = true
                                    status = "已打开 ${selectedPort}，RS485 flags=${port.rs485Flags()}"
                                    readJob = scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                        val buffer = ByteArray(1024)
                                        while (isActive && port.isOpen) {
                                            val count = port.read(buffer, 50)
                                            if (count > 0) {
                                                val chunk = buffer.copyOf(count)
                                                withMain { appendRx(chunk) }
                                            }
                                        }
                                    }
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = if (opened) ErrorRed else BrandBlue),
                    ) { Text(if (opened) "关闭" else "打开") }

                    OutlinedButton(onClick = { rxText = ""; rxBytes = 0 }) { Text("清空接收") }
                }

                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("发送格式：", fontSize = 12.sp, color = TextMuted)
                    TextButton(onClick = { txIsHex = true }) {
                        Text("HEX", color = if (txIsHex) BrandBlue else TextMuted)
                    }
                    TextButton(onClick = { txIsHex = false }) {
                        Text("文本", color = if (!txIsHex) BrandBlue else TextMuted)
                    }
                }
                OutlinedTextField(
                    value = txHex,
                    onValueChange = { txHex = it },
                    label = { Text(if (txIsHex) "发送内容（HEX，如 01 03 00 50 00 02 C4 1A）" else "发送文本") },
                    modifier = Modifier.fillMaxWidth().height(72.dp),
                    textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = intervalMs,
                        onValueChange = { intervalMs = it.filter { c -> c.isDigit() } },
                        label = { Text("定时(ms)") },
                        modifier = Modifier.width(110.dp),
                    )
                    Button(onClick = { sendOnce() }, enabled = opened) { Text("发送一次") }
                    Button(
                        onClick = {
                            if (timerOn) {
                                timerJob?.cancel(); timerOn = false
                                status = "已停止定时发送（共 ${sentCount} 次）"
                            } else {
                                if (!port.isOpen) {
                                    status = "请先打开串口"
                                } else {
                                    val period = intervalMs.toLongOrNull()?.coerceAtLeast(50) ?: 500
                                    timerOn = true
                                    sentCount = 0
                                    timerJob = scope.launch {
                                        while (isActive && port.isOpen) {
                                            val bytes = parseTx()
                                            if (bytes == null || bytes.isEmpty()) {
                                                status = "发送内容不合法（HEX 需偶数位），已停止定时"
                                                timerOn = false
                                                break
                                            }
                                            val written = withContext(Dispatchers.IO) { port.write(bytes) }
                                            if (written < 0) {
                                                status = "发送失败，已停止定时"
                                                timerOn = false
                                                break
                                            }
                                            sentCount += 1
                                            status = "定时发送中：第 ${sentCount} 次，间隔 ${period} ms"
                                            delay(period)
                                        }
                                        timerOn = false
                                    }
                                }
                            }
                        },
                        enabled = opened,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (timerOn) ErrorRed else BrandBlueSoft,
                            contentColor = if (timerOn) Color.White else BrandBlue,
                        ),
                    ) { Text(if (timerOn) "停止定时" else "定时发送") }
                }

                OutlinedButton(
                    onClick = { txHex = "03 03 0B 07 00 01 36 0D"; txIsHex = true },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("填入 读站号3状态字") }
            }

            // 右：接收
            Column(
                Modifier.weight(1f).fillMaxHeight()
                    .background(Color.White, RoundedCornerShape(10.dp)).padding(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("接收区", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                    Spacer(Modifier.width(8.dp))
                    Text("共 $rxBytes 字节", fontSize = 11.sp, color = SuccessGreen)
                    Spacer(Modifier.weight(1f))
                    Text(if (opened) "已打开" else "未打开", fontSize = 11.sp, color = if (opened) SuccessGreen else TextMuted)
                }
                Spacer(Modifier.height(6.dp))
                Column(
                    Modifier.fillMaxSize().background(FieldBackground, RoundedCornerShape(8.dp))
                        .padding(8.dp).verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        rxText.ifBlank { "（等待数据…）" },
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = if (rxText.isBlank()) TextMuted else TextPrimary,
                    )
                }
            }
        }
    }
}

private fun parityName(parity: Int): String = when (parity) {
    1 -> "偶校验"
    2 -> "奇校验"
    else -> "无校验"
}

@Composable
private fun Picker(label: String, value: String, options: List<String>, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 12.sp, color = TextMuted, modifier = Modifier.width(78.dp))
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.weight(1f)) {
            Text(value, fontSize = 12.sp, color = TextPrimary, fontFamily = FontFamily.Monospace)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(option) }, onClick = { expanded = false; onSelect(option) })
            }
        }
    }
}

/** 从 IO 线程切回主线程更新 Compose 状态 */
private suspend fun withMain(block: () -> Unit) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { block() }
