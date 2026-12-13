/**
 * 核心层 / 驱动层 Node 自测（无浏览器依赖）。
 * 运行：node Code/web/tests/run-tests.mjs
 */
import { crc16Modbus, isCrcValid, withCrc } from '../js/core/modbus/crc16.js';
import {
  buildReadHoldingRequest,
  buildWriteSingleRequest,
  buildWriteMultipleRequest,
  frameLength,
  parseReadHoldingResponse,
  parseWriteSingleResponse,
  parseWriteMultipleResponse,
  ModbusException,
} from '../js/core/modbus/rtu.js';
import { ModbusMaster, ModbusTimeoutError, ModbusCrcError } from '../js/core/modbus/master.js';
import { SerialTransportBase } from '../js/transport/transport.js';
import { MockTransport, MockCl257rDevice } from '../js/transport/mock-transport.js';
import { Cl257rDriver, describeCommError } from '../js/driver/cl257r-driver.js';
import { parseParamCode, findParam, R } from '../js/driver/cl257r-registers.js';
import {
  decodeStatusWord,
  joinInt32,
  splitInt32,
  countsToMillimeters,
  encodeControlWord,
} from '../js/driver/cl257r-codec.js';
import { toHex, fromHex, equalBytes, sleep } from '../js/core/utils.js';
import { ResistanceModuleDriver } from '../js/driver/resistance-driver.js';
import {
  decodeChannelsFromBytes,
  decodeChannelsFromWords,
  formatOhms,
} from '../js/driver/resistance-codec.js';
import {
  ResistanceRegisters,
  channelAddress,
  parseChannelIndex,
} from '../js/driver/resistance-registers.js';
import {
  MockResistanceDevice,
  MockResistanceTransport,
} from '../js/transport/mock-resistance-transport.js';
import { parseReadHoldingAny } from '../js/core/modbus/rtu.js';
import { Y201Driver } from '../js/driver/y201-driver.js';
import { Y201Registers, divisionToStep, formatWeight } from '../js/driver/y201-registers.js';
import { decodeWeight, joinInt32 as joinY201Int32, splitInt32 as splitY201 } from '../js/driver/y201-codec.js';
import { MockY201Device, MockY201Transport } from '../js/transport/mock-y201-transport.js';
import { MockBusTransport } from '../js/transport/mock-bus-transport.js';
import { PROCESS_DEFAULTS, mmToCounts, countsToMm } from '../js/config/process-config.js';

const results = [];
let failures = 0;

async function test(name, fn) {
  try {
    await fn();
    results.push(`  PASS  ${name}`);
  } catch (err) {
    failures += 1;
    results.push(`  FAIL  ${name}\n        ${err.message}`);
  }
}

function assert(condition, message) {
  if (!condition) throw new Error(message ?? '断言失败');
}

function assertEqual(actual, expected, message) {
  if (actual !== expected) {
    throw new Error(`${message ?? '值不相等'}：期望 ${JSON.stringify(expected)}，实际 ${JSON.stringify(actual)}`);
  }
}

async function withMockDriver(options = {}, run) {
  const transport = new MockTransport(options.transport ?? {});
  const master = new ModbusMaster(transport, { timeoutMs: 80, retries: 1, ...options.master });
  master.attach();
  await transport.open({ baudRate: 115200, parity: 'none', stopBits: 1 });
  const driver = new Cl257rDriver({ master, slaveId: options.slaveId ?? 1 });
  try {
    await run({ transport, master, driver });
  } finally {
    await transport.close();
    master.detach();
  }
}

await test('CRC16 与手册参考帧一致（01 03 00 00 00 0A C5 CD）', () => {
  const frame = withCrc(new Uint8Array([0x01, 0x03, 0x00, 0x00, 0x00, 0x0a]));
  assertEqual(toHex(frame), '01 03 00 00 00 0A C5 CD');
  assertEqual(crc16Modbus(new Uint8Array([0x01, 0x03, 0x00, 0x0b, 0x00, 0x01])), 0xc8f5);
  assert(isCrcValid(frame), 'CRC 应校验通过');
});

await test('读状态字请求帧：01 03 0B 07 00 01 37 EF', () => {
  const adu = buildReadHoldingRequest({ slaveId: 1, startAddress: R.statusWord, quantity: 1 });
  assertEqual(toHex(adu), '01 03 0B 07 00 01 37 EF');
});

await test('写控制字请求帧与应答解析', () => {
  const adu = buildWriteSingleRequest({ slaveId: 1, address: R.controlWord, value: 1 });
  assertEqual(toHex(adu), '01 06 0D 00 00 01 4A A6');
  const response = parseWriteSingleResponse(adu, { slaveId: 1 });
  assertEqual(response.address, R.controlWord);
  assertEqual(response.value, 1);
});

await test('应答帧长度推断与寄存器解析', () => {
  const response = withCrc(new Uint8Array([0x01, 0x03, 0x02, 0x00, 0x11]));
  assertEqual(frameLength(response), 7);
  const values = parseReadHoldingResponse(response, { slaveId: 1, quantity: 1 });
  assertEqual(values[0], 0x0011);
  assertEqual(frameLength(new Uint8Array([0x01, 0x83])), 5, '异常帧固定 5 字节');
});

await test('hex 工具往返', () => {
  const bytes = fromHex('01 03 00 0B 00 01');
  assertEqual(toHex(bytes), '01 03 00 0B 00 01');
  assert(equalBytes(bytes, Uint8Array.from([1, 3, 0, 11, 0, 1])), '字节应一致');
});

await test('主站 + 模拟从站：读状态字', async () => {
  await withMockDriver({}, async ({ driver, master }) => {
    const status = await driver.readStatus();
    assertEqual(status.raw, 0x0011);
    assert(status.inPosition, '到位位应为 1');
    assert(status.enabled, '使能位应为 1');
    assertEqual(master.stats.responses, 1);
  });
});

await test('主站 + 模拟从站：监控快照 3 次批量读', async () => {
  await withMockDriver({}, async ({ driver, master }) => {
    const monitor = await driver.readMonitor();
    assertEqual(monitor.busVoltage, 48);
    assertEqual(monitor.di, 1);
    assertEqual(monitor.feedbackPosition, 0);
    assertEqual(monitor.status.raw, 0x0011);
    assertEqual(master.stats.requests, 3);
  });
});

await test('站号不符 => 超时且可翻译为现场提示', async () => {
  await withMockDriver({ transport: { device: new MockCl257rDevice({ slaveId: 2 }) } }, async ({ driver }) => {
    let error = null;
    try {
      await driver.probe();
    } catch (err) {
      error = err;
    }
    assert(error instanceof ModbusTimeoutError, `应超时，实际 ${error?.name}`);
    assert(describeCommError(error).includes('从站无应答'), describeCommError(error));
  });
});

await test('超时后按配置重试（retries=1 共 2 次请求）', async () => {
  const device = new MockCl257rDevice({ slaveId: 9 });
  await withMockDriver({ transport: { device } }, async ({ driver, master }) => {
    try {
      await driver.probe();
    } catch {
      // 预期失败
    }
    assertEqual(master.stats.requests, 2);
    assertEqual(master.stats.timeouts, 2);
    assertEqual(master.stats.retries, 1);
  });
});

await test('CRC 错误帧被识别', async () => {
  const device = new MockCl257rDevice();
  await withMockDriver({ transport: { device, failure: { crcRate: 1 } } }, async ({ driver, master }) => {
    let error = null;
    try {
      await driver.probe();
    } catch (err) {
      error = err;
    }
    assert(error instanceof ModbusCrcError, `应为 CRC 错误，实际 ${error?.name}`);
    assertEqual(master.stats.crcErrors, 2, '重试后应累计 2 次 CRC 错');
  });
});

await test('从站异常帧（非法地址）不重试并抛 ModbusException', async () => {
  await withMockDriver({}, async ({ driver, master }) => {
    let error = null;
    try {
      await driver.readRegisters(0x2000, 1);
    } catch (err) {
      error = err;
    }
    assert(error instanceof ModbusException, `应为从站异常，实际 ${error?.name}`);
    assertEqual(error.code, 2);
    assertEqual(master.stats.requests, 1, '异常不应重试');
    assertEqual(master.stats.exceptions, 1);
  });
});

await test('转换器回显（先回发请求再给应答）仍能正确解析', async () => {
  class EchoTransport extends SerialTransportBase {
    constructor(device) {
      super();
      this.device = device;
      this.opened = false;
    }
    get isOpen() {
      return this.opened;
    }
    async open() {
      this.opened = true;
    }
    async write(bytes) {
      setTimeout(() => this.emitData(bytes), 1); // 本地回显
      const response = this.device.handleRequest(bytes);
      if (response) setTimeout(() => this.emitData(response), 6);
    }
  }
  const transport = new EchoTransport(new MockCl257rDevice());
  const master = new ModbusMaster(transport, { timeoutMs: 120, retries: 0 });
  master.attach();
  await transport.open({});
  try {
    const values = await master.readHoldingRegisters(1, R.statusWord, 1);
    assertEqual(values[0], 0x0011);
  } finally {
    master.detach();
  }
});

await test('站号扫描在模拟总线上命中站号 1', async () => {
  await withMockDriver({}, async ({ driver }) => {
    const hits = await driver.scanSlaves({ from: 1, to: 5, timeoutMs: 40, retries: 0 });
    assertEqual(hits.length, 1);
    assertEqual(hits[0].slaveId, 1);
    assertEqual(hits[0].statusWord, 0x0011);
  });
});

await test('32 位整数高低字拼接/拆分与位置换算', () => {
  assertEqual(joinInt32(0xc350, 0x0000), 50000);
  assertEqual(joinInt32(0x0000, 0xffff), -65536);
  assertEqual(joinInt32(0x0000, 0xffff, 'highFirst'), 0x0000ffff);
  const [low, high] = splitInt32(-123456);
  assertEqual(joinInt32(low, high), -123456);
  assertEqual(countsToMillimeters(1000, { pulsesPerRev: 1000, leadMm: 4 }), 4);
  assertEqual(countsToMillimeters(250, { pulsesPerRev: 1000, leadMm: 4 }), 1);
});

await test('状态字位解析与控制字组装', () => {
  const status = decodeStatusWord(0b001_0111);
  assert(status.inPosition && status.homingDone && status.running && status.enabled, '低位组合应正确');
  assert(!status.fault && !status.positiveLimit, '故障位/正限位应为 0');
  assertEqual(encodeControlWord({ positionStart: true, absolute: true }), 0b11);
  assertEqual(encodeControlWord({ homing: true }), 0b10000);
  assertEqual(encodeControlWord({ stop: true, emergencyStop: true }), 0b1100000);
});

await test('参数号解析：P0B-12 -> 0x0B12，P10-30 -> 0x1030', () => {
  assertEqual(parseParamCode('P0B-12').addr, 0x0b12);
  assertEqual(parseParamCode('P0B-12').code, 'P0B-12');
  assertEqual(parseParamCode('P10-30').addr, 0x1030);
  assertEqual(parseParamCode('0x0B12').addr, 0x0b12);
  assertEqual(parseParamCode('P0B-12').addr, 2834, '手册例子：十进制 2834');
  assertEqual(findParam('P05-01').name, '每转位置指令数（细分）');
  assert(parseParamCode('XYZ') === null, '非法输入应返回 null');
});

await test('按参数号读取（模拟从站出厂值）', async () => {
  await withMockDriver({}, async ({ driver }) => {
    const ppr = await driver.readParam('P05-01');
    assertEqual(ppr.value, 1000);
    assertEqual(ppr.addrText, '0x0501');
    const encoder = await driver.readParam('P00-13');
    assertEqual(encoder.value, 4000);
    const target = await driver.readParam('P10-30');
    assertEqual(target.width, 32);
    assertEqual(target.value, 50000);
  });
});

await test('读设备信息', async () => {
  await withMockDriver({}, async ({ driver }) => {
    const info = await driver.readDeviceInfo();
    assertEqual(info.pulsesPerRev, 1000);
    assertEqual(info.encoderLines, 4000);
    assertEqual(info.encoderType, 48);
    assertEqual(info.paritySetting, 0);
    assertEqual(info.busVoltage, 48);
  });
});

await test('监控快照中的位置换算为毫米', async () => {
  await withMockDriver({}, async ({ driver, transport }) => {
    transport.device.setCounts(2500);
    const monitor = await driver.readMonitor();
    assertEqual(monitor.feedbackPosition, 2500);
    assertEqual(monitor.positionMm, 10); // 2500/1000*4
  });
});

/* ==========================================================================
 * 电阻采集模块（R-X08，8 通道）
 * ========================================================================== */

async function withResistanceDriver(options, run) {
  const device = new MockResistanceDevice({ slaveId: options.slaveId ?? 2, mode: options.mode ?? 'full' });
  const transport = new MockResistanceTransport({ device });
  const master = new ModbusMaster(transport, { timeoutMs: 120, retries: 0 });
  master.attach();
  await transport.open({ baudRate: 9600, parity: 'none', stopBits: 1 });
  const driver = new ResistanceModuleDriver({
    master,
    slaveId: options.slaveId ?? 2,
    modelChannels: options.modelChannels ?? 0,
  });
  try {
    await run({ transport, master, driver, device });
  } finally {
    await transport.close();
    master.detach();
  }
}

await test('电阻模块请求帧与手册一致（站号 2 为 05 5E，站号 1 为 05 6D）', () => {
  const slave2 = buildReadHoldingRequest({ slaveId: 2, startAddress: ResistanceRegisters.START_ADDRESS, quantity: ResistanceRegisters.TOTAL_REGISTERS });
  assertEqual(toHex(slave2), '02 03 06 A4 00 10 05 5E');
  const slave1 = buildReadHoldingRequest({ slaveId: 1, startAddress: ResistanceRegisters.START_ADDRESS, quantity: ResistanceRegisters.TOTAL_REGISTERS });
  assertEqual(toHex(slave1), '01 03 06 A4 00 10 05 6D');
});

await test('电阻模块解析 8 通道应答（手册示例：CH0=8217.6Ω，CH7=0.5Ω）', () => {
  // 手册示例数据：CH0 = 0x00014100，CH1~CH6 = 0，CH7 = 0x00000005
  const data = new Uint8Array(32);
  data.set([0x00, 0x01, 0x41, 0x00], 0);
  data.set([0x00, 0x00, 0x00, 0x05], 28);
  const channels = decodeChannelsFromBytes(data);
  assertEqual(channels.length, 8);
  assertEqual(channels[0].raw, 0x00014100);
  assertEqual(channels[0].ohms, 8217.6);
  assertEqual(channels[7].raw, 5);
  assertEqual(channels[7].ohms, 0.5);
  assertEqual(formatOhms(channels[7].ohms), '0.50 Ω');
  assertEqual(channelAddress(0), 0x06A4);
  assertEqual(channelAddress(7), 0x06B2);
});

await test('电阻模块应答帧整体 CRC（自洽数据）', () => {
  const data = new Uint8Array(32);
  data.set([0x00, 0x01, 0x41, 0x00], 0);
  data.set([0x00, 0x00, 0x00, 0x05], 28);
  const frame = withCrc(new Uint8Array([0x01, 0x03, 0x20, ...data]));
  assertEqual(frame.length, 37);
  assert(isCrcValid(frame), 'CRC 应通过');
  // 手册正文写的 CRC 是 72 EA，但与其列出的数据不自洽；按数据计算应为 B2 E9
  assertEqual(toHex(frame.slice(-2)), 'B2 E9');
});

await test('电阻模块驱动读全部 8 通道（8 路型号）', async () => {
  await withResistanceDriver({ mode: 'full', modelChannels: 8 }, async ({ driver, device }) => {
    device.setChannel(0, 8217.6);
    device.setChannel(3, 123.4);
    device.setChannel(7, 0.5);
    const snapshot = await driver.readChannels();
    assertEqual(snapshot.channels.length, 8);
    assertEqual(snapshot.channelCount, 8);
    assertEqual(snapshot.complete, true);
    assertEqual(snapshot.channels[0].ohms.toFixed(1), '8217.6');
    assertEqual(snapshot.channels[3].ohms.toFixed(1), '123.4');
    assertEqual(snapshot.channels[7].ohms.toFixed(1), '0.5');
  });
});

await test('单路型号：请求 2 个寄存器，返回 1 个通道即为完整', async () => {
  await withResistanceDriver({ mode: 'firstOnly', modelChannels: 1 }, async ({ driver, device }) => {
    device.setChannel(0, 500.0);
    assertEqual(driver.requestQuantity, 2);
    assertEqual(toHex(driver.buildReadRequest().adu), '02 03 06 A4 00 02 85 53');
    const snapshot = await driver.readChannels();
    assertEqual(snapshot.channelCount, 1);
    assertEqual(snapshot.expectedChannels, 1);
    assertEqual(snapshot.complete, true);
    assertEqual(snapshot.registerCount, 2);
    assertEqual(snapshot.channels[0].ohms.toFixed(1), '500.0');
  });
});

await test('配置为 8 路但设备只回 1 路时判定不完整', async () => {
  await withResistanceDriver({ mode: 'firstOnly', modelChannels: 8 }, async ({ driver, device }) => {
    device.setChannel(0, 100.0);
    const snapshot = await driver.readChannels();
    assertEqual(snapshot.channelCount, 1);
    assertEqual(snapshot.expectedChannels, 8);
    assertEqual(snapshot.complete, false);
  });
});

await test('自动识别型号：按实际返回长度判定，不误报', async () => {
  await withResistanceDriver({ mode: 'firstOnly', modelChannels: 0 }, async ({ driver, device }) => {
    device.setChannel(0, 250.0);
    const snapshot = await driver.readChannels();
    assertEqual(snapshot.channelCount, 1);
    assertEqual(snapshot.expectedChannels, 1);
    assertEqual(snapshot.complete, true);
    assertEqual(driver.requestQuantity, 16, '自动模式按 8 路请求');
  });
});

await test('宽松解析：从站少回字节时不抛错，严格解析会抛错', async () => {
  const frame = withCrc(new Uint8Array([0x02, 0x03, 0x04, 0x00, 0x00, 0x00, 0x00]));
  const loose = parseReadHoldingAny(frame, { slaveId: 2 });
  assertEqual(loose.registerCount, 2);
  let threw = false;
  try {
    parseReadHoldingResponse(frame, { slaveId: 2, quantity: 16 });
  } catch {
    threw = true;
  }
  assert(threw, '严格解析应当抛错');
});

await test('电阻模块数据长度非法时抛错', () => {
  let threw = false;
  try {
    decodeChannelsFromBytes(new Uint8Array([0x00, 0x01, 0x02]));
  } catch {
    threw = true;
  }
  assert(threw, '3 字节数据应抛错');
});

await test('电阻模块字序可切换 + 通道号解析', () => {
  const words = [0x0001, 0x4100];
  const highFirst = decodeChannelsFromWords(words, { wordOrder: 'highFirst' });
  assertEqual(highFirst[0].raw, 0x00014100);
  const lowFirst = decodeChannelsFromWords(words, { wordOrder: 'lowFirst' });
  assertEqual(lowFirst[0].raw, 0x41000001);
  assertEqual(parseChannelIndex('CH3'), 3);
  assertEqual(parseChannelIndex('7'), 7);
  assertEqual(parseChannelIndex(0), 0);
  assertEqual(parseChannelIndex('8'), null);
});

/* ==========================================================================
 * Y201 数字重量变送器
 * ========================================================================== */

async function withY201(options, run) {
  const device = new MockY201Device({ slaveId: options.slaveId ?? 1, divisionCode: options.divisionCode ?? 6 });
  const transport = new MockY201Transport({ device });
  const master = new ModbusMaster(transport, { timeoutMs: 150, retries: 0 });
  master.attach();
  await transport.open({ baudRate: 9600, parity: 'none', stopBits: 1 });
  const driver = new Y201Driver({ master, slaveId: options.slaveId ?? 1 });
  try {
    await run({ transport, master, driver, device });
  } finally {
    await transport.close();
    master.detach();
  }
}

await test('Y201 读毛重请求帧与手册一致（01 03 00 50 00 02 C4 1A）', () => {
  const adu = buildReadHoldingRequest({ slaveId: 1, startAddress: Y201Registers.GROSS_WEIGHT, quantity: 2 });
  assertEqual(toHex(adu), '01 03 00 50 00 02 C4 1A');
});

await test('Y201 32 位补码解码与分度换算', () => {
  // 手册：FF FF FF BA = -70；FF FF FE C9 = -311
  assertEqual(joinY201Int32(0xffff, 0xffba), -70);
  assertEqual(joinY201Int32(0xffff, 0xfec9), -311);
  assertEqual(joinY201Int32(0x0000, 0x0084), 132);
  const [high, low] = splitY201(-311);
  assertEqual(joinY201Int32(high, low), -311);
  assertEqual(divisionToStep(6), 0.01);
  assertEqual(divisionToStep(9), 0.1);
  assertEqual(divisionToStep(12), 1);
  const weight = decodeWeight([0xffff, 0xffba], 6);
  assertEqual(weight.raw, -70);
  assertEqual(Number(weight.kg.toFixed(2)), -0.7);
  assertEqual(weight.text, '-0.70 kg');
  assertEqual(formatWeight(1.234, 0.001), '1.234 kg');
});

await test('Y201 驱动读重量与设置（模拟设备）', async () => {
  await withY201({ divisionCode: 6 }, async ({ driver, device }) => {
    device.setWeightKg(1.23);
    const weight = await driver.readWeight();
    assertEqual(weight.raw, 123);
    assertEqual(Number(weight.kg.toFixed(2)), 1.23);
    assertEqual(weight.divisionCode, 6);

    const settings = await driver.readSettings();
    assertEqual(settings.divisionCode, 6);
    assertEqual(settings.sensorRange, 10000);
    assertEqual(settings.maxCapacity, 10000);
  });
});

await test('Y201 支持负重量（补码）', async () => {
  await withY201({ divisionCode: 6 }, async ({ driver, device }) => {
    device.setWeightKg(-0.7);
    const weight = await driver.readWeight();
    assertEqual(weight.raw, -70);
    assertEqual(Number(weight.kg.toFixed(2)), -0.7);
  });
});

await test('模拟总线：三台设备按站号各自应答', async () => {  const cl257r = new MockCl257rDevice({ slaveId: 3 });
  const resistance = new MockResistanceDevice({ slaveId: 2, mode: 'firstOnly' });
  const y201 = new MockY201Device({ slaveId: 1, divisionCode: 6 });
  y201.setWeightKg(2.5);
  const bus = new MockBusTransport({ devices: [cl257r, resistance, y201] });
  const master = new ModbusMaster(bus, { timeoutMs: 200, retries: 0 });
  master.attach();
  await bus.open({ baudRate: 9600, parity: 'none', stopBits: 1 });
  try {
    const stepper = new Cl257rDriver({ master, slaveId: 3 });
    const resistanceDriver = new ResistanceModuleDriver({ master, slaveId: 2, modelChannels: 1 });
    const weightDriver = new Y201Driver({ master, slaveId: 1 });

    const status = await stepper.readStatus();
    assertEqual(status.raw, 0x0011);
    const channels = await resistanceDriver.readChannels();
    assertEqual(channels.channelCount, 1);
    const weight = await weightDriver.readWeight();
    assertEqual(Number(weight.kg.toFixed(2)), 2.5);

    // 不存在的站号：应当超时
    let threw = false;
    try {
      await master.readHoldingRegisters(9, 0x0b07, 1, { timeoutMs: 80, retries: 0 });
    } catch (error) {
      threw = error instanceof ModbusTimeoutError;
    }
    assert(threw, '不存在的站号应超时');
  } finally {
    await bus.close();
    master.detach();
  }
});

/* ==========================================================================
 * 运动控制与工艺换算
 * ========================================================================== */

async function withStepper(run) {
  const device = new MockCl257rDevice({ slaveId: 3 });
  const transport = new MockTransport({ device, latencyMs: 3 });
  const master = new ModbusMaster(transport, { timeoutMs: 300, retries: 0 });
  master.attach();
  await transport.open({ baudRate: 9600, parity: 'none', stopBits: 1 });
  const driver = new Cl257rDriver({ master, slaveId: 3 });
  try {
    await run({ driver, device });
  } finally {
    device.stopSimulatedMotion();
    await transport.close();
    master.detach();
  }
}

await test('运动：相对定位到指定指令数', async () => {
  await withStepper(async ({ driver }) => {
    await driver.startRelativeMove(1000, { speed: 600, accel: 0, decel: 0 });
    const status = await driver.waitInPosition({ timeoutMs: 5000, pollMs: 60 });
    assert(status.inPosition, '到位位应为 1');
    const monitor = await driver.readMonitor();
    assertEqual(monitor.feedbackPosition, 1000);
  });
});

await test('运动：绝对定位 + 位置清零', async () => {
  await withStepper(async ({ driver }) => {
    await driver.startAbsoluteMove(500, { speed: 600, accel: 0, decel: 0 });
    await driver.waitInPosition({ timeoutMs: 5000, pollMs: 60 });
    let monitor = await driver.readMonitor();
    assertEqual(monitor.feedbackPosition, 500);
    await driver.clearPosition();
    await sleep(120);
    monitor = await driver.readMonitor();
    assertEqual(monitor.feedbackPosition, 0);
  });
});

await test('运动：回零后位置为 0 且回零完成位为 1', async () => {
  await withStepper(async ({ driver, device }) => {
    device.setCounts(2500);
    await driver.home();
    const status = await driver.waitHomingDone({ timeoutMs: 6000, pollMs: 60 });
    assert(status.homingDone, '回零完成位应为 1');
    const monitor = await driver.readMonitor();
    assertEqual(monitor.feedbackPosition, 0);
  });
});

await test('运动：停止指令可中断运动', async () => {
  await withStepper(async ({ driver }) => {
    await driver.startRelativeMove(20000, { speed: 600, accel: 0, decel: 0 });
    await sleep(150);
    await driver.stop();
    await driver.waitInPosition({ timeoutMs: 3000, pollMs: 60 });
    const monitor = await driver.readMonitor();
    assert(monitor.feedbackPosition > 0 && monitor.feedbackPosition < 20000,
      `停止后位置应在 0~20000 之间，实际 ${monitor.feedbackPosition}`);
  });
});

await test('工艺换算：mm ↔ 指令数', () => {
  assertEqual(mmToCounts(4, { pulsesPerRev: 1000, leadMm: 4 }), 1000);
  assertEqual(mmToCounts(0.1, { pulsesPerRev: 1000, leadMm: 4 }), 25);
  assertEqual(countsToMm(1250, { pulsesPerRev: 1000, leadMm: 4 }), 5);
  assertEqual(PROCESS_DEFAULTS.pulsesPerRev, 1000);
  assert(PROCESS_DEFAULTS.maxTravelMm > PROCESS_DEFAULTS.safeMarginMm, '行程上限应大于安全余量');
});

await test('帧间隔：相邻两帧之间至少留出 interFrameGapMs', async () => {
  const device = new MockCl257rDevice({ slaveId: 3 });
  const transport = new MockTransport({ device, latencyMs: 1 });
  const writeTimes = [];
  const originalWrite = transport.write.bind(transport);
  transport.write = async (bytes) => {
    writeTimes.push(Date.now());
    await originalWrite(bytes);
  };
  const master = new ModbusMaster(transport, { timeoutMs: 300, retries: 0, interFrameGapMs: 30 });
  master.attach();
  await transport.open({ baudRate: 9600, parity: 'none', stopBits: 1 });
  try {
    const driver = new Cl257rDriver({ master, slaveId: 3 });
    await driver.readStatus();
    await driver.readStatus();
    assertEqual(writeTimes.length, 2);
    const gap = writeTimes[1] - writeTimes[0];
    assert(gap >= 30, `两帧间隔应 ≥ 30 ms，实际 ${gap} ms`);
  } finally {
    await transport.close();
    master.detach();
  }
});

await test('超时后迟到的应答被丢弃，不污染下一帧', async () => {
  const { SerialTransportBase } = await import('../js/transport/transport.js');
  const { withCrc } = await import('../js/core/modbus/crc16.js');

  class LateTransport extends SerialTransportBase {
    #open = false;
    constructor(delayMs) {
      super();
      this.delayMs = delayMs;
    }
    get isOpen() { return this.#open; }
    get info() { return { kind: 'fake', label: '迟到应答' }; }
    async open() { this.#open = true; }
    async close() { this.#open = false; }
    async write() {
      setTimeout(() => {
        this.emitData(withCrc(new Uint8Array([3, 0x03, 0x02, 0x00, 0x11])));
      }, this.delayMs);
    }
  }

  const transport = new LateTransport(120);
  const master = new ModbusMaster(transport, { timeoutMs: 60, retries: 0, interFrameGapMs: 5 });
  master.attach();
  await transport.open({ baudRate: 9600 });
  try {
    let threw = false;
    try {
      await master.readHoldingRegisters(3, 0x0b07, 1);
    } catch {
      threw = true;
    }
    assert(threw, '第一次请求应超时');
    await sleep(220);
    const stats = master.stats;
    assert(stats.discarded >= 1, `迟到帧应被丢弃，discarded=${stats.discarded}`);
    assertEqual(stats.responses, 0);
  } finally {
    await transport.close();
    master.detach();
  }
});

await test('0x10 写多个寄存器：帧与解析', async () => {
  const adu = buildWriteMultipleRequest({ slaveId: 3, startAddress: 0x1030, values: [25, 0] });
  assertEqual(toHex(adu), toHex(withCrc(new Uint8Array([3, 0x10, 0x10, 0x30, 0, 2, 4, 0, 25, 0, 0]))));
  const response = withCrc(new Uint8Array([3, 0x10, 0x10, 0x30, 0, 2]));
  const parsed = parseWriteMultipleResponse(response, { slaveId: 3 });
  assertEqual(parsed.address, 0x1030);
  assertEqual(parsed.quantity, 2);
});

await test('驱动器 32 位参数用 0x10 写（目标位置）', async () => {
  await withStepper(async ({ driver }) => {
    await driver.writeU32(R.targetPosition, 25);
    const words = await driver.readRegisters(R.targetPosition, 2);
    assertEqual(words[0] | (words[1] << 16), 25);
  });
});

await test('急停指令：控制字 Bit6 立刻停止运动', async () => {
  await withStepper(async ({ driver }) => {
    await driver.startRelativeMove(20000, { speed: 600, accel: 0, decel: 0 });
    await sleep(120);
    await driver.emergencyStop();
    await sleep(150);
    const status = await driver.readStatus({ timeoutMs: 300, retries: 0 });
    assert(!status.running, '急停后运行位应为 0');
  });
});

console.log('CL257R / 电阻模块 核心自测');
console.log(results.join('\n'));
console.log(`\n共 ${results.length} 项，失败 ${failures} 项`);
process.exit(failures === 0 ? 0 : 1);
