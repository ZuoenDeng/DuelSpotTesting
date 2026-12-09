package com.duelspot.stepper.driver.resistance

import java.util.Locale

/**
 * 电阻模块数据解析（纯函数）。
 * 每个通道 4 字节：高字在前，原始值 ÷ 10 = Ω。
 */
object ResistanceCodec {

    /**
     * 从寄存器字数组解析通道。
     * @param words 每通道 2 个字
     */
    fun decodeFromWords(
        words: IntArray,
        wordOrder: ChannelWordOrder = ChannelWordOrder.HIGH_FIRST,
        maxChannels: Int = ResistanceRegisters.CHANNEL_COUNT,
    ): List<ResistanceChannel> {
        require(words.size % ResistanceRegisters.REGISTERS_PER_CHANNEL == 0) {
            "寄存器数量必须是 ${ResistanceRegisters.REGISTERS_PER_CHANNEL} 的整数倍，实际 ${words.size}"
        }
        val count = minOf(words.size / ResistanceRegisters.REGISTERS_PER_CHANNEL, maxChannels)
        return (0 until count).map { index ->
            val first = words[index * 2] and 0xFFFF
            val second = words[index * 2 + 1] and 0xFFFF
            val raw: Long = when (wordOrder) {
                ChannelWordOrder.HIGH_FIRST -> (first.toLong() shl 16) or second.toLong()
                ChannelWordOrder.LOW_FIRST -> (second.toLong() shl 16) or first.toLong()
            }
            ResistanceChannel(
                index = index,
                raw = raw,
                ohms = raw * ResistanceRegisters.OHM_PER_LSB,
                address = ResistanceRegisters.channelAddress(index),
            )
        }
    }

    /** 从应答帧的 data 段（每通道 4 字节）解析 */
    fun decodeFromBytes(
        bytes: ByteArray,
        wordOrder: ChannelWordOrder = ChannelWordOrder.HIGH_FIRST,
        maxChannels: Int = ResistanceRegisters.CHANNEL_COUNT,
    ): List<ResistanceChannel> {
        require(bytes.size % 4 == 0) { "数据长度必须是 4 的整数倍，实际 ${bytes.size}" }
        val words = IntArray(bytes.size / 2) { index ->
            ((bytes[index * 2].toInt() and 0xFF) shl 8) or (bytes[index * 2 + 1].toInt() and 0xFF)
        }
        return decodeFromWords(words, wordOrder, maxChannels)
    }

    /** <10 Ω 保留两位，其余一位 */
    fun formatOhms(ohms: Double): String {
        if (!ohms.isFinite()) return "—"
        return if (ohms < 10) String.format(Locale.CHINA, "%.2f Ω", ohms)
        else String.format(Locale.CHINA, "%.1f Ω", ohms)
    }

    /** "CH0=8217.6 Ω  CH1=0.5 Ω" */
    fun describe(channels: List<ResistanceChannel>): String =
        channels.joinToString("  ") { channel -> "CH${channel.index}=${formatOhms(channel.ohms)}" }
}
