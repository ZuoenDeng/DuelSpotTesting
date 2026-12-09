package com.duelspot.stepper.transport.serial

import java.io.File

/**
 * 常见工业安卓设备的 RS485 串口节点。
 * 现场可以用 `adb shell ls -l /dev/ttyS*` 找到真正可用的那一个。
 */
object SerialPortFinder {

    val candidates: List<String> = listOf(
        "/dev/ttyS1", "/dev/ttyS3", "/dev/ttyS4", "/dev/ttyS2", "/dev/ttyS0",
        "/dev/ttyHSL0", "/dev/ttyHSL1", "/dev/ttyMSM0",
        "/dev/ttyACM0", "/dev/ttyUSB0",
    )

    /** 节点存在且当前进程可读写的串口 */
    fun available(): List<String> = candidates.filter { path ->
        val file = File(path)
        file.exists() && file.canRead() && file.canWrite()
    }

    /** 节点存在但没有权限的情况，给界面提示用 */
    fun existingWithoutPermission(): List<String> = candidates.filter { path ->
        val file = File(path)
        file.exists() && (!file.canRead() || !file.canWrite())
    }
}
