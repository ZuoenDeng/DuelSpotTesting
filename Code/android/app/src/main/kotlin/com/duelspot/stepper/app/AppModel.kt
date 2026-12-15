package com.duelspot.stepper.app

import androidx.compose.runtime.Immutable

/**
 * 出厂固定参数与工艺假设值（对应 Web 版 config 目录）。
 *
 * 通信参数出厂固化，界面不提供修改入口；工艺/机械参数为当前假设值，
 * 现场确认后只改这里（与 Web 版 process-config.js 保持一致）。
 */
object AppConfig {
    // ---- 通信（出厂固定）----
    const val BAUD_RATE = 9600
    const val DATA_BITS = 8
    const val TIMEOUT_MS = 300L
    const val RETRIES = 1
    const val FRAME_GAP_MS = 12L

    const val WEIGHT_SLAVE = 1
    const val RESISTANCE_SLAVE = 2
    const val STEPPER_SLAVE = 3
    const val RESISTANCE_CHANNELS = 1 // 现场为单路型号（回 4 字节）
    /** 现场称重传感器下压为负读数：乘 -1 后界面/判定显示为正压力 */
    const val WEIGHT_SIGN = -1.0

    // ---- 工艺/机械（假设值，待现场确认）----
    const val LEAD_MM = 4.0
    const val PULSES_PER_REV = 1000
    const val MAX_TRAVEL_MM = 30.0
    const val SAFE_MARGIN_MM = 2.0

    const val TRAVEL_STEP_MM = 0.1
    const val FORCE_STEP_KG = 0.01
    /** 手动下降防撞保护：压力 ≥ 5 kg 时禁止继续下降 */
    const val COLLISION_FORCE_KG = 5.0
    const val COLLISION_POLL_MS = 50L
    const val HOLD_STEP_SEC = 0.1

    const val TRAVEL_SPEED_RPM = 60
    const val ACCEL_MS = 100
    const val DECEL_MS = 100

    /** 点动步长可选范围（mm），与 Web 版一致：0.01 ~ 5 */
    val STEP_OPTIONS_MM = listOf(0.01, 0.02, 0.05, 0.1, 0.5, 1.0, 5.0)

    /** 行程加减固定步长（mm），与点动步长解耦 */
    const val TRAVEL_ADJUST_MM = 0.01

    /** 长按连续运动：单次下发到最大行程，松开停止 */
    const val JOG_TRAVEL_MM = 30.0

    const val JOG_MAX_HOLD_MS = 15_000L

    /** 压接/返回单程固定时长（ms）：不论行程多少都按此时长走完（慢→快→慢） */
    const val PRESS_PROFILE_MS = 2_000L
    /** 两段压接：快速接近阶段，测力超过空载基线这么多就切换慢速压接 */
    const val CONTACT_DELTA_KG = 0.30
    /** 两段压接：慢速压接速度（mm/s），速度越低力过冲越小 */
    const val CREEP_SPEED_MM_PER_SEC = 0.40

    /** 压接过程中测力轮询间隔（ms） */
    const val FORCE_POLL_MS = 150L
    /** 慢速压接阶段测力轮询延时；加读取耗时后约 200 ms 一次 */
    const val CREEP_POLL_MS = 150L
    /** 回升（复位）速度 mm/s：不做慢速回升 */
    const val RETURN_SPEED_MM_PER_SEC = 10.0

    /** 受力达标后快速停止的减速时间（ms） */
    const val FAST_STOP_DECEL_MS = 50

    const val MOVE_TIMEOUT_MS = 15_000L
    const val HOMING_TIMEOUT_MS = 20_000L
    const val POLL_INTERVAL_MS = 500L

    const val FORCE_TOLERANCE_KG = 0.05
    const val RESISTANCE_MIN_OHM = 10.0
    const val RESISTANCE_MAX_OHM = 14.0

    const val MAX_RECORDS = 200

    fun mmToCounts(mm: Double): Int = Math.round(mm / LEAD_MM * PULSES_PER_REV).toInt()

    fun countsToMm(counts: Int): Double = counts.toDouble() / PULSES_PER_REV * LEAD_MM
}

/** 三台从机的标识 */
enum class DeviceKey(val label: String, val short: String, val slaveId: Int) {
    WEIGHT("重量变送器 Y201", "重量变送器", AppConfig.WEIGHT_SLAVE),
    RESISTANCE("电阻模块 R-X08", "电阻模块", AppConfig.RESISTANCE_SLAVE),
    STEPPER("步进驱动器 CL257R", "步进驱动器", AppConfig.STEPPER_SLAVE),
}

val DeviceOrder = listOf(DeviceKey.WEIGHT, DeviceKey.RESISTANCE, DeviceKey.STEPPER)

enum class ConnStatus { DISCONNECTED, CONNECTING, CONNECTED, ERROR }

enum class DeviceState(val text: String) {
    IDLE("未连接"),
    ONLINE("在线"),
    OFFLINE("离线"),
    IGNORED("已忽略"),
}

data class DeviceStatus(
    val key: DeviceKey,
    val state: DeviceState = DeviceState.IDLE,
    val detail: String = "",
    val error: String = "",
    val at: Long = 0,
)

enum class TestPhase(val text: String) {
    IDLE("待机"),
    MOVING("压接中"),
    HOLDING("保持中"),
    RETURNING("复位中"),
    DONE("已保存"),
    ERROR("异常"),
}

data class TestRun(
    val phase: TestPhase = TestPhase.IDLE,
    val message: String = "",
    val pass: Boolean? = null,
    val pressureKg: Double? = null,
    val resistanceOhm: Double? = null,
)

data class ProcessSettings(
    val travelMm: Double = 0.0,
    val forceKg: Double = 0.0,
    val holdSec: Double = 0.0,
    val stepMm: Double = 0.1,
)

data class TestRecord(
    val seq: Int,
    val time: String,
    val travelMm: Double,
    val forceKg: Double,
    val holdSec: Double,
    val pressureKg: Double,
    val resistanceOhm: Double,
    val pass: Boolean,
)

data class LogEntry(
    val time: String,
    val direction: String, // TX / RX / INFO / ERR
    val hex: String,
    val note: String,
)

data class DeviceSnapshot(
    val weightKg: Double? = null,
    val weightRaw: Int? = null,
    val resistanceOhm: Double? = null,
    val stepperStatus: Int? = null,
    val positionMm: Double? = null,
)

@Immutable
data class UiState(
    val connection: ConnStatus = ConnStatus.DISCONNECTED,
    val connText: String = "未连接",
    val error: String? = null,
    val serialConfig: SerialConfigView = SerialConfigView(),
    val devices: Map<DeviceKey, DeviceStatus> = DeviceKey.entries.associateWith { DeviceStatus(it) },
    val monitor: MonitorSnapshotView? = null,
    val snapshot: DeviceSnapshot = DeviceSnapshot(),
    val stats: StatsView = StatsView(),
    val process: ProcessSettings = ProcessSettings(),
    val test: TestRun = TestRun(),
    val records: List<TestRecord> = emptyList(),
    val motionBusy: Boolean = false,
    val lastMotionNote: String = "",
    val offlineAlert: List<DeviceStatus> = emptyList(),
    val lastExport: String? = null,
    val calibration: CalibrationView = CalibrationView(),
    /** 检查更新/下载进度文本；非空时顶栏「检查更新」按钮显示它并禁用 */
    val updateText: String? = null,
)

data class CalibrationView(
    /** 每圈指令数（细分） */
    val pulsesPerRev: Int = 1000,
    /** 丝杆导程（mm） */
    val leadMm: Double = 4.0,
)

data class SerialConfigView(
    val portPath: String = "",
    val portOptions: List<String> = emptyList(),
)

data class StatsView(
    val requests: Int = 0,
    val responses: Int = 0,
    val timeouts: Int = 0,
    val crcErrors: Int = 0,
    val lastRttMs: Double? = null,
) {
    val rateText: String
        get() = if (requests == 0) "—" else "%.1f%%".format(responses * 100.0 / requests)
}

data class MonitorSnapshotView(
    val statusWord: Int,
    val statusText: String,
    val givenPosition: Int,
    val feedbackPosition: Int,
    val positionMm: Double,
    val busVoltage: Double,
    val errorCode: Int,
)
