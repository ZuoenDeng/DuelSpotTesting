/**
 * 通信错误 -> 面向现场操作者的中文提示（各设备驱动共用）。
 */
export function describeCommError(error) {
  if (!error) return '未知错误';
  if (error.name === 'ModbusTimeoutError') {
    return '从站无应答：请检查 A/B 接线、站号拨码、波特率与校验设置，以及驱动器是否上电';
  }
  if (error.name === 'ModbusCrcError') {
    return 'CRC 校验失败：干扰或波特率/校验不匹配，可尝试降低波特率或检查屏蔽地';
  }
  if (error.name === 'ModbusException') {
    return `从站返回异常：${error.message}`;
  }
  if (error.name === 'TransportError') return error.message;
  return error.message ?? String(error);
}
