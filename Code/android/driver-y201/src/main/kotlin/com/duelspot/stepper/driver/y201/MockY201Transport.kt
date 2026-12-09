package com.duelspot.stepper.driver.y201

import com.duelspot.stepper.core.modbus.Crc16
import com.duelspot.stepper.core.modbus.ModbusFunction
import com.duelspot.stepper.core.modbus.SerialConfig
import com.duelspot.stepper.core.modbus.SerialTransport
import com.duelspot.stepper.core.modbus.TransportException
import com.duelspot.stepper.core.modbus.TransportInfo
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * 虚拟 Y201 数字重量变送器：用于无硬件演练与 JVM 单元测试。
 */
class MockY201Device(
    var slaveId: Int = 1,
    divisionCode: Int = 6,
) {
    private val registers = mutableMapOf<Int, Int>()

    init {
        setRegister(Y201Registers.DIVISION, divisionCode)
        setRegister(Y201Registers.SENSOR_RANGE, 0)
        setRegister(Y201Registers.SENSOR_RANGE + 1, 10000)
        setRegister(Y201Registers.MAX_CAPACITY, 0)
        setRegister(Y201Registers.MAX_CAPACITY + 1, 10000)
        setWeightKg(0.0)
    }

    fun setRegister(address: Int, value: Int) {
        registers[address] = value and 0xFFFF
    }

    fun getRegister(address: Int): Int = registers[address] ?: 0

    fun getDivisionCode(): Int = getRegister(Y201Registers.DIVISION)

    fun getDivisionStep(): Double = Y201Registers.divisionToStep(getDivisionCode())

    fun setWeightKg(kg: Double) {
        setRaw((kg / getDivisionStep()).roundToInt())
    }

    fun setRaw(raw: Int) {
        val (high, low) = Y201Codec.splitInt32(raw)
        setRegister(Y201Registers.GROSS_WEIGHT, high)
        setRegister(Y201Registers.GROSS_WEIGHT + 1, low)
    }

    fun getRaw(): Int = Y201Codec.joinInt32(
        getRegister(Y201Registers.GROSS_WEIGHT),
        getRegister(Y201Registers.GROSS_WEIGHT + 1),
    )

    fun handleRequest(adu: ByteArray): ByteArray? {
        if (adu.size < 8) return null
        if (!Crc16.isValid(adu)) return null
        if ((adu[0].toInt() and 0xFF) != slaveId) return null
        val function = adu[1].toInt() and 0xFF
        return when (function) {
            ModbusFunction.READ_HOLDING -> {
                val start = ((adu[2].toInt() and 0xFF) shl 8) or (adu[3].toInt() and 0xFF)
                val quantity = ((adu[4].toInt() and 0xFF) shl 8) or (adu[5].toInt() and 0xFF)
                if (quantity !in 1..125) return exception(function, 3)
                val body = mutableListOf<Byte>(slaveId.toByte(), function.toByte(), (quantity * 2).toByte())
                for (index in 0 until quantity) {
                    val value = getRegister(start + index)
                    body += ((value shr 8) and 0xFF).toByte()
                    body += (value and 0xFF).toByte()
                }
                Crc16.append(body.toByteArray())
            }
            ModbusFunction.WRITE_SINGLE -> {
                val address = ((adu[2].toInt() and 0xFF) shl 8) or (adu[3].toInt() and 0xFF)
                val value = ((adu[4].toInt() and 0xFF) shl 8) or (adu[5].toInt() and 0xFF)
                setRegister(address, value)
                adu.copyOf()
            }
            else -> exception(function, 1)
        }
    }

    private fun exception(function: Int, code: Int): ByteArray =
        Crc16.append(byteArrayOf(slaveId.toByte(), (function or 0x80).toByte(), code.toByte()))
}

class MockY201Transport(
    val device: MockY201Device = MockY201Device(),
    private val latencyMs: Long = 6,
) : SerialTransport {

    private var dataCallback: ((ByteArray) -> Unit)? = null

    override var isOpen: Boolean = false
        private set

    override val info: TransportInfo = TransportInfo("mock-y201", "模拟重量变送器（虚拟 Y201）")

    override fun setDataCallback(callback: (ByteArray) -> Unit) {
        dataCallback = callback
    }

    override fun setErrorCallback(callback: (Throwable) -> Unit) = Unit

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
