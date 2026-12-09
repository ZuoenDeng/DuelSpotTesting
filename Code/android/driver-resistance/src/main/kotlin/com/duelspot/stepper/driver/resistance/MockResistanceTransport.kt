package com.duelspot.stepper.driver.resistance

import com.duelspot.stepper.core.modbus.Crc16
import com.duelspot.stepper.core.modbus.ModbusFunction
import com.duelspot.stepper.core.modbus.SerialConfig
import com.duelspot.stepper.core.modbus.SerialTransport
import com.duelspot.stepper.core.modbus.TransportException
import com.duelspot.stepper.core.modbus.TransportInfo
import kotlinx.coroutines.delay
import kotlin.math.roundToLong

/** 模拟模式：FULL 返回全部 8 通道；FIRST_ONLY 只返回通道 0（真实通信板当前表现） */
enum class MockResistanceMode { FULL, FIRST_ONLY }

/**
 * 虚拟电阻采集模块：用于无硬件演练与 JVM 单元测试。
 */
class MockResistanceDevice(
    var slaveId: Int = 2,
    var mode: MockResistanceMode = MockResistanceMode.FULL,
) {
    private val rawValues = LongArray(ResistanceRegisters.CHANNEL_COUNT)

    fun setChannel(index: Int, ohms: Double) {
        rawValues[index] = (ohms / ResistanceRegisters.OHM_PER_LSB).roundToLong()
    }

    fun setRaw(index: Int, raw: Long) {
        rawValues[index] = raw
    }

    fun getRaw(index: Int): Long = rawValues[index]

    fun handleRequest(adu: ByteArray): ByteArray? {
        if (adu.size < 8) return null
        if (!Crc16.isValid(adu)) return null
        if ((adu[0].toInt() and 0xFF) != slaveId) return null
        val function = adu[1].toInt() and 0xFF
        if (function != ModbusFunction.READ_HOLDING) return exception(function, 1)
        val start = ((adu[2].toInt() and 0xFF) shl 8) or (adu[3].toInt() and 0xFF)
        val quantity = ((adu[4].toInt() and 0xFF) shl 8) or (adu[5].toInt() and 0xFF)
        if (start != ResistanceRegisters.START_ADDRESS) return exception(function, 2)

        val allowed = minOf(quantity, ResistanceRegisters.TOTAL_REGISTERS)
        val channelCount = when (mode) {
            MockResistanceMode.FIRST_ONLY -> 1
            MockResistanceMode.FULL -> allowed / 2
        }
        val body = mutableListOf<Byte>(
            slaveId.toByte(),
            function.toByte(),
            (channelCount * 4).toByte(),
        )
        for (index in 0 until channelCount) {
            val raw = rawValues[index]
            val high = ((raw shr 16) and 0xFFFF).toInt()
            val low = (raw and 0xFFFF).toInt()
            body += (high shr 8 and 0xFF).toByte()
            body += (high and 0xFF).toByte()
            body += (low shr 8 and 0xFF).toByte()
            body += (low and 0xFF).toByte()
        }
        return Crc16.append(body.toByteArray())
    }

    private fun exception(function: Int, code: Int): ByteArray =
        Crc16.append(byteArrayOf(slaveId.toByte(), (function or 0x80).toByte(), code.toByte()))
}

class MockResistanceTransport(
    val device: MockResistanceDevice = MockResistanceDevice(),
    private val latencyMs: Long = 6,
) : SerialTransport {

    private var dataCallback: ((ByteArray) -> Unit)? = null
    private var errorCallback: ((Throwable) -> Unit)? = null

    override var isOpen: Boolean = false
        private set

    override val info: TransportInfo = TransportInfo("mock-resistance", "模拟电阻模块（虚拟 R-X08）")

    override fun setDataCallback(callback: (ByteArray) -> Unit) {
        dataCallback = callback
    }

    override fun setErrorCallback(callback: (Throwable) -> Unit) {
        errorCallback = callback
    }

    override suspend fun open(config: SerialConfig) {
        isOpen = true
    }

    override suspend fun close() {
        isOpen = false
    }

    override suspend fun write(bytes: ByteArray) {
        if (!isOpen) throw TransportException("模拟串口未打开")
        val response = device.handleRequest(bytes) ?: return
        delay(latencyMs)
        dataCallback?.invoke(response)
    }
}
