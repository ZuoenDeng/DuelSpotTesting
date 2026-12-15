/**
 * 组合根（Composition Root）。
 *
 * 设计要点（按现场要求）：
 *  - 通信参数（9600 8N1、站号 1/2/3）出厂固定，界面不提供修改入口；
 *  - 一条 485 总线上三台从机：重量变送器 #1、电阻模块 #2、步进驱动器 #3；
 *  - 「连接」后逐台探测，任何一台失联都会弹窗提示并给出处置方案
 *    （重试失联设备 / 仅使用在线设备 / 查看日志）。
 */
import { StateStore } from './ui/state-store.js';
import { Toast } from './ui/toast.js';
import { MainView } from './ui/main-view.js';
import { Drawer } from './ui/drawer.js';
import { Modal } from './ui/modal.js';
import { ConnectionPanel } from './ui/panels/connection-panel.js';
import { MonitorPanel } from './ui/panels/monitor-panel.js';
import { LogPanel } from './ui/panels/log-panel.js';
import { RingLog } from './core/log/ring-log.js';
import { ModbusMaster } from './core/modbus/master.js';
import { describeFrame } from './core/modbus/rtu.js';
import { toHex } from './core/utils.js';
import { WebSerialTransport } from './transport/web-serial-transport.js';
import { MockCl257rDevice } from './transport/mock-transport.js';
import { MockResistanceDevice } from './transport/mock-resistance-transport.js';
import { MockY201Device } from './transport/mock-y201-transport.js';
import { MockBusTransport } from './transport/mock-bus-transport.js';
import { Cl257rDriver, describeCommError } from './driver/cl257r-driver.js';
import { ResistanceModuleDriver } from './driver/resistance-driver.js';
import { Y201Driver } from './driver/y201-driver.js';
import { STATUS_BIT_LABELS } from './driver/cl257r-codec.js';
import { R } from './driver/cl257r-registers.js';
import {
  FIXED_SERIAL,
  FIXED_DEVICES,
  DEVICE_ORDER,
  DEVICE_TIPS,
  describeFixedSerial,
} from './config/device-config.js';
import { PROCESS_DEFAULTS, mmToCounts, countsToMm } from './config/process-config.js';
import {
  loadRecords,
  appendRecord,
  recordsToCsv,
  downloadCsv,
  nextSeq,
} from './data/records-store.js';

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

// 构建标识：用于确认浏览器加载的是最新 JS（缓存排查用）
const APP_BUILD = '2026-12-14 10:00 · 运动起点修正';

const SETTINGS_KEY = 'cl257r.web.settings.v2';
const STATUS_KEYS = ['inPosition', 'homingDone', 'running', 'fault', 'enabled', 'positiveLimit', 'negativeLimit'];
const RETRY_OFFLINE_MS = 5000;

const statusText = (status) => STATUS_BIT_LABELS
  .filter((item) => status?.[STATUS_KEYS[item.bit]])
  .map((item) => item.label)
  .join('、') || '无位有效';

function loadSettings() {
  try {
    return JSON.parse(localStorage.getItem(SETTINGS_KEY) ?? '{}');
  } catch {
    return {};
  }
}

function saveSettings(settings) {
  try {
    localStorage.setItem(SETTINGS_KEY, JSON.stringify(settings));
  } catch {
    // 隐私模式下可能不可用
  }
}

class AppController {
  #store;
  #log;
  #toast;
  #mainView;
  #drawer = null;
  #modal = null;
  #panels = {};
  #actions = null;

  #port = null;
  #portLabel = '';
  #transport = null;
  #master = null;
  #stepper = null;
  #resistance = null;
  #weight = null;

  #pollTimer = null;
  #polling = false;
  #motionBusy = false;
  #testTimer = null;
  #jogActive = false;
  #jogTimer = null;
  #collisionStop = false;
  #safetyTimer = null;
  #failures = { stepper: 0, resistance: 0, weight: 0 };
  #skipUntil = { stepper: 0, resistance: 0, weight: 0 };

  constructor({ store, log, toast, mainView, modal }) {
    this.#store = store;
    this.#log = log;
    this.#toast = toast;
    this.#mainView = mainView;
    this.#modal = modal;
  }

  get actions() {
    return this.#actions;
  }

  openDrawer(tab = 'connection') {
    this.#drawer?.open(tab);
  }

  /* ------------------------------ 初始化 ---------------------------------- */

  async init() {
    this.#drawer = new Drawer({
      root: document.getElementById('drawer'),
      mask: document.getElementById('drawerMask'),
      onClose: () => {},
    });
    this.#drawer.mount();
    this.#modal.mount();

    this.#actions = this.#createActions();

    this.#panels.connection = new ConnectionPanel({ actions: this.#actions, toast: this.#toast });
    this.#panels.monitor = new MonitorPanel({ actions: this.#actions });
    this.#panels.log = new LogPanel({ actions: this.#actions, log: this.#log });

    this.#panels.connection.mount(document.getElementById('paneConnection'));
    this.#panels.monitor.mount(document.getElementById('paneMonitor'));
    this.#panels.log.mount(document.getElementById('paneLog'));

    this.#mainView.mount();

    this.#store.subscribe((state) => {
      this.#panels.connection.render(state);
      this.#panels.monitor.render(state);
      this.#mainView.renderComm({ connection: state.connection, monitor: state.monitor, extras: state.extras });
      this.#mainView.render(state);
    });

    this.#appendLog('info', null, '界面构建：' + APP_BUILD);
    this.#appendLog('info', null, '界面已启动；点击右上角「RS-485 未连接」打开设备面板');
    this.#appendLog('info', null, `固定通信参数：${describeFixedSerial()}；站号：重量 1 / 电阻 2 / 步进 3`);

    if (!WebSerialTransport.isSupported()) {
      this.#toast.show('当前浏览器不支持 Web Serial，请用 Chrome/Edge 打开；也可点「模拟设备」验证界面', { duration: 4200 });
      this.#appendLog('info', null, '当前浏览器不支持 Web Serial（需 Chrome/Edge 89+ 且通过 http://localhost 访问）');
    } else {
      await this.#restoreGrantedPort();
    }
  }

  /* ------------------------------ 动作集合 -------------------------------- */

  #createActions() {
    return {
      selectPort: () => this.selectPort(),
      useMock: () => this.useMock(),
      connect: () => this.connect(),
      disconnect: () => this.disconnect(),
      reconnectAll: () => this.reconnectAll(),
      reconnectDevice: (key) => this.reconnectDevice(key),
      toggleIgnoreDevice: (key) => this.toggleIgnoreDevice(key),
      selfTest: () => this.selfTest(),
      setPolling: (enabled) => this.setPolling(enabled),
      setPollInterval: (ms) => this.setPollInterval(ms),
      setCalibration: (patch) => this.setCalibration(patch),
      // 工艺参数
      adjustTravel: (delta) => this.adjustTravel(delta),
      setStepMm: (value) => this.setStepMm(value),
      setTravel: (value) => this.setTravelValue(value),
      stepTravel: (sign) => this.adjustTravel(sign * 0.01),
      adjustForce: (delta) => this.adjustForce(delta),
      zeroForce: () => this.setForceValue(0),
      setForce: (value) => this.setForceValue(value),
      setHold: (value) => this.setHoldValue(value),
      adjustHold: (delta) => this.adjustHold(delta),
      zeroHold: () => this.setHoldValue(0),
      saveConditions: () => this.saveConditions(),
      browseRecords: () => this.browseRecords(),
      // 运动控制
      jogUp: () => this.jog(1),
      jogDown: () => this.jog(-1),
      jogStart: (direction) => this.jogStart(direction),
      jogStop: () => this.jogStop(),
      zeroAxis: () => this.zeroAxis(),
      homing: () => this.zeroAxis(),
      stopMotion: () => this.stopMotion(),
      emergencyStop: () => this.emergencyStop(),
      // 测试流程
      startTest: () => this.startTest(),
      readMotionParams: () => this.readMotionParams(),
      writeMotionParams: (params) => this.writeMotionParams(params),
      writeSoftLimits: (params) => this.writeSoftLimits(params),
      clearLogs: () => this.#log.clear(),
      toggleDrawer: (tab) => this.#drawer.toggle(tab),
      openTab: (tab) => this.#drawer.open(tab),
      toast: (message) => this.#toast.show(message),
    };
  }

  /* ------------------------------ 串口选择 -------------------------------- */

  async #restoreGrantedPort() {
    try {
      const ports = await WebSerialTransport.getGrantedPorts();
      if (ports.length === 0) return;
      const port = ports[0];
      this.#port = port;
      this.#portLabel = WebSerialTransport.describePort(port).label;
      this.#store.patch({ connection: { portLabel: this.#portLabel } });
      this.#appendLog('info', null, `已恢复浏览器授权过的串口：${this.#portLabel}`);
    } catch (err) {
      this.#appendLog('info', null, `恢复串口授权失败：${err.message}`);
    }
  }

  async selectPort() {
    try {
      const port = await WebSerialTransport.requestPort();
      this.#port = port;
      this.#portLabel = WebSerialTransport.describePort(port).label;
      this.#store.patch({ connection: { portLabel: this.#portLabel, transportKind: 'serial' } });
      this.#appendLog('info', null, `已选择串口：${this.#portLabel}`);
      this.#toast.show(`已选择：${this.#portLabel}`);
    } catch (err) {
      if (err?.name !== 'NotFoundError') this.#toast.show(`选择串口失败：${err.message ?? err}`);
    }
  }

  useMock() {
    if (this.#store.get().connection.status === 'connected') {
      this.#toast.show('请先断开连接');
      return;
    }
    this.#store.patch({ connection: { transportKind: 'mock' } });
    this.#appendLog('info', null, '已切换到模拟设备（三台从机均为虚拟设备）');
    this.#toast.show('已切换为模拟设备，点击「连接」');
  }

  /* ------------------------------ 连接管理 -------------------------------- */

  #transportKind() {
    return this.#store.get().connection.transportKind;
  }

  #createTransport() {
    if (this.#transportKind() === 'mock') {
      const stepper = new MockCl257rDevice({ slaveId: FIXED_DEVICES.stepper.slaveId });
      const resistance = new MockResistanceDevice({
        slaveId: FIXED_DEVICES.resistance.slaveId,
        mode: FIXED_DEVICES.resistance.modelChannels === 8 ? 'full' : 'firstOnly',
      });
      const weight = new MockY201Device({
        slaveId: FIXED_DEVICES.weight.slaveId,
        divisionCode: FIXED_DEVICES.weight.divisionCode,
      });
      resistance.setChannel(0, 12.4);
      weight.setWeightKg(-2.34); // 现场下压为负读数：取反后界面显示 +2.34
      return new MockBusTransport({ devices: [weight, resistance, stepper], latencyMs: 6 });
    }
    if (!this.#port) throw new Error('尚未选择串口设备');
    return new WebSerialTransport(this.#port, this.#portLabel);
  }

  async connect() {
    const { connection } = this.#store.get();
    if (this.#transport?.isOpen) return;
    if (connection.transportKind === 'serial' && !this.#port) {
      this.#toast.show('请先点击「选择串口…」授权串口设备');
      this.#drawer.open('connection');
      return;
    }

    this.#store.patch({ connection: { status: 'connecting', error: '' } });
    this.#appendLog('info', null,
      `开始连接：${connection.transportKind === 'mock' ? '模拟设备' : this.#portLabel}，${describeFixedSerial()}，` +
      `站号 重量 ${FIXED_DEVICES.weight.slaveId} / 电阻 ${FIXED_DEVICES.resistance.slaveId} / 步进 ${FIXED_DEVICES.stepper.slaveId}`);

    try {
      const transport = this.#createTransport();
      const master = new ModbusMaster(transport, {
        timeoutMs: FIXED_SERIAL.timeoutMs,
        retries: FIXED_SERIAL.retries,
      });
      this.#bindMasterEvents(master);
      master.attach();
      await transport.open({ ...FIXED_SERIAL });
      // 总线刚打开时设备/适配器需要短暂稳定，避免首帧丢失被误判离线
      await sleep(300);

      this.#transport = transport;
      this.#master = master;
      this.#stepper = new Cl257rDriver({
        master,
        slaveId: FIXED_DEVICES.stepper.slaveId,
        pulsesPerRev: this.#store.get().calibration.pulsesPerRev,
        leadMm: this.#store.get().calibration.leadMm,
      });
      this.#resistance = new ResistanceModuleDriver({
        master,
        slaveId: FIXED_DEVICES.resistance.slaveId,
        modelChannels: FIXED_DEVICES.resistance.modelChannels,
      });
      this.#weight = new Y201Driver({ master, slaveId: FIXED_DEVICES.weight.slaveId, weightSign: -1 });

      this.#resetDeviceStatus();
      const results = await this.#probeAll();
      const online = results.filter((item) => item.online).length;
      this.#appendLog('info', null,
        `设备探测：${online}/${results.length} 在线（${results.map((item) => `${FIXED_DEVICES[item.key].short}${item.online ? '✔' : '✘'}`).join(' ')}）`);
      this.#store.patch({ connection: { status: 'connected', connectedAt: Date.now(), error: '' }, stats: master.stats });

      if (online === 0) {
        this.#store.patch({ connection: { status: 'error', error: '串口已打开，但三台从机均无响应' } });
        this.#notifyOffline(results.filter((item) => !item.online), {
          title: '三台从机均无响应',
          message: `串口（${connection.transportKind === 'mock' ? '模拟设备' : this.#portLabel}）已打开，但站号 1/2/3 都没有应答。请先检查接线与供电。`,
          includeRetryAll: true,
        });
        return;
      }

      await this.#refreshAll(true);
      this.#startPolling();

      const offline = results.filter((item) => !item.online);
      if (offline.length) {
        this.#notifyOffline(offline, {
          title: '有从机未响应',
          message: '其余设备已开始工作；可重试失联设备，或仅使用在线设备继续。',
          includeRetryAll: true,
        });
      } else {
        this.#toast.show('三台从机均连接成功');
      }

      this.selfTest();
    } catch (err) {
      await this.#closeTransport();
      const message = describeCommError(err);
      this.#store.patch({ connection: { status: 'error', error: message } });
      this.#appendLog('err', null, `连接失败：${message}`);
      this.#modal.show({
        title: '连接失败',
        message,
        actions: [
          { label: '重试', primary: true, onClick: () => this.connect() },
          { label: '选择串口', onClick: () => this.selectPort() },
          { label: '查看日志', onClick: () => this.#drawer.open('log') },
          { label: '关闭' },
        ],
      });
    }
  }

  /** 逐台探测三台从机，返回 [{key, online, detail, ms}] */
  async #probeAll() {
    const results = [];
    // 首帧偶发丢失：失败后隔一小段再试一次，仍失败才判离线
    const probe = async (key, action) => {
      const startedAt = Date.now();
      let lastError = null;
      for (let attempt = 0; attempt < 2; attempt += 1) {
        try {
          const detail = await action();
          results.push({ key, online: true, detail, ms: Date.now() - startedAt });
          this.#setDeviceStatus(key, { state: 'online', detail, error: '', at: Date.now() });
          this.#failures[key] = 0;
          this.#skipUntil[key] = 0;
          return;
        } catch (err) {
          lastError = err;
          if (attempt === 0) await sleep(150);
        }
      }
      const error = describeCommError(lastError);
      results.push({ key, online: false, detail: error, ms: Date.now() - startedAt });
      this.#setDeviceStatus(key, { state: 'offline', detail: '', error, at: Date.now() });
    };

    if (this.#stepper) {
      await probe('stepper', async () => {
        const status = await this.#stepper.readStatus({ timeoutMs: 500, retries: 1 });
        return `状态字 0x${status.raw.toString(16).toUpperCase().padStart(4, '0')}（${statusText(status)}）`;
      });
    }
    if (this.#resistance) {
      await probe('resistance', async () => {
        const snapshot = await this.#resistance.readChannels({ timeoutMs: 500, retries: 1 });
        return snapshot.channels.map((item) => `CH${item.index}=${item.ohms.toFixed(1)} Ω`).join('　') || '无数据';
      });
    }
    if (this.#weight) {
      await probe('weight', async () => {
        const weight = await this.#weight.readWeight({ timeoutMs: 500, retries: 1 });
        return `${weight.text}（原始 ${weight.raw}，分度 ${weight.divisionText}）`;
      });
    }
    return results;
  }

  /** 失联弹窗：重试 / 仅用在线设备 / 查看日志 */
  #notifyOffline(offline, { title, message, includeRetryAll }) {
    if (!offline.length) return;
    const items = offline.map((item) => ({
      text: `${FIXED_DEVICES[item.key].label}（站号 ${FIXED_DEVICES[item.key].slaveId}）无响应`,
      tip: `${item.detail ?? ''}　${DEVICE_TIPS[item.key] ?? ''}`,
      tone: 'danger',
    }));
    this.#modal.show({
      title,
      message,
      items,
      actions: [
        ...(includeRetryAll ? [{ label: '重试失联设备', primary: true, onClick: () => this.reconnectAll() }] : []),
        { label: '仅使用在线设备', onClick: () => this.#ignoreOffline() },
        { label: '查看日志', onClick: () => this.#drawer.open('log') },
        { label: '关闭' },
      ],
    });
  }

  async reconnectAll() {
    if (!this.#master) {
      this.#toast.show('请先连接串口');
      return;
    }
    const results = await this.#probeAll();
    const offline = results.filter((item) => !item.online);
    if (offline.length) {
      this.#notifyOffline(offline, {
        title: '仍有从机无响应',
        message: '请按提示检查对应设备的供电与 485 接线后再试。',
        includeRetryAll: true,
      });
    } else {
      this.#toast.show('三台从机均已在线');
      await this.#refreshAll(true);
    }
  }

  async reconnectDevice(key) {
    if (!this.#master) return;
    try {
      const detail = await this.#probeOne(key);
      this.#setDeviceStatus(key, { state: 'online', detail, error: '', at: Date.now() });
      this.#failures[key] = 0;
      this.#skipUntil[key] = 0;
      this.#toast.show(`${FIXED_DEVICES[key].short} 已恢复`);
      this.#appendLog('info', null, `${FIXED_DEVICES[key].short} 重连成功`);
    } catch (err) {
      const error = describeCommError(err);
      this.#setDeviceStatus(key, { state: 'offline', detail: '', error, at: Date.now() });
      this.#skipUntil[key] = Date.now() + RETRY_OFFLINE_MS;
      this.#notifyOffline([{ key, detail: error }], {
        title: `${FIXED_DEVICES[key].short} 仍未响应`,
        message: '可继续检查接线后重试，或忽略该设备只用其余设备工作。',
        includeRetryAll: true,
      });
    }
  }

  #probeOne(key) {
    if (key === 'stepper') {
      return this.#stepper.readStatus({ timeoutMs: 300, retries: 1 }).then((status) =>
        `状态字 0x${status.raw.toString(16).toUpperCase().padStart(4, '0')}（${statusText(status)}）`);
    }
    if (key === 'resistance') {
      return this.#resistance.readChannels({ timeoutMs: 300, retries: 1 }).then((snapshot) =>
        snapshot.channels.map((item) => `CH${item.index}=${item.ohms.toFixed(1)} Ω`).join('　'));
    }
    return this.#weight.readWeight({ timeoutMs: 300, retries: 1 }).then((weight) =>
      `${weight.text}（原始 ${weight.raw}）`);
  }

  toggleIgnoreDevice(key) {
    const current = this.#store.get().deviceStatus?.[key];
    if (current?.state === 'ignored') {
      this.#setDeviceStatus(key, { state: 'offline', detail: '', error: '已重新启用，等待重连' });
      this.reconnectDevice(key);
      return;
    }
    this.#setDeviceStatus(key, { state: 'ignored', detail: '已忽略（不参与轮询）', error: '' });
    this.#appendLog('info', null, `${FIXED_DEVICES[key].short} 已忽略`);
    this.#toast.show(`${FIXED_DEVICES[key].short} 已忽略`);
  }

  #ignoreOffline() {
    for (const key of DEVICE_ORDER) {
      const state = this.#store.get().deviceStatus?.[key]?.state;
      if (state === 'offline') this.#setDeviceStatus(key, { state: 'ignored', detail: '已忽略（不参与轮询）', error: '' });
    }
  }

  /**
   * 调试用（仅模拟设备模式）：把某台从机从模拟总线移除并触发失联流程，
   * 用于验证「失联弹窗 + 处置方案」；真实设备不会走这里。
   */
  async simulateOffline(key) {
    if (!(this.#transport instanceof MockBusTransport)) {
      this.#toast.show('仅模拟设备模式下可模拟失联');
      return false;
    }
    const device = FIXED_DEVICES[key];
    if (!device) return false;
    this.#transport.removeDevice(device.slaveId);
    this.#appendLog('info', null, `[调试] 模拟 ${device.short} 失联`);
    // 触发到「掉线」阈值（当前为连续 3 次失败）
    for (let i = 0; i < 3; i += 1) this.#handleFailure(key, new Error('模拟失联'));
    return true;
  }

  #resetDeviceStatus() {
    const deviceStatus = {};
    for (const key of DEVICE_ORDER) deviceStatus[key] = { state: 'idle', detail: '', error: '', at: 0 };
    this.#store.patch({ deviceStatus });
  }

  #setDeviceStatus(key, patch) {
    const deviceStatus = { ...this.#store.get().deviceStatus };
    deviceStatus[key] = { ...(deviceStatus[key] ?? {}), ...patch };
    this.#store.patch({ deviceStatus });
  }

  async disconnect() {
    this.#stopPolling();
    if (this.#testTimer) {
      clearInterval(this.#testTimer);
      this.#testTimer = null;
    }
    if (this.#jogTimer) {
      clearTimeout(this.#jogTimer);
      this.#jogTimer = null;
    }
    this.#jogActive = false;
    this.#motionBusy = false;
    await this.#closeTransport();
    this.#store.patch({
      connection: { status: 'disconnected', error: '', connectedAt: 0 },
      monitor: null,
      deviceInfo: null,
      stats: { requests: 0, responses: 0, timeouts: 0, crcErrors: 0, exceptions: 0, retries: 0, lastRttMs: null },
      polling: { failures: 0 },
      extras: { weight: null, resistance: null, weightError: null, resistanceError: null, probe: [] },
      motion: { busy: false, phase: 'idle', message: '' },
      testRun: { phase: 'idle', message: '', pass: null, pressureKg: null, resistanceOhm: null },
    });
    this.#resetDeviceStatus();
    this.#appendLog('info', null, '已断开连接');
  }

  async #closeTransport() {
    if (this.#master) this.#master.detach();
    this.#master = null;
    this.#stepper = null;
    this.#resistance = null;
    this.#weight = null;
    if (this.#transport) {
      try {
        await this.#transport.close();
      } catch {
        // 设备已拔出时忽略
      }
    }
    this.#transport = null;
  }

  /* ------------------------------ 自检 ------------------------------------ */

  async selfTest() {
    if (!this.#stepper || !this.#master) return null;
    try {
      const info = await this.#stepper.readDeviceInfo();
      if (!this.#master) return null;
      this.#store.patch({ deviceInfo: info, stats: this.#master.stats });
      this.#appendLog('info', null,
        `步进自检：每圈指令数 ${info.pulsesPerRev}，编码器线数 ${info.encoderLines}，校验设置 ${info.paritySetting}，母线 ${info.busVoltage.toFixed(1)} V`);
      return info;
    } catch (err) {
      this.#appendLog('err', null, `步进自检失败：${describeCommError(err)}`);
      return null;
    }
  }

  /* ------------------------------ 工艺参数 -------------------------------- */

  #countsParams() {
    const { calibration } = this.#store.get();
    return { pulsesPerRev: calibration.pulsesPerRev, leadMm: calibration.leadMm };
  }

  /** 当前步长（mm） */
  #stepMm() {
    const value = Number(this.#store.get().process.stepMm);
    return Number.isFinite(value) && value > 0 ? value : 0.1;
  }

  setStepMm(value) {
    const step = Math.max(0.01, Math.min(5, Number(value) || 0.1));
    this.#store.patch({ process: { ...this.#store.get().process, stepMm: step } });
    this.#persist();
  }

  /** 直接设定行程（可增可减，0~上限） */
  setTravelValue(value) {
    const travelMm = Math.max(0, Math.min(PROCESS_DEFAULTS.maxTravelMm, Number(value) || 0));
    this.#store.patch({
      process: { ...this.#store.get().process, travelMm: Math.round(travelMm * 1000) / 1000 },
    });
    this.#persist();
  }
  adjustTravel(delta) {
    const process = this.#store.get().process;
    const travelMm = Math.max(0, Math.min(PROCESS_DEFAULTS.maxTravelMm,
      Math.round((process.travelMm + (delta ?? 0.01)) * 1000) / 1000));
    this.#store.patch({ process: { ...process, travelMm } });
    this.#persist();
  }

  /** 直接设定受力（0~50 kg） */
  setForceValue(value) {
    const forceKg = Math.max(0, Math.min(50, Math.round((Number(value) || 0) * 1000) / 1000));
    this.#store.patch({ process: { ...this.#store.get().process, forceKg } });
    this.#persist();
  }
  adjustForce(delta) {
    const process = this.#store.get().process;
    const forceKg = Math.max(0, Math.min(50, Math.round((process.forceKg + delta) * 1000) / 1000));
    this.#store.patch({ process: { ...process, forceKg } });
    this.#persist();
  }

  /** 直接设定保持时间（0~99.9 s，0.1 步进） */
  setHoldValue(value) {
    const holdSec = Math.max(0, Math.min(99.9, Math.round((Number(value) || 0) * 10) / 10));
    this.#store.patch({ process: { ...this.#store.get().process, holdSec } });
    this.#persist();
  }
  adjustHold(delta) {
    const process = this.#store.get().process;
    const holdSec = Math.max(0, Math.min(99.9, Math.round((process.holdSec + delta) * 10) / 10));
    this.#store.patch({ process: { ...process, holdSec } });
    this.#persist();
  }

  saveConditions() {
    this.#persist();
    const { travelMm, forceKg, holdSec } = this.#store.get().process;
    this.#appendLog('info', null, `工艺参数已保存：行程 ${travelMm.toFixed(2)} mm，受力 ${forceKg.toFixed(3)} kg，保持 ${holdSec.toFixed(1)} 秒`);
    this.#toast.show('工艺参数已保存');
  }

  browseRecords() {
    const records = this.#store.get().records;
    if (!records.length) {
      this.#modal.show({ title: '测试数据', message: '暂无记录。完成一次测试后会自动保存。', actions: [{ label: '关闭' }] });
      return;
    }
    const items = records.slice(0, 8).map((item) => ({
      text: `#${item.seq}　${item.time}`,
      tip: `行程 ${Number(item.travelMm).toFixed(2)} mm　受力 ${Number(item.forceKg).toFixed(3)} kg　` +
        `压力 ${Number(item.pressureKg).toFixed(3)} kg　电阻 ${Number(item.resistanceOhm).toFixed(1)} Ω　` +
        `${item.pass ? '合格' : '不合格'}`,
      tone: item.pass ? '' : 'danger',
    }));
    this.#modal.show({
      title: `测试数据（共 ${records.length} 条，显示最近 ${items.length} 条）`,
      items,
      actions: [
        {
          label: '下载 CSV',
          primary: true,
          onClick: () => {
            downloadCsv(`测试记录_${new Date().toISOString().slice(0, 10)}.csv`, recordsToCsv(records));
            this.#toast.show('CSV 已开始下载');
          },
        },
        { label: '关闭' },
      ],
    });
  }

  /* ------------------------------ 运动控制 -------------------------------- */

  #setMotion(patch) {
    this.#store.patch({ motion: { ...this.#store.get().motion, ...patch } });
  }

  #ensureMotionReady() {
    if (!this.#stepper) {
      this.#toast.show('请先连接设备');
      return false;
    }
    if (this.#store.get().deviceStatus?.stepper?.state !== 'online') {
      this.#toast.show('步进驱动器不在线，无法运动');
      return false;
    }
    if (this.#motionBusy) {
      this.#toast.show('正在运动，请稍候');
      return false;
    }
    return true;
  }

  async jog(direction) {
    if (!this.#ensureMotionReady()) return;
    if (await this.#downBlockedByForce(direction)) return;
    const step = this.#stepMm();
    const mm = step * (direction > 0 ? 1 : -1);
    if (direction < 0) {
      this.#collisionStop = false;
      this.#startSafetyWatch();
    }
    try {
      await this.#moveRelative(mm, direction > 0 ? `上升 ${PROCESS_DEFAULTS.travelStepMm} mm` : `下降 ${PROCESS_DEFAULTS.travelStepMm} mm`);
    } finally {
      if (direction < 0) this.#stopSafetyWatch();
    }
  }

  /** 手动下降前检查：压力 ≥ 5 kg 拒绝下降（防撞机） */
  async #downBlockedByForce(direction) {
    if (direction >= 0) return false;
    const weight = await this.#weight?.readWeight({ timeoutMs: 300, retries: 0 }).catch(() => null);
    const force = weight?.kg ?? this.#store.get().extras?.weight?.kg ?? 0;
    if (force >= PROCESS_DEFAULTS.collisionForceKg) {
      const message = `压力 ${Number(force).toFixed(2)} kg ≥ ${PROCESS_DEFAULTS.collisionForceKg} kg，禁止继续下降`;
      this.#toast.show(message, { duration: 3000 });
      this.#appendLog('err', null, message);
      return true;
    }
    return false;
  }

  /** 长按连续运动：下发一段较长的相对定位，松开时 jogStop 发送停止 */
  async jogStart(direction) {
    if (!this.#stepper || this.#motionBusy) return;
    if (this.#store.get().deviceStatus?.stepper?.state !== 'online') {
      this.#toast.show('步进驱动器不在线，无法运动');
      return;
    }
    if (await this.#downBlockedByForce(direction)) return;
    this.#motionBusy = true;
    this.#jogActive = true;
    this.#collisionStop = false;
    this.#setMotion({
      busy: true,
      phase: 'moving',
      message: direction > 0 ? '上升中…（松开立即停止）' : '下降中…（松开立即停止）',
    });
    this.#startSafetyWatch();
    this.#jogTimer = setTimeout(() => this.jogStop(), PROCESS_DEFAULTS.jogMaxHoldMs);
    try {
      // 长按 = 一次连续运动：直接下发到最大行程，按 10 mm/s 连续走，
      // 不重发目标（避免顿挫），松开时由 jogStop 发停止。
      const { leadMm } = this.#store.get().calibration;
      const lead = Number(leadMm) > 0 ? Number(leadMm) : 4;
      // 长按速度 = 当前步长（mm/s）；受驱动器最低 1 rpm 限制（导程 4 mm 时约 0.067 mm/s）
      const targetMmPerSec = this.#stepMm();
      const exactRpm = (targetMmPerSec * 60) / lead;
      if (exactRpm < 1) {
        // 目标速度低于 1 rpm：改为“每秒走一个步长”的间歇点动，
        // 平均速度 = 步长 mm/s（0.01 mm 步长 = 0.01 mm/s）
        while (this.#jogActive && !this.#collisionStop) {
          const cycleStart = Date.now();
          await this.#stepper.startRelativeMove(
            mmToCounts(this.#stepMm() * direction, this.#countsParams()),
            {
              speed: 1,
              accel: PROCESS_DEFAULTS.accelMs,
              decel: PROCESS_DEFAULTS.jogDecelMs,
              interrupt: true,
            },
          );
          await this.#stepper.waitInPosition({
            timeoutMs: 3000,
            pollMs: 50,
            shouldStop: () => !this.#jogActive || this.#collisionStop,
          });
          const elapsed = Date.now() - cycleStart;
          if (elapsed < 1000) await sleep(1000 - elapsed);
        }
        return;
      }
      const speedRpm = Math.max(1, Math.floor(exactRpm));
      const counts = mmToCounts(PROCESS_DEFAULTS.jogTravelMm * direction, this.#countsParams());
      await this.#stepper.setPositioningParams(
        { speed: speedRpm, decel: PROCESS_DEFAULTS.jogDecelMs },
        { timeoutMs: 500, retries: 1 },
      );
      await this.#stepper.startRelativeMove(counts, {
        speed: speedRpm,
        accel: PROCESS_DEFAULTS.accelMs,
        decel: PROCESS_DEFAULTS.jogDecelMs,
        interrupt: true,
      });
      // 运动在驱动器内部连续执行；这里只等待松开（jogStop 会发停止）
      while (this.#jogActive && !this.#collisionStop) {
        await sleep(50);
      }
    } catch (err) {
      if (this.#jogActive && !this.#collisionStop) {
        const message = describeCommError(err);
        this.#appendLog('err', null, `连续运动失败：${message}`);
        this.#toast.show(`连续运动失败：${message}`);
      }
    } finally {
      this.#jogActive = false;
      this.#motionBusy = false;
      if (this.#jogTimer) {
        clearTimeout(this.#jogTimer);
        this.#jogTimer = null;
      }
      this.#stopSafetyWatch();
      this.#setMotion({ busy: false, phase: 'idle', message: '' });
      await this.#refreshAll(true);
    }
  }

  /** 松开按钮：立即停止（控制字 Bit5） */
  async jogStop() {
    this.#jogActive = false;
    if (this.#jogTimer) {
      clearTimeout(this.#jogTimer);
      this.#jogTimer = null;
    }
    if (!this.#stepper) return;
    try {
      await this.#stepper.stop();
      await sleep(120);
    } catch (err) {
      this.#appendLog('err', null, `停止连续运动失败：${describeCommError(err)}`);
    } finally {
      this.#stopSafetyWatch();
      this.#motionBusy = false;
      this.#setMotion({ busy: false, phase: 'idle', message: '' });
      await this.#refreshAll(true);
    }
  }

  /* ------------------------------ 撞机/超载保护 ------------------------------ */

  /** 运动期间周期性检查驱动器故障与测力值，超限立即急停 */
  #startSafetyWatch() {
    this.#stopSafetyWatch();
    this.#safetyTimer = setInterval(async () => {
      if (!this.#stepper || this.#collisionStop) return;
      try {
        const status = await this.#stepper.readStatus({ timeoutMs: 300, retries: 0 });
        if (status.fault) {
          this.#triggerCollision('驱动器报故障（状态字 Bit3）');
          return;
        }
        if (this.#weight) {
          const weight = await this.#weight.readWeight({ timeoutMs: 300, retries: 0 });
          // 只有“正压力”（向下施压）才受保护；负值表示未接触工件/回程，不应触发
          if (weight.kg >= PROCESS_DEFAULTS.collisionForceKg) {
            this.#triggerCollision(`压力 ${weight.kg.toFixed(2)} kg 超过安全阈值 ${PROCESS_DEFAULTS.collisionForceKg} kg`);
          }
        }
      } catch {
        // 单次读取失败忽略，下一周期继续
      }
    }, PROCESS_DEFAULTS.safetyPollMs);
  }

  #stopSafetyWatch() {
    if (this.#safetyTimer) clearInterval(this.#safetyTimer);
    this.#safetyTimer = null;
  }

  #triggerCollision(reason) {
    if (this.#collisionStop) return;
    this.#collisionStop = true;
    this.#jogActive = false;
    this.#motionBusy = false;
    this.#appendLog('err', null, `撞机/超载保护：${reason}`);
    this.#toast.show(`已急停：${reason}`, { duration: 4000 });
    Promise.resolve(this.#stepper?.emergencyStop()).catch(() => {});
    this.#setMotion({ busy: false, phase: 'idle', message: `保护停止：${reason}` });
  }

  async #moveRelative(mm, label) {
    const counts = mmToCounts(mm, this.#countsParams());
    this.#motionBusy = true;
    this.#setMotion({ busy: true, phase: 'moving', message: label });
    try {
      await this.#stepper.startRelativeMove(counts, {
        speed: PROCESS_DEFAULTS.travelSpeedRpm,
        accel: PROCESS_DEFAULTS.accelMs,
        decel: PROCESS_DEFAULTS.decelMs,
      });
      await this.#stepper.waitInPosition({ timeoutMs: PROCESS_DEFAULTS.moveTimeoutMs });
      await this.#refreshAll(true);
      this.#appendLog('info', null, `${label} 完成，反馈位置 ${this.#store.get().monitor?.positionMm?.toFixed(3) ?? '-'} mm`);
    } catch (err) {
      const message = describeCommError(err);
      this.#appendLog('err', null, `${label} 失败：${message}`);
      this.#toast.show(`${label} 失败：${message}`, { duration: 3600 });
    } finally {
      this.#motionBusy = false;
      this.#setMotion({ busy: false, phase: 'idle', message: '' });
    }
  }

  async #moveAbsolute(mm, label) {
    const counts = mmToCounts(mm, this.#countsParams());
    this.#setMotion({ busy: true, phase: 'moving', message: label });
    try {
      await this.#stepper.startAbsoluteMove(counts, {
        speed: PROCESS_DEFAULTS.travelSpeedRpm,
        accel: PROCESS_DEFAULTS.accelMs,
        decel: PROCESS_DEFAULTS.decelMs,
      });
      await this.#stepper.waitInPosition({ timeoutMs: PROCESS_DEFAULTS.moveTimeoutMs });
      await this.#refreshAll(true);
    } finally {
      this.#setMotion({ busy: false, phase: 'idle', message: '' });
    }
  }

  async zeroAxis() {
    if (!this.#ensureMotionReady()) return;
    this.#motionBusy = true;
    this.#setMotion({ busy: true, phase: 'homing', message: '回零中…' });
    try {
      await this.#stepper.home();
      await this.#stepper.waitHomingDone({ timeoutMs: PROCESS_DEFAULTS.homingTimeoutMs });
      await this.#stepper.clearPosition();
      this.#store.patch({ process: { ...this.#store.get().process, travelMm: 0 } });
      await this.#refreshAll(true);
      this.#appendLog('info', null, '回零完成，位置已清零，行程值归零');
      this.#toast.show('已回零');
    } catch (err) {
      const message = describeCommError(err);
      this.#appendLog('err', null, `回零失败：${message}`);
      this.#toast.show(`回零失败：${message}`, { duration: 3600 });
    } finally {
      this.#motionBusy = false;
      this.#setMotion({ busy: false, phase: 'idle', message: '' });
    }
  }

  async stopMotion() {
    if (this.#jogTimer) {
      clearTimeout(this.#jogTimer);
      this.#jogTimer = null;
    }
    this.#jogActive = false;
    if (!this.#stepper) return;
    try {
      await this.#stepper.stop();
      this.#appendLog('info', null, '已发送停止指令（控制字 Bit5）');
      this.#toast.show('已停止');
    } catch (err) {
      this.#toast.show(`停止失败：${describeCommError(err)}`);
    } finally {
      this.#motionBusy = false;
      this.#setMotion({ busy: false, phase: 'idle', message: '' });
    }
  }

  async emergencyStop() {
    if (!this.#stepper) return;
    try {
      await this.#stepper.emergencyStop();
      this.#appendLog('err', null, '已发送急停指令（控制字 Bit6）');
      this.#toast.show('已急停');
    } catch (err) {
      this.#toast.show(`急停失败：${describeCommError(err)}`);
    } finally {
      this.#motionBusy = false;
      this.#setMotion({ busy: false, phase: 'idle', message: '' });
    }
  }

  /** 读取运动参数（速度/加减速/软限位），用于界面回填 */
  async readMotionParams() {
    if (!this.#stepper) return null;
    const tolerance = { timeoutMs: 400, retries: 1 };
    try {
      const speed = await this.#stepper.readU16(R.positioningSpeed, tolerance);
      const accel = await this.#stepper.readU16(R.accelTime, tolerance);
      const decel = await this.#stepper.readU16(R.decelTime, tolerance);
      const positive = await this.#stepper.readU32(R.positiveSoftLimit, tolerance);
      const negative = await this.#stepper.readU32(R.negativeSoftLimit, tolerance);
      this.#appendLog('info', null, `运动参数：速度 ${speed} rpm，加速 ${accel} ms，减速 ${decel} ms；软限位 ${negative} ~ ${positive}`);
      return { speed, accel, decel, positiveSoftLimit: positive, negativeSoftLimit: negative };
    } catch (err) {
      const message = describeCommError(err);
      this.#appendLog('err', null, `读取运动参数失败：${message}`);
      this.#toast.show(`读取运动参数失败：${message}`);
      return null;
    }
  }

  /** 写入速度/加减速（16 位参数，0x06 即可） */
  async writeMotionParams({ speed, accel, decel }) {
    if (!this.#stepper) return false;
    try {
      await this.#stepper.setPositioningParams({ speed, accel, decel }, { timeoutMs: 500, retries: 1 });
      this.#appendLog('info', null, `已写入运动参数：速度 ${speed} rpm，加速 ${accel} ms，减速 ${decel} ms`);
      this.#toast.show('运动参数已写入');
      return true;
    } catch (err) {
      const message = describeCommError(err);
      this.#appendLog('err', null, `写入运动参数失败：${message}`);
      this.#toast.show(`写入运动参数失败：${message}`);
      return false;
    }
  }
  /** 写入软限位（32 位参数，按每圈指令数与导程换算成指令数） */
  async writeSoftLimits({ negativeMm, positiveMm }) {
    if (!this.#stepper) return false;
    const { pulsesPerRev, leadMm } = this.#store.get().calibration;
    const negativeCounts = mmToCounts(negativeMm, { pulsesPerRev, leadMm });
    const positiveCounts = mmToCounts(positiveMm, { pulsesPerRev, leadMm });
    try {
      await this.#stepper.writeU32(R.negativeSoftLimit, negativeCounts, { timeoutMs: 500, retries: 1 });
      await this.#stepper.writeU32(R.positiveSoftLimit, positiveCounts, { timeoutMs: 500, retries: 1 });
      this.#appendLog('info', null,
        `已写入软限位：${negativeMm} mm (${negativeCounts}) ~ ${positiveMm} mm (${positiveCounts})`);
      this.#toast.show('软限位已写入（需回零后生效）');
      return true;
    } catch (err) {
      const message = describeCommError(err);
      this.#appendLog('err', null, `写入软限位失败：${message}`);
      this.#toast.show(`写入软限位失败：${message}`);
      return false;
    }
  }
  /* ------------------------------ 测试流程 -------------------------------- */

  #setTest(patch) {
    this.#store.patch({ testRun: { ...this.#store.get().testRun, ...patch } });
  }

  #hold(seconds) {
    const totalMs = Math.max(100, Math.round(seconds * 1000));
    return new Promise((resolve) => {
      const startedAt = Date.now();
      this.#appendLog('info', null, `保压开始：设定 ${seconds.toFixed(1)} s`);
      if (this.#testTimer) clearInterval(this.#testTimer);
      this.#testTimer = setInterval(() => {
        const remainMs = Math.max(0, totalMs - (Date.now() - startedAt));
        this.#setTest({ phase: 'holding', message: `保压中…剩余 ${(remainMs / 1000).toFixed(1)} 秒` });
        if (remainMs <= 0) {
          clearInterval(this.#testTimer);
          this.#testTimer = null;
          this.#appendLog('info', null, `保压结束：实际 ${((Date.now() - startedAt) / 1000).toFixed(2)} s`);
          resolve();
        }
      }, 50);
    });
  }

  /**
   * 压接过程中轮询测力：
   * - 达到设定受力 → 快速停止（缩短减速时间后发 Bit5），返回 true
   * - 驱动器走完行程 → 返回 false
   */
  async #waitForceOrTravel(targetKg, rampMs) {
    const startedAt = Date.now();
    const timeout = PROCESS_DEFAULTS.pressProfileMs + Math.max(800, rampMs);
    let sawRunning = false;
    while (Date.now() - startedAt < timeout) {
      if (this.#collisionStop) return true;
      const status = await this.#stepper.readStatus({ timeoutMs: 300, retries: 0 }).catch(() => null);
      if (status?.fault) throw new Error('驱动器报故障，请检查错误码 P0B-08');
      if (status) {
        if (status.running) {
          sawRunning = true;
        } else if (sawRunning || (status.inPosition && Date.now() - startedAt > 500)) {
          // 见过运行中后停下，或长时间处于到位状态 → 视为走完
          return false;
        }
      }
      const weight = await this.#weight?.readWeight({ timeoutMs: 300, retries: 0 }).catch(() => null);
      if (weight && weight.kg >= targetKg) {
        await this.#stepper
          .setPositioningParams({ decel: PROCESS_DEFAULTS.fastStopDecelMs }, { timeoutMs: 300, retries: 1 })
          .catch(() => {});
        await this.#stepper.stop({ timeoutMs: 300, retries: 1 }).catch(() => {});
        return true;
      }
      await sleep(PROCESS_DEFAULTS.forcePollMs);
    }
    return false;
  }

  /** 等驱动器停稳（最多 2 s） */
  async #settleStop() {
    // 发停止后驱动器需要一点时间置「运行=0」，先等 150 ms 再确认，避免读到旧状态
    await sleep(150);
    const deadline = Date.now() + 2000;
    while (Date.now() < deadline) {
      const status = await this.#stepper.readStatus({ timeoutMs: 300, retries: 0 }).catch(() => null);
      if (status && !status.running) return;
      await sleep(80);
    }
  }
  async startTest() {
    const state = this.#store.get();
    if (this.#motionBusy || state.testRun.phase === 'moving' || state.testRun.phase === 'holding' || state.testRun.phase === 'returning') return;
    if (!this.#stepper || state.deviceStatus?.stepper?.state !== 'online') {
      this.#toast.show('步进驱动器不在线，无法开始测试');
      return;
    }
    if (state.deviceStatus?.weight?.state !== 'online') {
      this.#toast.show('重量变送器不在线，无法开始测试');
      return;
    }
    if (state.deviceStatus?.resistance?.state !== 'online') {
      this.#toast.show('电阻模块不在线，无法开始测试');
      return;
    }
    const { travelMm, forceKg, holdSec } = state.process;
    if (travelMm <= 0) {
      this.#toast.show('请先用「进量」设置行程');
      return;
    }
    if (forceKg <= 0) {
      this.#toast.show('请先设置受力值');
      return;
    }
    if (travelMm > PROCESS_DEFAULTS.maxTravelMm - PROCESS_DEFAULTS.safeMarginMm) {
      this.#toast.show(`行程超出安全上限（${PROCESS_DEFAULTS.maxTravelMm - PROCESS_DEFAULTS.safeMarginMm} mm）`);
      return;
    }

    this.#motionBusy = true;
    this.#collisionStop = false;
    // 自动测试不套用“手动下降 5 kg 防撞”阈值：按设定受力正常压接
    this.#setTest({ phase: 'moving', message: `压接中…（目标 ${travelMm.toFixed(2)} mm）`, pass: null, pressureKg: null, resistanceOhm: null });
    this.#appendLog('info', null, `开始测试：行程 ${travelMm.toFixed(2)} mm，受力 ${forceKg.toFixed(3)} kg，保持 ${holdSec.toFixed(1)} 秒`);

    let startCounts = 0;
    let recorded = false;
    try {
      const { leadMm } = this.#countsParams();
      const lead = Number(leadMm) > 0 ? Number(leadMm) : 4;
      const profileSec = PROCESS_DEFAULTS.pressProfileMs / 1000;
      const rampMs = Math.max(50, Math.round(PROCESS_DEFAULTS.pressProfileMs / 2));
      // 驱动器启动定位时锁定加速/减速时间，途中改减速不生效；
      // 一开始就减速 100ms 并降低峰值速度，总时长仍约 2s，受力达标时才能快速停住
      const fastDecelMs = PROCESS_DEFAULTS.fastStopDecelMs ?? 100;
      const cruiseMs = Math.max(0, PROCESS_DEFAULTS.pressProfileMs - rampMs - fastDecelMs);
      const effectiveSec = (0.5 * rampMs + cruiseMs + 0.5 * fastDecelMs) / 1000;

      // 1) 压接：从当前位置向下走「行程」
      startCounts = await this.#stepper.readU32(R.feedbackPosition, { timeoutMs: 500, retries: 1 });
      const peakMmPerSec = travelMm / effectiveSec;
      const speedRpm = Math.max(1, Math.round((peakMmPerSec * 60) / lead));
      await this.#stepper.setPositioningParams(
        { speed: speedRpm, accel: rampMs, decel: fastDecelMs },
        { timeoutMs: 600, retries: 1 },
      );
      this.#setTest({
        phase: 'moving',
        message: `压接中…（${travelMm.toFixed(2)} mm / ${profileSec.toFixed(1)} s / 受力 ${forceKg.toFixed(2)} kg）`,
      });
      // 向下压接 = 负方向（与「上升」正计数相反）
      // 速度/加减速已在上面写好，这里只下发目标与控制字（省 3 帧，约 120 ms）
      await this.#stepper.startRelativeMove(-mmToCounts(travelMm, this.#countsParams()), {
        interrupt: true,
      });

      // 途中轮询测力：达到设定受力立即快速停止；走满行程则正常到位
      const forceReached = await this.#waitForceOrTravel(forceKg, rampMs);
      if (forceReached) await this.#settleStop();

      const stopCounts = await this.#stepper.readU32(R.feedbackPosition, { timeoutMs: 500, retries: 1 });
      const movedCounts = Math.round(Math.abs(stopCounts - startCounts));
      const movedMm = countsToMm(movedCounts, this.#countsParams());
      this.#appendLog('info', null,
        `压接到位：命令 ${travelMm.toFixed(2)} mm，实际 ${movedMm.toFixed(2)} mm${forceReached ? '（受力达标停止）' : '（走满行程）'}`);

      // 复位参数在保压前就写好，保压结束即可直接发运动（减少保压后的等待）
      // 回升用固定较快速度（不做慢速回升）
      const returnRpm = Math.max(1, Math.round((10 * 60) / lead));
      if (movedCounts > 0) {
        await this.#stepper.setPositioningParams(
          { speed: returnRpm, accel: PROCESS_DEFAULTS.accelMs, decel: PROCESS_DEFAULTS.decelMs },
          { timeoutMs: 600, retries: 1 },
        );
      }

      // 2) 保压并计时；采样与保压并行，保压结束不用再等读取
      this.#setTest({ phase: 'holding', message: `保压中…剩余 ${holdSec.toFixed(1)} 秒` });
      const sampling = (async () => {
        const weightSample = await this.#weight?.readWeight({ timeoutMs: 300, retries: 0 }).catch(() => null);
        const resistanceSample = await this.#resistance?.readChannels({ timeoutMs: 300, retries: 0 }).catch(() => null);
        return { weightSample, resistanceSample };
      })();
      const [, samples] = await Promise.all([this.#hold(holdSec), sampling]);

      // 3) 判定
      const pressure = samples.weightSample?.kg ?? this.#store.get().extras?.weight?.kg ?? 0;
      const resistance = samples.resistanceSample?.channels?.[0]?.ohms
        ?? this.#store.get().extras?.resistance?.channels?.[0]?.ohms
        ?? null;
      const forceOk = pressure >= forceKg - PROCESS_DEFAULTS.forceToleranceKg;
      const resistanceOk = resistance != null
        && resistance >= PROCESS_DEFAULTS.resistanceMinOhm
        && resistance <= PROCESS_DEFAULTS.resistanceMaxOhm;
      const pass = forceOk && resistanceOk;
      this.#setTest({ pressureKg: pressure, resistanceOhm: resistance, pass });

      // 4) 自动复位：按实际走过的距离相对退回起点（参数已在保压前写好）
      if (movedCounts > 0) {
        this.#appendLog('info', null, '开始复位');
        this.#setTest({ phase: 'returning', message: '复位中…' });
        await this.#stepper.startRelativeMove(movedCounts, { interrupt: true });
        await this.#stepper.waitInPosition({ timeoutMs: PROCESS_DEFAULTS.pressProfileMs + 1500 });
        await this.#refreshAll(true);
      }

      // 5) 记录
      const record = {
        seq: nextSeq(this.#store.get().records),
        time: new Date().toLocaleString('zh-CN', { hour12: false }),
        travelMm,
        forceKg,
        holdSec,
        pressureKg: pressure,
        resistanceOhm: resistance ?? 0,
        pass,
      };
      const records = appendRecord(record);
      recorded = true;
      this.#store.patch({ records });
      this.#setTest({ phase: 'done', message: pass ? '测试完成：合格' : '测试完成：不合格' });
      this.#appendLog('info', null,
        `测试完成 #${record.seq}：压力 ${pressure.toFixed(3)} kg，电阻 ${resistance?.toFixed(1) ?? '-'} Ω，${pass ? '合格' : '不合格'}`);
      this.#toast.show(pass ? `测试完成（#${record.seq} 合格）` : `测试完成（#${record.seq} 不合格）`, { duration: 3200 });
    } catch (err) {
      const message = describeCommError(err);
      this.#setTest({ phase: 'error', message: `测试中断：${message}` });
      this.#appendLog('err', null, `测试中断：${message}`);
      this.#toast.show(`测试中断：${message}`, { duration: 3600 });
      // 不论结果如何，都把本次测试记录到右侧列表（中断按不合格记录）
      if (!recorded) {
        const failPressure = this.#store.get().extras?.weight?.kg ?? 0;
        const failResistance = this.#store.get().extras?.resistance?.channels?.[0]?.ohms ?? 0;
        const record = {
          seq: nextSeq(this.#store.get().records),
          time: new Date().toLocaleString('zh-CN', { hour12: false }),
          travelMm,
          forceKg,
          holdSec,
          pressureKg: failPressure,
          resistanceOhm: failResistance,
          pass: false,
        };
        const records = appendRecord(record);
        recorded = true;
        this.#store.patch({ records });
        this.#appendLog('err', null, `测试中断 #${record.seq} 已记录：压力 ${Number(failPressure).toFixed(3)} kg`);
      }
      // 中断后回升到起点，避免停在工件上
      try {
        const cur = await this.#stepper.readU32(R.feedbackPosition, { timeoutMs: 500, retries: 1 });
        const back = startCounts - cur;
        if (back !== 0) {
          const lead = Number(this.#countsParams().leadMm) > 0 ? Number(this.#countsParams().leadMm) : 4;
          await this.#stepper.setPositioningParams(
            { speed: Math.max(1, Math.round((10 * 60) / lead)), accel: PROCESS_DEFAULTS.accelMs, decel: PROCESS_DEFAULTS.decelMs },
            { timeoutMs: 600, retries: 1 },
          );
          await this.#stepper.startRelativeMove(back, { interrupt: true });
          await this.#stepper.waitInPosition({ timeoutMs: PROCESS_DEFAULTS.moveTimeoutMs });
        }
      } catch {
        // 复位失败保留原状态
      }
    } finally {
      this.#stopSafetyWatch();
      this.#motionBusy = false;
      this.#setMotion({ busy: false, phase: 'idle', message: '' });
      if (this.#testTimer) {
        clearInterval(this.#testTimer);
        this.#testTimer = null;
      }
    }
  }

  /* ------------------------------ 轮询 ------------------------------------ */

  #startPolling() {
    this.#stopPolling();
    const { polling } = this.#store.get();
    if (!polling.enabled) return;
    this.#pollTimer = setInterval(() => this.#refreshAll(false), polling.intervalMs);
  }

  #stopPolling() {
    if (this.#pollTimer) clearInterval(this.#pollTimer);
    this.#pollTimer = null;
    this.#polling = false;
  }

  async #refreshAll(force) {
    const master = this.#master;
    if (!master || this.#polling) return;
    // 运动过程中不主动抢占总线；force=true 用于动作结束后的显式刷新
    if (this.#motionBusy && !force) return;
    const { polling } = this.#store.get();
    if (!force && !polling.enabled) return;
    this.#polling = true;
    try {
      await this.#pollStepper();
      await this.#pollWeight();
      await this.#pollResistance();
      this.#store.patch({ stats: master.stats });
    } finally {
      this.#polling = false;
    }
  }

  async #pollStepper() {
    const state = this.#store.get().deviceStatus?.stepper?.state;
    if (!this.#stepper || state === 'ignored') return;
    const now = Date.now();
    if (state === 'offline' && now < this.#skipUntil.stepper) return;
    try {
      const monitor = await this.#stepper.readMonitor();
      this.#store.patch({ monitor, polling: { failures: 0 } });
      this.#failures.stepper = 0;
      this.#setDeviceStatus('stepper', {
        state: 'online',
        detail: `状态字 0x${monitor.statusWord.toString(16).toUpperCase().padStart(4, '0')}（${statusText(monitor.status)}）`,
        error: '',
        at: now,
      });
    } catch (err) {
      this.#handleFailure('stepper', err);
    }
  }

  async #pollWeight() {
    const state = this.#store.get().deviceStatus?.weight?.state;
    if (!this.#weight || state === 'ignored') return;
    const now = Date.now();
    if (state === 'offline' && now < this.#skipUntil.weight) return;
    try {
      const weight = await this.#weight.readWeight({ timeoutMs: 400, retries: 1 });
      this.#failures.weight = 0;
      this.#setDeviceStatus('weight', { state: 'online', detail: weight.text, error: '', at: now });
      this.#store.patch({ extras: { ...this.#store.get().extras, weight, weightError: null } });
    } catch (err) {
      this.#handleFailure('weight', err);
    }
  }

  async #pollResistance() {
    const state = this.#store.get().deviceStatus?.resistance?.state;
    if (!this.#resistance || state === 'ignored') return;
    const now = Date.now();
    if (state === 'offline' && now < this.#skipUntil.resistance) return;
    try {
      const snapshot = await this.#resistance.readChannels({ timeoutMs: 400, retries: 1 });
      this.#failures.resistance = 0;
      this.#setDeviceStatus('resistance', {
        state: 'online',
        detail: snapshot.channels.map((item) => `CH${item.index}=${item.ohms.toFixed(1)} Ω`).join('　'),
        error: '',
        at: now,
      });
      this.#store.patch({ extras: { ...this.#store.get().extras, resistance: snapshot, resistanceError: null } });
    } catch (err) {
      this.#handleFailure('resistance', err);
    }
  }

  #handleFailure(key, err) {
    this.#failures[key] += 1;
    const error = describeCommError(err);
    if (this.#failures[key] === 1) this.#appendLog('info', null, `${FIXED_DEVICES[key].short} 通信失败 1 次：${error}`);
    if (this.#failures[key] < 3) return;

    const wasOnline = this.#store.get().deviceStatus?.[key]?.state === 'online';
    this.#setDeviceStatus(key, { state: 'offline', detail: '', error, at: Date.now() });
    this.#skipUntil[key] = Date.now() + RETRY_OFFLINE_MS;
    if (!wasOnline) return;

    this.#appendLog('err', null, `${FIXED_DEVICES[key].short} 失联：${error}`);
    this.#toast.show(`${FIXED_DEVICES[key].short} 失联：${error}`, { duration: 3600 });
    this.#notifyOffline([{ key, detail: error }], {
      title: `${FIXED_DEVICES[key].short} 失联`,
      message: '运行中该设备不再应答，可重试或忽略后继续。',
      includeRetryAll: true,
    });
  }

  setPolling(enabled) {
    this.#store.patch({ polling: { enabled: !!enabled, failures: 0 } });
    this.#persist();
    if (this.#store.get().connection.status === 'connected') {
      if (enabled) this.#startPolling();
      else this.#stopPolling();
    }
  }

  setPollInterval(ms) {
    this.#store.patch({ polling: { intervalMs: Math.max(100, Number(ms) || 500) } });
    this.#persist();
    if (this.#store.get().connection.status === 'connected') this.#startPolling();
  }

  setCalibration(patch) {
    const calibration = { ...this.#store.get().calibration, ...patch };
    calibration.pulsesPerRev = Math.max(1, Number(calibration.pulsesPerRev) || 1000);
    calibration.leadMm = Number(calibration.leadMm) > 0 ? Number(calibration.leadMm) : 4;
    this.#store.patch({ calibration });
    if (this.#stepper) {
      this.#stepper.pulsesPerRev = calibration.pulsesPerRev;
      this.#stepper.leadMm = calibration.leadMm;
    }
    this.#persist();
    this.#refreshAll(true);
  }

  #persist() {
    const { calibration, polling, process } = this.#store.get();
    saveSettings({
      pulsesPerRev: calibration.pulsesPerRev,
      leadMm: calibration.leadMm,
      polling: { enabled: polling.enabled, intervalMs: polling.intervalMs },
      process: {
        travelMm: process.travelMm,
        forceKg: process.forceKg,
        holdSec: process.holdSec,
        stepMm: process.stepMm,
      },
    });
  }

  /* ------------------------------ 日志 ------------------------------------ */

  #bindMasterEvents(master) {
    master.bus.on('tx', ({ adu }) => this.#appendLog('tx', adu, describeFrame(adu, { direction: 'tx' })));
    master.bus.on('rx', ({ adu, rttMs }) => this.#appendLog('rx', adu, `${describeFrame(adu)}　${rttMs.toFixed(1)} ms`));
    master.bus.on('error', ({ error }) => this.#appendLog('err', null, `${error.name ?? '错误'}：${error.message ?? error}`));
    master.bus.on('retry', ({ attempt, reason }) => this.#appendLog('info', null, `第 ${attempt} 次重试（${reason ?? '原因未知'}）`));
    master.bus.on('bad-frame', ({ bytes }) => this.#appendLog('err', bytes, '收到 CRC 校验错误的帧'));
    master.bus.on('unsolicited', ({ bytes }) => this.#appendLog('info', bytes, '收到未请求的数据（已忽略）'));
    master.bus.on('discarded', ({ bytes }) => this.#appendLog('info', bytes, '超时后收到迟到数据（已丢弃，避免污染下一帧）'));
  }

  #appendLog(dir, bytes, note) {
    const hex = bytes ? toHex(bytes) : '';
    this.#log.append({ dir, hex, note });
    // 同步到本机日志文件（Code/tools/log-sink），便于直接排查；服务未启动时静默忽略
    try {
      const line = `${new Date().toISOString()} [${dir}] ${hex} ${note ?? ''}`.trim();
      fetch('http://127.0.0.1:8098/log', {
        method: 'POST',
        headers: { 'Content-Type': 'text/plain' },
        body: line,
      }).catch(() => {});
    } catch {
      // 忽略
    }
  }
}

/* --------------------------------------------------------------------------- */
/* 启动                                                                        */
/* --------------------------------------------------------------------------- */
async function bootstrap() {
  const settings = loadSettings();

  const store = new StateStore({
    connection: {
      status: 'disconnected',
      transportKind: 'serial',
      portLabel: '',
      error: '',
      connectedAt: 0,
      config: { ...FIXED_SERIAL },
    },
    monitor: null,
    deviceInfo: null,
    stats: { requests: 0, responses: 0, timeouts: 0, crcErrors: 0, exceptions: 0, retries: 0, lastRttMs: null },
    polling: {
      enabled: settings.polling?.enabled ?? true,
      intervalMs: settings.polling?.intervalMs ?? 500,
      failures: 0,
    },
    calibration: {
      pulsesPerRev: settings.pulsesPerRev ?? PROCESS_DEFAULTS.pulsesPerRev,
      leadMm: settings.leadMm ?? PROCESS_DEFAULTS.leadMm,
    },
    process: {
      travelMm: Number(settings.process?.travelMm) || 0,
      forceKg: Number(settings.process?.forceKg) || 0,
      holdSec: Number(settings.process?.holdSec) || 0,
      stepMm: Number(settings.process?.stepMm) || 0.1,
    },
    motion: { busy: false, phase: 'idle', message: '' },
    testRun: { phase: 'idle', message: '', pass: null, pressureKg: null, resistanceOhm: null },
    records: loadRecords(),
    deviceStatus: {
      stepper: { state: 'idle', detail: '', error: '', at: 0 },
      resistance: { state: 'idle', detail: '', error: '', at: 0 },
      weight: { state: 'idle', detail: '', error: '', at: 0 },
    },
    extras: {
      weight: null,
      resistance: null,
      weightError: null,
      resistanceError: null,
      probe: [],
    },
  });

  const log = new RingLog(600);
  const toast = new Toast(document.getElementById('toast'));
  const modal = new Modal(document.getElementById('app'));

  let controller = null;
  const mainView = new MainView({
    toast,
    onOpenComm: (tab) => controller?.openDrawer(tab),
    getActions: () => controller?.actions ?? null,
  });
  controller = new AppController({ store, log, toast, mainView, modal });

  const appEl = document.getElementById('app');
  const fit = () => {
    const scale = Math.min(window.innerWidth / 1024, window.innerHeight / 600, 2);
    appEl.style.transform = `scale(${scale})`;
  };
  window.addEventListener('resize', fit);
  fit();

  window.addEventListener('unhandledrejection', (event) => {
    console.error('未处理的异步异常', event.reason);
    toast.show(`内部异常：${event.reason?.message ?? event.reason}`);
  });

  await controller.init();
  window.__cl257rApp = { store, log, controller, modal, simulateOffline: (key) => controller.simulateOffline(key) };
}

bootstrap();
