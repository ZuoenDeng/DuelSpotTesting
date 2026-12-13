/**
 * Modbus RTU 主站（半双工事务模型）。
 *
 * 职责：
 *  1) 串行化事务（RS485 同一时刻只能有一个请求在途）；
 *  2) 负责超时、重试、CRC 校验、从站异常解析；
 *  3) 处理部分 USB-RS485 转换器的本地回显；
 *  4) 统计通信质量，向 UI 广播事件。
 *
 * 事件：tx / rx / error / retry / unsolicited / bad-frame
 */
import { isCrcValid } from './crc16.js';
import {
  FunctionCode,
  ModbusException,
  frameLength,
  buildReadHoldingRequest,
  buildWriteSingleRequest,
  buildWriteMultipleRequest,
  parseWriteMultipleResponse,
  parseReadHoldingResponse,
  parseReadHoldingAny,
  parseWriteSingleResponse,
} from './rtu.js';
import { EventBus } from '../log/event-bus.js';
import { concatBytes, equalBytes, nowMs, sleep, toHex } from '../utils.js';

export class ModbusTimeoutError extends Error {
  constructor(message) {
    super(message);
    this.name = 'ModbusTimeoutError';
  }
}

export class ModbusCrcError extends Error {
  constructor(message, frame) {
    super(message);
    this.name = 'ModbusCrcError';
    this.frame = frame;
  }
}

export class ModbusMaster {
  #transport;
  #bus = new EventBus();
  #timeoutMs;
  #retries;
  #interFrameGapMs;
  #drainUntil = 0;
  #queueTail = Promise.resolve();
  #pending = null;
  #unsubscribers = [];
  #stats = {
    requests: 0,
    responses: 0,
    timeouts: 0,
    crcErrors: 0,
    exceptions: 0,
    retries: 0,
    unsolicited: 0,
    discarded: 0,
    lastRttMs: null,
    lastError: null,
  };

  constructor(transport, { timeoutMs = 300, retries = 1, interFrameGapMs = 10 } = {}) {
    this.#transport = transport;
    this.#timeoutMs = timeoutMs;
    this.#retries = retries;
    this.#interFrameGapMs = interFrameGapMs;
  }

  get bus() {
    return this.#bus;
  }

  get stats() {
    return { ...this.#stats };
  }

  get timeoutMs() {
    return this.#timeoutMs;
  }

  set timeoutMs(value) {
    this.#timeoutMs = Math.max(20, Number(value) || 300);
  }

  get retries() {
    return this.#retries;
  }

  set retries(value) {
    this.#retries = Math.max(0, Number(value) | 0);
  }

  /** 订阅传输层数据；连接建立后调用一次 */
  attach() {
    this.detach();
    this.#unsubscribers.push(this.#transport.onData((chunk) => this.#handleData(chunk)));
    this.#unsubscribers.push(this.#transport.onError((err) => this.#handleTransportError(err)));
  }

  detach() {
    for (const off of this.#unsubscribers) off();
    this.#unsubscribers = [];
    this.#pending = null;
  }

  resetStats() {
    this.#stats = {
      requests: 0, responses: 0, timeouts: 0, crcErrors: 0, exceptions: 0,
      retries: 0, unsolicited: 0, discarded: 0, lastRttMs: null, lastError: null,
    };
  }

  /**
   * 读保持寄存器，返回 Uint16Array。
   * options.tolerant = true 时按从站实际返回长度解析（用于只回固定长度的模块）。
   */
  readHoldingRegisters(slaveId, startAddress, quantity, options = {}) {
    const adu = buildReadHoldingRequest({ slaveId, startAddress, quantity });
    return this.#transact(adu, {
      slaveId,
      timeoutMs: options.timeoutMs ?? this.#timeoutMs,
      retries: options.retries ?? this.#retries,
      parse: (frame) => (options.tolerant
        ? parseReadHoldingAny(frame, { slaveId }).values
        : parseReadHoldingResponse(frame, { slaveId, quantity })),
    });
  }

  /** 写单个寄存器 */
  writeSingleRegister(slaveId, address, value, options = {}) {
    const adu = buildWriteSingleRequest({ slaveId, address, value });
    return this.#transact(adu, {
      slaveId,
      timeoutMs: options.timeoutMs ?? this.#timeoutMs,
      retries: options.retries ?? this.#retries,
      parse: (frame) => parseWriteSingleResponse(frame, { slaveId }),
    });
  }

  /** 0x10 写多个寄存器（32 位参数必须整体写，CL257R 单写会返回异常 8） */
  writeMultipleRegisters(slaveId, startAddress, values, options = {}) {
    const adu = buildWriteMultipleRequest({ slaveId, startAddress, values });
    return this.#transact(adu, {
      slaveId,
      timeoutMs: options.timeoutMs ?? this.#timeoutMs,
      retries: options.retries ?? this.#retries,
      parse: (frame) => parseWriteMultipleResponse(frame, { slaveId }),
    });
  }

  /** 探测：能读到寄存器即视为在线 */
  async probe(slaveId, address = 0x0b07, options = {}) {
    const values = await this.readHoldingRegisters(slaveId, address, 1, options);
    return { online: true, value: values[0] };
  }

  // ---------------------------------------------------------------------------
  // 内部实现
  // ---------------------------------------------------------------------------

  #enqueue(task) {
    const run = this.#queueTail.then(task, task);
    // 队列尾部吞掉异常，保证后续事务不被阻断
    this.#queueTail = run.then(() => undefined, () => undefined);
    return run;
  }

  #transact(adu, { slaveId, timeoutMs, retries, parse }) {
    return this.#enqueue(async () => {
      // 上一事务超时后，先等静默窗口结束再发下一帧，
      // 否则新请求的应答会被当成“迟到帧”丢弃（实测踩过）。
      const waitDrain = this.#drainUntil - nowMs();
      if (waitDrain > 0) await sleep(waitDrain);
      let lastError = null;
      try {
        for (let attempt = 0; attempt <= retries; attempt++) {
          if (attempt > 0) {
            this.#stats.retries += 1;
            this.#bus.emit('retry', { attempt, adu, reason: lastError?.message });
          }
          try {
            const { frame, rttMs } = await this.#exchange(adu, timeoutMs);
            let parsed;
            try {
              parsed = parse(frame);
            } catch (err) {
              if (err instanceof ModbusException) throw err;
              throw new ModbusCrcError(err.message, frame);
            }
            this.#stats.responses += 1;
            this.#stats.lastRttMs = rttMs;
            this.#bus.emit('rx', { adu: frame, rttMs, slaveId });
            return parsed;
          } catch (err) {
            lastError = err;
            this.#stats.lastError = err.message;
            if (err instanceof ModbusException) {
              this.#stats.exceptions += 1;
              this.#bus.emit('error', { error: err, adu, fatal: true });
              throw err;
            }
            if (err instanceof ModbusTimeoutError) this.#stats.timeouts += 1;
            else if (err instanceof ModbusCrcError) this.#stats.crcErrors += 1;
            this.#bus.emit('error', { error: err, adu, fatal: attempt >= retries });
            if (attempt >= retries) throw err;
          }
        }
        throw lastError ?? new Error('事务执行失败');
      } finally {
        // 帧间隔：留给 485 从机换向与处理的时间。
        // 实测 R-X08 电阻模块在其它从机通信后需要 ~10 ms，否则首帧会丢。
        await sleep(this.#interFrameGapMs);
      }
    });
  }

  #exchange(adu, timeoutMs) {
    return new Promise((resolve, reject) => {
      const ctx = {
        adu,
        buffer: new Uint8Array(0),
        startedAt: nowMs(),
        timer: 0,
        settled: false,
        resolve,
        reject,
      };
      this.#pending = ctx;
      ctx.timer = setTimeout(() => {
        this.#settle(ctx, new ModbusTimeoutError(`应答超时（${timeoutMs} ms，站号 ${adu[0]}）`));
      }, timeoutMs);
      this.#stats.requests += 1;
      this.#bus.emit('tx', { adu });
      this.#transport.write(adu).catch((err) => this.#settle(ctx, err));
    });
  }

  #settle(ctx, error, result) {
    if (ctx.settled) return;
    ctx.settled = true;
    clearTimeout(ctx.timer);
    if (this.#pending === ctx) this.#pending = null;
    if (error) {
      // 超时后很可能有迟到的应答帧：丢弃一小段时间内的输入，避免污染下一帧
      if (error instanceof ModbusTimeoutError) {
        this.#drainUntil = nowMs() + Math.max(80, this.#interFrameGapMs * 4);
      }
      ctx.reject(error);
    } else {
      ctx.resolve(result);
    }
  }

  #handleData(chunk) {
    // 超时后的静默窗口：丢掉迟到的字节
    if (nowMs() < this.#drainUntil) {
      this.#stats.discarded += 1;
      this.#bus.emit('discarded', { bytes: chunk });
      return;
    }
    if (!this.#pending) {
      this.#stats.unsolicited += 1;
      this.#bus.emit('unsolicited', { bytes: chunk });
      return;
    }
    const ctx = this.#pending;
    ctx.buffer = concatBytes(ctx.buffer, chunk);

    // 去掉转换器本地回显（整帧）。
    // 注意：0x06 写单寄存器的应答与请求完全相同，不能当回显剥掉。
    if (ctx.buffer.length >= ctx.adu.length && equalBytes(ctx.buffer.subarray(0, ctx.adu.length), ctx.adu)) {
      if (ctx.adu[1] !== FunctionCode.WRITE_SINGLE) {
        ctx.buffer = ctx.buffer.subarray(ctx.adu.length);
      }
    } else if (ctx.adu.length > ctx.buffer.length && equalBytes(ctx.adu.subarray(0, ctx.buffer.length), ctx.buffer)) {
      // 收到的字节还可能是回显的前半段，继续等
      if (ctx.adu[1] !== FunctionCode.WRITE_SINGLE) return;
    }
    if (ctx.buffer.length === 0) return;

    const total = frameLength(ctx.buffer);
    if (total === 0 || ctx.buffer.length < total) return;

    const frame = ctx.buffer.subarray(0, total);
    ctx.buffer = ctx.buffer.subarray(total);
    if (!isCrcValid(frame)) {
      this.#bus.emit('bad-frame', { bytes: frame });
      this.#settle(ctx, new ModbusCrcError(`CRC 校验失败：${toHex(frame)}`, frame));
      return;
    }
    this.#settle(ctx, null, { frame, rttMs: nowMs() - ctx.startedAt });
  }

  #handleTransportError(err) {
    if (this.#pending) this.#settle(this.#pending, err);
    this.#bus.emit('error', { error: err, fatal: true });
  }
}
