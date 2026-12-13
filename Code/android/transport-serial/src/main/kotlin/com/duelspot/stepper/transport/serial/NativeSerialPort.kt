package com.duelspot.stepper.transport.serial

import java.io.FileDescriptor

/**
 * JNI 声明，对应 src/main/cpp/serial_port.c。
 */
internal object NativeSerialPort {

    init {
        System.loadLibrary("serial_port")
    }

    /**
     * @param parity 0 无校验 / 1 偶校验 / 2 奇校验
     * @return 打开失败返回 null
     */
    external fun open(
        path: String,
        baudRate: Int,
        dataBits: Int,
        parity: Int,
        stopBits: Int,
        rs485Mode: Int,
    ): FileDescriptor?

    /** @return 当前 RS485 flags；-1 = 内核不支持 */
    external fun queryRs485(fileDescriptor: FileDescriptor): Int

    /** 手动控制 RTS（方向脚）：0 成功，-1 失败 */
    external fun setRts(fileDescriptor: FileDescriptor, on: Int): Int

    /** @return 读到字节数；0 = 超时；-1 = 错误 */
    external fun read(fileDescriptor: FileDescriptor, buffer: ByteArray, timeoutMs: Int): Int

    /** @return 写入字节数；<0 = 错误 */
    external fun write(fileDescriptor: FileDescriptor, buffer: ByteArray, length: Int): Int

    external fun close(fileDescriptor: FileDescriptor)
}
