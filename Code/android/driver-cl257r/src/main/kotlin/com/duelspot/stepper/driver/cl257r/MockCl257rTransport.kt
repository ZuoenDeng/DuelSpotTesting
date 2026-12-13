package com.duelspot.stepper.driver.cl257r

import com.duelspot.stepper.core.modbus.Crc16
import com.duelspot.stepper.core.modbus.ModbusFunction
import com.duelspot.stepper.core.modbus.SerialConfig
import com.duelspot.stepper.core.modbus.SerialTransport
import com.duelspot.stepper.core.modbus.TransportException
import com.duelspot.stepper.core.modbus.TransportInfo
import kotlinx.coroutines.delay

/**
 * 虚拟 CL257R：出厂值取自手册“出厂设定”列。
 * 用于无硬件时演练界面，也用于 JVM 单元测试。
 */
class MockCl257rDevice(initialSlaveId: Int = 1) {

    var slaveId: Int = initialSlaveId
    private val registers = mutableMapOf<Int, Int>()

    init {
        seedDefaults()
    }

    private fun seedDefaults() {
        // P00 组
        setRegister(0x0003, 7000) // 额定电流
        setRegister(0x0011, 48) // 编码器类型 ABZ
        setRegister(0x0013, 4000) // 编码器线数
        setRegister(0x0017, 0) // 编码器方向
        // P02 组
        setRegister(0x0200, 3) // 闭环
        setRegister(0x0202, 0)
        setRegister(0x0222, 0) // 无校验 1 停止位
        // P05 组
        setRegister(0x0501, 1000) // 每圈指令数
        setRegister(0x050F, 0)
        setRegister(0x0519, 20)
        setRegister(0x051D, 4000)
        // P0B 监控组
        setRegister(0x0B04, 0x0001) // DI0 原点有效
        setRegister(0x0B05, 0)
        setRegister(0x0B06, 480) // 48.0 V
        setRegister(0x0B07, 0x0011) // 到位 + 使能
        setRegister(0x0B08, 0)
        setCounts(0)
        setSpeed(0)
        // P0D 组
        setRegister(0x0D00, 0)
        // P10 组
        setRegister(0x1032, 60)
        setRegister(0x1033, 100)
        setRegister(0x1034, 100)
        setRegister(0x1035, 120)
        setRegister(0x1038, 17)
        setRegister(0x1039, 120)
        setRegister(0x103A, 60)
        setRegister(0x103B, 100)
        setRegister(0x1030, 0xC350) // 目标位置 50000
        setRegister(0x1031, 0)
    }

    fun getRegister(address: Int): Int = registers[address] ?: 0

    fun setRegister(address: Int, value: Int) {
        registers[address] = value and 0xFFFF
    }

    /** 同时更新给定/反馈/编码器位置，位置误差清零 */
    fun setCounts(counts: Int) {
        val low = counts and 0xFFFF
        val high = (counts ushr 16) and 0xFFFF
        setRegister(0x0B10, low)
        setRegister(0x0B11, high)
        setRegister(0x0B12, low)
        setRegister(0x0B13, high)
        setRegister(0x0B14, low)
        setRegister(0x0B15, high)
        setRegister(0x0B18, 0)
        setRegister(0x0B19, 0)
    }

    fun setSpeed(rpm: Int) {
        setRegister(0x0B20, rpm.coerceAtLeast(0))
        setRegister(0x0B23, rpm.coerceAtLeast(0))
    }

    /** 处理一帧请求，返回应答帧；返回 null 表示不应答（站号不符 / CRC 错） */
    fun handleRequest(adu: ByteArray): ByteArray? {
        if (adu.size < 8) return null
        if (!Crc16.isValid(adu)) return null
        if ((adu[0].toInt() and 0xFF) != slaveId) return null
        val function = adu[1].toInt() and 0xFF
        return when (function) {
            ModbusFunction.READ_HOLDING -> {
                val start = ((adu[2].toInt() and 0xFF) shl 8) or (adu[3].toInt() and 0xFF)
                val quantity = ((adu[4].toInt() and 0xFF) shl 8) or (adu[5].toInt() and 0xFF)
                when {
                    quantity !in 1..125 -> exception(function, 3)
                    start > 0x12FF -> exception(function, 2)
                    else -> {
                        val body = mutableListOf<Byte>(slaveId.toByte(), function.toByte(), (quantity * 2).toByte())
                        for (offset in 0 until quantity) {
                            val value = getRegister(start + offset)
                            body += ((value shr 8) and 0xFF).toByte()
                            body += (value and 0xFF).toByte()
                        }
                        Crc16.append(body.toByteArray())
                    }
                }
            }

            ModbusFunction.WRITE_SINGLE -> {
                val address = ((adu[2].toInt() and 0xFF) shl 8) or (adu[3].toInt() and 0xFF)
                val value = ((adu[4].toInt() and 0xFF) shl 8) or (adu[5].toInt() and 0xFF)
                if (address > 0x12FF) {
                    exception(function, 2)
                } else {
                    setRegister(address, value)
                    adu.copyOf()
                }
            }

            ModbusFunction.WRITE_MULTIPLE -> {
                val start = ((adu[2].toInt() and 0xFF) shl 8) or (adu[3].toInt() and 0xFF)
                val quantity = ((adu[4].toInt() and 0xFF) shl 8) or (adu[5].toInt() and 0xFF)
                when {
                    start > 0x12FF -> exception(function, 2)
                    quantity !in 1..123 || adu.size < 7 + quantity * 2 -> exception(function, 3)
                    else -> {
                        for (offset in 0 until quantity) {
                            val value = ((adu[7 + offset * 2].toInt() and 0xFF) shl 8) or
                                (adu[8 + offset * 2].toInt() and 0xFF)
                            setRegister(start + offset, value)
                        }
                        Crc16.append(
                            byteArrayOf(
                                slaveId.toByte(),
                                function.toByte(),
                                adu[2],
                                adu[3],
                                adu[4],
                                adu[5],
                            ),
                        )
                    }
                }
            }

            else -> exception(function, 1)
        }
    }

    private fun exception(function: Int, code: Int): ByteArray =
        Crc16.append(byteArrayOf(slaveId.toByte(), (function or 0x80).toByte(), code.toByte()))
}

/**
 * 模拟串口：把请求交给虚拟驱动器，延时后回调应答。
 */
class MockCl257rTransport(
    initialSlaveId: Int = 1,
    private val latencyMs: Long = 6,
) : SerialTransport {

    val device = MockCl257rDevice(initialSlaveId)
    private var dataCallback: ((ByteArray) -> Unit)? = null
    private var errorCallback: ((Throwable) -> Unit)? = null

    override var isOpen: Boolean = false
        private set

    override val info = TransportInfo("mock", "模拟设备（虚拟 CL257R）")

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
        val response = device.handleRequest(bytes)
        if (response == null) {
            errorCallback?.let { /* 无应答：交给主站超时处理 */ }
            return
        }
        delay(latencyMs)
        dataCallback?.invoke(response)
    }
}
