package com.duelspot.stepper.driver.cl257r

/** 32 位参数的高低字顺序；手册默认低字在前 */
enum class WordOrder { LOW_FIRST, HIGH_FIRST }

/** 状态字 P0B-07 解析结果 */
data class DriverStatus(
    val raw: Int,
    val inPosition: Boolean,
    val homingDone: Boolean,
    val running: Boolean,
    val fault: Boolean,
    val enabled: Boolean,
    val positiveLimit: Boolean,
    val negativeLimit: Boolean,
) {
    /** "到位、使能" 这样的中文摘要 */
    val text: String
        get() = buildList {
            if (inPosition) add("到位")
            if (homingDone) add("回零完成")
            if (running) add("电机运行")
            if (fault) add("故障")
            if (enabled) add("使能")
            if (positiveLimit) add("正限位")
            if (negativeLimit) add("负限位")
        }.joinToString("、").ifEmpty { "无位有效" }
}

/** 控制字 P0D-00 的位序号 */
object ControlBits {
    const val POSITION_START = 0
    const val ABSOLUTE_MODE = 1
    const val INTERRUPT = 2
    const val JOG = 3
    const val HOMING = 4
    const val STOP = 5
    const val EMERGENCY_STOP = 6
}

/** 状态字 7 个位的中文名，顺序与 bit0~bit6 对应 */
val StatusBitLabels = listOf("到位", "回零完成", "电机运行", "故障", "使能", "正限位", "负限位")

object Cl257rCodec {

    fun decodeStatus(raw: Int): DriverStatus {
        val word = raw and 0xFFFF
        fun bit(index: Int) = (word shr index) and 1 == 1
        return DriverStatus(
            raw = word,
            inPosition = bit(0),
            homingDone = bit(1),
            running = bit(2),
            fault = bit(3),
            enabled = bit(4),
            positiveLimit = bit(5),
            negativeLimit = bit(6),
        )
    }

    /** 组装控制字（第二步运动控制使用） */
    fun encodeControl(
        positionStart: Boolean = false,
        absolute: Boolean = false,
        interrupt: Boolean = false,
        jog: Boolean = false,
        homing: Boolean = false,
        stop: Boolean = false,
        emergencyStop: Boolean = false,
    ): Int {
        var word = 0
        if (positionStart) word = word or (1 shl ControlBits.POSITION_START)
        if (absolute) word = word or (1 shl ControlBits.ABSOLUTE_MODE)
        if (interrupt) word = word or (1 shl ControlBits.INTERRUPT)
        if (jog) word = word or (1 shl ControlBits.JOG)
        if (homing) word = word or (1 shl ControlBits.HOMING)
        if (stop) word = word or (1 shl ControlBits.STOP)
        if (emergencyStop) word = word or (1 shl ControlBits.EMERGENCY_STOP)
        return word and 0xFFFF
    }

    fun joinInt32(low: Int, high: Int, order: WordOrder = WordOrder.LOW_FIRST): Int {
        val lo = if (order == WordOrder.LOW_FIRST) low else high
        val hi = if (order == WordOrder.LOW_FIRST) high else low
        return ((hi and 0xFFFF) shl 16) or (lo and 0xFFFF)
    }

    fun splitInt32(value: Int, order: WordOrder = WordOrder.LOW_FIRST): Pair<Int, Int> {
        val low = value and 0xFFFF
        val high = (value ushr 16) and 0xFFFF
        return if (order == WordOrder.LOW_FIRST) low to high else high to low
    }

    /**
     * 指令单位 -> 毫米：mm = 指令数 ÷ 每圈指令数 × 丝杆导程。
     * 每圈指令数取自 P05-01，导程由机械结构决定。
     */
    fun countsToMillimeters(counts: Int, pulsesPerRev: Int, leadMm: Double): Double {
        if (pulsesPerRev <= 0) return 0.0
        return counts.toDouble() / pulsesPerRev * leadMm
    }

    fun millimetersToCounts(millimeters: Double, pulsesPerRev: Int, leadMm: Double): Int {
        if (leadMm <= 0.0) return 0
        return Math.round(millimeters / leadMm * pulsesPerRev).toInt()
    }

    fun errorText(code: Int): String = when (code) {
        0 -> "无故障"
        1 -> "过流或相间短路（Err1）"
        2 -> "电源电压过高（Err2）"
        3 -> "电源电压过低（Err3）"
        4 -> "动力线错误"
        5 -> "电机超差（Err5）"
        6 -> "485 存在 Modbus 错误帧（Err6）"
        else -> "未知错误码 $code"
    }

    /** 位图 -> 置位的位号列表，用于 DI/DO 监视 */
    fun setBits(word: Int, count: Int = 8): List<Int> =
        (0 until count).filter { (word shr it) and 1 == 1 }
}
