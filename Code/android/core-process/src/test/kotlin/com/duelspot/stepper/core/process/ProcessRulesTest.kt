package com.duelspot.stepper.core.process

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PressRulesTest {

    @Test
    fun safetyLimitIsOneAndHalfTargetPlusOne() {
        assertEquals(16.0, PressRules.safetyLimitKg(10.0), 1e-9)
        assertEquals(2.5, PressRules.safetyLimitKg(1.0), 1e-9)
    }

    @Test
    fun fastProfileMatchesConfiguredTotalTime() {
        // 2000 ms: accel 1000, decel 100, cruise 900 -> effective 1.45 s
        val p = PressRules.fastPressProfile(10.0, 2000, 1000, 100, 5.0)
        assertEquals(1.45, p.effectiveSec, 1e-9)
        assertEquals(6.896, 10.0 / p.effectiveSec, 1e-2)
        assertEquals(2000, p.expectedMotionMs)
        assertEquals(3500, p.deadlineMs)
        assertTrue(p.speedRpm >= 1)
    }

    @Test
    fun creepSpeedHasAtLeastOneRpm() {
        assertEquals(1, PressRules.creepRpm(5.0, 0.01))
        assertEquals(4, PressRules.creepRpm(5.0, 0.4))
    }

    @Test
    fun creepDurationIncludesRampsAndMove() {
        // 5 rpm, lead 5 mm -> 0.4167 mm/s; 5 mm -> 12 s; +0.05 s ramps = 12.05 s
        val ms = PressRules.creepMotionMs(5.0, 5, 5.0, 100, 100)
        assertEquals(12050.0, ms.toDouble(), 60.0)
    }

    @Test
    fun forceAndResistancePassBoundaries() {
        assertTrue(PressRules.forcePass(9.95, 10.0, 0.05))
        assertFalse(PressRules.forcePass(9.94, 10.0, 0.05))
        assertTrue(PressRules.resistancePass(10.0, 10.0, 14.0))
        assertTrue(PressRules.resistancePass(14.0, 10.0, 14.0))
        assertFalse(PressRules.resistancePass(null, 10.0, 14.0))
        assertFalse(PressRules.resistancePass(14.1, 10.0, 14.0))
    }
}

class PressCycleTest {

    @Test
    fun approachContinuesBelowContact() {
        val c = PressCycle(10.0, 3.55)
        assertEquals(PressStage.APPROACH, c.stage)
        assertEquals(PressDecision.CONTINUE, c.approach(3.0))
        assertEquals(PressStage.APPROACH, c.stage)
    }

    @Test
    fun approachDetectsContactAndMovesToCreep() {
        val c = PressCycle(10.0, 3.55)
        assertEquals(PressDecision.CONTACT_DETECTED, c.approach(3.6))
        assertEquals(PressStage.CREEP, c.stage)
    }

    @Test
    fun approachForceReachedTakesPriorityOverContact() {
        val c = PressCycle(10.0, 3.55)
        assertEquals(PressDecision.FORCE_REACHED, c.approach(10.0))
        assertEquals(PressStage.HOLD, c.stage)
    }

    @Test
    fun safetyTakesPriorityOverEverything() {
        val c = PressCycle(10.0, 3.55)
        assertEquals(PressDecision.SAFETY_EXCEEDED, c.approach(16.0))
        assertEquals(PressStage.ERROR, c.stage)
    }

    @Test
    fun creepStopsOnForceAndSafety() {
        val c = PressCycle(10.0, 3.55)
        c.beginCreep()
        assertEquals(PressDecision.CONTINUE, c.creep(5.0))
        assertEquals(PressDecision.FORCE_REACHED, c.creep(10.05))
        assertEquals(PressStage.HOLD, c.stage)

        val c2 = PressCycle(10.0, 3.55)
        assertEquals(PressDecision.SAFETY_EXCEEDED, c2.creep(16.0))
        assertEquals(PressStage.ERROR, c2.stage)
    }

    @Test
    fun confirmForceAfterStop() {
        val c = PressCycle(10.0, 3.55)
        assertFalse(c.confirmForceAfterStop(9.9))
        assertEquals(PressStage.APPROACH, c.stage)
        assertTrue(c.confirmForceAfterStop(10.1))
        assertEquals(PressStage.HOLD, c.stage)
    }

    @Test
    fun holdSafetyCheck() {
        val c = PressCycle(10.0, 3.55)
        assertFalse(c.holdExceeded(15.99))
        assertTrue(c.holdExceeded(16.0))
        assertEquals(PressStage.ERROR, c.stage)
    }

    @Test
    fun stageTransitions() {
        val c = PressCycle(10.0, 3.55)
        c.beginHold()
        assertEquals(PressStage.HOLD, c.stage)
        c.beginReturn()
        assertEquals(PressStage.RETURN, c.stage)
        c.complete()
        assertEquals(PressStage.DONE, c.stage)
        c.fail()
        assertEquals(PressStage.ERROR, c.stage)
    }
}

class MotionArbiterTest {

    @Test
    fun onlyOneOwnerAtATime() {
        val a = MotionArbiter()
        assertTrue(a.tryAcquire(MotionOwner.TEST))
        assertFalse(a.tryAcquire(MotionOwner.JOG_STEP))
        assertEquals(MotionOwner.TEST, a.currentOwner())
        assertTrue(a.isBusy())
    }

    @Test
    fun releaseOnlyByOwner() {
        val a = MotionArbiter()
        assertTrue(a.tryAcquire(MotionOwner.TEST))
        assertFalse(a.release(MotionOwner.JOG_LONG))
        assertTrue(a.isBusy())
        assertTrue(a.release(MotionOwner.TEST))
        assertFalse(a.isBusy())
        assertNull(a.currentOwner())
    }

    @Test
    fun forceReleaseAllowsNewOwner() {
        val a = MotionArbiter()
        assertTrue(a.tryAcquire(MotionOwner.JOG_LONG))
        a.forceRelease()
        assertTrue(a.tryAcquire(MotionOwner.ZERO))
        assertEquals(MotionOwner.ZERO, a.currentOwner())
    }
}
