/**
 * 电阻采集模块（R-X08，8 通道）寄存器定义。
 *
 * 手册要点：
 *  - 从机地址：默认 01H（本工装现场为 02H）
 *  - 功能码：03H 读保持寄存器（【4 区】寄存器）
 *  - 起始地址：06A4H
 *  - 读取长度：0010H = 16 个字（32 字节）
 *  - 通道映射：通道 0 → 06A4(高)/06A5(低)，通道 1 → 06A6/06A7，……，
 *              通道 7 → 06B2/06B3
 *  - 数值：高字在前，原始值 ÷ 10 = 电阻值（Ω）
 *      例：00 01 41 00 → 0x00014100 = 82176 → 8217.6 Ω
 */
export const ResistanceRegisters = {
  START_ADDRESS: 0x06a4,
  CHANNEL_COUNT: 8,
  REGISTERS_PER_CHANNEL: 2,
  TOTAL_REGISTERS: 16,
};

/** 原始值到 Ω 的换算系数：原始值 × 0.1 = Ω */
export const OHM_PER_LSB = 0.1;

/** 32 位值的高低字顺序；本模块为高字在前 */
export const ChannelWordOrder = {
  HIGH_FIRST: 'highFirst',
  LOW_FIRST: 'lowFirst',
};

/** 通道 index 的起始寄存器地址（高字） */
export function channelAddress(index) {
  return ResistanceRegisters.START_ADDRESS + index * ResistanceRegisters.REGISTERS_PER_CHANNEL;
}

/** 支持 "CH3" / "3" / 3 三种写法 */
export function parseChannelIndex(input) {
  if (typeof input === 'number') return input;
  const text = String(input).trim().toUpperCase();
  const match = /^(?:CH)?(\d)$/.exec(text);
  if (!match) return null;
  const index = Number(match[1]);
  return index < ResistanceRegisters.CHANNEL_COUNT ? index : null;
}

export function formatChannelAddress(index) {
  return `0x${channelAddress(index).toString(16).toUpperCase().padStart(4, '0')}`;
}
