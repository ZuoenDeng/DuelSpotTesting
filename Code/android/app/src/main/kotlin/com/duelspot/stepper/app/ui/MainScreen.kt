package com.duelspot.stepper.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.duelspot.stepper.app.AppConfig
import com.duelspot.stepper.app.CommViewModel
import com.duelspot.stepper.app.ConnStatus
import com.duelspot.stepper.app.DeviceKey
import com.duelspot.stepper.app.TestPhase
import com.duelspot.stepper.app.TestRecord
import com.duelspot.stepper.app.DeviceSnapshot
import com.duelspot.stepper.app.ProcessSettings
import com.duelspot.stepper.app.TestRun
import com.duelspot.stepper.app.UiState
import com.duelspot.stepper.app.ScreenshotManager
import com.duelspot.stepper.app.findActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
fun MainScreen(viewModel: CommViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    var showDrawer by remember { mutableStateOf(false) }
    var showRecords by remember { mutableStateOf(false) }

    LaunchedEffect(state.error) {
        state.error?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearError()
        }
    }

    LaunchedEffect(state.lastExport) {
        state.lastExport?.let {
            snackbarHostState.showSnackbar("CSV 已导出：$it")
            viewModel.clearExportNote()
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(PageBackground)
            .pointerInput(Unit) { detectTapGestures(onTap = { focusManager.clearFocus() }) },
    ) {
        // 1024×600 设计画布：按屏幕 dp 尺寸等比缩放，保证平板/不同密度下布局一致
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val scale = minOf(maxWidth.value / 1024f, maxHeight.value / 600f)
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .size(1024.dp, 600.dp)
                        .graphicsLayer(scaleX = scale, scaleY = scale),
                ) {
                    Column(Modifier.fillMaxSize().padding(12.dp)) {
                        TopBar(
                            connection = state.connection,
                            connText = state.connText,
                            records = state.records,
                            updateText = state.updateText,
                            onOpenComm = { showDrawer = true },
                            onCheckUpdate = { viewModel.checkUpdate() },
                            onScreenshot = { context.findActivity()?.let { ScreenshotManager.captureAndUpload(it) } },
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            LeftColumn(
                                process = state.process,
                                motionBusy = state.motionBusy,
                                viewModel = viewModel,
                            ) { showRecords = true }
                            MiddleColumn(
                                process = state.process,
                                snapshot = state.snapshot,
                                test = state.test,
                                connection = state.connection,
                                motionBusy = state.motionBusy,
                                lastMotionNote = state.lastMotionNote,
                                viewModel = viewModel,
                                modifier = Modifier.weight(1f),
                            )
                            RightColumn(records = state.records) { showRecords = true }
                        }
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
        )

        if (showDrawer) {
            CommPanel(
                state = state,
                viewModel = viewModel,
                onClose = { showDrawer = false },
            )
        }

        state.offlineAlert.takeIf { it.isNotEmpty() }?.let { offline ->
            AlertDialog(
                onDismissRequest = { viewModel.dismissOfflineAlert() },
                title = { Text("从机通信异常") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        offline.forEach { status ->
                            DeviceAlertItem(status)
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { viewModel.reconnectAll() }) { Text("重试失联设备") }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = { viewModel.ignoreOfflineDevices() }) { Text("仅使用在线设备") }
                        TextButton(onClick = { showDrawer = true; viewModel.dismissOfflineAlert() }) { Text("查看日志") }
                    }
                },
            )
        }

        if (showRecords) {
            RecordsDialog(
                records = state.records,
                onExport = {
                    showRecords = false
                    viewModel.exportRecords()
                },
                onDismiss = { showRecords = false },
            )
        }
    }
}

/* ------------------------------ 顶部 ------------------------------ */

@Composable
private fun TopBar(
    connection: ConnStatus,
    connText: String,
    records: List<TestRecord>,
    updateText: String?,
    onOpenComm: () -> Unit,
    onCheckUpdate: () -> Unit,
    onScreenshot: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color.White),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth().height(56.dp),
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(4.dp).height(22.dp).background(BrandBlue, RoundedCornerShape(2.dp)))
            Spacer(Modifier.width(10.dp))
            Text("双点毛细管压接及电阻检测工装", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
            Spacer(Modifier.weight(1f))
            Box(
                Modifier
                    .clickable { onOpenComm() }
                    .border(1.dp, BorderColor, RoundedCornerShape(50))
                    .background(Color.White, RoundedCornerShape(50))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .background(commDotColor(connection), CircleShape),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "RS-485 $connText",
                        fontSize = 12.sp,
                        color = if (connection == ConnStatus.ERROR) ErrorRed else TextSecondary,
                    )
                }
            }
            Spacer(Modifier.width(16.dp))
            Spacer(Modifier.width(10.dp))
            TextButton(onClick = onScreenshot) {
                Text("截图", fontSize = 12.sp, color = BrandBlue)
            }
            TextButton(onClick = onCheckUpdate, enabled = updateText == null) {
                Text(updateText ?: "检查更新", fontSize = 12.sp, color = if (updateText == null) BrandBlue else TextMuted)
            }
            Text("流水号 ${"%03d".format((records.maxOfOrNull { it.seq } ?: 0) + 1)}", fontSize = 12.sp, color = TextSecondary)
            Spacer(Modifier.width(16.dp))
            Text("系统时间 ${currentClock()}", fontSize = 12.sp, color = TextSecondary)
        }
    }
}

/* ------------------------------ 左栏 ------------------------------ */

@Composable
private fun LeftColumn(process: ProcessSettings, motionBusy: Boolean, viewModel: CommViewModel, onBrowse: () -> Unit) {
    Column(Modifier.width(320.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Card(
            colors = CardDefaults.cardColors(containerColor = Color.White),
            shape = RoundedCornerShape(10.dp),
        ) {
            Column(Modifier.padding(12.dp)) {
                SectionTitle("行程设置", "加减 0.01 mm / 次")
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallButton("归零") { viewModel.clearTravel() }
                    RepeatSmallButton("减") { viewModel.adjustTravel(-AppConfig.TRAVEL_ADJUST_MM) }
                    EditableValueBox(
                        value = process.travelMm,
                        decimals = 2,
                        unit = "mm",
                        modifier = Modifier.weight(1f),
                    ) { viewModel.setTravelMm(it) }
                    RepeatSmallButton("加") { viewModel.adjustTravel(AppConfig.TRAVEL_ADJUST_MM) }
                }
            }
        }

        StepCard(
            title = "受力设置",
            subtitle = "按「加 / 减」调整受力值",
            value = process.forceKg,
            decimals = 2,
            unit = "kg",
            onZero = { viewModel.clearForce() },
            onUp = { viewModel.adjustForce(AppConfig.FORCE_STEP_KG) },
            onDown = { viewModel.adjustForce(-AppConfig.FORCE_STEP_KG) },
            onSet = { viewModel.setForceKg(it) },
        )

        StepCard(
            title = "保持时间",
            subtitle = "步进 ${AppConfig.HOLD_STEP_SEC} 秒 / 次",
            value = process.holdSec,
            decimals = 1,
            unit = "秒",
            onZero = { viewModel.clearHold() },
            onUp = { viewModel.adjustHold(AppConfig.HOLD_STEP_SEC) },
            onDown = { viewModel.adjustHold(-AppConfig.HOLD_STEP_SEC) },
            onSet = { viewModel.setHoldSec(it) },
        )

        Card(
            colors = CardDefaults.cardColors(containerColor = Color.White),
            shape = RoundedCornerShape(10.dp),
        ) {
            Column(Modifier.padding(12.dp)) {
                Text("操作", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { viewModel.startTest() },
                        enabled = !motionBusy,
                        colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.width(170.dp).height(118.dp),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("▶", fontSize = 22.sp)
                            Spacer(Modifier.height(6.dp))
                            Text("开始测试", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = { viewModel.saveConditions() },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().height(54.dp),
                        ) { Text("保存条件") }
                        OutlinedButton(
                            onClick = onBrowse,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().height(54.dp),
                        ) { Text("浏览数据") }
                    }
                }
            }
        }
    }
}

@Composable
private fun StepCard(
    title: String,
    subtitle: String,
    value: Double,
    decimals: Int,
    unit: String,
    onZero: () -> Unit,
    onUp: () -> Unit,
    onDown: () -> Unit,
    onSet: (Double) -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color.White),
        shape = RoundedCornerShape(10.dp),
    ) {
        Column(Modifier.padding(12.dp)) {
            SectionTitle(title, subtitle)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallButton("归零", onZero)
                RepeatSmallButton("减", onDown)
                EditableValueBox(
                    value = value,
                    decimals = decimals,
                    unit = unit,
                    modifier = Modifier.weight(1f),
                    onCommit = onSet,
                )
                RepeatSmallButton("加", onUp)
            }
        }
    }
}

/** 可键盘输入的数值框：只允许数字与小数点，回车或失焦提交 */
@Composable
private fun EditableValueBox(
    value: Double,
    decimals: Int,
    unit: String,
    modifier: Modifier = Modifier,
    onCommit: (Double) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val formatted = "%.${decimals}f".format(value)
    var focused by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf(formatted) }
    LaunchedEffect(value, focused) {
        if (!focused) text = formatted
    }

    fun commit() {
        val parsed = text.toDoubleOrNull()
        if (parsed != null) onCommit(parsed)
        text = if (parsed != null) "%.${decimals}f".format(parsed) else formatted
    }

    Row(
        modifier = modifier
            .height(48.dp)
            .background(FieldBackground, RoundedCornerShape(10.dp))
            .border(1.dp, if (focused) BrandBlue else BorderColor, RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        BasicTextField(
            value = text,
            onValueChange = { input ->
                val filtered = input.filter { it.isDigit() || it == '.' }
                if (filtered.count { it == '.' } <= 1) {
                    text = filtered
                    // 边输入边提交，避免点「开始测试」时来不及回车
                    filtered.toDoubleOrNull()?.let { onCommit(it) }
                }
            },
            singleLine = true,
            textStyle = TextStyle(
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = TextPrimary,
                textAlign = TextAlign.Center,
                fontFamily = FontFamily.Monospace,
            ),
            cursorBrush = SolidColor(BrandBlue),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = {
                commit()
                focusManager.clearFocus()
            }),
            modifier = Modifier
                .weight(1f)
                .onFocusChanged {
                    val nowFocused = it.isFocused
                    if (focused && !nowFocused) commit()
                    focused = nowFocused
                },
        )
        Text(unit, fontSize = 12.sp, color = TextSecondary)
    }
}
@Composable
private fun SmallButton(label: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.width(50.dp).height(40.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
    ) {
        Text(label, fontSize = 13.sp, color = BrandBlue, maxLines = 1, softWrap = false)
    }
}

/** 小号加减按钮：点按一次，按住 400 ms 后每 90 ms 连续调整（与网页版一致） */
@Composable
private fun RepeatSmallButton(label: String, onStep: () -> Unit) {
    val scope = rememberCoroutineScope()
    Box(
        modifier = Modifier
            .width(50.dp)
            .height(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .border(1.dp, BrandBlue, RoundedCornerShape(10.dp))
            .background(Color.White)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    onStep()
                    var job: kotlinx.coroutines.Job? = null
                    job = scope.launch {
                        delay(400)
                        while (isActive) {
                            onStep()
                            delay(90)
                        }
                    }
                    waitForUpOrCancellation()
                    job?.cancel()
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 13.sp, color = BrandBlue, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun SquareButton(label: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.size(56.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
    ) { Text(label, fontSize = 18.sp, color = TextSecondary) }
}

/* ------------------------------ 中栏 ------------------------------ */

@Composable
private fun MiddleColumn(
    process: ProcessSettings,
    snapshot: DeviceSnapshot,
    test: TestRun,
    connection: ConnStatus,
    motionBusy: Boolean,
    lastMotionNote: String,
    viewModel: CommViewModel,
    modifier: Modifier = Modifier,
) {
    var stepMenu by remember { mutableStateOf(false) }
    Column(modifier.fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // 电机调试卡（与网页版一致：白底卡片内放步长 + 上升/下降）
        Card(
            colors = CardDefaults.cardColors(containerColor = Color.White),
            shape = RoundedCornerShape(10.dp),
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("步长", fontSize = 12.sp, color = TextSecondary)
                    Box(Modifier.weight(1f)) {
                        OutlinedButton(
                            onClick = { stepMenu = true },
                            modifier = Modifier.fillMaxWidth().height(36.dp),
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Text("%.2f mm".format(process.stepMm), fontSize = 13.sp)
                        }
                        DropdownMenu(expanded = stepMenu, onDismissRequest = { stepMenu = false }) {
                            AppConfig.STEP_OPTIONS_MM.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text("$option mm") },
                                    onClick = {
                                        viewModel.setStepMm(option)
                                        stepMenu = false
                                    },
                                )
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HoldJogButton("▲ 上升", 1, viewModel, Modifier.weight(1f))
                    HoldJogButton("下降 ▼", -1, viewModel, Modifier.weight(1f))
                }
            }
        }

        BigValueCard("测力值", "%.3f".format(snapshot.weightKg ?: 0.0), "kg", Modifier.weight(1f))
        BigValueCard("电阻值", "%.1f".format(snapshot.resistanceOhm ?: 0.0).padStart(5, '0'), "Ω", Modifier.weight(1f))

        Card(
            colors = CardDefaults.cardColors(containerColor = Color.White),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(12.dp)) {
                Text("运行状态", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusPill(motionBusy, lastMotionNote, test)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        statusMessage(test, motionBusy, lastMotionNote, connection, snapshot),
                        fontSize = 12.sp,
                        color = TextMuted,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        onClick = { viewModel.emergencyStop() },
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.height(32.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp),
                    ) { Text("急停", fontSize = 12.sp, color = ErrorRed, fontWeight = FontWeight.Bold) }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "轴反馈 ${"%.2f".format(snapshot.positionMm ?: 0.0)} mm" +
                        (snapshot.stepperStatus?.let { "　状态字 0x%04X".format(it) } ?: ""),
                    fontSize = 11.sp,
                    color = TextSecondary,
                )
                if (motionBusy) {
                    Spacer(Modifier.height(4.dp))
                    Text(lastMotionNote, fontSize = 11.sp, color = BrandBlue)
                }
            }
        }
    }
}

@Composable
private fun HoldJogButton(label: String, direction: Int, viewModel: CommViewModel, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    Box(
        modifier = modifier
            .height(52.dp)
            .clip(RoundedCornerShape(10.dp))
            .border(1.dp, BrandBlue, RoundedCornerShape(10.dp))
            .background(BrandBlueSoft)
            .pointerInput(direction) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var longPressed = false
                    val job = scope.launch {
                        delay(350)
                        longPressed = true
                        viewModel.jogStart(direction)
                    }
                    val up = waitForUpOrCancellation()
                    job.cancel()
                    if (longPressed) {
                        viewModel.jogStop()
                    } else if (up != null) {
                        viewModel.jogStep(direction)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, color = BrandBlue)
    }
}

@Composable
private fun BigValueCard(title: String, value: String, unit: String, modifier: Modifier = Modifier) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color.White),
        shape = RoundedCornerShape(10.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(title, fontSize = 13.sp, color = TextSecondary)
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .background(FieldBackground, RoundedCornerShape(10.dp))
                    .border(1.dp, BorderColor, RoundedCornerShape(10.dp)),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Text(value, fontSize = 34.sp, fontWeight = FontWeight.Bold, color = TextPrimary, fontFamily = FontFamily.Monospace)
                Spacer(Modifier.width(8.dp))
                Text(unit, fontSize = 16.sp, color = TextSecondary, modifier = Modifier.padding(bottom = 6.dp))
            }
        }
    }
}

@Composable
private fun StatusPill(motionBusy: Boolean, lastMotionNote: String, test: TestRun) {
    val text = when {
        motionBusy && lastMotionNote.contains("回零") -> "回零中"
        motionBusy -> "运动中"
        else -> test.phase.text
    }
    val background = when {
        test.phase == TestPhase.ERROR -> Color(0xFFFCEBEB)
        test.phase == TestPhase.DONE -> Color(0xFFE8F6EE)
        text == "待机" -> Color(0xFFEEF1F6)
        else -> BrandBlueSoft
    }
    val color = when {
        test.phase == TestPhase.ERROR -> ErrorRed
        test.phase == TestPhase.DONE -> SuccessGreen
        text == "待机" -> TextMuted
        else -> BrandBlue
    }
    Box(
        Modifier.background(background, RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 6.dp),
    ) { Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = color) }
}

private fun statusMessage(
    test: TestRun,
    motionBusy: Boolean,
    lastMotionNote: String,
    connection: ConnStatus,
    snapshot: DeviceSnapshot,
): String {
    if (test.message.isNotBlank()) return test.message
    if (motionBusy) return lastMotionNote
    if (connection != ConnStatus.CONNECTED) return "连接设备后开始测试"
    val parts = listOfNotNull(
        snapshot.positionMm?.let { "轴反馈 %.2f mm".format(it) },
        snapshot.weightKg?.let { "测力 %.3f kg".format(it) },
        snapshot.resistanceOhm?.let { "电阻 %.1f Ω".format(it) },
    )
    return parts.joinToString("　").ifBlank { "已连接，等待开始测试。" }
}

/* ------------------------------ 右栏 ------------------------------ */

@Composable
private fun RightColumn(records: List<TestRecord>, onBrowse: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color.White),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.width(350.dp).fillMaxHeight(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text("测试数据记录", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
            Text("含测试条件、测试时间、压力与电阻值；可导出 CSV", fontSize = 11.sp, color = TextMuted)
            Spacer(Modifier.height(8.dp))
            RecordHeader()
            LazyColumn(Modifier.weight(1f)) {
                items(records) { record -> RecordRow(record) }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onBrowse) { Text("浏览 / 导出") }
            }
        }
    }
}

@Composable
private fun RecordHeader() {
    Row(Modifier.fillMaxWidth().background(Color(0xFF3B4A66)).padding(vertical = 8.dp)) {
        listOf("流水号" to 0.9f, "时间" to 1.6f, "行程" to 0.9f, "受力" to 1f, "保持" to 0.9f, "压力" to 1f, "电阻" to 0.9f)
            .forEach { (label, weight) ->
                Text(
                    label,
                    fontSize = 11.sp,
                    color = Color.White,
                    modifier = Modifier.weight(weight),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
    }
}

@Composable
private fun RecordRow(record: TestRecord) {
    val color = if (record.pass) TextPrimary else ErrorRed
    val parts = record.time.split(" ")
    val dateText = (parts.getOrNull(0) ?: "").takeLast(5).replace("-", "/")
    val clockText = parts.getOrNull(1) ?: record.time.takeLast(8)
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (record.pass) Color.White else Color(0xFFFDF3F3))
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RecordCell("%03d".format(record.seq), 0.9f, color)
        Column(Modifier.weight(1.6f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(dateText, fontSize = 10.sp, color = color)
            Text(clockText, fontSize = 11.sp, color = color)
        }
        RecordCell("%.2f".format(record.travelMm), 0.9f, color)
        RecordCell("%.3f".format(record.forceKg), 1f, color)
        RecordCell("%.1f".format(record.holdSec), 0.9f, color)
        RecordCell("%.3f".format(record.pressureKg), 1f, color)
        RecordCell("%.1f".format(record.resistanceOhm), 0.9f, color)
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.RecordCell(text: String, weight: Float, color: Color) {
    Text(
        text,
        fontSize = 11.sp,
        color = color,
        modifier = Modifier.weight(weight),
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
    )
}

/* ------------------------------ 记录弹窗 ------------------------------ */

@Composable
private fun RecordsDialog(records: List<TestRecord>, onExport: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("测试数据（共 ${records.size} 条）") },
        text = {
            if (records.isEmpty()) {
                Text("暂无记录。完成一次测试后会自动保存。")
            } else {
                Column(Modifier.fillMaxWidth().height(300.dp).verticalScroll(rememberScrollState())) {
                    records.forEach { record ->
                        Text(
                            "#%03d  %s  行程 %.2f mm  受力 %.3f kg  压力 %.3f kg  电阻 %.1f Ω  %s".format(
                                record.seq, record.time, record.travelMm, record.forceKg,
                                record.pressureKg, record.resistanceOhm, if (record.pass) "合格" else "不合格",
                            ),
                            fontSize = 12.sp,
                            color = if (record.pass) TextPrimary else ErrorRed,
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onExport, enabled = records.isNotEmpty()) { Text("导出 CSV") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

/* ------------------------------ 小组件 ------------------------------ */

@Composable
private fun SectionTitle(title: String, subtitle: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
        Spacer(Modifier.width(8.dp))
        Text(subtitle, fontSize = 11.sp, color = TextMuted)
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun ValueBox(text: String, unit: String, modifier: Modifier = Modifier) {
    Row(
        modifier
            .height(48.dp)
            .background(FieldBackground, RoundedCornerShape(10.dp))
            .border(1.dp, BorderColor, RoundedCornerShape(10.dp)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(text, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = TextPrimary, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
        Spacer(Modifier.width(6.dp))
        Text(unit, fontSize = 12.sp, color = TextMuted, modifier = Modifier.padding(bottom = 3.dp), maxLines = 1, softWrap = false)
    }
}

@Composable
private fun DeviceAlertItem(status: com.duelspot.stepper.app.DeviceStatus) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Color(0xFFFDF6F6), RoundedCornerShape(8.dp))
            .border(1.dp, Color(0xFFF3C2C2), RoundedCornerShape(8.dp))
            .padding(10.dp),
    ) {
        Text("${status.key.label}（站号 ${status.key.slaveId}）无响应", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
        if (status.error.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(status.error, fontSize = 11.sp, color = ErrorRed)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            when (status.key) {
                DeviceKey.WEIGHT -> "检查变送器 DC10~30V 供电与 485 接线，确认站号为 1"
                DeviceKey.RESISTANCE -> "检查电阻模块供电与 485 接线，确认站号为 2"
                DeviceKey.STEPPER -> "检查驱动器 24V 供电、485 接线（A/B）、站号拨码与 SW8 终端电阻"
            },
            fontSize = 11.sp,
            color = TextMuted,
        )
    }
}

private fun commDotColor(status: ConnStatus): Color = when (status) {
    ConnStatus.CONNECTED -> SuccessGreen
    ConnStatus.CONNECTING -> WarnOrange
    ConnStatus.ERROR -> ErrorRed
    ConnStatus.DISCONNECTED -> Color(0xFFA9B4C6)
}

private fun currentClock(): String =
    java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.CHINA).format(java.util.Date())
