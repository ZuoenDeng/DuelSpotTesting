package com.duelspot.stepper.transport.serial

import java.io.FileDescriptor

/**
 * 简单的串口收发句柄（给“串口收发测试”页面用）。
 * 直接走 NativeSerialPort，不经过 Modbus 层。
 */
class SerialToolPort {

    private var descriptor: FileDescriptor? = null
    private var path: String = ""

    val isOpen: Boolean get() = descriptor != null

    /** @return null 表示成功，否则为错误信息 */
    fun open(
        path: String,
        baudRate: Int,
        dataBits: Int = 8,
        parity: Int = 0,
        stopBits: Int = 1,
        rs485Mode: Int = 0,
    ): String? {
        close()
        return try {
            val fd = NativeSerialPort.open(path, baudRate, dataBits, parity, stopBits, rs485Mode)
                ?: return "打开失败：$path（权限或节点不可用）"
            descriptor = fd
            this.path = path
            null
        } catch (error: Throwable) {
            "打开异常：${error.message ?: error.javaClass.simpleName}"
        }
    }

    fun write(bytes: ByteArray): Int {
        val fd = descriptor ?: return -1
        return runCatching { NativeSerialPort.write(fd, bytes, bytes.size) }.getOrDefault(-1)
    }

    /** @return 读到字节数；0 = 超时；-1 = 出错 */
    fun read(buffer: ByteArray, timeoutMs: Int): Int {
        val fd = descriptor ?: return -1
        return runCatching { NativeSerialPort.read(fd, buffer, timeoutMs) }.getOrDefault(-1)
    }

    fun rs485Flags(): Int {
        val fd = descriptor ?: return -1
        return runCatching { NativeSerialPort.queryRs485(fd) }.getOrDefault(-1)
    }

    fun close() {
        descriptor?.let { fd -> runCatching { NativeSerialPort.close(fd) } }
        descriptor = null
        path = ""
    }

    fun describe(): String = if (isOpen) "$path 已打开" else "未打开"
}
