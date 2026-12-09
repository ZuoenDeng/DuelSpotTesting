/**
 * Modbus RTU CRC16（多项式 0xA001，初值 0xFFFF，低字节在前）。
 * 参考向量：01 03 00 00 00 0A -> CRC 0xCDC5，帧尾 C5 CD。
 */
export function crc16Modbus(bytes) {
  let crc = 0xffff;
  for (let i = 0; i < bytes.length; i++) {
    crc ^= bytes[i];
    for (let bit = 0; bit < 8; bit++) {
      crc = crc & 0x0001 ? (crc >> 1) ^ 0xa001 : crc >> 1;
    }
  }
  return crc & 0xffff;
}

/** 为 PDU 追加 CRC，返回完整 ADU */
export function withCrc(pdu) {
  const crc = crc16Modbus(pdu);
  const out = new Uint8Array(pdu.length + 2);
  out.set(pdu, 0);
  out[pdu.length] = crc & 0xff;
  out[pdu.length + 1] = (crc >> 8) & 0xff;
  return out;
}

/** 校验一帧 ADU 的 CRC */
export function isCrcValid(frame) {
  if (frame.length < 4) return false;
  const calc = crc16Modbus(frame.subarray(0, frame.length - 2));
  return frame[frame.length - 2] === (calc & 0xff) && frame[frame.length - 1] === ((calc >> 8) & 0xff);
}
