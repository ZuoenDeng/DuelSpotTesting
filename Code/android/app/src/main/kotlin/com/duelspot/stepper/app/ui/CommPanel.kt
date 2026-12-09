package com.duelspot.stepper.app.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duelspot.stepper.app.CommViewModel
import com.duelspot.stepper.app.ConnectionStatus
import com.duelspot.stepper.app.LogDirection
import com.duelspot.stepper.app.TransportMode
import com.duelspot.stepper.app.UiState
import com.duelspot.stepper.core.modbus.SerialParity
import com.duelspot.stepper.core.modbus.SupportedBaudRates
import com.duelspot.stepper.driver.cl257r.Cl257rParamCatalog
import com.duelspot.stepper.driver.cl257r.ParamWidth
import com.duelspot.stepper.driver.cl257r.StatusBitLabels

private enum class CommTab(val title: String) {
    CONNECTION("连接"),
    MONITOR("监控"),
    LOG("日志"),
    PARAM("参数"),
}

@Composable
fun CommPanel(state: UiState, vm: CommViewModel, onClose: () -> Unit) {
    var tab by remember { mutableStateOf(CommTab.CONNECTION) }

    Row(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxHeight().background(Color(0x47222F3C)).clickable(onClick = onClose))
        Surface(Modifier.width(560.dp).fillMaxHeight(), color = Color.White) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("RS-485 通信", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                        Text("CL257R-ABZ · Modbus RTU", fontSize = 11.sp, color = TextMuted)
                    }
                    Box(
                        Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, BorderColor, RoundedCornerShape(8.dp))
                            .clickable(onClick = onClose),
                        contentAlignment = Alignment.Center,
                    ) { Text("×", fontSize = 18.sp, color = TextSecondary) }
                }

                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    CommTab.entries.forEach { item ->
                        val active = item == tab
                        Box(
                            Modifier.clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
                                .background(if (active) BrandBlueSoft else Color.Transparent)
                                .clickable { tab = item }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text(
                                item.title,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (active) BrandBlue else TextSecondary,
                            )
                        }
                    }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFFE8EDF4)))

                Box(Modifier.fillMaxSize().padding(14.dp)) {
                    when (tab) {
                        CommTab.CONNECTION -> ConnectionTab(state, vm)
                        CommTab.MONITOR -> MonitorTab(state, vm)
                        CommTab.LOG -> LogTab(state, vm)
                        CommTab.PARAM -> ParamTab(state, vm)
                    }
                }
            }
        }
    }
}

/* ------------------------------------------------------------------------- */
/* 连接页                                                                     */
/* ------------------------------------------------------------------------- */

@Composable
private fun ConnectionTab(state: UiState, vm: CommViewModel) {
    val connection = state.connection
    val connected = connection.status == ConnectionStatus.CONNECTED
    val busy = connection.status == ConnectionStatus.CONNECTING || state.scan.running

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle("连接参数")

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ModeChip("系统串口 /dev/ttyS*", connection.mode == TransportMode.SERIAL, enabled = !connected) {
                vm.setMode(TransportMode.SERIAL)
            }
            ModeChip("模拟设备", connection.mode == TransportMode.MOCK, enabled = !connected) {
                vm.setMode(TransportMode.MOCK)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DropdownField(
                label = "串口节点",
                value = connection.nodePath,
                options = (connection.availableNodes + connection.nodePath).distinct().filter { it.isNotBlank() },
                labelOf = { it },
                onSelect = { vm.setNodePath(it) },
                modifier = Modifier.weight(1f),
            )
            DropdownField(
                label = "从站站号（SW1~SW5）",
                value = connection.slaveId,
                options = (1..31).toList(),
                labelOf = { it.toString() },
                onSelect = { vm.setSlaveId(it) },
                modifier = Modifier.weight(1f),
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DropdownField(
                label = "波特率（SW6~SW7）",
                value = connection.baudRate,
                options = SupportedBaudRates,
                labelOf = { "$it bps" },
                onSelect = { vm.setBaudRate(it) },
                modifier = Modifier.weight(1f),
            )
            DropdownField(
                label = "校验位（P02-22）",
                value = connection.parity,
                options = SerialParity.entries,
                labelOf = { it.label },
                onSelect = { vm.setParity(it) },
                modifier = Modifier.weight(1f),
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DropdownField(
                label = "停止位",
                value = connection.stopBits,
                options = listOf(1, 2),
                labelOf = { "$it 位" },
                onSelect = { vm.setStopBits(it) },
                modifier = Modifier.weight(1f),
            )
            DropdownField(
                label = "重试次数",
                value = connection.retries,
                options = listOf(0, 1, 2, 3),
                labelOf = { "$it 次" },
                onSelect = { vm.setRetries(it) },
                modifier = Modifier.weight(1f),
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton("连接", enabled = !connected && !busy, onClick = vm::connect)
            DangerButton("断开", enabled = connected || connection.status == ConnectionStatus.ERROR, onClick = vm::disconnect)
            SoftOutlineButton("自检", enabled = connected && !state.scan.running, onClick = vm::selfTest)
            SoftOutlineButton("刷新节点", enabled = !connected, onClick = vm::refreshNodes)
        }

        Text(
            when {
                connection.error != null -> "状态：${connection.status}｜${connection.error}"
                connection.mode == TransportMode.MOCK -> "当前为模拟设备模式，无需选择串口"
                connection.availableNodes.isEmpty() -> "未发现可读写的串口节点：请确认设备自带 RS485 口，或执行 adb shell ls -l /dev/ttyS*"
                else -> "可用节点：${connection.availableNodes.joinToString("、")}"
            },
            fontSize = 11.sp,
            color = if (connection.error != null) ErrorRed else TextMuted,
        )
        if (connection.inaccessibleNodes.isNotEmpty()) {
            Text("无权限节点：${connection.inaccessibleNodes.joinToString("、")}（需放开权限或 chmod 666）", fontSize = 11.sp, color = WarnOrange)
        }

        SectionTitle("站号扫描")

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SoftOutlineButton("扫描站号 1~31", enabled = !state.scan.running && !connected, onClick = vm::scanSlaves)
            SoftOutlineButton("取消", enabled = state.scan.running, onClick = vm::cancelScan)
        }

        if (state.scan.total > 0) {
            val fraction = (state.scan.done.toFloat() / state.scan.total).coerceIn(0f, 1f)
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(999.dp)),
                color = BrandBlue,
                trackColor = FieldBackground,
            )
        }
        Text(state.scan.message, fontSize = 11.sp, color = TextMuted)

        state.scan.hits.forEach { hit ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color(0xFFF9FBFE))
                    .border(1.dp, Color(0xFFDCE4EF), RoundedCornerShape(8.dp)).padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("站号 ${hit.slaveId}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                    Text(
                        "状态字 0x%04X　%s".format(hit.status.raw, hit.status.text),
                        fontSize = 11.sp,
                        color = TextMuted,
                    )
                }
                SoftOutlineButton("使用", enabled = !connected, onClick = { vm.applyScanHit(hit) })
            }
        }

        SectionTitle("自检结果")
        val info = state.deviceInfo
        if (info == null) {
            Text("连接后点击「自检」读取驱动器关键参数（P05-01、P00-13、P02-22、母线电压、状态字）。", fontSize = 11.sp, color = TextMuted)
        } else {
            KeyValueRow("每圈指令数", "${info.pulsesPerRev} P/r（P05-01）")
            KeyValueRow("编码器线数", "${info.encoderLines}（P00-13）")
            KeyValueRow("编码器类型", if (info.encoderType == 48) "ABZ 增量式" else "${info.encoderType}（P00-11）")
            KeyValueRow("校验设置", "P02-22=${info.paritySetting}")
            KeyValueRow("控制算法", if (info.controlAlgorithm == 3) "闭环（P02-00=3）" else "开环（P02-00=1）")
            KeyValueRow("额定电流", "${info.ratedCurrent} mA")
            KeyValueRow("母线电压", "%.1f V".format(info.busVoltage))
            KeyValueRow("状态字", "0x%04X　%s".format(info.status.raw, info.status.text))
        }

        SectionTitle("现场接线与拨码")
        Text(
            "1. RS485 端子：485+ 接 A（D+）、485- 接 B（D-），地线接 3/5/6 脚 GND；A/B 接反时完全无应答，可先互换试。\n" +
                "2. 最后一台驱动器把 SW8 拨到 ON（120 Ω 终端电阻）；总线长或干扰大时优先降低波特率。\n" +
                "3. 站号由 SW1~SW5 决定（1~31）；波特率由 SW6/SW7：OFF/OFF=115200、ON/OFF=38400、OFF/ON=19200、ON/ON=9600。\n" +
                "4. 校验位由 P02-22 决定（默认 0=无校验 1 停止位），修改后需重新上电。\n" +
                "5. 驱动器报 Err6 表示 485 存在 Modbus 错误帧：多半是波特率/校验不匹配。",
            fontSize = 11.sp,
            color = TextMuted,
        )
    }
}

/* ------------------------------------------------------------------------- */
/* 监控页                                                                     */
/* ------------------------------------------------------------------------- */

@Composable
private fun MonitorTab(state: UiState, vm: CommViewModel) {
    val monitor = state.monitor
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionTitle("轮询")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Switch(checked = state.polling.enabled, onCheckedChange = vm::setPolling)
            Text("启用周期刷新", fontSize = 12.sp, color = TextSecondary)
            Spacer(Modifier.width(8.dp))
            listOf(200L, 500L, 1000L).forEach { interval ->
                ModeChip("${interval} ms", state.polling.intervalMs == interval, enabled = true) {
                    vm.setPollInterval(interval)
                }
            }
        }
        Text(
            when {
                state.connection.status != ConnectionStatus.CONNECTED -> "未连接"
                state.polling.failures >= 3 -> "连续 ${state.polling.failures} 次读取失败，请检查接线与参数"
                state.polling.enabled -> "每 ${state.polling.intervalMs} ms 读取一次监控数据"
                else -> "周期刷新已暂停"
            },
            fontSize = 11.sp,
            color = if (state.polling.failures >= 3) ErrorRed else TextMuted,
        )

        SectionTitle("驱动状态字（P0B-07）")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val flags = monitor?.status
            val items = listOf(
                flags?.inPosition == true,
                flags?.homingDone == true,
                flags?.running == true,
                flags?.fault == true,
                flags?.enabled == true,
                flags?.positiveLimit == true,
                flags?.negativeLimit == true,
            )
            StatusBitLabels.forEachIndexed { index, label ->
                val on = items[index]
                Box(
                    Modifier.clip(RoundedCornerShape(8.dp))
                        .background(if (on) BrandBlueSoft else FieldBackground)
                        .border(1.dp, if (on) Color(0xFFBFD8FB) else Color(0xFFE3E9F2), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(
                        label,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (on) BrandBlue else Color(0xFFA9B4C6),
                        maxLines = 1,
                    )
                }
            }
        }

        SectionTitle("实时数据")
        if (monitor == null) {
            Text("连接后可看到 P0B 监控参数。", fontSize = 11.sp, color = TextMuted)
        } else {
            KeyValueRow("状态字", "0x%04X".format(monitor.status.raw))
            KeyValueRow("给定位置", "${monitor.givenPosition}")
            KeyValueRow("反馈位置", "%d　≈ %.3f mm".format(monitor.feedbackPosition, monitor.positionMm))
            KeyValueRow("编码器位置", "${monitor.encoderPosition}")
            KeyValueRow("位置误差", "${monitor.positionError}")
            KeyValueRow("速度指令", "${monitor.speedCommand} rpm / ${monitor.speedCommandPulse} p/s")
            KeyValueRow("速度反馈", "${monitor.speedFeedback} rpm / ${monitor.speedFeedbackPulse} p/s")
            KeyValueRow("母线电压", "%.1f V".format(monitor.busVoltage))
            KeyValueRow("DI / DO", "0x%04X / 0x%04X".format(monitor.di, monitor.doBits))
            KeyValueRow("错误码", "${monitor.errorCode}　${monitor.errorText}")
        }

        SectionTitle("位置换算")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            NumberField(
                label = "每圈指令数（P05-01）",
                value = state.calibration.pulsesPerRev.toString(),
                modifier = Modifier.weight(1f),
                onCommit = { text -> text.toIntOrNull()?.let { vm.setCalibration(pulsesPerRev = it) } },
            )
            NumberField(
                label = "丝杆导程（mm/圈）",
                value = "%.2f".format(state.calibration.leadMm),
                modifier = Modifier.weight(1f),
                onCommit = { text -> text.toDoubleOrNull()?.let { vm.setCalibration(leadMm = it) } },
            )
        }

        SectionTitle("通信质量")
        val stats = state.stats
        KeyValueRow("请求 / 应答", "${stats.requests} / ${stats.responses}")
        KeyValueRow("成功率", "%.1f%%".format(stats.successRate * 100))
        KeyValueRow("超时 / CRC 错", "${stats.timeouts} / ${stats.crcErrors}")
        KeyValueRow("从站异常 / 重试", "${stats.exceptions} / ${stats.retries}")
        KeyValueRow("最近往返耗时", stats.lastRttMs?.let { "%.1f ms".format(it) } ?: "—")
    }
}

/* ------------------------------------------------------------------------- */
/* 日志页                                                                     */
/* ------------------------------------------------------------------------- */

@Composable
private fun LogTab(state: UiState, vm: CommViewModel) {
    Column(Modifier.fillMaxSize()) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SoftOutlineButton("清空", enabled = state.logs.isNotEmpty(), onClick = vm::clearLogs)
            Text("共 ${state.logs.size} 条", fontSize = 11.sp, color = TextMuted, modifier = Modifier.padding(top = 8.dp))
        }
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)).background(Color(0xFF101827)),
        ) {
            if (state.logs.isEmpty()) {
                Text("暂无通信记录。连接后这里的每一帧收发都会显示。", fontSize = 11.sp, color = Color(0xFF6E7C93), modifier = Modifier.padding(12.dp))
            } else {
                LazyColumn(Modifier.fillMaxSize().padding(10.dp)) {
                    items(state.logs) { entry ->
                        val (color, tag) = when (entry.direction) {
                            LogDirection.TX -> Color(0xFF58A6FF) to "TX"
                            LogDirection.RX -> Color(0xFF3FB950) to "RX"
                            LogDirection.ERROR -> Color(0xFFF85149) to "ERR"
                            LogDirection.INFO -> Color(0xFFD29922) to "INF"
                        }
                        Row(Modifier.fillMaxWidth()) {
                            Text(entry.time, fontSize = 10.sp, color = Color(0xFF6E7C93), fontFamily = FontFamily.Monospace)
                            Spacer(Modifier.width(6.dp))
                            Text(tag, fontSize = 10.sp, color = color, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                            Spacer(Modifier.width(6.dp))
                            Column {
                                if (entry.hex.isNotBlank()) {
                                    Text(entry.hex, fontSize = 10.sp, color = Color(0xFFA6B4C8), fontFamily = FontFamily.Monospace)
                                }
                                Text(entry.note, fontSize = 10.sp, color = Color(0xFF8B98AD), fontFamily = FontFamily.Monospace)
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                    }
                }
            }
        }
    }
}

/* ------------------------------------------------------------------------- */
/* 参数页                                                                     */
/* ------------------------------------------------------------------------- */

@Composable
private fun ParamTab(state: UiState, vm: CommViewModel) {
    var query by remember { mutableStateOf("P0B-07") }
    Column(Modifier.fillMaxSize()) {
        SectionTitle("按参数号读取")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.weight(1f).height(52.dp),
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp),
            )
            PrimaryButton("读取", enabled = state.connection.status == ConnectionStatus.CONNECTED) { vm.readParam(query) }
        }
        val result = state.paramResult
        val error = state.paramError
        Text(
            when {
                error != null -> error
                result != null -> "${result.code}（${result.addressText}，${if (result.width == ParamWidth.BIT32) 32 else 16} 位）= ${result.value} ${result.unit}"
                else -> "支持 P0B-12 / 0B-12 / 0x0B12 三种写法；32 位参数自动读两个字"
            },
            fontSize = 11.sp,
            color = if (error != null) ErrorRed else TextMuted,
        )

        Spacer(Modifier.height(10.dp))
        SectionTitle("手册参数目录")
        LazyColumn(Modifier.fillMaxSize()) {
            items(Cl257rParamCatalog.items) { def ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(def.code, fontSize = 12.sp, color = TextPrimary, modifier = Modifier.width(64.dp))
                    Column(Modifier.weight(1f)) {
                        Text(def.name, fontSize = 12.sp, color = TextPrimary)
                        Text(
                            "0x%04X　%s%s".format(def.address, def.unit, if (def.access.name == "RO") "　只读" else ""),
                            fontSize = 10.sp,
                            color = TextMuted,
                        )
                    }
                    SoftOutlineButton("读", enabled = state.connection.status == ConnectionStatus.CONNECTED) {
                        vm.readParam(def.code)
                    }
                }
            }
        }
    }
}

/* ------------------------------------------------------------------------- */
/* 通用小组件                                                                 */
/* ------------------------------------------------------------------------- */

@Composable
private fun SectionTitle(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(3.dp).height(12.dp).clip(RoundedCornerShape(2.dp)).background(BrandBlue))
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
    }
}

@Composable
private fun KeyValueRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, fontSize = 12.sp, color = TextMuted, modifier = Modifier.width(120.dp))
        Text(value, fontSize = 12.sp, color = TextPrimary, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ModeChip(text: String, active: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(8.dp))
            .background(if (active) BrandBlueSoft else Color.White)
            .border(1.dp, if (active) BrandBlue else BorderColor, RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(
            text,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = when {
                !enabled -> TextMuted
                active -> BrandBlue
                else -> TextSecondary
            },
            maxLines = 1,
        )
    }
}

@Composable
private fun <T> DropdownField(
    label: String,
    value: T,
    options: List<T>,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier) {
        Text(label, fontSize = 11.sp, color = TextSecondary)
        Spacer(Modifier.height(4.dp))
        Box {
            Row(
                Modifier.fillMaxWidth().height(32.dp).clip(RoundedCornerShape(8.dp)).background(FieldBackground)
                    .border(1.dp, Color(0xFFDCE4EF), RoundedCornerShape(8.dp))
                    .clickable { expanded = true }.padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(labelOf(value), fontSize = 12.sp, color = TextPrimary, maxLines = 1, modifier = Modifier.weight(1f))
                Text("▾", fontSize = 10.sp, color = TextMuted)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(labelOf(option), fontSize = 12.sp) },
                        onClick = {
                            expanded = false
                            onSelect(option)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun NumberField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    onCommit: (String) -> Unit,
) {
    var text by remember(value) { mutableStateOf(value) }
    Column(modifier) {
        Text(label, fontSize = 11.sp, color = TextSecondary)
        Spacer(Modifier.height(4.dp))
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.fillMaxWidth().height(52.dp),
            singleLine = true,
            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
            ),
        )
        SoftOutlineButton("应用", enabled = true) { onCommit(text) }
    }
}

@Composable
private fun PrimaryButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, if (enabled) BrandBlue else BorderColor),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (enabled) BrandBlue else FieldBackground,
            contentColor = if (enabled) Color.White else TextMuted,
        ),
    ) { Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun DangerButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, if (enabled) ErrorRed else BorderColor),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = Color.White,
            contentColor = if (enabled) ErrorRed else TextMuted,
        ),
    ) { Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun SoftOutlineButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, if (enabled) Color(0xFFBFD8FB) else BorderColor),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (enabled) BrandBlueSoft else FieldBackground,
            contentColor = if (enabled) BrandBlue else TextMuted,
        ),
    ) { Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
}
