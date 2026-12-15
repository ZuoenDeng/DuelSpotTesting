package com.duelspot.stepper.core.process

/** 快速接近阶段的速度规划（纯计算，便于单测） */
data class FastPressProfile(
    val effectiveSec: Double,
    val speedRpm: Int,
    val expectedMotionMs: Long,
    val deadlineMs: Long,
)

/**
 * 压接工艺的纯规则：速度规划、安全限值、判定与停止条件。
 * 不依赖 Android、串口或协程，方便单元测试。
 */
object PressRules {
    const val SAFETY_FACTOR = 1.5
    const val SAFETY_ADD_KG = 1.0

    /** 受力超限兜底阈值：设定受力 × 1.5 + 1 kg */
    fun safetyLimitKg(targetKg: Double): Double = targetKg * SAFETY_FACTOR + SAFETY_ADD_KG

    /** 接触判定阈值：空载基线 + 增量 */
    fun contactThresholdKg(baselineKg: Double, deltaKg: Double): Double = baselineKg + deltaKg

    /**
     * 快速接近曲线：加速 accelMs、减速 decelMs、剩余时间巡航，
     * 保证总运动时长约 profileMs，通过降低峰值速度匹配行程。
     */
    fun fastPressProfile(
        travelMm: Double,
        profileMs: Long,
        accelMs: Int,
        decelMs: Int,
        leadMm: Double,
    ): FastPressProfile {
        val cruiseMs = (profileMs - accelMs - decelMs).coerceAtLeast(0)
        val effectiveSec = (0.5 * accelMs + cruiseMs + 0.5 * decelMs) / 1000.0
        val safeLead = leadMm.coerceAtLeast(0.1)
        val peakMmPerSec = if (effectiveSec > 0) travelMm / effectiveSec else 0.0
        val speedRpm = (peakMmPerSec * 60.0 / safeLead).toInt().coerceAtLeast(1)
        return FastPressProfile(
            effectiveSec = effectiveSec,
            speedRpm = speedRpm,
            expectedMotionMs = profileMs,
            deadlineMs = profileMs + 1500,
        )
    }

    /** 慢速压接速度（rpm），最低 1 rpm */
    fun creepRpm(leadMm: Double, speedMmPerSec: Double): Int =
        (speedMmPerSec * 60.0 / leadMm.coerceAtLeast(0.1)).toInt().coerceAtLeast(1)

    /** 慢速压接预计运动时间（ms） */
    fun creepMotionMs(
        remainingMm: Double,
        rpm: Int,
        leadMm: Double,
        accelMs: Int,
        decelMs: Int,
    ): Long {
        val safeRpm = rpm.coerceAtLeast(1)
        val speedMmPerSec = safeRpm * leadMm.coerceAtLeast(0.1) / 60.0
        val moveMs = if (speedMmPerSec > 0) remainingMm / speedMmPerSec * 1000.0 else 0.0
        return (0.5 * accelMs + 0.5 * decelMs + moveMs).toLong()
    }

    /** 回升（复位）固定速度 rpm */
    fun returnRpm(leadMm: Double, speedMmPerSec: Double): Int =
        (speedMmPerSec * 60.0 / leadMm.coerceAtLeast(0.1)).toInt().coerceAtLeast(1)

    fun forceReached(forceKg: Double, targetKg: Double): Boolean = forceKg >= targetKg

    fun safetyExceeded(forceKg: Double, safetyLimitKg: Double): Boolean = forceKg >= safetyLimitKg

    fun forcePass(pressureKg: Double, targetKg: Double, toleranceKg: Double): Boolean =
        pressureKg >= targetKg - toleranceKg

    fun resistancePass(ohms: Double?, minOhm: Double, maxOhm: Double): Boolean =
        ohms != null && ohms >= minOhm && ohms <= maxOhm
}
