package com.duelspot.stepper.core.process

enum class MotionOwner { JOG_STEP, JOG_LONG, ZERO, TEST }

/**
 * 运动指令仲裁：同一时刻只允许一个运动所有者（点动/长按/回零/自动测试）。
 * 紧急停止可调用 forceRelease() 立即释放所有权，然后由上层重新允许操作。
 */
class MotionArbiter {
    @Volatile
    private var owner: MotionOwner? = null

    @Synchronized
    fun tryAcquire(owner: MotionOwner): Boolean {
        if (this.owner != null) return false
        this.owner = owner
        return true
    }

    @Synchronized
    fun release(owner: MotionOwner): Boolean {
        if (this.owner == owner) {
            this.owner = null
            return true
        }
        return false
    }

    @Synchronized
    fun forceRelease() {
        owner = null
    }

    @Synchronized
    fun currentOwner(): MotionOwner? = owner

    @Synchronized
    fun isBusy(): Boolean = owner != null
}
