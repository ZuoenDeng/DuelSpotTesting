package com.duelspot.stepper.core.modbus

import java.io.IOException

enum class SerialParity(val label: String) {
    NONE("无校验"),
    EVEN("偶校验"),
    ODD("奇校验"),
}

/**
 * 串口参数。nodePath 只在 Android 自带 RS485 口的场景下使用，例如 /dev/ttyS1。
 */
data class SerialConfig(
    val baudRate: Int = 115200,
    val dataBits: Int = 8,
    val parity: SerialParity = SerialParity.NONE,
    val stopBits: Int = 1,
    val nodePath: String = "",
) {
    /** "115200 8N1" */
    val displayText: String
        get() {
            val parityChar = when (parity) {
                SerialParity.NONE -> "N"
                SerialParity.EVEN -> "E"
                SerialParity.ODD -> "O"
            }
            return "$baudRate $dataBits$parityChar$stopBits"
        }
}

data class TransportInfo(
    val kind: String,
    val label: String,
)

class TransportException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * 传输层契约：只负责收发字节。
 * Android 实现见 transport-serial 模块的 TtySerialTransport；测试实现见 MockCl257rTransport。
 */
interface SerialTransport {
    val isOpen: Boolean
    val info: TransportInfo

    fun setDataCallback(callback: (ByteArray) -> Unit)

    fun setErrorCallback(callback: (Throwable) -> Unit)

    suspend fun open(config: SerialConfig)

    suspend fun close()

    suspend fun write(bytes: ByteArray)
}

/** 手册 1.3 节：波特率由 SW6/SW7 拨码决定 */
val SupportedBaudRates = listOf(115200, 38400, 19200, 9600)

val SupportedStopBits = listOf(1, 2)
