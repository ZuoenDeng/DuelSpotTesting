package com.duelspot.stepper.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.duelspot.stepper.app.CommViewModel
import com.duelspot.stepper.app.ConnectionStatus
import com.duelspot.stepper.app.UiState
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class TestRecord(
    val seq: String,
    val time: String,
    val travel: Double,
    val force: Double,
    val hold: Double,
    val pressure: Double,
    val resistance: Double,
)

@Composable
fun MainScreen(vm: CommViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    var showComm by remember { mutableStateOf(false) }

    var travel by rememberSaveable { mutableStateOf(0.0) }
    var force by rememberSaveable { mutableStateOf(0.0) }
    var hold by rememberSaveable { mutableStateOf(0.0) }
    var seq by rememberSaveable { mutableStateOf(3) }
    var phase by remember { mutableStateOf("待机") }
    val records = remember { mutableStateListOf<TestRecord>() }

    var clock by remember { mutableStateOf(clockText()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            clock = clockText()
        }
    }

    Box(Modifier.fillMaxSize().background(PageBackground)) {
        Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // ---------------- 顶部标题栏 ----------------
            Card(
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, BorderColor),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            ) {
                Row(
                    Modifier.fillMaxSize().padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(6.dp).height(28.dp).clip(RoundedCornerShape(3.dp)).background(BrandBlue))
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "双点毛细管压接及电阻检测工装",
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                    )
                    Spacer(Modifier.weight(1f))
                    CommChip(state, onClick = { showComm = true })
                    Spacer(Modifier.width(18.dp))
                    Text("流水号 ", fontSize = 13.sp, color = TextSecondary)
                    Text(seq.toString().padStart(3, '0'), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                    Spacer(Modifier.width(18.dp))
                    Text("系统时间 ", fontSize = 13.sp, color = TextSecondary)
                    Text(clock, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                }
            }

            // ---------------- 三栏主体 ----------------
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                // 左栏：测试条件 + 操作
                Column(Modifier.weight(0.36f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    PanelCard("行程设置", "步进 0.1 mm / 次") {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            SmallOutlineButton("归零", Modifier.width(66.dp).height(46.dp)) { travel = 0.0 }
                            ValueBox(travel, 2, "mm", Modifier.weight(1f))
                            SmallOutlineButton("进量", Modifier.width(66.dp).height(46.dp)) {
                                travel = ((travel + 0.1) * 100).toInt() / 100.0
                            }
                        }
                    }
                    PanelCard("受力设置", "上 / 下箭头调整受力值") {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            SmallOutlineButton("▲", Modifier.width(66.dp).height(46.dp)) {
                                force = ((force + 0.01) * 1000).toInt() / 1000.0
                            }
                            ValueBox(force, 3, "kg", Modifier.weight(1f))
                            SmallOutlineButton("▼", Modifier.width(66.dp).height(46.dp)) {
                                force = ((force - 0.01) * 1000).toInt().coerceAtLeast(0) / 1000.0
                            }
                        }
                    }
                    PanelCard("保持时间", "步进 0.1 秒 / 次") {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            SmallOutlineButton("加", Modifier.width(66.dp).height(46.dp)) {
                                hold = ((hold + 0.1) * 10).toInt() / 10.0
                            }
                            ValueBox(hold, 1, "秒", Modifier.weight(1f))
                            SmallOutlineButton("减", Modifier.width(66.dp).height(46.dp)) {
                                hold = ((hold - 0.1) * 10).toInt().coerceAtLeast(0) / 10.0
                            }
                        }
                    }
                    PanelCard("操作", modifier = Modifier.weight(1f)) {
                        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                SoftButton("保存条件", Modifier.fillMaxWidth().weight(1f)) {
                                    vm.showToast("测试条件已保存：行程 %.2f mm，受力 %.3f kg，保持 %.1f 秒".format(travel, force, hold))
                                }
                                SoftButton("浏览数据", Modifier.fillMaxWidth().weight(1f)) {
                                    vm.showToast("数据导出将在记录保存流程接入后开放")
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    if (phase != "待机") return@OutlinedButton
                                    if (force <= 0) {
                                        vm.showToast("请先在「受力设置」中设定受力值")
                                        return@OutlinedButton
                                    }
                                    // 第二步接入真实测试流程；这里先占位提示
                                    vm.showToast("测试流程将在下个步骤接入（当前阶段验证 RS-485 连接）")
                                },
                                modifier = Modifier.weight(1.5f).fillMaxHeight(),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = BrandBlue,
                                    contentColor = Color.White,
                                ),
                                border = BorderStroke(1.dp, BrandBlue),
                            ) {
                                Text("开始测试", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                // 中栏：电机调节 + 实时数据
                Column(Modifier.weight(0.26f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Card(
                        modifier = Modifier.fillMaxWidth().height(60.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = Color.White),
                        border = BorderStroke(1.dp, BorderColor),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    ) {
                        Row(
                            Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            SmallOutlineButton("上升", Modifier.weight(1f).height(40.dp)) {
                                travel = ((travel + 0.1) * 100).toInt() / 100.0
                                vm.showToast("电机点动（JOG）将在第二步接入控制字 P0D-00 Bit3")
                            }
                            SmallOutlineButton("下降", Modifier.weight(1f).height(40.dp)) {
                                travel = ((travel - 0.1) * 100).toInt().coerceAtLeast(0) / 100.0
                                vm.showToast("电机点动（JOG）将在第二步接入控制字 P0D-00 Bit3")
                            }
                        }
                    }
                    DataCard("测力值", "0.000", "kg", modifier = Modifier.weight(1f))
                    DataCard("电阻值", "000.0", "Ω", modifier = Modifier.weight(1f))
                    PanelCard("运行状态", modifier = Modifier.height(108.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(
                                Modifier.clip(RoundedCornerShape(999.dp)).background(
                                    if (phase == "待机") FieldBackground else BrandBlueSoft,
                                ).padding(horizontal = 16.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    phase,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (phase == "待机") TextMuted else BrandBlue,
                                )
                            }
                            Text(
                                statusDescription(state),
                                fontSize = 12.sp,
                                color = TextMuted,
                            )
                        }
                    }
                }

                // 右栏：测试数据记录
                Column(Modifier.weight(0.32f).fillMaxHeight()) {
                    PanelCard("测试数据记录", "含测试条件、测试时间、压力与电阻值；可经 U 盘 COPY 导出", modifier = Modifier.fillMaxSize()) {
                        RecordTable(records, Modifier.fillMaxWidth().weight(1f))
                    }
                }
            }
        }

        if (showComm) {
            CommPanel(state = state, vm = vm, onClose = { showComm = false })
        }

        state.toast?.let { message ->
            LaunchedEffect(message) {
                delay(2200)
                vm.clearToast()
            }
            Box(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp)
                    .clip(RoundedCornerShape(10.dp)).background(Color(0xE61B2430))
                    .padding(horizontal = 22.dp, vertical = 10.dp),
            ) {
                Text(message, color = Color.White, fontSize = 14.sp)
            }
        }
    }
}

private fun statusDescription(state: UiState): String {
    val monitor = state.monitor
    return if (state.connection.status == ConnectionStatus.CONNECTED && monitor != null) {
        "轴反馈 %.2f mm　母线 %.1f V　状态字 0x%04X".format(
            monitor.positionMm,
            monitor.busVoltage,
            monitor.status.raw,
        )
    } else {
        "设置测试条件后，点击「开始测试」；保持时间到后自动复位并保存数据。"
    }
}

@Composable
private fun CommChip(state: UiState, onClick: () -> Unit) {
    val (text, color) = when (state.connection.status) {
        ConnectionStatus.CONNECTED -> "RS-485 通信在线" to SuccessGreen
        ConnectionStatus.CONNECTING -> "RS-485 连接中…" to BrandBlue
        ConnectionStatus.ERROR -> "RS-485 通信异常" to ErrorRed
        ConnectionStatus.DISCONNECTED -> "RS-485 未连接" to Color(0xFFA9B4C6)
    }
    Row(
        modifier = Modifier.clip(RoundedCornerShape(999.dp)).clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = 13.sp, color = TextSecondary)
    }
}

@Composable
private fun PanelCard(
    title: String,
    tag: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        border = BorderStroke(1.dp, BorderColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                if (!tag.isNullOrBlank()) {
                    Spacer(Modifier.width(8.dp))
                    Text(tag, fontSize = 11.sp, color = TextMuted, maxLines = 1)
                }
            }
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun ValueBox(value: Double, digits: Int, unit: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.height(46.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(FieldBackground)
            .border(1.dp, Color(0xFFDCE4EF), RoundedCornerShape(10.dp)),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "%.${digits}f".format(value),
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            color = TextPrimary,
        )
        Spacer(Modifier.width(8.dp))
        Text(unit, fontSize = 13.sp, color = TextMuted)
    }
}

@Composable
private fun DataCard(label: String, value: String, unit: String, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        border = BorderStroke(1.dp, BorderColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.Center) {
            Text(label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextSecondary)
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().height(64.dp).clip(RoundedCornerShape(12.dp)).background(FieldBackground),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(value, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                Spacer(Modifier.width(12.dp))
                Text(unit, fontSize = 14.sp, color = TextMuted)
            }
        }
    }
}

@Composable
private fun SmallOutlineButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, BrandBlue),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = BrandBlue),
        contentPadding = PaddingValues(horizontal = 4.dp),
    ) {
        Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun SoftButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Color(0xFFBFD8FB)),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = BrandBlueSoft, contentColor = BrandBlue),
    ) {
        Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun RecordTable(records: List<TestRecord>, modifier: Modifier = Modifier) {
    val weights = listOf(0.9f, 1.5f, 0.9f, 1.0f, 0.8f, 1.0f, 0.9f)
    val headers = listOf("流水号", "时间", "行程", "受力", "保持", "压力", "电阻")
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp))
                .background(Color(0xFF2B3A55)).padding(vertical = 7.dp),
        ) {
            headers.forEachIndexed { index, header ->
                Text(
                    header,
                    modifier = Modifier.weight(weights[index]),
                    fontSize = 11.sp,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
            }
        }
        if (records.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
                Text("完成一次测试后，记录会自动出现在这里", fontSize = 11.sp, color = TextMuted, modifier = Modifier.padding(top = 12.dp))
            }
        } else {
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                items(records) { record ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        val cells = listOf(
                            record.seq,
                            record.time,
                            "%.2f".format(record.travel),
                            "%.3f".format(record.force),
                            "%.1f".format(record.hold),
                            "%.3f".format(record.pressure),
                            "%.1f".format(record.resistance),
                        )
                        cells.forEachIndexed { index, cell ->
                            Text(
                                cell,
                                modifier = Modifier.weight(weights[index]),
                                fontSize = 11.sp,
                                color = TextSecondary,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun clockText(): String =
    SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(Date())
