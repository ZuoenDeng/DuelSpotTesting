/**
 * Modbus RTU 帧编解码（ADU 层）。
 * 只实现 CL257R 用到的功能码：0x03 读保持寄存器、0x06 写单个寄存器。
 * 从站异常（功能码最高位置 1）统一抛出 ModbusException。
 */
import { withCrc, isCrcValid } from './crc16.js';
import { toHex } from '../utils.js';

export const FunctionCode = {
  READ_HOLDING: 0x03,
  WRITE_SINGLE: 0x06,
  WRITE_MULTIPLE: 0x10,
};

export const ExceptionText = {
  1: '非法功能码',
  2: '非法数据地址',
  3: '非法数据值',
  4: '从站设备故障',
  5: '从站已确认，但处理时间过长',
  6: '从站设备忙',
  8: '驱动器拒绝（当前模式不支持或参数受限）',
};

export class ModbusException extends Error {
  constructor(code, context = {}) {
    super(`从站异常 ${code}：${ExceptionText[code] ?? '未知异常'}`);
    this.name = 'ModbusException';
    this.code = code;
    this.slaveId = context.slaveId;
    this.functionCode = context.functionCode;
  }
}

function pduReadHolding(slaveId, startAddress, quantity) {
  return withCrc(new Uint8Array([
    slaveId,
    FunctionCode.READ_HOLDING,
    (startAddress >> 8) & 0xff,
    startAddress & 0xff,
    (quantity >> 8) & 0xff,
    quantity & 0xff,
  ]));
}

function pduWriteSingle(slaveId, address, value) {
  return withCrc(new Uint8Array([
    slaveId,
    FunctionCode.WRITE_SINGLE,
    (address >> 8) & 0xff,
    address & 0xff,
    (value >> 8) & 0xff,
    value & 0xff,
  ]));
}

export const buildReadHoldingRequest = ({ slaveId, startAddress, quantity }) => {
  if (quantity < 1 || quantity > 125) throw new Error('读取数量必须为 1~125');
  return pduReadHolding(slaveId, startAddress, quantity);
};

export const buildWriteSingleRequest = ({ slaveId, address, value }) => {
  if (value < 0 || value > 0xffff) throw new Error('写入值必须为 0~65535');
  return pduWriteSingle(slaveId, address, value);
};

/** 0x10 写多个寄存器（CL257R 的 32 位参数必须整体写，否则异常 8） */
export const buildWriteMultipleRequest = ({ slaveId, startAddress, values }) => {
  if (values.length < 1 || values.length > 123) throw new Error('写入数量必须为 1~123');
  const bytes = [
    slaveId,
    FunctionCode.WRITE_MULTIPLE,
    (startAddress >> 8) & 0xff,
    startAddress & 0xff,
    (values.length >> 8) & 0xff,
    values.length & 0xff,
    values.length * 2,
  ];
  for (const value of values) {
    if (value < 0 || value > 0xffff) throw new Error('写入值必须为 0~65535');
    bytes.push((value >> 8) & 0xff, value & 0xff);
  }
  return withCrc(new Uint8Array(bytes));
};

/**
 * 根据已收到的字节推算这一帧的总长度；返回 0 表示还需要更多字节。
 * 依据功能码区分应答格式，异常帧固定 5 字节。
 */
export function frameLength(buffer) {
  if (buffer.length < 2) return 0;
  const fn = buffer[1];
  if (fn & 0x80) return 5;
  switch (fn) {
    case FunctionCode.READ_HOLDING:
      return buffer.length < 3 ? 0 : 5 + buffer[2];
    case FunctionCode.WRITE_SINGLE:
    case FunctionCode.WRITE_MULTIPLE:
      return 8;
    default:
      return 5;
  }
}

function assertResponse(frame, { slaveId, functionCode }) {
  if (!isCrcValid(frame)) throw new Error(`CRC 校验失败：${toHex(frame)}`);
  if (frame[0] !== slaveId) throw new Error(`站号不匹配：期望 ${slaveId}，收到 ${frame[0]}`);
  if (frame[1] & 0x80) throw new ModbusException(frame[2], { slaveId, functionCode });
  if (frame[1] !== functionCode) throw new Error(`功能码不匹配：期望 ${functionCode}，收到 ${frame[1]}`);
}

/** 解析 0x03 应答，返回 Uint16Array（寄存器原始值） */
export function parseReadHoldingResponse(frame, { slaveId, quantity }) {
  assertResponse(frame, { slaveId, functionCode: FunctionCode.READ_HOLDING });
  const byteCount = frame[2];
  if (byteCount !== quantity * 2) {
    throw new Error(`字节数不匹配：期望 ${quantity * 2}，收到 ${byteCount}`);
  }
  const values = new Uint16Array(quantity);
  for (let i = 0; i < quantity; i++) {
    values[i] = (frame[3 + i * 2] << 8) | frame[4 + i * 2];
  }
  return values;
}

/**
 * 宽松解析 0x03 应答：按从站实际返回的字节数解析，不校验请求数量。
 * 用于少数「无论请求多少只返回固定长度」的模块（如电阻采集模块的通信板）。
 */
export function parseReadHoldingAny(frame, { slaveId }) {
  assertResponse(frame, { slaveId, functionCode: FunctionCode.READ_HOLDING });
  const byteCount = frame[2];
  if (byteCount % 2 !== 0) throw new Error(`字节数不是偶数：${byteCount}`);
  const count = byteCount / 2;
  const values = new Uint16Array(count);
  for (let i = 0; i < count; i++) {
    values[i] = (frame[3 + i * 2] << 8) | frame[4 + i * 2];
  }
  return { values, byteCount, registerCount: count };
}

/** 解析 0x06 应答（回显地址与写入值） */
export function parseWriteSingleResponse(frame, { slaveId }) {
  assertResponse(frame, { slaveId, functionCode: FunctionCode.WRITE_SINGLE });
  return {
    address: (frame[2] << 8) | frame[3],
    value: (frame[4] << 8) | frame[5],
  };
}

/** 解析 0x10 应答（回显起始地址与寄存器数量） */
export function parseWriteMultipleResponse(frame, { slaveId }) {
  assertResponse(frame, { slaveId, functionCode: FunctionCode.WRITE_MULTIPLE });
  return {
    address: (frame[2] << 8) | frame[3],
    quantity: (frame[4] << 8) | frame[5],
  };
}

/** 把一帧翻译成日志用的中文摘要 */
export function describeFrame(frame, { direction = 'rx' } = {}) {
  if (frame.length < 2) return '帧过短';
  const slaveId = frame[0];
  const fn = frame[1];
  if (direction === 'tx') {
    if (fn === FunctionCode.READ_HOLDING) {
      const addr = (frame[2] << 8) | frame[3];
      const qty = (frame[4] << 8) | frame[5];
      return `读寄存器 站号=${slaveId} 地址=0x${addr.toString(16).toUpperCase().padStart(4, '0')} 数量=${qty}`;
    }
    if (fn === FunctionCode.WRITE_SINGLE) {
      const addr = (frame[2] << 8) | frame[3];
      const value = (frame[4] << 8) | frame[5];
      return `写寄存器 站号=${slaveId} 地址=0x${addr.toString(16).toUpperCase().padStart(4, '0')} 值=${value}`;
    }
    return `请求 站号=${slaveId} 功能码=0x${fn.toString(16)}`;
  }
  if (fn & 0x80) return `异常应答 站号=${slaveId} 异常码=${frame[2]}（${ExceptionText[frame[2]] ?? '未知'}）`;
  if (fn === FunctionCode.READ_HOLDING) {
    return `读应答 站号=${slaveId} 字节数=${frame[2]} 寄存器数=${frame[2] / 2}`;
  }
  if (fn === FunctionCode.WRITE_SINGLE) {
    return `写应答 站号=${slaveId} 地址=0x${(((frame[2] << 8) | frame[3]).toString(16).toUpperCase().padStart(4, '0'))} 值=${(frame[4] << 8) | frame[5]}`;
  }
  return `应答 站号=${slaveId} 功能码=0x${fn.toString(16)}`;
}
