/**
 * Web Serial 传输层实现（Chrome / Edge，需 https 或 localhost）。
 * 打开、读循环、写都封装在这里，上层不接触浏览器 API。
 */
import { SerialTransportBase, TransportError } from './transport.js';
import { sleep } from '../core/utils.js';

const USB_CHIP_NAMES = [
  { vendorId: 0x0403, name: 'FTDI' },
  { vendorId: 0x1a86, name: '沁恒 CH34x' },
  { vendorId: 0x10c4, name: 'Silicon Labs CP210x' },
  { vendorId: 0x067b, name: 'Prolific PL2303' },
  { vendorId: 0x2341, name: 'Arduino' },
];

export class WebSerialTransport extends SerialTransportBase {
  #port;
  #label;
  #open = false;
  #reader = null;
  #readLoop = null;
  #disconnectHandler = null;

  static isSupported() {
    return typeof navigator !== 'undefined' && 'serial' in navigator;
  }

  /** 弹窗让用户选择串口（必须由点击事件触发） */
  static async requestPort() {
    if (!WebSerialTransport.isSupported()) {
      throw new TransportError('当前浏览器不支持 Web Serial，请使用 Chrome/Edge 并通过 http://localhost 访问', 'unsupported');
    }
    return navigator.serial.requestPort();
  }

  /** 已授权的串口（浏览器会记住） */
  static async getGrantedPorts() {
    if (!WebSerialTransport.isSupported()) return [];
    return navigator.serial.getPorts();
  }

  static describePort(port) {
    const info = typeof port.getInfo === 'function' ? port.getInfo() : {};
    const chip = USB_CHIP_NAMES.find((item) => item.vendorId === info.usbVendorId);
    const vid = info.usbVendorId?.toString(16).toUpperCase().padStart(4, '0');
    const pid = info.usbProductId?.toString(16).toUpperCase().padStart(4, '0');
    const label = chip ? `${chip.name} USB 串口` : 'USB 串口';
    return {
      kind: 'web-serial',
      label: vid ? `${label}（VID:${vid} PID:${pid}）` : label,
      usbVendorId: info.usbVendorId ?? null,
      usbProductId: info.usbProductId ?? null,
    };
  }

  constructor(port, label = '') {
    super();
    this.#port = port;
    this.#label = label || WebSerialTransport.describePort(port).label;
  }

  get isOpen() {
    return this.#open;
  }

  get info() {
    return { ...WebSerialTransport.describePort(this.#port), label: this.#label };
  }

  async open(config) {
    if (this.#open) throw new TransportError('串口已经打开');
    try {
      await this.#port.open({
        baudRate: config.baudRate,
        dataBits: config.dataBits ?? 8,
        parity: config.parity ?? 'none',
        stopBits: config.stopBits ?? 1,
        bufferSize: 4096,
        flowControl: 'none',
      });
    } catch (err) {
      throw new TransportError(`打开串口失败：${err.message ?? err}`, 'open-failed');
    }
    this.#open = true;
    this.#disconnectHandler = () => {
      if (!this.#open) return;
      this.#open = false;
      this.emitError(new TransportError('串口设备已拔出', 'disconnected'));
    };
    this.#port.addEventListener?.('disconnect', this.#disconnectHandler);
    this.#startReadLoop();
  }

  async close() {
    if (!this.#open) return;
    this.#open = false;
    if (this.#disconnectHandler) {
      this.#port.removeEventListener?.('disconnect', this.#disconnectHandler);
      this.#disconnectHandler = null;
    }
    try {
      await this.#reader?.cancel();
    } catch {
      // 读循环已结束，忽略
    }
    try {
      await this.#readLoop;
    } catch {
      // 读循环异常已在内部上报
    }
    try {
      await this.#port.close();
    } catch {
      // 设备已拔出时会抛错，忽略
    }
  }

  async write(bytes) {
    if (!this.#open || !this.#port.writable) throw new TransportError('串口未打开', 'not-open');
    const writer = this.#port.writable.getWriter();
    try {
      await writer.write(bytes);
    } catch (err) {
      throw new TransportError(`串口写入失败：${err.message ?? err}`, 'write-failed');
    } finally {
      try {
        writer.releaseLock();
      } catch {
        // ignore
      }
    }
  }

  #startReadLoop() {
    this.#readLoop = (async () => {
      while (this.#open) {
        const readable = this.#port.readable;
        if (!readable) break;
        this.#reader = readable.getReader();
        try {
          for (;;) {
            const { value, done } = await this.#reader.read();
            if (done) break;
            if (value && value.length) this.emitData(value);
          }
        } catch (err) {
          if (this.#open) this.emitError(new TransportError(`串口读取失败：${err?.message ?? err}`, 'read-failed'));
          break;
        } finally {
          try {
            this.#reader.releaseLock();
          } catch {
            // ignore
          }
          this.#reader = null;
        }
        if (this.#open) await sleep(30);
        else break;
      }
    })();
  }
}
