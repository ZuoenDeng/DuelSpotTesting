/**
 * 电阻采集模块数据解析（纯函数）。
 *
 * 每个通道 4 字节：高字在前，原始值 ÷ 10 = Ω。
 */
import {
  ResistanceRegisters,
  OHM_PER_LSB,
  ChannelWordOrder,
} from './resistance-registers.js';

/**
 * 从「寄存器字数组」解析通道。
 * @param {Uint16Array|number[]} words 从站返回的寄存器值（每个通道 2 个字）
 * @returns {Array<{index:number, raw:number, ohms:number, address:number}>}
 */
export function decodeChannelsFromWords(words, { wordOrder = ChannelWordOrder.HIGH_FIRST, maxChannels = ResistanceRegisters.CHANNEL_COUNT } = {}) {
  if (words.length % ResistanceRegisters.REGISTERS_PER_CHANNEL !== 0) {
    throw new Error(`寄存器数量必须是 ${ResistanceRegisters.REGISTERS_PER_CHANNEL} 的整数倍，实际 ${words.length}`);
  }
  const count = Math.min(words.length / ResistanceRegisters.REGISTERS_PER_CHANNEL, maxChannels);
  const channels = [];
  for (let i = 0; i < count; i++) {
    const first = words[i * 2] & 0xffff;
    const second = words[i * 2 + 1] & 0xffff;
    const raw = wordOrder === ChannelWordOrder.HIGH_FIRST
      ? first * 0x10000 + second
      : second * 0x10000 + first;
    channels.push({
      index: i,
      raw,
      ohms: raw * OHM_PER_LSB,
      address: ResistanceRegisters.START_ADDRESS + i * 2,
    });
  }
  return channels;
}

/**
 * 从原始字节（应答帧 data 段）解析通道。
 * @param {Uint8Array} bytes 每通道 4 字节
 */
export function decodeChannelsFromBytes(bytes, options = {}) {
  if (bytes.length % 4 !== 0) throw new Error(`数据长度必须是 4 的整数倍，实际 ${bytes.length}`);
  const words = [];
  for (let i = 0; i < bytes.length; i += 2) words.push((bytes[i] << 8) | bytes[i + 1]);
  return decodeChannelsFromWords(words, options);
}

/** 毫欧/欧显示：<10 Ω 保留两位，其余一位 */
export function formatOhms(ohms) {
  if (!Number.isFinite(ohms)) return '—';
  return ohms < 10 ? `${ohms.toFixed(2)} Ω` : `${ohms.toFixed(1)} Ω`;
}

/** "CH0=8217.6 Ω  CH1=0.5 Ω" */
export function describeChannels(channels) {
  return channels.map((item) => `CH${item.index}=${formatOhms(item.ohms)}`).join('  ');
}
