/**
 * 出厂固定的通信参数与设备站号。
 *
 * 设备出厂后这些信息不再修改，因此界面上不提供任何修改入口；
 * 需要变更时只改本文件（或由厂家在维护模式处理），界面自动跟随。
 */
export const FIXED_SERIAL = Object.freeze({
  baudRate: 9600,
  dataBits: 8,
  parity: 'none',
  stopBits: 1,
  timeoutMs: 300,
  /** 帧间隔：R-X08 在其它从机通信后需要约 10 ms 才能应答 */
  interFrameGapMs: 12,
  retries: 1,
});

export const FIXED_DEVICES = Object.freeze({
  stepper: Object.freeze({
    key: 'stepper',
    label: '步进驱动器 CL257R',
    short: '步进驱动器',
    slaveId: 3,
  }),
  resistance: Object.freeze({
    key: 'resistance',
    label: '电阻模块 R-X08',
    short: '电阻模块',
    slaveId: 2,
    modelChannels: 1, // 现场为单路型号（回 4 字节）
  }),
  weight: Object.freeze({
    key: 'weight',
    label: '重量变送器 Y201',
    short: '重量变送器',
    slaveId: 1,
    divisionCode: 6, // 分度 0.01，仅作为兜底默认值，实际以设备读取为准
  }),
});

/** 界面展示顺序：从机编号由小到大 */
export const DEVICE_ORDER = ['weight', 'resistance', 'stepper'];

/** 某设备失联时的处置建议（界面弹窗/状态卡里展示） */
export const DEVICE_TIPS = Object.freeze({
  stepper: '检查驱动器 24V 供电、485 接线（A/B）、站号拨码 SW1~SW5 与 SW8 终端电阻',
  resistance: '检查电阻模块供电与 485 接线，确认站号为 2、未与其他设备冲突',
  weight: '检查变送器 DC10~30V 供电与 485 接线，确认站号为 1',
});

/** 串口参数描述：9600 8N1 */
export function describeFixedSerial() {
  return `${FIXED_SERIAL.baudRate} bps · ${FIXED_SERIAL.dataBits} 数据位 · 无校验 · ${FIXED_SERIAL.stopBits} 停止位`;
}
