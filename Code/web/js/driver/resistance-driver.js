/**
 * 电阻采集模块设备层（R-X08 系列）。
 *
 * 该系列有两种型号：
 *   - 单路型号：只返回 2 个寄存器（4 字节）——本工装现场使用
 *   - 8 路型号：返回 16 个寄存器（32 字节）
 * 两者协议完全相同（03 读 0x06A4，高字在前，原始值 ÷ 10 = Ω），只是通道数不同。
 *
 * 驱动通过 modelChannels 配置型号：
 *   1  → 单路：请求 2 个寄存器
 *   8  → 8 路：请求 16 个寄存器
 *   0  → 自动：请求 16 个寄存器，按实际返回长度识别通道数（默认）
 *
 * 只依赖 ModbusMaster，不关心底层是 Web Serial、安卓原生串口还是模拟设备。
 */
import { ResistanceRegisters, ChannelWordOrder, channelAddress } from './resistance-registers.js';
import { decodeChannelsFromWords, describeChannels, formatOhms } from './resistance-codec.js';
import { describeCommError } from '../core/comm-errors.js';
import { buildReadHoldingRequest, describeFrame } from '../core/modbus/rtu.js';

export const ResistanceModels = {
  /** 自动识别（按从站实际返回长度） */
  AUTO: 0,
  /** 单路型号：2 个寄存器 / 4 字节 */
  SINGLE_CHANNEL: 1,
  /** 8 路型号：16 个寄存器 / 32 字节 */
  EIGHT_CHANNEL: 8,
};

export class ResistanceModuleDriver {
  #master;
  #slaveId;
  #wordOrder;
  #modelChannels;

  constructor({ master, slaveId = 2, wordOrder = ChannelWordOrder.HIGH_FIRST, modelChannels = ResistanceModels.AUTO }) {
    this.#master = master;
    this.#slaveId = slaveId;
    this.#wordOrder = wordOrder;
    this.#modelChannels = normalizeModel(modelChannels);
  }

  get master() {
    return this.#master;
  }

  get slaveId() {
    return this.#slaveId;
  }

  set slaveId(value) {
    this.#slaveId = Math.max(0, Math.min(247, Number(value) | 0));
  }

  get wordOrder() {
    return this.#wordOrder;
  }

  /** 0 自动 / 1 单路 / 8 八路 */
  get modelChannels() {
    return this.#modelChannels;
  }

  set modelChannels(value) {
    this.#modelChannels = normalizeModel(value);
  }

  /** 该型号一次要读多少个寄存器 */
  get requestQuantity() {
    return this.#modelChannels === ResistanceModels.SINGLE_CHANNEL ? 2 : ResistanceRegisters.TOTAL_REGISTERS;
  }

  /** 该型号应有几个通道；自动时为 0（未知） */
  get expectedChannelCount() {
    return this.#modelChannels;
  }

  /** 读一次全部通道 */
  async readChannels(options = {}) {
    const startedAt = Date.now();
    const words = await this.#master.readHoldingRegisters(
      this.#slaveId,
      ResistanceRegisters.START_ADDRESS,
      this.requestQuantity,
      { tolerant: true, ...options },
    );
    const channels = decodeChannelsFromWords(words, {
      wordOrder: this.#wordOrder,
      maxChannels: ResistanceRegisters.CHANNEL_COUNT,
    });
    const expectedChannels = this.#modelChannels || channels.length;
    return {
      at: Date.now(),
      elapsedMs: Date.now() - startedAt,
      channels,
      registerCount: words.length,
      channelCount: channels.length,
      expectedChannels,
      /** 实际通道数是否与型号一致；自动识别时恒为 true */
      complete: channels.length === expectedChannels,
      summary: describeChannels(channels),
    };
  }

  /** 只取某个通道（底层仍是一次整块读） */
  async readChannel(index, options = {}) {
    const snapshot = await this.readChannels(options);
    return snapshot.channels[index] ?? null;
  }

  /** 连通性探测：能读到数据即在线 */
  async probe(options = {}) {
    const snapshot = await this.readChannels(options);
    return {
      online: true,
      channelCount: snapshot.channelCount,
      expectedChannels: snapshot.expectedChannels,
      complete: snapshot.complete,
    };
  }

  /** 生成「读全部通道」的请求帧，便于日志对照 */
  buildReadRequest() {
    const adu = buildReadHoldingRequest({
      slaveId: this.#slaveId,
      startAddress: ResistanceRegisters.START_ADDRESS,
      quantity: this.requestQuantity,
    });
    return {
      adu,
      text: describeFrame(adu, { direction: 'tx' }),
      channel0Address: channelAddress(0),
      quantity: this.requestQuantity,
    };
  }
}

function normalizeModel(value) {
  const number = Number(value);
  if (number === ResistanceModels.SINGLE_CHANNEL) return ResistanceModels.SINGLE_CHANNEL;
  if (number === ResistanceModels.EIGHT_CHANNEL) return ResistanceModels.EIGHT_CHANNEL;
  return ResistanceModels.AUTO;
}

export { describeCommError, formatOhms };
