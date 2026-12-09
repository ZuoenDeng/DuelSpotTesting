package com.duelspot.stepper.driver.y201

import com.duelspot.stepper.core.modbus.ModbusMaster
import com.duelspot.stepper.core.modbus.ModbusRtu
import com.duelspot.stepper.core.modbus.SerialConfig
import com.duelspot.stepper.core.modbus.toHexString
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class Y201DeviceTest {

    private fun create(device: MockY201Device = MockY201Device(slaveId = 1, divisionCode = 6)): Pair<Y201Driver, MockY201Transport> {
        val transport = MockY201Transport(device)
        val master = ModbusMaster(transport, timeoutMs = 150, retries = 0)
        master.attach()
        runBlocking { transport.open(SerialConfig(baudRate = 9600)) }
        return Y201Driver(master, slaveId = 1) to transport
    }

    @Test
    fun requestFrameMatchesManual() {
        val adu = ModbusRtu.readHoldingRequest(1, Y201Registers.GROSS_WEIGHT, 2)
        assertEquals("01 03 00 50 00 02 C4 1A", adu.toHexString())
    }

    @Test
    fun decodeTwosComplementAndDivision() {
        assertEquals(-70, Y201Codec.joinInt32(0xFFFF, 0xFFBA))
        assertEquals(-311, Y201Codec.joinInt32(0xFFFF, 0xFEC9))
        assertEquals(132, Y201Codec.joinInt32(0x0000, 0x0084))
        val (high, low) = Y201Codec.splitInt32(-311)
        assertEquals(-311, Y201Codec.joinInt32(high, low))

        assertEquals(0.01, Y201Registers.divisionToStep(6), 0.0001)
        assertEquals(0.1, Y201Registers.divisionToStep(9), 0.0001)
        assertEquals(1.0, Y201Registers.divisionToStep(12), 0.0001)

        val weight = Y201Codec.decodeWeight(intArrayOf(0xFFFF, 0xFFBA), 6)
        assertEquals(-70, weight.raw)
        assertEquals(-0.7, weight.kg, 0.0001)
        assertEquals("-0.70 kg", weight.text)
    }

    @Test
    fun readsWeightAndSettings() = runBlocking {
        val (driver, transport) = create()
        transport.device.setWeightKg(1.23)
        val weight = driver.readWeight()
        assertEquals(123, weight.raw)
        assertEquals(1.23, weight.kg, 0.0001)
        assertEquals(6, weight.divisionCode)

        val settings = driver.readSettings()
        assertEquals(6, settings.divisionCode)
        assertEquals(10000, settings.sensorRange)
        assertEquals(10000, settings.maxCapacity)
    }

    @Test
    fun readsNegativeWeight() = runBlocking {
        val (driver, transport) = create()
        transport.device.setWeightKg(-0.7)
        val weight = driver.readWeight()
        assertEquals(-70, weight.raw)
        assertEquals(-0.7, weight.kg, 0.0001)
    }

    @Test
    fun probeReturnsTrueForMock() = runBlocking {
        val (driver, _) = create()
        assertEquals(true, driver.probe())
    }

    @Test
    fun wordOrderSwitch() {
        assertEquals(-70, Y201Codec.joinInt32(0xFFFF, 0xFFBA, Y201WordOrder.HIGH_FIRST))
        assertEquals(
            Y201Codec.joinInt32(0x0000, 0x0084, Y201WordOrder.LOW_FIRST),
            0x00840000,
            "低字在前时 00 00 / 00 84 会拼成 0x00840000",
        )
    }
}
