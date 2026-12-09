/**
 * Y201 数据解析（纯函数）。
 *
 * 32 位有符号、默认高字在前：
 *   FF FF FF BA → 0xFFFFFFBA = -70
 * 实际重量 = 原始值 × 分度（kg，默认单位 Hg）
 */
import { divisionToStep, divisionToText, formatWeight } from './y201-registers.js';

/** 高字在前（HH-LL）/ 低字在前（LL-HH） */
export const Y201WordOrder = {
  HIGH_FIRST: 'highFirst',
  LOW_FIRST: 'lowFirst',
};

export function joinInt32(first, second, wordOrder = Y201WordOrder.HIGH_FIRST) {
  const high = wordOrder === Y201WordOrder.HIGH_FIRST ? first : second;
  const low = wordOrder === Y201WordOrder.HIGH_FIRST ? second : first;
  const raw = (((high & 0xffff) << 16) | (low & 0xffff)) >>> 0;
  return raw >= 0x80000000 ? raw - 0x100000000 : raw;
}

export function splitInt32(value, wordOrder = Y201WordOrder.HIGH_FIRST) {
  const raw = value < 0 ? value >>> 0 : value;
  const high = (raw >>> 16) & 0xffff;
  const low = raw & 0xffff;
  return wordOrder === Y201WordOrder.HIGH_FIRST ? [high, low] : [low, high];
}

/**
 * 由毛重寄存器（2 个）与分度编码得到重量。
 * @returns {{ raw:number, kg:number, step:number, divisionCode:number, text:string }}
 */
export function decodeWeight(words, divisionCode, { wordOrder = Y201WordOrder.HIGH_FIRST } = {}) {
  const raw = joinInt32(words[0], words[1], wordOrder);
  const step = divisionToStep(divisionCode);
  const kg = raw * step;
  return {
    raw,
    kg,
    step,
    divisionCode,
    divisionText: divisionToText(divisionCode),
    text: formatWeight(kg, step),
  };
}

/** 只解析原始 32 位值（读数用于调试） */
export function decodeRaw32(words, options = {}) {
  return joinInt32(words[0], words[1], options.wordOrder ?? Y201WordOrder.HIGH_FIRST);
}
