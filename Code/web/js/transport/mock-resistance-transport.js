/**
 * 模拟电阻采集模块（R-X08）：用于无硬件演练与单元测试。
 *
 * mode:
 *   'full'      —— 按请求长度返回（标准 8 通道，32 字节）
 *   'firstOnly' —— 只返回通道 0 的两个寄存器（真实通信板当前的表现）
 */
import { SerialTransportBase, TransportError } from './transport.js';
import { withCrc, isCrcValid } from '../core/modbus/crc16.js';
import { FunctionCode } from '../core/modbus/rtu.js';
import { ResistanceRegisters } from '../driver/resistance-registers.js';

export class MockResistanceDevice {
  constructor({ slaveId = 2, mode = 'full' } = {}) {
    this.slaveId = slaveId;
    this.mode = mode;
    this.rawValues = new Array(ResistanceRegisters.CHANNEL_COUNT).fill(0);
  }

  /** 按欧姆设置某通道 */
  setChannel(index, ohms) {
    this.rawValues[index] = Math.round(ohms / 0.1) >>> 0;
  }

  /** 直接设置原始值 */
  setRaw(index, raw) {
    this.rawValues[index] = raw >>> 0;
  }

  getRaw(index) {
    return this.rawValues[index];
  }

  /** 通道 k 的高字 / 低字 */
  channelWords(index) {
    const raw = this.rawValues[index] >>> 0;
    return [(raw >>> 16) & 0xffff, raw & 0xffff];
  }

  handleRequest(adu) {
    if (adu.length < 8) return null;
    if (!isCrcValid(adu)) return null;
    if (adu[0] !== this.slaveId) return null;
    const functionCode = adu[1];
    if (functionCode !== FunctionCode.READ_HOLDING) {
      return withCrc(new Uint8Array([this.slaveId, functionCode | 0x80, 1]));
    }
    const start = (adu[2] << 8) | adu[3];
    const quantity = (adu[4] << 8) | adu[5];
    if (start !== ResistanceRegisters.START_ADDRESS) {
      return withCrc(new Uint8Array([this.slaveId, functionCode | 0x80, 2]));
    }
    const allowed = Math.min(quantity, ResistanceRegisters.TOTAL_REGISTERS);
    const channelCount = this.mode === 'firstOnly' ? 1 : Math.floor(allowed / 2);
    const data = [];
    for (let i = 0; i < channelCount; i++) {
      const [high, low] = this.channelWords(i);
      data.push((high >> 8) & 0xff, high & 0xff, (low >> 8) & 0xff, low & 0xff);
    }
    return withCrc(new Uint8Array([this.slaveId, functionCode, data.length, ...data]));
  }
}

export class MockResistanceTransport extends SerialTransportBase {
  #open = false;
  #device;
  #latencyMs;

  constructor({ device = new MockResistanceDevice(), latencyMs = 6 } = {}) {
    super();
    this.#device = device;
    this.#latencyMs = latencyMs;
  }

  get device() {
    return this.#device;
  }

  get isOpen() {
    return this.#open;
  }

  get info() {
    return { kind: 'mock-resistance', label: '模拟电阻模块（虚拟 R-X08）' };
  }

  async open() {
    this.#open = true;
  }

  async close() {
    this.#open = false;
  }

  async write(bytes) {
    if (!this.#open) throw new TransportError('模拟串口未打开', 'not-open');
    const response = this.#device.handleRequest(bytes);
    if (!response) return;
    setTimeout(() => {
      if (this.#open) this.emitData(response);
    }, this.#latencyMs);
  }
}
