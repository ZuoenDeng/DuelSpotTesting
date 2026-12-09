/**
 * 模拟 Y201 数字重量变送器：用于无硬件演练与单元测试。
 */
import { SerialTransportBase, TransportError } from './transport.js';
import { withCrc, isCrcValid } from '../core/modbus/crc16.js';
import { FunctionCode } from '../core/modbus/rtu.js';
import { Y201Registers, divisionToStep } from '../driver/y201-registers.js';
import { splitInt32 } from '../driver/y201-codec.js';

export class MockY201Device {
  constructor({ slaveId = 1, divisionCode = 6 } = {}) {
    this.slaveId = slaveId;
    this.registers = new Map();
    this.setRegister(Y201Registers.DIVISION, divisionCode);
    // 传感器量程 / 最大称量 = 10000（0.01 分度 → 100.00 kg）
    this.setRegister(Y201Registers.SENSOR_RANGE, 0);
    this.setRegister(Y201Registers.SENSOR_RANGE + 1, 10000);
    this.setRegister(Y201Registers.MAX_CAPACITY, 0);
    this.setRegister(Y201Registers.MAX_CAPACITY + 1, 10000);
    this.setWeightKg(0);
  }

  setRegister(address, value) {
    this.registers.set(address, value & 0xffff);
  }

  getRegister(address) {
    return this.registers.get(address) ?? 0;
  }

  get divisionCode() {
    return this.getRegister(Y201Registers.DIVISION);
  }

  get divisionStep() {
    return divisionToStep(this.divisionCode);
  }

  /** 按 kg 设置毛重（内部换算成原始值） */
  setWeightKg(kg) {
    this.setRaw(Math.round(kg / this.divisionStep));
  }

  setRaw(raw) {
    const [high, low] = splitInt32(Math.trunc(raw));
    this.setRegister(Y201Registers.GROSS_WEIGHT, high);
    this.setRegister(Y201Registers.GROSS_WEIGHT + 1, low);
  }

  getRaw() {
    const high = this.getRegister(Y201Registers.GROSS_WEIGHT);
    const low = this.getRegister(Y201Registers.GROSS_WEIGHT + 1);
    const raw = ((high << 16) | low) >>> 0;
    return raw >= 0x80000000 ? raw - 0x100000000 : raw;
  }

  handleRequest(adu) {
    if (adu.length < 8) return null;
    if (!isCrcValid(adu)) return null;
    if (adu[0] !== this.slaveId) return null;
    const functionCode = adu[1];
    if (functionCode === FunctionCode.READ_HOLDING) {
      const start = (adu[2] << 8) | adu[3];
      const quantity = (adu[4] << 8) | adu[5];
      if (quantity < 1 || quantity > 125) return this.#exception(functionCode, 3);
      const data = [];
      for (let i = 0; i < quantity; i++) {
        const value = this.getRegister(start + i);
        data.push((value >> 8) & 0xff, value & 0xff);
      }
      return withCrc(new Uint8Array([this.slaveId, functionCode, data.length, ...data]));
    }
    if (functionCode === FunctionCode.WRITE_SINGLE) {
      const address = (adu[2] << 8) | adu[3];
      const value = (adu[4] << 8) | adu[5];
      this.setRegister(address, value);
      return adu.slice();
    }
    return this.#exception(functionCode, 1);
  }

  #exception(functionCode, code) {
    return withCrc(new Uint8Array([this.slaveId, (functionCode | 0x80) & 0xff, code]));
  }
}

export class MockY201Transport extends SerialTransportBase {
  #open = false;
  #latencyMs;

  constructor({ device = new MockY201Device(), latencyMs = 6 } = {}) {
    super();
    this.device = device;
    this.#latencyMs = latencyMs;
  }

  get isOpen() {
    return this.#open;
  }

  get info() {
    return { kind: 'mock-y201', label: '模拟重量变送器（虚拟 Y201）' };
  }

  async open() {
    this.#open = true;
  }

  async close() {
    this.#open = false;
  }

  async write(bytes) {
    if (!this.#open) throw new TransportError('模拟串口未打开', 'not-open');
    const response = this.device.handleRequest(bytes);
    if (!response) return;
    setTimeout(() => {
      if (this.#open) this.emitData(response);
    }, this.#latencyMs);
  }
}
