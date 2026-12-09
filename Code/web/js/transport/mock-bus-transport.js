/**
 * 模拟 485 总线：一条总线上挂多台设备（按站号路由）。
 *
 * 用于「步进驱动器 + 电阻模块 + 重量变送器」共线的无硬件演练：
 *   const bus = new MockBusTransport({ devices: [cl257r, resistance, y201] });
 *   bus.deviceById(3)?.startSimulatedMotion?.(200);
 */
import { SerialTransportBase, TransportError } from './transport.js';

export class MockBusTransport extends SerialTransportBase {
  #devices = new Map();
  #open = false;
  #latencyMs;

  constructor({ devices = [], latencyMs = 5 } = {}) {
    super();
    for (const device of devices) {
      if (typeof device?.slaveId === 'number') this.#devices.set(device.slaveId, device);
    }
    this.#latencyMs = latencyMs;
  }

  get isOpen() {
    return this.#open;
  }

  get info() {
    return {
      kind: 'mock-bus',
      label: `模拟总线（${[...this.#devices.values()].map((device) => `#${device.slaveId}`).join(' ')}）`,
    };
  }

  get devices() {
    return [...this.#devices.values()];
  }

  deviceById(slaveId) {
    return this.#devices.get(slaveId) ?? null;
  }

  /** 调试用：临时移除一台设备，模拟失联 */
  removeDevice(slaveId) {
    const device = this.#devices.get(slaveId) ?? null;
    this.#devices.delete(slaveId);
    return device;
  }

  /** 调试用：把设备放回总线 */
  addDevice(device) {
    if (typeof device?.slaveId === 'number') this.#devices.set(device.slaveId, device);
  }

  async open() {
    this.#open = true;
  }

  async close() {
    this.#open = false;
    for (const device of this.#devices.values()) {
      device.stopSimulatedMotion?.();
    }
  }

  async write(bytes) {
    if (!this.#open) throw new TransportError('模拟总线未打开', 'not-open');
    if (!bytes.length) return;
    const device = this.#devices.get(bytes[0]);
    if (!device) return; // 总线上没有这个站号：静默（与真机一致）
    const response = device.handleRequest(bytes);
    if (!response) return;
    setTimeout(() => {
      if (this.#open) this.emitData(response);
    }, this.#latencyMs);
  }
}
