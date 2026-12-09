package com.duelspot.stepper.driver.resistance

import com.duelspot.stepper.core.modbus.ModbusMaster
import com.duelspot.stepper.core.modbus.SerialConfig
import com.duelspot.stepper.core.modbus.toHexString
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ResistanceModuleTest {

    private fun create(
        mode: MockResistanceMode = MockResistanceMode.FULL,
        modelChannels: Int = ResistanceModels.AUTO,
    ): Pair<ResistanceModuleDriver, MockResistanceTransport> {
        val transport = MockResistanceTransport(MockResistanceDevice(slaveId = 2, mode = mode))
        val master = ModbusMaster(transport, timeoutMs = 100, retries = 0)
        master.attach()
        runBlocking { transport.open(SerialConfig(baudRate = 9600)) }
        return ResistanceModuleDriver(master, slaveId = 2, modelChannels = modelChannels) to transport
    }

    @Test
    fun requestFrameMatchesManualForEightChannelModel() {
        val (driver, _) = create(modelChannels = ResistanceModels.EIGHT_CHANNEL)
        assertEquals(16, driver.requestQuantity)
        assertEquals("02 03 06 A4 00 10 05 5E", driver.buildReadRequest().toHexString())
    }

    @Test
    fun singleChannelModelRequestsTwoRegisters() {
        val (driver, _) = create(modelChannels = ResistanceModels.SINGLE_CHANNEL)
        assertEquals(2, driver.requestQuantity)
        assertEquals("02 03 06 A4 00 02 85 53", driver.buildReadRequest().toHexString())
    }

    @Test
    fun decodeManualExample() {
        // 手册示例：CH0 = 0x00014100（8217.6 Ω），CH1~CH6 = 0，CH7 = 0x00000005（0.5 Ω）
        val data = ByteArray(32)
        data[1] = 0x01
        data[2] = 0x41
        data[3] = 0x00
        data[31] = 0x05
        val channels = ResistanceCodec.decodeFromBytes(data)
        assertEquals(8, channels.size)
        assertEquals(0x00014100L, channels[0].raw)
        assertEquals(8217.6, channels[0].ohms, 0.001)
        assertEquals(0.5, channels[7].ohms, 0.001)
        assertEquals(0x06A4, channels[0].address)
        assertEquals(0x06B2, channels[7].address)
        assertEquals("0.50 Ω", ResistanceCodec.formatOhms(0.5))
    }

    @Test
    fun readsEightChannelsFromEightChannelModel() = runBlocking {
        val (driver, transport) = create(mode = MockResistanceMode.FULL, modelChannels = ResistanceModels.EIGHT_CHANNEL)
        transport.device.setChannel(0, 8217.6)
        transport.device.setChannel(3, 123.4)
        transport.device.setChannel(7, 0.5)
        val snapshot = driver.readChannels()
        assertEquals(8, snapshot.channelCount)
        assertEquals(8, snapshot.expectedChannels)
        assertTrue(snapshot.complete)
        assertEquals(8217.6, snapshot.channels[0].ohms, 0.01)
        assertEquals(123.4, snapshot.channels[3].ohms, 0.01)
        assertEquals(0.5, snapshot.channels[7].ohms, 0.01)
    }

    @Test
    fun singleChannelModelIsComplete() = runBlocking {
        val (driver, transport) = create(mode = MockResistanceMode.FIRST_ONLY, modelChannels = ResistanceModels.SINGLE_CHANNEL)
        transport.device.setChannel(0, 500.0)
        val snapshot = driver.readChannels()
        assertEquals(1, snapshot.channelCount)
        assertEquals(1, snapshot.expectedChannels)
        assertTrue(snapshot.complete, "单路型号只回 1 个通道是正常的")
        assertEquals(2, snapshot.registerCount)
        assertEquals(500.0, snapshot.channels[0].ohms, 0.01)
    }

    @Test
    fun mismatchWhenConfiguredForEightButDeviceReturnsOne() = runBlocking {
        val (driver, transport) = create(mode = MockResistanceMode.FIRST_ONLY, modelChannels = ResistanceModels.EIGHT_CHANNEL)
        transport.device.setChannel(0, 100.0)
        val snapshot = driver.readChannels()
        assertEquals(1, snapshot.channelCount)
        assertEquals(8, snapshot.expectedChannels)
        assertFalse(snapshot.complete)
    }

    @Test
    fun autoModelDetectsFromResponse() = runBlocking {
        val (driver, transport) = create(mode = MockResistanceMode.FIRST_ONLY, modelChannels = ResistanceModels.AUTO)
        transport.device.setChannel(0, 250.0)
        val snapshot = driver.readChannels()
        assertEquals(1, snapshot.channelCount)
        assertEquals(1, snapshot.expectedChannels)
        assertTrue(snapshot.complete)
        assertEquals(16, driver.requestQuantity, "自动模式按 8 路请求")
    }

    @Test
    fun wordOrderSwitch() {
        val words = intArrayOf(0x0001, 0x4100)
        assertEquals(0x00014100L, ResistanceCodec.decodeFromWords(words, ChannelWordOrder.HIGH_FIRST)[0].raw)
        assertEquals(0x41000001L, ResistanceCodec.decodeFromWords(words, ChannelWordOrder.LOW_FIRST)[0].raw)
    }

    @Test
    fun invalidLengthThrows() {
        assertFailsWith<IllegalArgumentException> {
            ResistanceCodec.decodeFromBytes(byteArrayOf(0, 1, 2))
        }
    }

    @Test
    fun channelAddresses() {
        assertEquals(0x06A4, ResistanceRegisters.channelAddress(0))
        assertEquals(0x06B2, ResistanceRegisters.channelAddress(7))
        assertEquals("0x06B3", ResistanceRegisters.formatAddress(0x06B3))
    }
}
