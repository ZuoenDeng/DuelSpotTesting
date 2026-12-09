/**
 * CL257R-ABZ 寄存器与参数表（摘自《CL257R-ABZ 步进使用手册 V1.1》）。
 *
 * 地址规则（手册 3.1 节）：
 *   参数号 Pgg-nn 的 16 位地址 = 0xggnn，例如 P0B-12 -> 0x0B12（十进制 2834）。
 *   32 位参数占两个连续寄存器：低字在参数号地址，高字在 +1，例如
 *   P0B-12（反馈位置）-> 0x0B12(低) + 0x0B13(高)。
 */
export function addressOf(group, index) {
  return ((group << 8) | index) & 0xffff;
}

/** 手册里 32 位参数都是“低字在前”，若现场设备相反可切换 wordOrder */
export const WORD_ORDER = { LOW_FIRST: 'lowFirst', HIGH_FIRST: 'highFirst' };

/** 常用寄存器地址 */
export const R = {
  // P0B 监控组
  diStatus: 0x0b04,
  doStatus: 0x0b05,
  busVoltage: 0x0b06, // 0.1V
  statusWord: 0x0b07,
  errorCode: 0x0b08,
  givenPosition: 0x0b10, // 32 位，指令单位
  feedbackPosition: 0x0b12, // 32 位，指令单位
  encoderPosition: 0x0b14, // 32 位，编码器单位
  positionError: 0x0b18, // 32 位，编码器单位
  speedCommand: 0x0b20, // 16 位，1rpm
  speedCommandPulse: 0x0b21, // 32 位，pulse/s
  speedFeedback: 0x0b23, // 16 位，1rpm
  speedFeedbackPulse: 0x0b24, // 32 位，pulse/s

  // P0D 辅助功能组
  controlWord: 0x0d00,
  parameterAction: 0x0d02, // 0 无操作 1 复位 2 保存
  faultReset: 0x0d03, // 0 无操作 1 复位
  positionClear: 0x0d04, // 0 无操作 1 复位

  // P10 总线控制组
  negativeSoftLimit: 0x1011, // 32 位
  positiveSoftLimit: 0x1013, // 32 位
  targetPosition: 0x1030, // 32 位
  positioningSpeed: 0x1032, // rpm
  accelTime: 0x1033, // ms
  decelTime: 0x1034, // ms
  jogSpeed: 0x1035,
  jogAccelTime: 0x1036,
  jogDecelTime: 0x1037,
  homingMode: 0x1038,
  homingSpeed: 0x1039,
  homingCreepSpeed: 0x103a,
  homingAccelTime: 0x103b,
  homingOffset: 0x103c,

  // 其它组
  ratedCurrent: 0x0003, // P00-03 mA
  encoderType: 0x0011, // P00-11
  encoderLines: 0x0013, // P00-13
  encoderDirection: 0x0017, // P00-17
  controlAlgorithm: 0x0200, // P02-00 1 开环 3 闭环
  modbusParity: 0x0222, // P02-22
  pulsesPerRev: 0x0501, // P05-01 每圈指令数
  softLimitMode: 0x050f, // P05-0F
  inPositionThreshold: 0x0519, // P05-19
  positionErrorLimit: 0x051d, // P05-1D
};

/**
 * 参数目录：code 为手册参数号，addr 为 16 位地址，width 为 16/32 位，
 * access 为 RW/RO，unit/range/default 供 UI 展示。
 */
export const PARAM_CATALOG = [
  // P00 步进电机参数
  { code: 'P00-03', addr: 0x0003, width: 16, access: 'RW', name: '额定电流', unit: 'mA', range: '100~7000', def: 7000 },
  { code: 'P00-11', addr: 0x0011, width: 16, access: 'RW', name: '编码器类型', unit: '', range: '48/16/32', def: 48, enumText: { 48: 'ABZ 增量式', 16: '绝对值式', 32: '磁感应式' } },
  { code: 'P00-13', addr: 0x0013, width: 16, access: 'RW', name: '编码器线数', unit: '', range: '0~8388608', def: 4000 },
  { code: 'P00-17', addr: 0x0017, width: 16, access: 'RW', name: '编码器方向', unit: '', range: '0/1', def: 0, enumText: { 0: '默认', 1: '反向' } },
  // P02 基本控制参数
  { code: 'P02-00', addr: 0x0200, width: 16, access: 'RW', name: '步进控制算法', unit: '', range: '1/3', def: 3, enumText: { 1: '开环控制', 3: '闭环控制' } },
  { code: 'P02-02', addr: 0x0202, width: 16, access: 'RW', name: '默认方向', unit: '', range: '0/1', def: 0, enumText: { 0: '默认', 1: '反向' } },
  { code: 'P02-22', addr: 0x0222, width: 16, access: 'RW', name: 'Modbus 校验设置', unit: '', range: '0~3', def: 0, enumText: { 0: '无校验 1 停止位', 1: '无校验 2 停止位', 2: '偶校验 1 停止位', 3: '奇校验 1 停止位' } },
  // P05 位置控制参数
  { code: 'P05-01', addr: 0x0501, width: 16, access: 'RW', name: '每转位置指令数（细分）', unit: 'P/r', range: '0~1048576', def: 1000 },
  { code: 'P05-0F', addr: 0x050f, width: 16, access: 'RW', name: '软件限位设置', unit: '', range: '0/1', def: 0, enumText: { 0: '无效', 1: '回零后有效' } },
  { code: 'P05-19', addr: 0x0519, width: 16, access: 'RW', name: '定位完成信号阈值', unit: '编码器单位', range: '1~65535', def: 20 },
  { code: 'P05-1D', addr: 0x051d, width: 16, access: 'RW', name: '位置误差过大阈值', unit: '编码器单位', range: '1~1073741824', def: 4000 },
  { code: 'P05-1F', addr: 0x051f, width: 16, access: 'RW', name: 'DI 触发定位的目标类型', unit: '', range: '0/1', def: 0, enumText: { 0: '相对', 1: '绝对' } },
  // P0B 监控参数（只读）
  { code: 'P0B-04', addr: 0x0b04, width: 16, access: 'RO', name: 'DI 输入信号监视', unit: '', range: '—' },
  { code: 'P0B-05', addr: 0x0b05, width: 16, access: 'RO', name: 'DO 输出信号监视', unit: '', range: '—' },
  { code: 'P0B-06', addr: 0x0b06, width: 16, access: 'RO', name: '母线电压', unit: '0.1V', range: '—' },
  { code: 'P0B-07', addr: 0x0b07, width: 16, access: 'RO', name: '驱动状态字', unit: '', range: '—' },
  { code: 'P0B-08', addr: 0x0b08, width: 16, access: 'RO', name: '驱动错误码', unit: '', range: '—', enumText: { 1: '过流', 2: '欠压', 3: '过压', 4: '动力线错误', 5: '超差' } },
  { code: 'P0B-10', addr: 0x0b10, width: 32, access: 'RO', name: '给定位置', unit: '指令单位', range: '—' },
  { code: 'P0B-12', addr: 0x0b12, width: 32, access: 'RO', name: '反馈位置', unit: '指令单位', range: '—' },
  { code: 'P0B-14', addr: 0x0b14, width: 32, access: 'RO', name: '反馈位置', unit: '编码器单位', range: '—' },
  { code: 'P0B-18', addr: 0x0b18, width: 32, access: 'RO', name: '位置误差', unit: '编码器单位', range: '—' },
  { code: 'P0B-20', addr: 0x0b20, width: 16, access: 'RO', name: '速度指令', unit: 'rpm', range: '—' },
  { code: 'P0B-21', addr: 0x0b21, width: 32, access: 'RO', name: '速度指令', unit: 'pulse/s', range: '—' },
  { code: 'P0B-23', addr: 0x0b23, width: 16, access: 'RO', name: '速度反馈', unit: 'rpm', range: '—' },
  { code: 'P0B-24', addr: 0x0b24, width: 32, access: 'RO', name: '速度反馈', unit: 'pulse/s', range: '—' },
  // P0D 辅助功能
  { code: 'P0D-00', addr: 0x0d00, width: 16, access: 'RW', name: '总线控制字', unit: '', range: 'bit0~bit6', def: 0 },
  { code: 'P0D-02', addr: 0x0d02, width: 16, access: 'RW', name: '参数操作', unit: '', range: '0/1/2', def: 0, enumText: { 0: '无操作', 1: '复位', 2: '保存' } },
  { code: 'P0D-03', addr: 0x0d03, width: 16, access: 'RW', name: '故障复位', unit: '', range: '0/1', def: 0 },
  { code: 'P0D-04', addr: 0x0d04, width: 16, access: 'RW', name: '位置清零', unit: '', range: '0/1', def: 0 },
  // P10 总线控制
  { code: 'P10-11', addr: 0x1011, width: 32, access: 'RW', name: '负软限位', unit: '指令单位', range: '-1073741824~1073741824', def: -2147483648 },
  { code: 'P10-13', addr: 0x1013, width: 32, access: 'RW', name: '正软限位', unit: '指令单位', range: '-1073741824~1073741824', def: 2147483647 },
  { code: 'P10-30', addr: 0x1030, width: 32, access: 'RW', name: '定位模式目标位置', unit: '指令单位', range: '-1073741824~1073741824', def: 50000 },
  { code: 'P10-32', addr: 0x1032, width: 16, access: 'RW', name: '定位模式速度', unit: 'rpm', range: '0~6000', def: 60 },
  { code: 'P10-33', addr: 0x1033, width: 16, access: 'RW', name: '定位模式加速度时间', unit: 'ms', range: '0~6000', def: 100 },
  { code: 'P10-34', addr: 0x1034, width: 16, access: 'RW', name: '定位模式减速度时间', unit: 'ms', range: '0~6000', def: 100 },
  { code: 'P10-35', addr: 0x1035, width: 16, access: 'RW', name: 'JOG 速度', unit: 'rpm', range: '0~6000', def: 120 },
  { code: 'P10-36', addr: 0x1036, width: 16, access: 'RW', name: 'JOG 加速时间', unit: 'ms', range: '0~6000', def: 100 },
  { code: 'P10-37', addr: 0x1037, width: 16, access: 'RW', name: 'JOG 减速时间', unit: 'ms', range: '0~6000', def: 100 },
  { code: 'P10-38', addr: 0x1038, width: 16, access: 'RW', name: '回零模式', unit: '', range: '1~14、17~35', def: 17 },
  { code: 'P10-39', addr: 0x1039, width: 16, access: 'RW', name: '回零速度', unit: 'rpm', range: '0~6000', def: 120 },
  { code: 'P10-3A', addr: 0x103a, width: 16, access: 'RW', name: '回零查询速度', unit: 'rpm', range: '0~6000', def: 60 },
  { code: 'P10-3B', addr: 0x103b, width: 16, access: 'RW', name: '回零加减速时间', unit: 'ms', range: '0~6000', def: 100 },
  { code: 'P10-3C', addr: 0x103c, width: 32, access: 'RW', name: '回零原点偏移', unit: '指令单位', range: '—', def: 0 },
  // P11 多段位置
  { code: 'P11-00', addr: 0x1100, width: 16, access: 'RW', name: '多段位置运行方式', unit: '', range: '0/1/2', def: 1, enumText: { 0: 'DI 切换运行', 1: '按次数循环', 2: '循环运行' } },
  { code: 'P11-07', addr: 0x1107, width: 16, access: 'RW', name: '循环次数', unit: '', range: '1~65535', def: 0 },
  { code: 'P11-10', addr: 0x1110, width: 32, access: 'RW', name: '第 1 段移动位移', unit: '指令单位', range: '—', def: 10000 },
  { code: 'P11-12', addr: 0x1112, width: 16, access: 'RW', name: '第 1 段最大运行速度', unit: 'rpm', range: '1~6000', def: 200 },
];

const catalogByCode = new Map(PARAM_CATALOG.map((item) => [item.code.toUpperCase(), item]));

export function findParam(code) {
  return catalogByCode.get(String(code).trim().toUpperCase()) ?? null;
}

/** 解析 "P0B-12" / "0B-12" / "0x0B12" 形式，返回 {code, addr} */
export function parseParamCode(input) {
  const text = String(input).trim().toUpperCase();
  const hexDirect = /^0X([0-9A-F]{4})$/.exec(text);
  if (hexDirect) {
    const addr = parseInt(hexDirect[1], 16);
    return { code: formatParamAddress(addr), addr };
  }
  const match = /^P?([0-9A-F]{2})-([0-9A-F]{2})$/.exec(text);
  if (!match) return null;
  const group = parseInt(match[1], 16);
  const index = parseInt(match[2], 16);
  return { code: `P${match[1]}-${match[2]}`, addr: addressOf(group, index) };
}

export function formatParamAddress(addr) {
  return `0x${addr.toString(16).toUpperCase().padStart(4, '0')}`;
}
