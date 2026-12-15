package com.duelspot.stepper.core.process

enum class PressStage { APPROACH, CREEP, HOLD, RETURN, DONE, ERROR }

enum class PressDecision { CONTINUE, FORCE_REACHED, CONTACT_DETECTED, SAFETY_EXCEEDED }

/**
 * 压接测试的纯状态机：只负责根据实时测力决定下一步动作和阶段，
 * 不包含任何 I/O 或延时。I/O 编排由 CommViewModel 完成。
 *
 * 阶段流转：APPROACH --接触--> CREEP --受力达标--> HOLD --保压结束--> RETURN --> DONE
 *          APPROACH --受力直接达标--> HOLD
 *          任意阶段超安全限值 --> ERROR
 */
class PressCycle(
    val targetKg: Double,
    val contactThresholdKg: Double,
    val safetyLimitKg: Double = PressRules.safetyLimitKg(targetKg),
) {
    var stage: PressStage = PressStage.APPROACH
        private set

    /** 快速接近阶段：先查安全，再查受力，最后查接触 */
    fun approach(forceKg: Double): PressDecision {
        if (safetyExceeded(forceKg)) return PressDecision.SAFETY_EXCEEDED
        if (PressRules.forceReached(forceKg, targetKg)) {
            stage = PressStage.HOLD
            return PressDecision.FORCE_REACHED
        }
        if (forceKg >= contactThresholdKg) {
            stage = PressStage.CREEP
            return PressDecision.CONTACT_DETECTED
        }
        return PressDecision.CONTINUE
    }

    /** 快速阶段停止后确认受力是否已经达标；达标则进入 HOLD */
    fun confirmForceAfterStop(forceKg: Double): Boolean {
        if (PressRules.forceReached(forceKg, targetKg)) {
            stage = PressStage.HOLD
            return true
        }
        return false
    }

    /** 慢速压接阶段：只查安全和受力达标 */
    fun creep(forceKg: Double): PressDecision {
        if (safetyExceeded(forceKg)) return PressDecision.SAFETY_EXCEEDED
        if (PressRules.forceReached(forceKg, targetKg)) {
            stage = PressStage.HOLD
            return PressDecision.FORCE_REACHED
        }
        return PressDecision.CONTINUE
    }

    /** 保压阶段是否超过安全限值 */
    fun holdExceeded(forceKg: Double): Boolean = safetyExceeded(forceKg)

    fun beginCreep() {
        stage = PressStage.CREEP
    }

    fun beginHold() {
        stage = PressStage.HOLD
    }

    fun beginReturn() {
        stage = PressStage.RETURN
    }

    fun complete() {
        stage = PressStage.DONE
    }

    fun fail() {
        stage = PressStage.ERROR
    }

    private fun safetyExceeded(forceKg: Double): Boolean {
        if (!PressRules.safetyExceeded(forceKg, safetyLimitKg)) return false
        stage = PressStage.ERROR
        return true
    }
}
