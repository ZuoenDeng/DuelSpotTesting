package com.duelspot.stepper.core.modbus

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

class ModbusTimeoutException(message: String) : Exception(message)

class ModbusCrcException(message: String, val frame: ByteArray) : Exception(message)

data class ModbusStats(
    val requests: Int = 0,
    val responses: Int = 0,
    val timeouts: Int = 0,
    val crcErrors: Int = 0,
    val exceptions: Int = 0,
    val retries: Int = 0,
    val discarded: Int = 0,
    val lastRttMs: Double? = null,
    val lastError: String? = null,
) {
    val successRate: Double
        get() = if (requests == 0) 0.0 else responses.toDouble() / requests
}

/** 通信事件：界面日志页订阅这个流 */
sealed interface ModbusEvent {
    data class Tx(val frame: ByteArray) : ModbusEvent
    data class Rx(val frame: ByteArray, val rttMs: Double) : ModbusEvent
    data class Retry(val attempt: Int, val reason: String?) : ModbusEvent
    data class Failure(val error: Throwable) : ModbusEvent
    data class BadFrame(val frame: ByteArray) : ModbusEvent
    data class Unsolicited(val bytes: ByteArray) : ModbusEvent
    data class Discarded(val bytes: ByteArray) : ModbusEvent
}

/**
 * Modbus RTU 主站（半双工事务模型）。
 *
 *  - Mutex 串行化事务：RS485 同一时刻只允许一个请求在途；
 *  - 每帧之后留 `interFrameGapMs` 间隔（R-X08 在其它从机通信后需约 10 ms 才能应答）；
 *  - 超时后丢弃一小段时间内的迟到字节，避免污染下一帧；
 *  - 0x06 写单寄存器的应答与请求完全相同，不能当作回显剥掉。
 */
class ModbusMaster(
    private val transport: SerialTransport,
    var timeoutMs: Long = 300,
    var retries: Int = 1,
    private val interFrameGapMs: Long = 10,
) {

    private val mutex = Mutex()
    private val inbox = Channel<ByteArray>(Channel.UNLIMITED)
    private val _events = MutableSharedFlow<ModbusEvent>(extraBufferCapacity = 256)
    val events: SharedFlow<ModbusEvent> = _events.asSharedFlow()

    @Volatile
    var stats: ModbusStats = ModbusStats()
        private set

    /** 超时后的静默窗口：丢弃迟到的应答字节 */
    @Volatile
    private var drainUntilMs: Long = 0

    fun attach() {
        transport.setDataCallback { chunk -> inbox.trySend(chunk) }
        transport.setErrorCallback { error -> _events.tryEmit(ModbusEvent.Failure(error)) }
    }

    fun resetStats() {
        stats = ModbusStats()
    }

    suspend fun readHoldingRegisters(
        slaveId: Int,
        startAddress: Int,
        quantity: Int,
        timeoutMs: Long? = null,
        retriesOverride: Int? = null,
        tolerant: Boolean = false,
    ): IntArray {
        val adu = ModbusRtu.readHoldingRequest(slaveId, startAddress, quantity)
        return transact(adu, timeoutMs, retriesOverride) { frame ->
            if (tolerant) {
                ModbusRtu.parseReadHoldingAny(frame, slaveId)
            } else {
                ModbusRtu.parseReadHolding(frame, slaveId, quantity)
            }
        }
    }

    suspend fun writeSingleRegister(
        slaveId: Int,
        address: Int,
        value: Int,
        timeoutMs: Long? = null,
        retriesOverride: Int? = null,
    ): Pair<Int, Int> {
        val adu = ModbusRtu.writeSingleRequest(slaveId, address, value)
        return transact(adu, timeoutMs, retriesOverride) { frame ->
            ModbusRtu.parseWriteSingle(frame, slaveId)
        }
    }

    /** 0x10 写多个寄存器（32 位参数必须整体写，CL257R 单写会返回异常 8） */
    suspend fun writeMultipleRegisters(
        slaveId: Int,
        startAddress: Int,
        values: IntArray,
        timeoutMs: Long? = null,
        retriesOverride: Int? = null,
    ): Pair<Int, Int> {
        val adu = ModbusRtu.writeMultipleRequest(slaveId, startAddress, values)
        return transact(adu, timeoutMs, retriesOverride) { frame ->
            ModbusRtu.parseWriteMultiple(frame, slaveId)
        }
    }

    // ---------------------------------------------------------------------
    // 内部实现
    // ---------------------------------------------------------------------

    private suspend fun <T> transact(
        adu: ByteArray,
        timeoutMs: Long?,
        retriesOverride: Int?,
        parse: (ByteArray) -> T,
    ): T {
        val timeout = timeoutMs ?: this.timeoutMs
        val maxAttempts = (retriesOverride ?: this.retries).coerceAtLeast(0) + 1
        return mutex.withLock {
            try {
                var lastError: Throwable? = null
                for (attempt in 0 until maxAttempts) {
                    if (attempt > 0) {
                        stats = stats.copy(retries = stats.retries + 1)
                        _events.tryEmit(ModbusEvent.Retry(attempt, lastError?.message))
                    }
                    stats = stats.copy(requests = stats.requests + 1)
                    _events.tryEmit(ModbusEvent.Tx(adu))
                    try {
                        val startedAt = System.nanoTime()
                        val frame = withTimeoutOrNull(timeout) { awaitFrame(adu) }
                            ?: throw ModbusTimeoutException(
                                "应答超时（${timeout} ms，站号 ${adu[0].toInt() and 0xFF}）",
                            )
                        val rttMs = (System.nanoTime() - startedAt) / 1_000_000.0
                        if (!Crc16.isValid(frame)) {
                            stats = stats.copy(crcErrors = stats.crcErrors + 1)
                            _events.tryEmit(ModbusEvent.BadFrame(frame))
                            throw ModbusCrcException("CRC 校验失败：${frame.toHexString()}", frame)
                        }
                        val parsed = parse(frame)
                        stats = stats.copy(
                            responses = stats.responses + 1,
                            lastRttMs = rttMs,
                            lastError = null,
                        )
                        _events.tryEmit(ModbusEvent.Rx(frame, rttMs))
                        return@withLock parsed
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: ModbusSlaveException) {
                        stats = stats.copy(exceptions = stats.exceptions + 1, lastError = e.message)
                        _events.tryEmit(ModbusEvent.Failure(e))
                        throw e
                    } catch (e: Exception) {
                        lastError = e
                        if (e is ModbusTimeoutException) {
                            stats = stats.copy(timeouts = stats.timeouts + 1)
                            // 迟到应答的静默窗口：先等窗口过去并丢弃窗口内残留帧，
                            // 再发下一次重试；否则重试刚发出的正常应答会被误当迟到数据丢弃
                            if (attempt < maxAttempts - 1) {
                                val until = System.currentTimeMillis() + maxOf(80L, interFrameGapMs * 4)
                                while (System.currentTimeMillis() < until) {
                                    while (inbox.tryReceive().isSuccess) {
                                        stats = stats.copy(discarded = stats.discarded + 1)
                                    }
                                    val remaining = until - System.currentTimeMillis()
                                    if (remaining > 0) delay(minOf(remaining, 10))
                                }
                                while (inbox.tryReceive().isSuccess) {
                                    stats = stats.copy(discarded = stats.discarded + 1)
                                }
                            }
                        }
                        stats = stats.copy(lastError = e.message)
                        _events.tryEmit(ModbusEvent.Failure(e))
                        if (attempt == maxAttempts - 1) throw e
                    }
                }
                throw lastError ?: IllegalStateException("事务执行失败")
            } finally {
                delay(interFrameGapMs)
            }
        }
    }

    private suspend fun awaitFrame(adu: ByteArray): ByteArray {
        // 丢弃上一事务可能残留的字节
        while (inbox.tryReceive().isSuccess) {
            // 丢弃
        }
        transport.write(adu)
        var buffer = ByteArray(0)
        while (true) {
            val chunk = inbox.receive()
            buffer += chunk
            // 0x06 的应答与请求完全相同，不能当回显剥掉
            if ((adu[1].toInt() and 0xFF) != ModbusFunction.WRITE_SINGLE) {
                buffer = stripEcho(buffer, adu)
            }
            if (buffer.isEmpty()) continue
            val total = ModbusRtu.frameLength(buffer)
            if (total == 0 || buffer.size < total) continue
            return buffer.copyOf(total)
        }
    }

    /**
     * 部分 USB-RS485 转换器会把本机发送的数据回显上来；
     * 这里按请求帧前缀把它剥掉，避免误判为应答。
     */
    private fun stripEcho(buffer: ByteArray, adu: ByteArray): ByteArray {
        if (buffer.size >= adu.size && buffer.copyOfRange(0, adu.size).contentEquals(adu)) {
            return buffer.copyOfRange(adu.size, buffer.size)
        }
        if (buffer.size < adu.size && adu.copyOfRange(0, buffer.size).contentEquals(buffer)) {
            return ByteArray(0)
        }
        return buffer
    }
}
