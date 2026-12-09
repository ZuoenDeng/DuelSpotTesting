/**
 * 通用字节/时间工具。
 * 说明：本文件不依赖浏览器 API，Node 下可直接单测。
 */

/** 字节数组 -> 十六进制字符串，默认空格分隔，如 "01 03 00 0B" */
export function toHex(bytes, sep = ' ') {
  let out = '';
  for (let i = 0; i < bytes.length; i++) {
    if (i > 0) out += sep;
    out += bytes[i].toString(16).padStart(2, '0').toUpperCase();
  }
  return out;
}

/** 十六进制字符串 -> Uint8Array，允许空格/逗号/0x 前缀 */
export function fromHex(text) {
  const clean = String(text).replace(/0x/gi, '').replace(/[,;\s]/g, '');
  if (clean.length % 2 !== 0) throw new Error('十六进制字符个数必须为偶数');
  if (!/^[0-9a-fA-F]*$/.test(clean)) throw new Error('包含非十六进制字符');
  const out = new Uint8Array(clean.length / 2);
  for (let i = 0; i < out.length; i++) out[i] = parseInt(clean.substr(i * 2, 2), 16);
  return out;
}

/** 拼接多个字节数组 */
export function concatBytes(...chunks) {
  let total = 0;
  for (const c of chunks) total += c.length;
  const out = new Uint8Array(total);
  let offset = 0;
  for (const c of chunks) {
    out.set(c, offset);
    offset += c.length;
  }
  return out;
}

/** 按字节比较 */
export function equalBytes(a, b) {
  if (a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false;
  return true;
}

export const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

export const clamp = (value, min, max) => Math.min(max, Math.max(min, value));

/** HH:MM:SS.mmm，用于通信日志时间戳 */
export function stampOf(date = new Date()) {
  const p = (n, w = 2) => String(n).padStart(w, '0');
  return `${p(date.getHours())}:${p(date.getMinutes())}:${p(date.getSeconds())}.${p(date.getMilliseconds(), 3)}`;
}

/** YYYY-MM-DD HH:MM:SS，用于业务记录 */
export function dateTimeOf(date = new Date()) {
  const p = (n, w = 2) => String(n).padStart(w, '0');
  return `${date.getFullYear()}-${p(date.getMonth() + 1)}-${p(date.getDate())} ` +
    `${p(date.getHours())}:${p(date.getMinutes())}:${p(date.getSeconds())}`;
}

/** 单调时钟（毫秒），用于测量往返耗时 */
export function nowMs() {
  if (typeof performance !== 'undefined' && typeof performance.now === 'function') return performance.now();
  return Date.now();
}
