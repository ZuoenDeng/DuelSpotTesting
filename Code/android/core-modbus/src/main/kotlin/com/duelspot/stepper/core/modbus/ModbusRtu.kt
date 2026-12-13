package com.duelspot.stepper.core.modbus

/** 从站返回的异常应答（功能码最高位置 1） */
class ModbusSlaveException(
    val exceptionCode: Int,
    val slaveId: Int,
    val functionCode: Int,
) : Exception("从站异常 $exceptionCode：${ModbusRtu.exceptionText(exceptionCode)}")

/** 帧结构不合法（长度、站号、功能码、字节数不匹配） */
class ModbusFrameException(message: String) : Exception(message)

object ModbusFunction {
    const val READ_HOLDING = 0x03
    const val WRITE_SINGLE = 0x06
    const val WRITE_MULTIPLE = 0x10
}

/**
 * Modbus RTU 帧编解码。只实现 CL257R 用到的 0x03 / 0x06。
 */
object ModbusRtu {

    private val exceptionTexts = mapOf(
        1 to "非法功能码",
        2 to "非法数据地址",
        3 to "非法数据值",
        4 to "从站设备故障",
        5 to "从站已确认，但处理时间过长",
        6 to "从站设备忙",
        8 to "驱动器拒绝（当前模式不支持或参数受限）",
    )

    fun exceptionText(code: Int): String = exceptionTexts[code] ?: "未知异常"

    fun readHoldingRequest(slaveId: Int, startAddress: Int, quantity: Int): ByteArray {
        require(quantity in 1..125) { "读取数量必须为 1~125" }
        return Crc16.append(
            byteArrayOf(
                slaveId.toByte(),
                ModbusFunction.READ_HOLDING.toByte(),
                (startAddress shr 8 and 0xFF).toByte(),
                (startAddress and 0xFF).toByte(),
                (quantity shr 8 and 0xFF).toByte(),
                (quantity and 0xFF).toByte(),
            ),
        )
    }

    fun writeSingleRequest(slaveId: Int, address: Int, value: Int): ByteArray {
        require(value in 0..0xFFFF) { "写入值必须为 0~65535" }
        return Crc16.append(
            byteArrayOf(
                slaveId.toByte(),
                ModbusFunction.WRITE_SINGLE.toByte(),
                (address shr 8 and 0xFF).toByte(),
                (address and 0xFF).toByte(),
                (value shr 8 and 0xFF).toByte(),
                (value and 0xFF).toByte(),
            ),
        )
    }

    /** 0x10 写多个寄存器（CL257R 的 32 位参数必须整体写，单写会返回异常 8） */
    fun writeMultipleRequest(slaveId: Int, startAddress: Int, values: IntArray): ByteArray {
        require(values.size in 1..123) { "写入数量必须为 1~123" }
        val payload = ByteArray(7 + values.size * 2)
        payload[0] = slaveId.toByte()
        payload[1] = ModbusFunction.WRITE_MULTIPLE.toByte()
        payload[2] = (startAddress shr 8 and 0xFF).toByte()
        payload[3] = (startAddress and 0xFF).toByte()
        payload[4] = (values.size shr 8 and 0xFF).toByte()
        payload[5] = (values.size and 0xFF).toByte()
        payload[6] = (values.size * 2).toByte()
        values.forEachIndexed { index, value ->
            require(value in 0..0xFFFF) { "写入值必须为 0~65535" }
            payload[7 + index * 2] = (value shr 8 and 0xFF).toByte()
            payload[8 + index * 2] = (value and 0xFF).toByte()
        }
        return Crc16.append(payload)
    }

    fun parseWriteMultiple(frame: ByteArray, slaveId: Int): Pair<Int, Int> {
        assertResponse(frame, slaveId, ModbusFunction.WRITE_MULTIPLE)
        return ((frame[2].toInt() and 0xFF) shl 8 or (frame[3].toInt() and 0xFF)) to
            ((frame[4].toInt() and 0xFF) shl 8 or (frame[5].toInt() and 0xFF))
    }

    /** 根据已收到的字节推算整帧长度；返回 0 表示还需要更多字节 */
    fun frameLength(buffer: ByteArray): Int {
        if (buffer.size < 2) return 0
        val function = buffer[1].toInt() and 0xFF
        if (function and 0x80 != 0) return 5
        return when (function) {
            ModbusFunction.READ_HOLDING -> if (buffer.size < 3) 0 else 5 + (buffer[2].toInt() and 0xFF)
            ModbusFunction.WRITE_SINGLE -> 8
            ModbusFunction.WRITE_MULTIPLE -> 8
            else -> 5
        }
    }

    fun parseReadHolding(frame: ByteArray, slaveId: Int, quantity: Int): IntArray {
        assertResponse(frame, slaveId, ModbusFunction.READ_HOLDING)
        val byteCount = frame[2].toInt() and 0xFF
        if (byteCount != quantity * 2) {
            throw ModbusFrameException("字节数不匹配：期望 ${quantity * 2}，收到 $byteCount")
        }
        return IntArray(quantity) { index ->
            ((frame[3 + index * 2].toInt() and 0xFF) shl 8) or (frame[4 + index * 2].toInt() and 0xFF)
        }
    }

    /**
     * 宽松解析：按从站实际返回的字节数解析，不校验请求数量。
     * 用于少数「无论请求多少只返回固定长度」的模块（如电阻采集模块的通信板）。
     */
    fun parseReadHoldingAny(frame: ByteArray, slaveId: Int): IntArray {
        assertResponse(frame, slaveId, ModbusFunction.READ_HOLDING)
        val byteCount = frame[2].toInt() and 0xFF
        if (byteCount % 2 != 0) throw ModbusFrameException("字节数不是偶数：$byteCount")
        val count = byteCount / 2
        return IntArray(count) { index ->
            ((frame[3 + index * 2].toInt() and 0xFF) shl 8) or (frame[4 + index * 2].toInt() and 0xFF)
        }
    }

    fun parseWriteSingle(frame: ByteArray, slaveId: Int): Pair<Int, Int> {
        assertResponse(frame, slaveId, ModbusFunction.WRITE_SINGLE)
        val address = ((frame[2].toInt() and 0xFF) shl 8) or (frame[3].toInt() and 0xFF)
        val value = ((frame[4].toInt() and 0xFF) shl 8) or (frame[5].toInt() and 0xFF)
        return address to value
    }

    private fun assertResponse(frame: ByteArray, slaveId: Int, functionCode: Int) {
        if (!Crc16.isValid(frame)) throw ModbusFrameException("CRC 校验失败：${frame.toHexString()}")
        if ((frame[0].toInt() and 0xFF) != slaveId) {
            throw ModbusFrameException("站号不匹配：期望 $slaveId，收到 ${frame[0].toInt() and 0xFF}")
        }
        val function = frame[1].toInt() and 0xFF
        if (function and 0x80 != 0) {
            throw ModbusSlaveException(frame[2].toInt() and 0xFF, slaveId, functionCode)
        }
        if (function != functionCode) {
            throw ModbusFrameException("功能码不匹配：期望 $functionCode，收到 $function")
        }
    }

    /** 日志摘要 */
    fun describe(frame: ByteArray, isRequest: Boolean): String {
        if (frame.size < 2) return "帧过短"
        val slaveId = frame[0].toInt() and 0xFF
        val function = frame[1].toInt() and 0xFF
        if (isRequest) {
            return when (function) {
                ModbusFunction.READ_HOLDING -> {
                    val address = ((frame[2].toInt() and 0xFF) shl 8) or (frame[3].toInt() and 0xFF)
                    val quantity = ((frame[4].toInt() and 0xFF) shl 8) or (frame[5].toInt() and 0xFF)
                    "读寄存器 站号=$slaveId 地址=0x${address.toString(16).uppercase().padStart(4, '0')} 数量=$quantity"
                }
                ModbusFunction.WRITE_SINGLE -> {
                    val address = ((frame[2].toInt() and 0xFF) shl 8) or (frame[3].toInt() and 0xFF)
                    val value = ((frame[4].toInt() and 0xFF) shl 8) or (frame[5].toInt() and 0xFF)
                    "写寄存器 站号=$slaveId 地址=0x${address.toString(16).uppercase().padStart(4, '0')} 值=$value"
                }
                else -> "请求 站号=$slaveId 功能码=0x${function.toString(16)}"
            }
        }
        if (function and 0x80 != 0) {
            val code = frame[2].toInt() and 0xFF
            return "异常应答 站号=$slaveId 异常码=$code（${exceptionText(code)}）"
        }
        return when (function) {
            ModbusFunction.READ_HOLDING -> "读应答 站号=$slaveId 字节数=${frame[2].toInt() and 0xFF}"
            ModbusFunction.WRITE_SINGLE -> {
                val address = ((frame[2].toInt() and 0xFF) shl 8) or (frame[3].toInt() and 0xFF)
                val value = ((frame[4].toInt() and 0xFF) shl 8) or (frame[5].toInt() and 0xFF)
                "写应答 站号=$slaveId 地址=0x${address.toString(16).uppercase().padStart(4, '0')} 值=$value"
            }
            else -> "应答 站号=$slaveId 功能码=0x${function.toString(16)}"
        }
    }
}
