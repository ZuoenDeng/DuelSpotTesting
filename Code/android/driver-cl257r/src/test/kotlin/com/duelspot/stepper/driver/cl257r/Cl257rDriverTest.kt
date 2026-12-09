package com.duelspot.stepper.driver.cl257r

import com.duelspot.stepper.core.modbus.ModbusMaster
import com.duelspot.stepper.core.modbus.ModbusTimeoutException
import com.duelspot.stepper.core.modbus.SerialConfig
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class Cl257rDriverTest {

    private fun createDriver(slaveId: Int = 1): Pair<Cl257rDriver, MockCl257rTransport> {
        val transport = MockCl257rTransport(slaveId)
        val master = ModbusMaster(transport, timeoutMs = 80, retries = 1)
        master.attach()
        runBlocking { transport.open(SerialConfig()) }
        return Cl257rDriver(master) to transport
    }

    @Test
    fun statusWordDecoding() {
        val status = Cl257rCodec.decodeStatus(0b001_0111)
        assertTrue(status.inPosition)
        assertTrue(status.homingDone)
        assertTrue(status.running)
        assertTrue(status.enabled)
        assertTrue(!status.fault)
        assertEquals("到位、回零完成、电机运行、使能", status.text)
    }

    @Test
    fun controlWordEncoding() {
        assertEquals(0b11, Cl257rCodec.encodeControl(positionStart = true, absolute = true))
        assertEquals(0b1_0000, Cl257rCodec.encodeControl(homing = true))
        assertEquals(0b110_0000, Cl257rCodec.encodeControl(stop = true, emergencyStop = true))
    }

    @Test
    fun int32JoinAndSplit() {
        assertEquals(50000, Cl257rCodec.joinInt32(0xC350, 0))
        assertEquals(-65536, Cl257rCodec.joinInt32(0, 0xFFFF))
        val (low, high) = Cl257rCodec.splitInt32(-123456)
        assertEquals(-123456, Cl257rCodec.joinInt32(low, high))
    }

    @Test
    fun positionConversion() {
        assertEquals(4.0, Cl257rCodec.countsToMillimeters(1000, 1000, 4.0))
        assertEquals(1.0, Cl257rCodec.countsToMillimeters(250, 1000, 4.0))
        assertEquals(500, Cl257rCodec.millimetersToCounts(2.0, 1000, 4.0))
    }

    @Test
    fun paramCatalogResolve() = runBlocking {
        assertEquals(0x0B12, Cl257rParamCatalog.resolve("P0B-12")?.address)
        assertEquals(0x1030, Cl257rParamCatalog.resolve("P10-30")?.address)
        assertEquals(0x0B12, Cl257rParamCatalog.resolve("0x0B12")?.address)
        assertEquals(0x0B12, Cl257rParamCatalog.resolve("0B-12")?.address)
        assertEquals("每转位置指令数（细分）", Cl257rParamCatalog.resolve("P05-01")?.name)
        assertEquals(null, Cl257rParamCatalog.resolve("XYZ"))
    }

    @Test
    fun readMonitorFromMockDevice() = runBlocking {
        val (driver, transport) = createDriver()
        transport.device.setCounts(2500)
        val monitor = driver.readMonitor()
        assertEquals(48.0, monitor.busVoltage)
        assertEquals(0x0011, monitor.status.raw)
        assertEquals(2500, monitor.feedbackPosition)
        assertEquals(10.0, monitor.positionMm) // 2500/1000*4
    }

    @Test
    fun readDeviceInfoFromMockDevice() = runBlocking {
        val (driver, _) = createDriver()
        val info = driver.readDeviceInfo()
        assertEquals(1000, info.pulsesPerRev)
        assertEquals(4000, info.encoderLines)
        assertEquals(48, info.encoderType)
        assertEquals(48.0, info.busVoltage)
    }

    @Test
    fun readParamByCode() = runBlocking {
        val (driver, _) = createDriver()
        val ppr = driver.readParam("P05-01")
        assertEquals(1000, ppr.value)
        assertEquals("0x0501", ppr.addressText)
        val target = driver.readParam("P10-30")
        assertEquals(50000, target.value)
        assertEquals(ParamWidth.BIT32, target.width)
    }

    @Test
    fun wrongSlaveIdTimesOut() = runBlocking {
        val (driver, _) = createDriver(slaveId = 5)
        val error = assertFailsWith<ModbusTimeoutException> { driver.probe() }
        assertTrue(CommErrors.describe(error).contains("从站无应答"))
    }

    @Test
    fun scanFindsMockDevice() = runBlocking {
        val (driver, _) = createDriver()
        val hits = driver.scanSlaves(from = 1, to = 5, timeoutMs = 40)
        assertEquals(1, hits.size)
        assertEquals(1, hits[0].slaveId)
        assertEquals(0x0011, hits[0].status.raw)
    }
}
