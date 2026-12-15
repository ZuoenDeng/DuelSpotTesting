package com.duelspot.stepper.driver.cl257r

import com.duelspot.stepper.core.modbus.ModbusCrcException
import com.duelspot.stepper.core.modbus.ModbusMaster
import com.duelspot.stepper.core.modbus.ModbusSlaveException
import com.duelspot.stepper.core.modbus.ModbusTimeoutException
import com.duelspot.stepper.core.modbus.TransportException
import kotlinx.coroutines.delay

/** 通信错误 -> 面向现场操作者的中文提示 */
object CommErrors {

    fun describe(error: Throwable): String = when (error) {
        is ModbusTimeoutException ->
            "从站无应答：请检查 A/B 接线、站号拨码、波特率与校验设置，以及驱动器是否上电"

        is ModbusCrcException ->
            "CRC 校验失败：干扰或波特率/校验不匹配，可尝试降低波特率或检查屏蔽地"

        is ModbusSlaveException -> "从站返回异常：${error.message}"

        is TransportException -> error.message ?: "串口错误"

        else -> error.message ?: error::class.simpleName ?: "未知错误"
    }
}

/**
 * 一次监控快照：3 次批量读，尽量少占总线。
 */
data class MonitorSnapshot(
    val at: Long,
    val elapsedMs: Long,
    val di: Int,
    val doBits: Int,
    val busVoltage: Double,
    val status: DriverStatus,
    val errorCode: Int,
    val errorText: String,
    val givenPosition: Int,
    val feedbackPosition: Int,
    val encoderPosition: Int,
    val positionError: Int,
    val speedCommand: Int,
    val speedCommandPulse: Int,
    val speedFeedback: Int,
    val speedFeedbackPulse: Int,
    val positionMm: Double,
)

data class DeviceInfo(
    val pulsesPerRev: Int,
    val encoderLines: Int,
    val encoderType: Int,
    val paritySetting: Int,
    val controlAlgorithm: Int,
    val ratedCurrent: Int,
    val busVoltage: Double,
    val status: DriverStatus,
)

data class ParamReadResult(
    val code: String,
    val address: Int,
    val width: ParamWidth,
    val value: Int,
    val name: String,
    val unit: String,
    val access: ParamAccess,
) {
    val addressText: String get() = Cl257rParamCatalog.formatAddress(address)
}

data class ScanHit(
    val slaveId: Int,
    val status: DriverStatus,
)

data class ScanProgress(
    val currentSlaveId: Int,
    val done: Int,
    val total: Int,
)

/**
 * CL257R-ABZ 设备驱动。
 * 只依赖 ModbusMaster，不关心底层是安卓原生串口、USB 串口还是模拟设备。
 */
class Cl257rDriver(
    private val master: ModbusMaster,
    var slaveId: Int = 1,
    var wordOrder: WordOrder = WordOrder.LOW_FIRST,
    var pulsesPerRev: Int = 1000,
    var leadMm: Double = 4.0,
) {

    suspend fun readRegisters(
        startAddress: Int,
        quantity: Int,
        timeoutMs: Long? = null,
        retries: Int? = null,
    ): IntArray = master.readHoldingRegisters(slaveId, startAddress, quantity, timeoutMs, retries)

    suspend fun readU16(address: Int, timeoutMs: Long? = null, retries: Int? = null): Int =
        readRegisters(address, 1, timeoutMs, retries)[0]

    suspend fun readI32(address: Int, timeoutMs: Long? = null, retries: Int? = null): Int {
        val values = readRegisters(address, 2, timeoutMs, retries)
        return Cl257rCodec.joinInt32(values[0], values[1], wordOrder)
    }

    /** 写单个 16 位寄存器（第二步运动控制使用） */
    suspend fun writeU16(address: Int, value: Int, timeoutMs: Long? = null, retries: Int? = null): Pair<Int, Int> =
        master.writeSingleRegister(slaveId, address, value and 0xFFFF, timeoutMs, retries)

    suspend fun writeI32(address: Int, value: Int, timeoutMs: Long? = null, retries: Int? = null) {
        val (first, second) = Cl257rCodec.splitInt32(value, wordOrder)
        // 32 位参数必须用 0x10 整体写，0x06 单写会被驱动器拒绝（异常 8）
        master.writeMultipleRegisters(slaveId, address, intArrayOf(first, second), timeoutMs, retries)
    }

    /** 最小连通性探测：读状态字 */
    suspend fun probe(): DriverStatus = readStatus()

    suspend fun readStatus(timeoutMs: Long? = null, retries: Int? = null): DriverStatus =
        Cl257rCodec.decodeStatus(readU16(Cl257rRegisters.STATUS_WORD, timeoutMs, retries))

    /** 读一次完整监控快照 */
    suspend fun readMonitor(): MonitorSnapshot {
        val startedAt = System.currentTimeMillis()

        // 0x0B04..0x0B08：DI / DO / 母线电压 / 状态字 / 错误码
        val blockA = readRegisters(Cl257rRegisters.DI_STATUS, 5)
        // 0x0B10..0x0B19：给定位置 / 反馈位置 / 编码器位置 / 位置误差（各 32 位）
        val blockB = readRegisters(Cl257rRegisters.GIVEN_POSITION, 10)
        // 0x0B20..0x0B25：速度指令 / 速度指令(pulse) / 速度反馈 / 速度反馈(pulse)
        val blockC = readRegisters(Cl257rRegisters.SPEED_COMMAND, 6)

        val given = Cl257rCodec.joinInt32(blockB[0], blockB[1], wordOrder)
        val feedback = Cl257rCodec.joinInt32(blockB[2], blockB[3], wordOrder)
        val encoder = Cl257rCodec.joinInt32(blockB[4], blockB[5], wordOrder)
        val positionError = Cl257rCodec.joinInt32(blockB[8], blockB[9], wordOrder)
        val errorCode = blockA[4]

        return MonitorSnapshot(
            at = System.currentTimeMillis(),
            elapsedMs = System.currentTimeMillis() - startedAt,
            di = blockA[0],
            doBits = blockA[1],
            busVoltage = blockA[2] / 10.0,
            status = Cl257rCodec.decodeStatus(blockA[3]),
            errorCode = errorCode,
            errorText = Cl257rCodec.errorText(errorCode),
            givenPosition = given,
            feedbackPosition = feedback,
            encoderPosition = encoder,
            positionError = positionError,
            speedCommand = blockC[0],
            speedCommandPulse = Cl257rCodec.joinInt32(blockC[1], blockC[2], wordOrder),
            speedFeedback = blockC[3],
            speedFeedbackPulse = Cl257rCodec.joinInt32(blockC[4], blockC[5], wordOrder),
            positionMm = Cl257rCodec.countsToMillimeters(feedback, pulsesPerRev, leadMm),
        )
    }

    /** 读设备关键信息（自检面板） */
    suspend fun readDeviceInfo(): DeviceInfo {
        val pulsesPerRev = readU16(Cl257rRegisters.PULSES_PER_REV)
        val encoderLines = readU16(Cl257rRegisters.ENCODER_LINES)
        val encoderType = readU16(Cl257rRegisters.ENCODER_TYPE)
        val paritySetting = readU16(Cl257rRegisters.MODBUS_PARITY)
        val controlAlgorithm = readU16(Cl257rRegisters.CONTROL_ALGORITHM)
        val ratedCurrent = readU16(Cl257rRegisters.RATED_CURRENT)
        val busVoltage = readU16(Cl257rRegisters.BUS_VOLTAGE) / 10.0
        val status = readStatus()
        return DeviceInfo(
            pulsesPerRev = pulsesPerRev,
            encoderLines = encoderLines,
            encoderType = encoderType,
            paritySetting = paritySetting,
            controlAlgorithm = controlAlgorithm,
            ratedCurrent = ratedCurrent,
            busVoltage = busVoltage,
            status = status,
        )
    }

    /** 按参数号读取：先查目录，再按地址兜底 */
    suspend fun readParam(input: String): ParamReadResult {
        val def = Cl257rParamCatalog.resolve(input)
            ?: throw IllegalArgumentException("无法识别的参数号：$input")
        val value = when (def.width) {
            ParamWidth.BIT32 -> readI32(def.address)
            ParamWidth.BIT16 -> readU16(def.address)
        }
        return ParamReadResult(
            code = def.code,
            address = def.address,
            width = def.width,
            value = value,
            name = def.name,
            unit = def.unit,
            access = def.access,
        )
    }

    // ------------------------------------------------------------------
    // 运动控制（与 Web 版一致）
    // ------------------------------------------------------------------

    suspend fun readControlWord(timeoutMs: Long? = null, retries: Int? = null): Int =
        readU16(Cl257rRegisters.CONTROL_WORD, timeoutMs, retries)

    suspend fun writeControlWord(
        value: Int,
        timeoutMs: Long? = null,
        retries: Int? = null,
    ): Pair<Int, Int> =
        writeU16(Cl257rRegisters.CONTROL_WORD, value and 0xFFFF, timeoutMs, retries)

    /** 定位参数：速度 P10-32（rpm）、加速 P10-33、减速 P10-34（ms） */
    suspend fun setPositioningParams(speed: Int? = null, accel: Int? = null, decel: Int? = null) {
        speed?.let { writeU16(Cl257rRegisters.POSITIONING_SPEED, it) }
        accel?.let { writeU16(Cl257rRegisters.ACCEL_TIME, it) }
        decel?.let { writeU16(Cl257rRegisters.DECEL_TIME, it) }
    }

    suspend fun writeTargetPosition(counts: Int) =
        writeI32(Cl257rRegisters.TARGET_POSITION, counts)

    /**
     * 触发一次定位（控制字 Bit0 上升沿，不需要清零，重新置 1 即可）。
     */
    suspend fun startMove(
        targetCounts: Int,
        absolute: Boolean = false,
        interrupt: Boolean = true,
        speed: Int? = null,
        accel: Int? = null,
        decel: Int? = null,
    ) {
        setPositioningParams(speed, accel, decel)
        writeTargetPosition(targetCounts)
        var word = 1 shl ControlBits.POSITION_START
        if (absolute) word = word or (1 shl ControlBits.ABSOLUTE_MODE)
        if (interrupt) word = word or (1 shl ControlBits.INTERRUPT)
        writeControlWord(word)
    }

    suspend fun startRelativeMove(
        targetCounts: Int,
        speed: Int? = null,
        accel: Int? = null,
        decel: Int? = null,
        interrupt: Boolean = true,
    ) = startMove(targetCounts, absolute = false, interrupt = interrupt, speed = speed, accel = accel, decel = decel)

    suspend fun startAbsoluteMove(
        targetCounts: Int,
        speed: Int? = null,
        accel: Int? = null,
        decel: Int? = null,
        interrupt: Boolean = true,
    ) = startMove(targetCounts, absolute = true, interrupt = interrupt, speed = speed, accel = accel, decel = decel)

    /**
     * 停止（控制字 Bit5）。
     * 必须同时置 Bit2「切换模式」，否则驱动器在定位运动执行期间会忽略新指令（手册 3.2.3）。
     */
    suspend fun stopMotion() = writeControlWord(
        (1 shl ControlBits.STOP) or (1 shl ControlBits.INTERRUPT),
    )

    /** 急停（控制字 Bit6），同样带 Bit2 打断位，运动中才生效 */
    suspend fun emergencyStop() = writeControlWord(
        (1 shl ControlBits.EMERGENCY_STOP) or (1 shl ControlBits.INTERRUPT),
    )

    /** 回零（控制字 Bit4） */
    suspend fun home() = writeControlWord(1 shl ControlBits.HOMING)

    /** 位置清零（P0D-04 = 1） */
    suspend fun clearPosition() = writeU16(Cl257rRegisters.POSITION_CLEAR, 1)

    /** 故障复位（P0D-03 = 1） */
    suspend fun resetFault() = writeU16(Cl257rRegisters.FAULT_RESET, 1)

    /** 等待到位：运行位=0 且到位位=1 */
    suspend fun waitInPosition(
        timeoutMs: Long = 15_000,
        pollMs: Long = 120,
        shouldStop: () -> Boolean = { false },
    ): DriverStatus {
        val startedAt = System.currentTimeMillis()
        while (System.currentTimeMillis() - startedAt < timeoutMs) {
            if (shouldStop()) throw IllegalStateException("运动等待被取消")
            val status = readStatus(timeoutMs = 300, retries = 0)
            if (status.fault) throw IllegalStateException("驱动器报故障，请检查错误码 P0B-08")
            if (!status.running && status.inPosition) return status
            delay(pollMs)
        }
        throw IllegalStateException("等待到位超时（${timeoutMs} ms）")
    }

    /** 等待回零完成：回零完成位=1 */
    suspend fun waitHomingDone(
        timeoutMs: Long = 20_000,
        pollMs: Long = 150,
        shouldStop: () -> Boolean = { false },
    ): DriverStatus {
        val startedAt = System.currentTimeMillis()
        while (System.currentTimeMillis() - startedAt < timeoutMs) {
            if (shouldStop()) throw IllegalStateException("回零等待被取消")
            val status = readStatus(timeoutMs = 300, retries = 0)
            if (status.fault) throw IllegalStateException("驱动器报故障，请检查错误码 P0B-08")
            if (status.homingDone) return status
            delay(pollMs)
        }
        throw IllegalStateException("等待回零超时（${timeoutMs} ms）")
    }

    /**
     * 扫描从站地址：站号不符的从站不应答，逐个探测即可。
     */    suspend fun scanSlaves(
        from: Int = 1,
        to: Int = 31,
        timeoutMs: Long = 60,
        onProgress: (ScanProgress) -> Unit = {},
        shouldStop: () -> Boolean = { false },
    ): List<ScanHit> {
        val hits = mutableListOf<ScanHit>()
        val total = to - from + 1
        for (id in from..to) {
            if (shouldStop()) break
            onProgress(ScanProgress(id, id - from, total))
            val previous = slaveId
            slaveId = id
            try {
                hits += ScanHit(id, readStatus(timeoutMs = timeoutMs, retries = 0))
            } catch (_: Exception) {
                // 无应答属于正常现象，继续下一站号
            } finally {
                slaveId = previous
            }
        }
        onProgress(ScanProgress(to, total, total))
        return hits
    }
}
