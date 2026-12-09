/**
 * CL257R 数据解释层：状态字 / 控制字 / 错误码 / 32 位整数 / 位置换算。
 * 纯函数，方便单测，也方便未来换屏或换协议时复用。
 */

/** 状态字 P0B-07 位定义（手册 3.2.3） */
export const StatusBit = {
  IN_POSITION: 0, // 到位完成
  HOMING_DONE: 1, // 回零完成
  RUNNING: 2, // 电机运行
  FAULT: 3, // 驱动报警
  ENABLED: 4, // 电机使能
  POSITIVE_LIMIT: 5, // 正限位信号
  NEGATIVE_LIMIT: 6, // 负限位信号
};

export const STATUS_BIT_LABELS = [
  { bit: 0, label: '到位' },
  { bit: 1, label: '回零完成' },
  { bit: 2, label: '电机运行' },
  { bit: 3, label: '故障' },
  { bit: 4, label: '使能' },
  { bit: 5, label: '正限位' },
  { bit: 6, label: '负限位' },
];

/** 控制字 P0D-00 位定义 */
export const ControlBit = {
  POSITION_START: 0, // 定位控制位（上升沿有效，无需清零）
  ABSOLUTE_MODE: 1, // 0 相对 1 绝对
  INTERRUPT: 2, // 0 忽略新指令 1 打断当前运动
  JOG: 3, // JOG 控制位
  HOMING: 4, // 回零控制位（上升沿有效）
  STOP: 5, // 停止控制位
  EMERGENCY_STOP: 6, // 急停控制位
};

export const ERROR_CODE_TEXT = {
  0: '无故障',
  1: '过流或相间短路（Err1）',
  2: '电源电压过高（Err2）',
  3: '电源电压过低（Err3）',
  4: '动力线错误',
  5: '电机超差（Err5）',
  6: '485 存在 Modbus 错误帧（Err6）',
};

/** 解析状态字 */
export function decodeStatusWord(raw) {
  const word = raw & 0xffff;
  const bit = (n) => (word >> n) & 1;
  return {
    raw: word,
    inPosition: !!bit(StatusBit.IN_POSITION),
    homingDone: !!bit(StatusBit.HOMING_DONE),
    running: !!bit(StatusBit.RUNNING),
    fault: !!bit(StatusBit.FAULT),
    enabled: !!bit(StatusBit.ENABLED),
    positiveLimit: !!bit(StatusBit.POSITIVE_LIMIT),
    negativeLimit: !!bit(StatusBit.NEGATIVE_LIMIT),
  };
}

/** 组装控制字（后续运动控制步骤使用） */
export function encodeControlWord({
  positionStart = false,
  absolute = false,
  interrupt = false,
  jog = false,
  homing = false,
  stop = false,
  emergencyStop = false,
} = {}) {
  let word = 0;
  if (positionStart) word |= 1 << ControlBit.POSITION_START;
  if (absolute) word |= 1 << ControlBit.ABSOLUTE_MODE;
  if (interrupt) word |= 1 << ControlBit.INTERRUPT;
  if (jog) word |= 1 << ControlBit.JOG;
  if (homing) word |= 1 << ControlBit.HOMING;
  if (stop) word |= 1 << ControlBit.STOP;
  if (emergencyStop) word |= 1 << ControlBit.EMERGENCY_STOP;
  return word & 0xffff;
}

export function describeErrorCode(code) {
  return ERROR_CODE_TEXT[code] ?? `未知错误码 ${code}`;
}

/** 由低/高两个 16 位寄存器拼 32 位有符号整数 */
export function joinInt32(low, high, order = 'lowFirst') {
  const lo = order === 'lowFirst' ? low : high;
  const hi = order === 'lowFirst' ? high : low;
  const raw = ((hi << 16) | lo) >>> 0;
  return raw >= 0x80000000 ? raw - 0x100000000 : raw;
}

/** 32 位有符号整数拆成 [低字, 高字] */
export function splitInt32(value, order = 'lowFirst') {
  const raw = value < 0 ? value >>> 0 : value;
  const low = raw & 0xffff;
  const high = (raw >>> 16) & 0xffff;
  return order === 'lowFirst' ? [low, high] : [high, low];
}

/**
 * 指令单位 -> 毫米：mm = counts / 每圈指令数 * 丝杆导程
 * 每圈指令数取自 P05-01，导程由机械结构决定（默认 4 mm/圈，可在界面改）。
 */
export function countsToMillimeters(counts, { pulsesPerRev = 1000, leadMm = 4 } = {}) {
  if (!pulsesPerRev) return 0;
  return (counts / pulsesPerRev) * leadMm;
}

export function millimetersToCounts(mm, { pulsesPerRev = 1000, leadMm = 4 } = {}) {
  if (!leadMm) return 0;
  return Math.round((mm / leadMm) * pulsesPerRev);
}

/** 位图 -> 置位的位号数组，用于 DI/DO 监视展示 */
export function bitsOf(word, count = 8) {
  const list = [];
  for (let i = 0; i < count; i++) if ((word >> i) & 1) list.push(i);
  return list;
}
