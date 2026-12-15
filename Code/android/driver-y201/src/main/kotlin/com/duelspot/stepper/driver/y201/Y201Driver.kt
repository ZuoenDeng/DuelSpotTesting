package com.duelspot.stepper.driver.y201

import com.duelspot.stepper.core.modbus.ModbusMaster

/**
 * Y201 数字重量变送器设备层。
 *
 * 与 CL257R / 电阻模块并列，可共用同一条 485 总线（不同站号）：
 *   val driver = Y201Driver(master, slaveId = 1)
 *   val weight = driver.readWeight()      // { raw, kg, step, text }
 *   driver.readSettings()                 // 量程 / 最大称量 / 分度
 */
class Y201Driver(
    private val master: ModbusMaster,
    var slaveId: Int = 1,
    var wordOrder: Y201WordOrder = Y201WordOrder.HIGH_FIRST,
    /** 读数符号：现场传感器下压为负时传 -1 */
    var weightSign: Double = 1.0,
) {

    private var divisionCode: Int? = null
    private var cachedSettings: Y201Settings? = null

    val settings: Y201Settings? get() = cachedSettings

    /** 读一次毛重（1 次请求；分度首次自动读取并缓存） */
    suspend fun readWeight(timeoutMs: Long? = null, retries: Int? = null): WeightReading {
        if (divisionCode == null) readSettings(timeoutMs, retries)
        val words = master.readHoldingRegisters(
            slaveId = slaveId,
            startAddress = Y201Registers.GROSS_WEIGHT,
            quantity = 2,
            timeoutMs = timeoutMs,
            retriesOverride = retries,
        )
        val reading = Y201Codec.decodeWeight(words, divisionCode ?: 0, wordOrder)
        val kg = reading.kg * weightSign
        return reading.copy(kg = kg)
    }

    /** 读量程 / 最大称量 / 分度 */
    suspend fun readSettings(timeoutMs: Long? = null, retries: Int? = null): Y201Settings {
        val division = master.readHoldingRegisters(slaveId, Y201Registers.DIVISION, 1, timeoutMs, retries)
        val range = master.readHoldingRegisters(slaveId, Y201Registers.SENSOR_RANGE, 2, timeoutMs, retries)
        val maxCapacity = master.readHoldingRegisters(slaveId, Y201Registers.MAX_CAPACITY, 2, timeoutMs, retries)
        divisionCode = division[0]
        val settings = Y201Settings(
            divisionCode = division[0],
            divisionStep = Y201Registers.divisionToStep(division[0]),
            sensorRange = Y201Codec.joinInt32(range[0], range[1], wordOrder),
            maxCapacity = Y201Codec.joinInt32(maxCapacity[0], maxCapacity[1], wordOrder),
        )
        cachedSettings = settings
        return settings
    }

    /** 连通性探测 */
    suspend fun probe(timeoutMs: Long? = null, retries: Int? = null): Boolean {
        val words = master.readHoldingRegisters(
            slaveId = slaveId,
            startAddress = Y201Registers.GROSS_WEIGHT,
            quantity = 2,
            timeoutMs = timeoutMs,
            retriesOverride = retries,
        )
        return words.size == 2
    }

    /**
     * 执行手动置零（写 0x005E = 1）。
     * 属于“动作”，界面需二次确认后再调用。
     */
    suspend fun executeZero(timeoutMs: Long? = null) {
        master.writeSingleRegister(slaveId, Y201Registers.EXECUTE_ZERO, 1, timeoutMs)
    }
}
