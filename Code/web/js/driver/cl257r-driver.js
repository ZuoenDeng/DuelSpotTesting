/**
 * CL257R-ABZ 设备驱动（设备层）。
 *
 * 只依赖 ModbusMaster 的读写接口，不关心底层是 Web Serial、安卓原生串口还是模拟设备。
 * 第一步（RS485 连接）用到：probe / readStatus / readMonitor / readDeviceInfo / scanSlaves。
 * 运动控制相关写入接口先保留，等第二步 UI 接入后再开放。
 */
import {
  R,
  WORD_ORDER,
  PARAM_CATALOG,
  findParam,
  parseParamCode,
  formatParamAddress,
} from './cl257r-registers.js';
import {
  decodeStatusWord,
  joinInt32,
  splitInt32,
  countsToMillimeters,
  describeErrorCode,
  encodeControlWord,
} from './cl257r-codec.js';

export class Cl257rDriver {
  #master;
  #slaveId;
  #wordOrder;
  #pulsesPerRev;
  #leadMm;

  constructor({ master, slaveId = 1, wordOrder = WORD_ORDER.LOW_FIRST, pulsesPerRev = 1000, leadMm = 4 }) {
    this.#master = master;
    this.#slaveId = slaveId;
    this.#wordOrder = wordOrder;
    this.#pulsesPerRev = pulsesPerRev;
    this.#leadMm = leadMm;
  }

  get master() {
    return this.#master;
  }

  get slaveId() {
    return this.#slaveId;
  }

  set slaveId(value) {
    this.#slaveId = Math.max(0, Math.min(31, Number(value) | 0));
  }

  get pulsesPerRev() {
    return this.#pulsesPerRev;
  }

  set pulsesPerRev(value) {
    this.#pulsesPerRev = Math.max(1, Number(value) || 1000);
  }

  get leadMm() {
    return this.#leadMm;
  }

  set leadMm(value) {
    this.#leadMm = Number(value) > 0 ? Number(value) : 4;
  }

  get wordOrder() {
    return this.#wordOrder;
  }

  /** 16 位寄存器批量读 */
  readRegisters(startAddress, quantity, options = {}) {
    return this.#master.readHoldingRegisters(this.#slaveId, startAddress, quantity, options);
  }

  async readU16(address, options = {}) {
    const values = await this.readRegisters(address, 1, options);
    return values[0];
  }

  async readU32(address, options = {}) {
    const values = await this.readRegisters(address, 2, options);
    return joinInt32(values[0], values[1], this.#wordOrder);
  }

  /** 写单个 16 位寄存器（第二步运动控制用；第一步 UI 不开放） */
  writeU16(address, value, options = {}) {
    return this.#master.writeSingleRegister(this.#slaveId, address, value & 0xffff, options);
  }

  async writeU32(address, value, options = {}) {
    const [first, second] = splitInt32(value, this.#wordOrder);
    // 手册实测：CL257R 的 32 位参数（如目标位置 P10-30）必须用 0x10 整体写，
    // 用 0x06 单写会返回异常 8（驱动器拒绝）。
    return this.#master.writeMultipleRegisters(this.#slaveId, address, [first, second], options);
  }

  /** 最小连通性探测：读状态字 */
  async probe(options = {}) {
    const statusWord = await this.readU16(R.statusWord, options);
    return { statusWord, status: decodeStatusWord(statusWord) };
  }

  /** 状态字 */
  async readStatus(options = {}) {
    const raw = await this.readU16(R.statusWord, options);
    return decodeStatusWord(raw);
  }

  /** 读一次完整监控快照：3 次批量读，尽量减少总线占用 */
  async readMonitor(options = {}) {
    const startedAt = Date.now();
    // 0x0B04..0x0B08：DI / DO / 母线电压 / 状态字 / 错误码
    const blockA = await this.readRegisters(R.diStatus, 5, options);
    // 0x0B10..0x0B19：给定位置 / 反馈位置 / 编码器位置 / 位置误差（各 32 位）
    const blockB = await this.readRegisters(R.givenPosition, 10, options);
    // 0x0B20..0x0B25：速度指令 / 速度指令(pulse) / 速度反馈 / 速度反馈(pulse)
    const blockC = await this.readRegisters(R.speedCommand, 6, options);

    const order = this.#wordOrder;
    const givenPosition = joinInt32(blockB[0], blockB[1], order);
    const feedbackPosition = joinInt32(blockB[2], blockB[3], order);
    const encoderPosition = joinInt32(blockB[4], blockB[5], order);
    const positionError = joinInt32(blockB[8], blockB[9], order);
    const statusRaw = blockA[3];

    return {
      at: Date.now(),
      elapsedMs: Date.now() - startedAt,
      di: blockA[0],
      do: blockA[1],
      busVoltage: blockA[2] / 10, // 0.1V -> V
      statusWord: statusRaw,
      status: decodeStatusWord(statusRaw),
      errorCode: blockA[4],
      errorText: describeErrorCode(blockA[4]),
      givenPosition,
      feedbackPosition,
      encoderPosition,
      positionError,
      speedCommand: blockC[0],
      speedCommandPulse: joinInt32(blockC[1], blockC[2], order),
      speedFeedback: blockC[3],
      speedFeedbackPulse: joinInt32(blockC[4], blockC[5], order),
      positionMm: countsToMillimeters(feedbackPosition, {
        pulsesPerRev: this.#pulsesPerRev,
        leadMm: this.#leadMm,
      }),
    };
  }

  /* ------------------------------ 运动控制 ------------------------------- */

  /** 读控制字 P0D-00 */
  readControlWord(options = {}) {
    return this.readU16(R.controlWord, options);
  }

  /** 写控制字 P0D-00 */
  writeControlWord(value, options = {}) {
    return this.writeU16(R.controlWord, value & 0xffff, options);
  }

  /** 设置定位参数：速度 P10-32（rpm）、加速 P10-33、减速 P10-34（ms） */
  async setPositioningParams({ speed, accel, decel } = {}, options = {}) {
    if (speed != null) await this.writeU16(R.positioningSpeed, speed, options);
    if (accel != null) await this.writeU16(R.accelTime, accel, options);
    if (decel != null) await this.writeU16(R.decelTime, decel, options);
  }

  /** 写定位目标位置（32 位，指令单位） */
  writeTargetPosition(counts, options = {}) {
    return this.writeU32(R.targetPosition, counts, options);
  }

  /**
   * 触发一次定位。
   * 手册：控制字 Bit0 上升沿触发，且不需要清零，重新置 1 即可。
   * @param {{targetCounts:number, absolute?:boolean, interrupt?:boolean, speed?:number, accel?:number, decel?:number}} params
   */
  async startMove({ targetCounts, absolute = false, interrupt = true, speed, accel, decel }, options = {}) {
    await this.setPositioningParams({ speed, accel, decel }, options);
    await this.writeTargetPosition(targetCounts, options);
    const word = encodeControlWord({ positionStart: true, absolute, interrupt });
    await this.writeControlWord(word, options);
    return { targetCounts, absolute, controlWord: word };
  }

  /** 相对定位（mm 由调用方换算成指令单位） */
  startRelativeMove(targetCounts, params = {}, options = {}) {
    return this.startMove({ targetCounts, absolute: false, ...params }, options);
  }

  /** 绝对定位 */
  startAbsoluteMove(targetCounts, params = {}, options = {}) {
    return this.startMove({ targetCounts, absolute: true, ...params }, options);
  }

  /** 停止（控制字 Bit5，必须带 Bit2 打断位，运动中才生效） */
  stop(options = {}) {
    return this.writeControlWord(encodeControlWord({ stop: true, interrupt: true }), options);
  }

  /** 急停（控制字 Bit6，同样带打断位） */
  emergencyStop(options = {}) {
    return this.writeControlWord(encodeControlWord({ emergencyStop: true, interrupt: true }), options);
  }

  /** 回零（控制字 Bit4 上升沿） */
  home(options = {}) {
    return this.writeControlWord(encodeControlWord({ homing: true }), options);
  }

  /** 位置清零（P0D-04 = 1） */
  clearPosition(options = {}) {
    return this.writeU16(R.positionClear, 1, options);
  }

  /** 故障复位（P0D-03 = 1） */
  resetFault(options = {}) {
    return this.writeU16(R.faultReset, 1, options);
  }

  /**
   * 等待「到位」：状态字 Bit2（电机运行）=0 且 Bit0（到位）=1。
   * @param {{timeoutMs?:number, pollMs?:number, shouldStop?:() => boolean}} opts
   */
  async waitInPosition({ timeoutMs = 15000, pollMs = 120, shouldStop } = {}) {
    const startedAt = Date.now();
    let status = null;
    while (Date.now() - startedAt < timeoutMs) {
      if (shouldStop?.()) throw new Error('运动等待被取消');
      status = await this.readStatus({ timeoutMs: 300, retries: 0 });
      if (status.fault) throw new Error('驱动器报故障，请检查错误码 P0B-08');
      if (!status.running && status.inPosition) return status;
      await new Promise((resolve) => setTimeout(resolve, pollMs));
    }
    throw new Error(`等待到位超时（${timeoutMs} ms）`);
  }

  /** 等待回零完成：状态字 Bit1 = 1 */
  async waitHomingDone({ timeoutMs = 20000, pollMs = 150, shouldStop } = {}) {
    const startedAt = Date.now();
    let status = null;
    while (Date.now() - startedAt < timeoutMs) {
      if (shouldStop?.()) throw new Error('回零等待被取消');
      status = await this.readStatus({ timeoutMs: 300, retries: 0 });
      if (status.fault) throw new Error('驱动器报故障，请检查错误码 P0B-08');
      if (status.homingDone) return status;
      await new Promise((resolve) => setTimeout(resolve, pollMs));
    }
    throw new Error(`等待回零超时（${timeoutMs} ms）`);
  }

  /** 读设备关键信息，用于“自检”面板 */
  async readDeviceInfo(options = {}) {    const info = {};
    info.pulsesPerRev = await this.readU16(R.pulsesPerRev, options);
    info.encoderLines = await this.readU16(R.encoderLines, options);
    info.encoderType = await this.readU16(R.encoderType, options);
    info.paritySetting = await this.readU16(R.modbusParity, options);
    info.controlAlgorithm = await this.readU16(R.controlAlgorithm, options);
    info.ratedCurrent = await this.readU16(R.ratedCurrent, options);
    info.busVoltage = (await this.readU16(R.busVoltage, options)) / 10;
    const statusRaw = await this.readU16(R.statusWord, options);
    info.statusWord = statusRaw;
    info.status = decodeStatusWord(statusRaw);
    return info;
  }

  /** 按参数号或地址读取，返回 {code, addr, value, width} */
  async readParam(input, options = {}) {
    const known = findParam(input);
    const code = known?.code ?? null;
    const parsed = parseParamCode(input);
    if (!known && !parsed) throw new Error(`无法识别的参数号：${input}`);
    const addr = known?.addr ?? parsed.addr;
    const width = known?.width ?? 16;
    const value = width === 32 ? await this.readU32(addr, options) : await this.readU16(addr, options);
    return {
      code: code ?? formatParamAddress(addr),
      addr,
      addrText: formatParamAddress(addr),
      width,
      value,
      name: known?.name ?? '',
      unit: known?.unit ?? '',
      access: known?.access ?? 'RW',
    };
  }

  /**
   * 扫描从站地址。RS485 上站号不符的从站不会应答，因此逐个探测即可。
   * @param {object} params from/to、单次超时、进度回调、停止判断函数
   * @returns {Promise<Array<{slaveId:number, statusWord:number}>>}
   */
  async scanSlaves({ from = 1, to = 31, timeoutMs = 60, retries = 0, onProgress, shouldStop } = {}) {
    const hits = [];
    const total = to - from + 1;
    for (let slaveId = from; slaveId <= to; slaveId++) {
      if (shouldStop?.()) break;
      onProgress?.({ current: slaveId, done: slaveId - from, total });
      const previous = this.#slaveId;
      this.#slaveId = slaveId;
      try {
        const statusWord = await this.readU16(R.statusWord, { timeoutMs, retries });
        hits.push({ slaveId, statusWord, status: decodeStatusWord(statusWord) });
      } catch {
        // 无应答：正常现象，继续下一个站号
      } finally {
        this.#slaveId = previous;
      }
    }
    onProgress?.({ current: to, done: total, total, finished: true });
    return hits;
  }
}

/** 把通信异常翻译成面向现场操作者的中文提示（与电阻模块共用实现） */
export { describeCommError } from '../core/comm-errors.js';
