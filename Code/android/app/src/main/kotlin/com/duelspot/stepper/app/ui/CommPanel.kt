package com.duelspot.stepper.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duelspot.stepper.app.AppConfig
import com.duelspot.stepper.app.CommViewModel
import com.duelspot.stepper.app.ConnStatus
import com.duelspot.stepper.app.DeviceKey
import com.duelspot.stepper.app.DeviceOrder
import com.duelspot.stepper.app.DeviceState
import com.duelspot.stepper.app.UiState

/**
 * 通信抽屉：串口连接、标定与从机状态。
 * 通信参数出厂固定（9600 8N1、站号 1/2/3），界面不提供修改入口。
 */
@Composable
fun CommPanel(state: UiState, viewModel: CommViewModel, onClose: () -> Unit) {
    var tab by remember { mutableIntStateOf(0) }

    Box(Modifier.fillMaxSize()) {
        // 遮罩
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0x3316233A))
                .clickable { onClose() },
        )
        Column(
            Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .fillMaxWidth(0.9f)
                .width(520.dp)
                .background(Color.White),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("RS-485 通信", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                    Text("三设备共用总线 · 9600 8N1", fontSize = 11.sp, color = TextMuted)
                }
                TextButton(onClick = onClose) { Text("关闭") }
            }

            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                listOf("设备", "日志").forEachIndexed { index, label ->
                    TextButton(
                        onClick = { tab = index },
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = if (tab == index) BrandBlue else TextMuted,
                        ),
                    ) {
                        Text(label, fontWeight = if (tab == index) FontWeight.Bold else FontWeight.Normal)
                    }
                }
            }
            HorizontalDivider(color = BorderColor)

            when (tab) {
                0 -> DeviceTab(state, viewModel)
                else -> LogTab(viewModel)
            }
        }
    }
}

/* ------------------------------ 设备页 ------------------------------ */

@Composable
private fun DeviceTab(state: UiState, viewModel: CommViewModel) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        SectionLabel("串口")
        if (state.serialConfig.portOptions.isEmpty()) {
            Text(
                "未找到可读写的 /dev/ttyS* 节点，请检查系统权限。",
                fontSize = 12.sp,
                color = ErrorRed,
                modifier = Modifier.padding(vertical = 6.dp),
            )
        } else {
            state.serialConfig.portOptions.forEach { path ->
                val selected = path == state.serialConfig.portPath
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .border(1.dp, if (selected) BrandBlue else BorderColor, RoundedCornerShape(8.dp))
                        .background(if (selected) BrandBlueSoft else Color.White, RoundedCornerShape(8.dp))
                        .clickable { viewModel.selectPort(path) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(path, fontSize = 13.sp, color = TextPrimary, fontFamily = FontFamily.Monospace)
                    Spacer(Modifier.weight(1f))
                    Text(
                        if (selected) "已选择" else "选择",
                        fontSize = 11.sp,
                        color = if (selected) BrandBlue else TextMuted,
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = { viewModel.refreshPorts() },
                colors = ButtonDefaults.buttonColors(containerColor = BrandBlueSoft, contentColor = BrandBlue),
            ) { Text("刷新串口") }
            Button(
                onClick = { viewModel.connect() },
                enabled = state.connection != ConnStatus.CONNECTED && state.connection != ConnStatus.CONNECTING,
            ) { Text("连接") }
            OutlinedButton(
                onClick = { viewModel.disconnect() },
                enabled = state.connection == ConnStatus.CONNECTED || state.connection == ConnStatus.ERROR,
            ) { Text("断开") }
        }

        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            var pulsesText by remember { mutableStateOf(state.calibration.pulsesPerRev.toString()) }
            OutlinedTextField(
                value = pulsesText,
                onValueChange = { pulsesText = it.filter { c -> c.isDigit() } },
                label = { Text("每圈指令数", fontSize = 11.sp) },
                singleLine = true,
                modifier = Modifier.width(118.dp),
            )
            OutlinedButton(onClick = {
                viewModel.setCalibration(pulsesText.toIntOrNull() ?: 1000)
            }) { Text("保存标定", fontSize = 12.sp) }
        }
        Text("导程固定 5 mm；实测位移有偏差时只调整每圈指令数", fontSize = 10.sp, color = TextMuted)
        Spacer(Modifier.height(6.dp))
        Text(
            "状态：${state.connText}｜${AppConfig.BAUD_RATE} 8N1｜${AppConfig.FRAME_GAP_MS} ms 帧间隔",
            fontSize = 11.sp,
            color = TextMuted,
        )

        Spacer(Modifier.height(16.dp))
        SectionLabel("从机状态")
        DeviceOrder.forEach { key ->
            DeviceRow(state, viewModel, key)
            Spacer(Modifier.height(8.dp))
        }

        Spacer(Modifier.height(8.dp))
        SectionLabel("出厂通信参数")
        Text(
            "9600 bps · 8 数据位 · 无校验 · 1 停止位；站号：重量 1 / 电阻 2 / 步进 3。\n" +
                "参数由设备出厂固化，界面不提供修改入口；现场确需变更请联系厂家维护。",
            fontSize = 11.sp,
            color = TextMuted,
        )
    }
}

@Composable
private fun DeviceRow(state: UiState, viewModel: CommViewModel, key: DeviceKey) {
    val status = state.devices[key] ?: return
    val stateText = status.state.text
    val tint = when (status.state) {
        DeviceState.ONLINE -> SuccessGreen
        DeviceState.OFFLINE -> ErrorRed
        DeviceState.IGNORED -> TextMuted
        DeviceState.IDLE -> TextMuted
    }
    Row(
        Modifier
            .fillMaxWidth()
            .background(Color(0xFFF9FBFE), RoundedCornerShape(10.dp))
            .border(1.dp, BorderColor, RoundedCornerShape(10.dp))
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).background(tint, CircleShape))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(key.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                Spacer(Modifier.width(8.dp))
                Text("站号 ${key.slaveId}", fontSize = 11.sp, color = TextMuted)
                Spacer(Modifier.width(8.dp))
                Text(stateText, fontSize = 11.sp, color = tint, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(3.dp))
            Text(
                status.error.ifBlank { status.detail.ifBlank { "—" } },
                fontSize = 11.sp,
                color = if (status.error.isNotBlank()) ErrorRed else TextSecondary,
            )
        }
        TextButton(
            onClick = { viewModel.reconnectDevice(key) },
            enabled = state.connection == ConnStatus.CONNECTED,
        ) { Text("重连", fontSize = 11.sp) }
        TextButton(
            onClick = { viewModel.toggleIgnore(key) },
            enabled = state.connection == ConnStatus.CONNECTED,
        ) { Text(if (status.state == DeviceState.IGNORED) "启用" else "忽略", fontSize = 11.sp) }
    }
}

@Composable
private fun LogTab(viewModel: CommViewModel) {
    val logs by viewModel.logEntries.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("通信日志（显示最近 ${logs.size} 条）", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { viewModel.uploadLog() }) { Text("上传日志") }
            TextButton(onClick = { viewModel.clearLog() }) { Text("清空") }
        }
        HorizontalDivider(color = BorderColor)
        LazyColumn(Modifier.weight(1f)) {
            items(logs) { entry ->
                val color = when (entry.direction) {
                    "TX" -> BrandBlue
                    "RX" -> SuccessGreen
                    "ERR" -> ErrorRed
                    else -> TextMuted
                }
                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Text(
                        "${entry.time}  ${entry.direction}  ${entry.note}",
                        fontSize = 10.sp,
                        color = color,
                    )
                    if (entry.hex.isNotBlank()) {
                        Text(
                            entry.hex,
                            fontSize = 10.sp,
                            color = TextSecondary,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(3.dp).height(14.dp).background(BrandBlue, RoundedCornerShape(2.dp)))
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
    }
    Spacer(Modifier.height(8.dp))
}
