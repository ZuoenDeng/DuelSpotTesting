/**
 * Y201 数字重量变送器寄存器定义（东莞市元益自动化科技有限公司）。
 *
 * 手册要点：
 *  - 协议：Modbus RTU，功能码 0x03 读 / 0x10 写多个寄存器
 *  - 默认：站号 1（F7-03）、9600（F7-02）、8N1（F7-04）
 *  - 32 位数据顺序：默认 HH-LL（高字在前，F7-07）
 *  - 毛重：0x0050 高字、0x0051 低字（手册标注 40081/40082），32 位有符号补码
 *  - 分度：0=0.001、6=0.01、9=0.1、12=1、14=5
 */
export const Y201Registers = {
  /** 毛重（32 位有符号，只读） */
  GROSS_WEIGHT: 0x0050,
  /** 标定零点（写 4 个寄存器） */
  CALIB_ZERO: 0x0024,
  /** 标定增益（写 4 个寄存器） */
  CALIB_GAIN: 0x0028,
  /** 传感器量程（32 位） */
  SENSOR_RANGE: 0x0030,
  /** 最大称量（32 位） */
  MAX_CAPACITY: 0x0056,
  /** 称台分度（16 位） */
  DIVISION: 0x0058,
  /** 手动清零范围（16 位，只写，满量程百分比） */
  MANUAL_ZERO_RANGE: 0x005d,
  /** 执行手动置零（16 位，写 1 触发） */
  EXECUTE_ZERO: 0x005e,
};

/** 分度编码 -> 实际分度值（kg） */
export const Y201DivisionMap = {
  0: 0.001,
  6: 0.01,
  9: 0.1,
  12: 1,
  14: 5,
};

export const Y201DivisionText = {
  0: '0.001',
  6: '0.01',
  9: '0.1',
  12: '1',
  14: '5',
};

export function divisionToStep(code) {
  return Y201DivisionMap[code] ?? 1;
}

export function divisionToText(code) {
  return Y201DivisionText[code] ?? `未知(${code})`;
}

/** 重量显示：按分度决定小数位 */
export function formatWeight(kg, step = 0.01) {
  if (!Number.isFinite(kg)) return '—';
  const decimals = step >= 1 ? 0 : step >= 0.1 ? 1 : step >= 0.01 ? 2 : 3;
  return `${kg.toFixed(decimals)} kg`;
}
