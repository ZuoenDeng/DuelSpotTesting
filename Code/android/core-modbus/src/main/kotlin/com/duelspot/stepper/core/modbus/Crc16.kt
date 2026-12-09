package com.duelspot.stepper.core.modbus

/**
 * Modbus RTU CRC16（多项式 0xA001，初值 0xFFFF，低字节在前）。
 * 参考向量：01 03 00 00 00 0A -> CRC 0xCDC5，帧尾 C5 CD。
 */
object Crc16 {

    fun modbus(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): Int {
        var crc = 0xFFFF
        for (i in offset until offset + length) {
            crc = crc xor (bytes[i].toInt() and 0xFF)
            repeat(8) {
                crc = if (crc and 0x0001 != 0) (crc ushr 1) xor 0xA001 else crc ushr 1
            }
        }
        return crc and 0xFFFF
    }

    /** 为 PDU 追加 CRC，返回完整 ADU */
    fun append(pdu: ByteArray): ByteArray {
        val crc = modbus(pdu)
        return pdu + byteArrayOf((crc and 0xFF).toByte(), ((crc shr 8) and 0xFF).toByte())
    }

    fun isValid(frame: ByteArray): Boolean {
        if (frame.size < 4) return false
        val crc = modbus(frame, 0, frame.size - 2)
        return frame[frame.size - 2] == (crc and 0xFF).toByte() &&
            frame[frame.size - 1] == ((crc shr 8) and 0xFF).toByte()
    }
}

/** 调试日志用的十六进制字符串，如 "01 03 00 0B" */
fun ByteArray.toHexString(separator: String = " ", upperCase: Boolean = true): String =
    joinToString(separator) { byte ->
        val text = (byte.toInt() and 0xFF).toString(16).padStart(2, '0')
        if (upperCase) text.uppercase() else text
    }
