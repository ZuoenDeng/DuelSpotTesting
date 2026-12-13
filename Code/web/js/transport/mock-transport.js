/**
 * 模拟传输层：内置“虚拟 CL257R”，支持读监控、写控制字、定位/回零/停止的时序模拟。
 * 用途：无硬件时验证 UI、测试流程与运动逻辑，也用于 Node 单元测试。
 */
import { SerialTransportBase, TransportError } from './transport.js';
import { withCrc, isCrcValid } from '../core/modbus/crc16.js';
import { FunctionCode } from '../core/modbus/rtu.js';
import { encodeControlWord } from '../driver/cl257r-codec.js';

/** 虚拟 CL257R 驱动器：寄存器默认值取自手册“出厂设定”列 */
export class MockCl257rDevice {
  constructor({ slaveId = 1 } = {}) {
    this.slaveId = slaveId;
    this.registers = new Map();
    this.motion = { speedCountsPerSec: 0, timer: null, direction: 1 };
    this.#moveTimer = null;
    this.#seedDefaults();
  }

  #moveTimer = null;

  #seedDefaults() {
    const set = (address, value) => this.registers.set(address, value & 0xffff);
    // P00 组
    set(0x0003, 7000);
    set(0x0011, 48);
    set(0x0013, 4000);
    set(0x0017, 0);
    // P02 组
    set(0x0200, 3);
    set(0x0202, 0);
    set(0x0222, 0);
    // P05 组
    set(0x0501, 1000);
    set(0x050f, 0);
    set(0x0519, 20);
    set(0x051d, 4000);
    // P0B 监控组
    set(0x0b04, 0x0001);
    set(0x0b05, 0x0000);
    set(0x0b06, 480);
    set(0x0b07, 0x0011); // 到位 + 使能
    set(0x0b08, 0);
    this.setCounts(0);
    // P0D 组
    set(0x0d00, 0);
    set(0x0d02, 0);
    set(0x0d03, 0);
    set(0x0d04, 0);
    // P10 组
    set(0x1011, 0x0000);
    set(0x1012, 0x8000);
    set(0x1013, 0xffff);
    set(0x1014, 0x7fff);
    set(0x1030, 0xc350); // 目标位置 50000（低字在前）
    set(0x1031, 0x0000);
    set(0x1032, 60);
    set(0x1033, 100);
    set(0x1034, 100);
    set(0x1035, 120);
    set(0x1036, 100);
    set(0x1037, 100);
    set(0x1038, 17);
    set(0x1039, 120);
    set(0x103a, 60);
    set(0x103b, 100);
  }

  getRegister(address) {
    return this.registers.get(address) ?? 0;
  }

  setRegister(address, value) {
    this.registers.set(address, value & 0xffff);
  }

  /** 同时更新给定/反馈/编码器位置，位置误差清零 */
  setCounts(counts) {
    const value = Math.trunc(counts);
    const low = value & 0xffff;
    const high = (value >> 16) & 0xffff;
    this.setRegister(0x0b10, low);
    this.setRegister(0x0b11, high);
    this.setRegister(0x0b12, low);
    this.setRegister(0x0b13, high);
    this.setRegister(0x0b14, low);
    this.setRegister(0x0b15, high);
    this.setRegister(0x0b18, 0);
    this.setRegister(0x0b19, 0);
  }

  getCounts() {
    const raw = (this.getRegister(0x0b12) | (this.getRegister(0x0b13) << 16)) >>> 0;
    return raw > 0x7fffffff ? raw - 0x100000000 : raw;
  }

  setSpeed(rpm) {
    const value = Math.trunc(rpm);
    this.setRegister(0x0b20, value < 0 ? 0 : value);
    this.setRegister(0x0b23, value < 0 ? 0 : value);
  }

  /** 状态字位操作 */
  #setStatusBits({ running, inPosition, homingDone }) {
    let word = this.getRegister(0x0b07);
    if (running === true) word |= 0x0004;
    if (running === false) word &= ~0x0004;
    if (inPosition === true) word |= 0x0001;
    if (inPosition === false) word &= ~0x0001;
    if (homingDone === true) word |= 0x0002;
    if (homingDone === false) word &= ~0x0002;
    this.setRegister(0x0b07, word & 0xffff);
  }

  /** 驱动器的“定位”指令：按速度模拟一段运动，到点置“到位” */
  #startPositioning() {
    const targetRaw = (this.getRegister(0x1030) | (this.getRegister(0x1031) << 16)) >>> 0;
    const target = targetRaw > 0x7fffffff ? targetRaw - 0x100000000 : targetRaw;
    const controlWord = this.getRegister(0x0d00);
    const absolute = (controlWord & 0x0002) !== 0;
    const interrupt = (controlWord & 0x0004) !== 0;

    if (this.#moveTimer && !interrupt) return; // 手册：有运动时忽略新指令
    this.#stopMoveTimer();

    const from = this.getCounts();
    const to = absolute ? target : from + target;
    const distance = Math.abs(to - from);
    const rpm = Math.max(1, this.getRegister(0x1032));
    const countsPerSec = (rpm * Math.max(1, this.getRegister(0x0501))) / 60;
    const durationMs = Math.max(60, Math.min(30000, (distance / countsPerSec) * 1000));

    this.#setStatusBits({ running: true, inPosition: false, homingDone: false });
    const startedAt = Date.now();
    this.#moveTimer = setInterval(() => {
      const ratio = Math.min(1, (Date.now() - startedAt) / durationMs);
      this.setCounts(Math.round(from + (to - from) * ratio));
      this.setSpeed(rpm);
      if (ratio >= 1) {
        this.#stopMoveTimer();
        this.setCounts(to);
        this.setSpeed(0);
        this.#setStatusBits({ running: false, inPosition: true });
      }
    }, 40);
  }

  /** 回零：模拟向 0 收一次，完成后置“回零完成 + 到位” */
  #startHoming() {
    this.#stopMoveTimer();
    const from = this.getCounts();
    const durationMs = 600;
    this.#setStatusBits({ running: true, inPosition: false, homingDone: false });
    const startedAt = Date.now();
    this.#moveTimer = setInterval(() => {
      const ratio = Math.min(1, (Date.now() - startedAt) / durationMs);
      this.setCounts(Math.round(from * (1 - ratio)));
      if (ratio >= 1) {
        this.#stopMoveTimer();
        this.setCounts(0);
        this.setSpeed(0);
        this.#setStatusBits({ running: false, inPosition: true, homingDone: true });
      }
    }, 40);
  }

  #stopMoveTimer() {
    if (this.#moveTimer) clearInterval(this.#moveTimer);
    this.#moveTimer = null;
  }

  /** 处理控制字（P0D-00）写入 */
  #handleControlWord(value) {
    if (value & (1 << 6)) {
      // 急停
      this.#stopMoveTimer();
      this.setSpeed(0);
      this.#setStatusBits({ running: false, inPosition: false });
      return;
    }
    if (value & (1 << 5)) {
      // 停止
      this.#stopMoveTimer();
      this.setSpeed(0);
      this.#setStatusBits({ running: false, inPosition: true });
      return;
    }
    if (value & (1 << 4)) {
      this.#startHoming();
      return;
    }
    if (value & (1 << 0)) {
      this.#startPositioning();
    }
  }

  /** 演示用：慢速往复（不影响定位指令） */
  startSimulatedMotion(speedCountsPerSec = 500) {
    this.stopSimulatedMotion();
    const bits = this.getRegister(0x0b07);
    this.setRegister(0x0b07, bits | 0x0004);
    this.motion.timer = setInterval(() => {
      let counts = this.getCounts() + this.motion.direction * Math.round(speedCountsPerSec / 10);
      if (counts > 20000 || counts < -20000) this.motion.direction *= -1;
      this.setCounts(counts);
      this.setSpeed((this.motion.direction * speedCountsPerSec) / 10);
    }, 100);
  }

  stopSimulatedMotion() {
    if (this.motion.timer) clearInterval(this.motion.timer);
    this.motion.timer = null;
    this.#stopMoveTimer();
    const bits = this.getRegister(0x0b07);
    this.setRegister(0x0b07, bits & ~0x0004 & 0xffff);
  }

  /** 处理一帧请求，返回应答帧或 null（不应答） */
  handleRequest(adu) {
    if (adu.length < 8) return null;
    if (!isCrcValid(adu)) return null;
    if (adu[0] !== this.slaveId) return null;
    const fn = adu[1];
    if (fn === FunctionCode.READ_HOLDING) {
      const start = (adu[2] << 8) | adu[3];
      const quantity = (adu[4] << 8) | adu[5];
      if (quantity < 1 || quantity > 125) return this.#exception(fn, 3);
      if (start > 0x12ff) return this.#exception(fn, 2);
      const body = [];
      for (let i = 0; i < quantity; i++) {
        const value = this.getRegister(start + i);
        body.push((value >> 8) & 0xff, value & 0xff);
      }
      return withCrc(new Uint8Array([this.slaveId, fn, body.length, ...body]));
    }
    if (fn === FunctionCode.WRITE_SINGLE) {
      const address = (adu[2] << 8) | adu[3];
      const value = (adu[4] << 8) | adu[5];
      if (address > 0x12ff) return this.#exception(fn, 2);
      this.setRegister(address, value);
      if (address === 0x0d00) this.#handleControlWord(value);
      if (address === 0x0d04 && value === 1) {
        this.setCounts(0);
        this.#setStatusBits({ inPosition: true });
      }
      return adu.slice();
    }
    if (fn === FunctionCode.WRITE_MULTIPLE) {
      const start = (adu[2] << 8) | adu[3];
      const quantity = (adu[4] << 8) | adu[5];
      if (start > 0x12ff) return this.#exception(fn, 2);
      if (quantity < 1 || adu.length < 7 + quantity * 2) return this.#exception(fn, 3);
      for (let i = 0; i < quantity; i++) {
        this.setRegister(start + i, (adu[7 + i * 2] << 8) | adu[8 + i * 2]);
      }
      return withCrc(new Uint8Array([this.slaveId, fn, adu[2], adu[3], adu[4], adu[5]]));
    }
    return this.#exception(fn, 1);
  }

  #exception(fn, code) {
    return withCrc(new Uint8Array([this.slaveId, (fn | 0x80) & 0xff, code]));
  }
}

export class MockTransport extends SerialTransportBase {
  #open = false;
  #config = null;
  #latencyMs;
  #failure;

  constructor({
    device = new MockCl257rDevice(),
    latencyMs = 8,
    failure = { timeoutRate: 0, crcRate: 0 },
  } = {}) {
    super();
    this.device = device;
    this.#latencyMs = latencyMs;
    this.#failure = failure;
  }

  get isOpen() {
    return this.#open;
  }

  get info() {
    return { kind: 'mock', label: '模拟设备（虚拟 CL257R）' };
  }

  setFailure({ timeoutRate = 0, crcRate = 0 } = {}) {
    this.#failure = { timeoutRate, crcRate };
  }

  async open(config) {
    this.#config = config;
    this.#open = true;
  }

  async close() {
    this.#open = false;
    this.device.stopSimulatedMotion();
  }

  async write(bytes) {
    if (!this.#open) throw new TransportError('模拟串口未打开', 'not-open');
    const timeoutRate = this.#failure?.timeoutRate ?? 0;
    const crcRate = this.#failure?.crcRate ?? 0;
    const roll = Math.random();
    if (roll < timeoutRate) return;
    const forceCrcError = roll < timeoutRate + crcRate;
    const response = this.device.handleRequest(bytes);
    if (!response) return;
    const payload = forceCrcError ? corruptCrc(response) : response;
    setTimeout(() => {
      if (this.#open) this.emitData(payload);
    }, this.#latencyMs);
  }
}

function corruptCrc(frame) {
  const copy = frame.slice();
  copy[copy.length - 1] ^= 0xff;
  return copy;
}
