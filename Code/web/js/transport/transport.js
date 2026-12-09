/**
 * 传输层契约（与 Android 侧 SerialTransport 接口一一对应）。
 *
 * 上层（ModbusMaster）只依赖本文件定义的接口，因此：
 *   - Web 端可用 Web Serial；
 *   - 安卓端可用 /dev/ttyS* 原生串口；
 *   - 调试时可用 MockTransport 模拟一台 CL257R。
 */
export class TransportError extends Error {
  constructor(message, code = 'transport-error') {
    super(message);
    this.name = 'TransportError';
    this.code = code;
  }
}

export class SerialTransportBase {
  #dataListeners = new Set();
  #errorListeners = new Set();

  get isOpen() {
    return false;
  }

  get info() {
    return { kind: 'unknown', label: '未选择设备' };
  }

  /* eslint-disable no-unused-vars */
  async open(serialConfig) {
    throw new TransportError('open() 未实现');
  }

  async close() {
    // 默认无需处理
  }

  async write(bytes) {
    throw new TransportError('write() 未实现');
  }
  /* eslint-enable no-unused-vars */

  /** 订阅接收到的字节（Uint8Array），返回取消订阅函数 */
  onData(listener) {
    this.#dataListeners.add(listener);
    return () => this.#dataListeners.delete(listener);
  }

  /** 订阅传输层错误（掉线、读写失败），返回取消订阅函数 */
  onError(listener) {
    this.#errorListeners.add(listener);
    return () => this.#errorListeners.delete(listener);
  }

  emitData(bytes) {
    for (const listener of this.#dataListeners) listener(bytes);
  }

  emitError(error) {
    for (const listener of this.#errorListeners) listener(error);
  }
}

/** 手册 1.3 节：波特率由 SW6/SW7 拨码决定 */
export const BAUD_RATE_OPTIONS = [115200, 38400, 19200, 9600];

export const PARITY_OPTIONS = [
  { value: 'none', label: '无校验（P02-22=0/1）' },
  { value: 'even', label: '偶校验（P02-22=2）' },
  { value: 'odd', label: '奇校验（P02-22=3）' },
];

export const STOP_BITS_OPTIONS = [1, 2];

/** 串口参数默认值：本工装现场为 站号 3、9600、无校验 1 停止位（P02-22=0） */
export const SERIAL_DEFAULTS = {
  baudRate: 9600,
  dataBits: 8,
  parity: 'none',
  stopBits: 1,
  slaveId: 3,
  timeoutMs: 300,
  retries: 1,
};

/** "115200 8N1" 这类简短描述 */
export function describeSerialConfig(config) {
  const parityChar = { none: 'N', even: 'E', odd: 'O' }[config.parity] ?? 'N';
  return `${config.baudRate} 8${parityChar}${config.stopBits}`;
}

/** 仅比较影响物理层的参数 */
export function serialSignature(config) {
  return `${config.baudRate}/${config.parity}/${config.stopBits}`;
}
