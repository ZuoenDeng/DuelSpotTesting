package com.duelspot.stepper.core.modbus

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 测试用传输层：收到请求后按 responder 返回应答 */
private class FakeTransport(private val responder: (ByteArray) -> ByteArray?) : SerialTransport {
    private var dataCallback: ((ByteArray) -> Unit)? = null
    var writeCount = 0
        private set

    override val isOpen: Boolean = true
    override val info = TransportInfo("test", "测试")

    override fun setDataCallback(callback: (ByteArray) -> Unit) {
        dataCallback = callback
    }

    override fun setErrorCallback(callback: (Throwable) -> Unit) = Unit

    override suspend fun open(config: SerialConfig) = Unit

    override suspend fun close() = Unit

    override suspend fun write(bytes: ByteArray) {
        writeCount += 1
        val response = responder(bytes) ?: return
        delay(1)
        dataCallback?.invoke(response)
    }
}

private fun readResponse(slaveId: Int, values: IntArray): ByteArray {
    val body = mutableListOf<Byte>(slaveId.toByte(), 0x03, (values.size * 2).toByte())
    for (value in values) {
        body += (value shr 8 and 0xFF).toByte()
        body += (value and 0xFF).toByte()
    }
    return Crc16.append(body.toByteArray())
}

class ModbusCoreTest {

    @Test
    fun crcMatchesReferenceFrame() {
        val frame = Crc16.append(byteArrayOf(0x01, 0x03, 0x00, 0x00, 0x00, 0x0A))
        assertEquals("01 03 00 00 00 0A C5 CD", frame.toHexString())
        assertTrue(Crc16.isValid(frame))
    }

    @Test
    fun readRequestBytes() {
        val adu = ModbusRtu.readHoldingRequest(slaveId = 1, startAddress = 0x0B07, quantity = 1)
        assertEquals("01 03 0B 07 00 01 37 EF", adu.toHexString())
    }

    @Test
    fun writeRequestBytes() {
        val adu = ModbusRtu.writeSingleRequest(slaveId = 1, address = 0x0D00, value = 1)
        assertEquals("01 06 0D 00 00 01 4A A6", adu.toHexString())
    }

    @Test
    fun frameLengthByFunctionCode() {
        assertEquals(7, ModbusRtu.frameLength(readResponse(1, intArrayOf(0x0011))))
        assertEquals(5, ModbusRtu.frameLength(byteArrayOf(0x01, 0x83.toByte())))
        assertEquals(0, ModbusRtu.frameLength(byteArrayOf(0x01, 0x03)))
    }

    @Test
    fun parseReadResponse() {
        val values = ModbusRtu.parseReadHolding(readResponse(1, intArrayOf(0x0011, 0x1234)), slaveId = 1, quantity = 2)
        assertEquals(0x0011, values[0])
        assertEquals(0x1234, values[1])
    }

    @Test
    fun masterReadsRegisters() = runBlocking {
        val transport = FakeTransport { readResponse(1, intArrayOf(0x0011)) }
        val master = ModbusMaster(transport, timeoutMs = 200, retries = 0)
        master.attach()
        val values = master.readHoldingRegisters(slaveId = 1, startAddress = 0x0B07, quantity = 1)
        assertEquals(0x0011, values[0])
        assertEquals(1, master.stats.requests)
        assertEquals(1, master.stats.responses)
    }

    @Test
    fun masterTimesOutAndRetries() = runBlocking {
        val transport = FakeTransport { null }
        val master = ModbusMaster(transport, timeoutMs = 40, retries = 1)
        master.attach()
        assertFailsWith<ModbusTimeoutException> {
            master.readHoldingRegisters(slaveId = 1, startAddress = 0x0B07, quantity = 1)
        }
        assertEquals(2, master.stats.requests)
        assertEquals(2, master.stats.timeouts)
        assertEquals(1, master.stats.retries)
    }

    @Test
    fun slaveExceptionIsNotRetried() = runBlocking {
        val transport = FakeTransport { Crc16.append(byteArrayOf(0x01, 0x83.toByte(), 0x02)) }
        val master = ModbusMaster(transport, timeoutMs = 100, retries = 2)
        master.attach()
        val error = assertFailsWith<ModbusSlaveException> {
            master.readHoldingRegisters(slaveId = 1, startAddress = 0x2000, quantity = 1)
        }
        assertEquals(2, error.exceptionCode)
        assertEquals(1, master.stats.requests)
        assertEquals(1, master.stats.exceptions)
    }

    @Test
    fun crcErrorIsDetectedAndCounted() = runBlocking {
        val transport = FakeTransport {
            val frame = readResponse(1, intArrayOf(0x0011))
            frame[frame.size - 1] = (frame[frame.size - 1].toInt() xor 0xFF).toByte()
            frame
        }
        val master = ModbusMaster(transport, timeoutMs = 100, retries = 0)
        master.attach()
        assertFailsWith<ModbusCrcException> {
            master.readHoldingRegisters(slaveId = 1, startAddress = 0x0B07, quantity = 1)
        }
        assertEquals(1, master.stats.crcErrors)
    }

    @Test
    fun localEchoIsStripped() = runBlocking {
        // 模拟“转换器把请求回显 + 随后给应答”的拼接到达
        val custom = object : SerialTransport {
            private var callback: ((ByteArray) -> Unit)? = null
            override val isOpen = true
            override val info = TransportInfo("test", "echo")
            override fun setDataCallback(callback: (ByteArray) -> Unit) { this.callback = callback }
            override fun setErrorCallback(callback: (Throwable) -> Unit) = Unit
            override suspend fun open(config: SerialConfig) = Unit
            override suspend fun close() = Unit
            override suspend fun write(bytes: ByteArray) {
                delay(1)
                callback?.invoke(bytes + readResponse(1, intArrayOf(0x0011)))
            }
        }
        val echoMaster = ModbusMaster(custom, timeoutMs = 200, retries = 0)
        echoMaster.attach()
        val values = echoMaster.readHoldingRegisters(slaveId = 1, startAddress = 0x0B07, quantity = 1)
        assertEquals(0x0011, values[0])
    }
}
