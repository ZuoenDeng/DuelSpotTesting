package com.duelspot.stepper.driver.resistance

/**
 * 电阻采集模块（R-X08，8 通道）寄存器定义。
 *
 * 手册要点：
 *  - 从机地址：默认 01H（本工装现场为 02H）
 *  - 功能码：03H 读保持寄存器（【4 区】寄存器）
 *  - 起始地址：06A4H
 *  - 读取长度：0010H = 16 个字（32 字节）
 *  - 通道映射：通道 0 → 06A4(高)/06A5(低)，通道 1 → 06A6/06A7，……，通道 7 → 06B2/06B3
 *  - 数值：高字在前，原始值 ÷ 10 = 电阻值（Ω）
 *      例：00 01 41 00 → 0x00014100 = 82176 → 8217.6 Ω
 */
object ResistanceRegisters {
    const val START_ADDRESS = 0x06A4
    const val CHANNEL_COUNT = 8
    const val REGISTERS_PER_CHANNEL = 2
    const val TOTAL_REGISTERS = 16

    /** 原始值 × 0.1 = Ω */
    const val OHM_PER_LSB = 0.1

    fun channelAddress(index: Int): Int = START_ADDRESS + index * REGISTERS_PER_CHANNEL

    fun formatAddress(address: Int): String = "0x" + address.toString(16).uppercase().padStart(4, '0')
}

/** 32 位值的高低字顺序；本模块为高字在前 */
enum class ChannelWordOrder { HIGH_FIRST, LOW_FIRST }

/** 单个通道的测量结果 */
data class ResistanceChannel(
    val index: Int,
    val raw: Long,
    val ohms: Double,
    val address: Int,
) {
    val display: String
        get() = ResistanceCodec.formatOhms(ohms)
}
