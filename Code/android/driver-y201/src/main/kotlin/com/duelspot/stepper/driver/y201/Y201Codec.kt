package com.duelspot.stepper.driver.y201

import java.util.Locale

/**
 * Y201 数据解析（纯函数）。
 *
 * FF FF FF BA → -70（补码）；实际重量 = 原始值 × 分度。
 */
object Y201Codec {

    fun joinInt32(first: Int, second: Int, wordOrder: Y201WordOrder = Y201WordOrder.HIGH_FIRST): Int {
        val high = if (wordOrder == Y201WordOrder.HIGH_FIRST) first else second
        val low = if (wordOrder == Y201WordOrder.HIGH_FIRST) second else first
        return ((high and 0xFFFF) shl 16) or (low and 0xFFFF)
    }

    fun splitInt32(value: Int, wordOrder: Y201WordOrder = Y201WordOrder.HIGH_FIRST): Pair<Int, Int> {
        val high = (value ushr 16) and 0xFFFF
        val low = value and 0xFFFF
        return if (wordOrder == Y201WordOrder.HIGH_FIRST) high to low else low to high
    }

    /** 由毛重寄存器（2 个字）与分度编码得到重量 */
    fun decodeWeight(
        words: IntArray,
        divisionCode: Int,
        wordOrder: Y201WordOrder = Y201WordOrder.HIGH_FIRST,
    ): WeightReading {
        val raw = joinInt32(words[0], words[1], wordOrder)
        val step = Y201Registers.divisionToStep(divisionCode)
        return WeightReading(
            raw = raw,
            kg = raw * step,
            step = step,
            divisionCode = divisionCode,
            divisionText = Y201Registers.divisionToText(divisionCode),
        )
    }

    /** 按分度决定小数位：0.001→3 位、0.01→2 位、0.1→1 位、≥1→0 位 */
    fun formatWeight(kg: Double, step: Double = 0.01): String {
        if (!kg.isFinite()) return "—"
        val decimals = when {
            step >= 1 -> 0
            step >= 0.1 -> 1
            step >= 0.01 -> 2
            else -> 3
        }
        return String.format(Locale.CHINA, "%.${decimals}f kg", kg)
    }
}
