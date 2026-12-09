/**
 * 测试记录的本地持久化与 CSV 导出。
 *
 * - 浏览器环境：写入 localStorage；
 * - 记录结构：{ seq, time, travelMm, forceKg, holdSec, pressureKg, resistanceOhm, pass }
 */
import { PROCESS_DEFAULTS } from '../config/process-config.js';

export function loadRecords() {
  try {
    const raw = localStorage.getItem(PROCESS_DEFAULTS.recordsKey);
    const list = raw ? JSON.parse(raw) : [];
    return Array.isArray(list) ? list : [];
  } catch {
    return [];
  }
}

export function saveRecords(records) {
  try {
    localStorage.setItem(PROCESS_DEFAULTS.recordsKey, JSON.stringify(records.slice(0, PROCESS_DEFAULTS.maxRecords)));
  } catch {
    // 隐私模式/配额不足时忽略
  }
}

export function appendRecord(record) {
  const records = loadRecords();
  records.unshift(record);
  saveRecords(records);
  return records;
}

export function nextSeq(records) {
  const max = records.reduce((acc, item) => Math.max(acc, Number(item.seq) || 0), 0);
  return String(max + 1).padStart(3, '0');
}

/** 生成 CSV 文本（含 BOM 便于 Excel 打开） */
export function recordsToCsv(records) {
  const header = ['流水号', '时间', '行程(mm)', '受力设定(kg)', '保持(s)', '压力实测(kg)', '电阻实测(Ω)', '判定'];
  const lines = [header.join(',')];
  for (const item of records) {
    lines.push([
      item.seq,
      item.time,
      Number(item.travelMm).toFixed(2),
      Number(item.forceKg).toFixed(3),
      Number(item.holdSec).toFixed(1),
      Number(item.pressureKg).toFixed(3),
      Number(item.resistanceOhm).toFixed(1),
      item.pass ? '合格' : '不合格',
    ].join(','));
  }
  return `\uFEFF${lines.join('\r\n')}`;
}

/** 触发浏览器下载 */
export function downloadCsv(filename, csvText) {
  const blob = new Blob([csvText], { type: 'text/csv;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const anchor = document.createElement('a');
  anchor.href = url;
  anchor.download = filename;
  document.body.append(anchor);
  anchor.click();
  anchor.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
