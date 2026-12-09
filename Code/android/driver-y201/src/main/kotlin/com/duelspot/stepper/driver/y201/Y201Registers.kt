package com.duelspot.stepper.driver.y201

/**
 * Y201 数字重量变送器寄存器定义（东莞市元益自动化科技有限公司）。
 *
 * 手册要点：
 *  - 协议：Modbus RTU，0x03 读 / 0x10 写多个寄存器
 *  - 默认：站号 1（F7-03）、9600（F7-02）、8N1（F7-04）
 *  - 32 位顺序：默认 HH-LL（高字在前，F7-07）
 *  - 毛重：0x0050 高字 / 0x0051 低字，32 位有符号补码
 *  - 分度：0=0.001、6=0.01、9=0.1、12=1、14=5
 */
object Y201Registers {
    const val GROSS_WEIGHT = 0x0050
    const val CALIB_ZERO = 0x0024
    const val CALIB_GAIN = 0x0028
    const val SENSOR_RANGE = 0x0030
    const val MAX_CAPACITY = 0x0056
    const val DIVISION = 0x0058
    const val MANUAL_ZERO_RANGE = 0x005D
    const val EXECUTE_ZERO = 0x005E

    fun divisionToStep(code: Int): Double = when (code) {
        0 -> 0.001
        6 -> 0.01
        9 -> 0.1
        12 -> 1.0
        14 -> 5.0
        else -> 1.0
    }

    fun divisionToText(code: Int): String = when (code) {
        0 -> "0.001"
        6 -> "0.01"
        9 -> "0.1"
        12 -> "1"
        14 -> "5"
        else -> "未知($code)"
    }

    fun formatAddress(address: Int): String = "0x" + address.toString(16).uppercase().padStart(4, '0')
}

/** 32 位数据顺序：默认高字在前 */
enum class Y201WordOrder { HIGH_FIRST, LOW_FIRST }

/** 一次重量读数 */
data class WeightReading(
    val raw: Int,
    val kg: Double,
    val step: Double,
    val divisionCode: Int,
    val divisionText: String,
) {
    val text: String get() = Y201Codec.formatWeight(kg, step)
}

/** 变送器设置（连接后读一次） */
data class Y201Settings(
    val divisionCode: Int,
    val divisionStep: Double,
    val sensorRange: Int,
    val maxCapacity: Int,
)
