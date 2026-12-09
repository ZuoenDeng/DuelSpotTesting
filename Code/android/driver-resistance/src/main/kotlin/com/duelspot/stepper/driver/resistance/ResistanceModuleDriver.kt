package com.duelspot.stepper.driver.resistance

import com.duelspot.stepper.core.modbus.ModbusMaster
import com.duelspot.stepper.core.modbus.ModbusRtu

/** 型号通道数：0 自动识别，1 单路型号，8 八路型号 */
object ResistanceModels {
    const val AUTO = 0
    const val SINGLE_CHANNEL = 1
    const val EIGHT_CHANNEL = 8
}

/**
 * 一次读取的全部通道结果。
 *
 * @param expectedChannels 型号应有多少通道（自动识别时等于实际返回的通道数）
 */
data class ResistanceSnapshot(
    val at: Long,
    val elapsedMs: Long,
    val channels: List<ResistanceChannel>,
    val registerCount: Int,
    val expectedChannels: Int,
) {
    val channelCount: Int get() = channels.size

    /** 实际通道数是否与型号一致；自动识别时恒为 true */
    val complete: Boolean get() = channelCount == expectedChannels

    val summary: String get() = ResistanceCodec.describe(channels)
}

/**
 * 电阻采集模块设备层（R-X08 系列）。
 *
 * 该系列有两种型号，协议完全相同、只是通道数不同：
 *  - 单路型号：只返回 2 个寄存器（4 字节）——本工装现场使用
 *  - 8 路型号：返回 16 个寄存器（32 字节）
 *
 * [modelChannels] 决定一次请求多少寄存器，以及「通道数是否完整」的判定依据。
 */
class ResistanceModuleDriver(
    private val master: ModbusMaster,
    var slaveId: Int = 2,
    var wordOrder: ChannelWordOrder = ChannelWordOrder.HIGH_FIRST,
    modelChannels: Int = ResistanceModels.AUTO,
) {

    var modelChannels: Int = normalizeModel(modelChannels)
        set(value) {
            field = normalizeModel(value)
        }

    /** 该型号一次要读多少个寄存器 */
    val requestQuantity: Int
        get() = if (modelChannels == ResistanceModels.SINGLE_CHANNEL) {
            2
        } else {
            ResistanceRegisters.TOTAL_REGISTERS
        }

    /** 读一次全部通道 */
    suspend fun readChannels(timeoutMs: Long? = null, retries: Int? = null): ResistanceSnapshot {
        val startedAt = System.currentTimeMillis()
        val words = master.readHoldingRegisters(
            slaveId = slaveId,
            startAddress = ResistanceRegisters.START_ADDRESS,
            quantity = requestQuantity,
            timeoutMs = timeoutMs,
            retriesOverride = retries,
            tolerant = true,
        )
        val channels = ResistanceCodec.decodeFromWords(words, wordOrder)
        val expected = if (modelChannels == ResistanceModels.AUTO) channels.size else modelChannels
        return ResistanceSnapshot(
            at = System.currentTimeMillis(),
            elapsedMs = System.currentTimeMillis() - startedAt,
            channels = channels,
            registerCount = words.size,
            expectedChannels = expected,
        )
    }

    /** 只取某个通道（底层仍是一次整块读） */
    suspend fun readChannel(index: Int): ResistanceChannel? = readChannels().channels.getOrNull(index)

    /** 连通性探测：能读到数据即在线 */
    suspend fun probe(): Boolean = runCatching { readChannels() }.isSuccess

    /** 生成「读全部通道」的请求帧，便于日志对照 */
    fun buildReadRequest(): ByteArray =
        ModbusRtu.readHoldingRequest(slaveId, ResistanceRegisters.START_ADDRESS, requestQuantity)

    private fun normalizeModel(value: Int): Int = when (value) {
        ResistanceModels.SINGLE_CHANNEL -> ResistanceModels.SINGLE_CHANNEL
        ResistanceModels.EIGHT_CHANNEL -> ResistanceModels.EIGHT_CHANNEL
        else -> ResistanceModels.AUTO
    }
}
