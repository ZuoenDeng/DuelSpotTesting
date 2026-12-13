/**
 * 设备页：串口连接 + 三个从机的连接状态。
 *
 * 设计约定（按现场要求）：
 *  - 通信参数（9600 8N1、站号 1/2/3）出厂固定，界面不提供任何修改入口；
 *  - 「连接」按钮下方分别显示三台从机的实时状态（在线/离线/已忽略）；
 *  - 某从机失联时提供处置：重连该设备、忽略该设备、查看日志（弹窗由 app.js 触发）。
 */
import { el, clear, $, setText, setDisabled } from '../dom.js';
import { FIXED_DEVICES, DEVICE_ORDER, DEVICE_TIPS, describeFixedSerial } from '../../config/device-config.js';

const STATE_TEXT = {
  idle: '未连接',
  online: '在线',
  offline: '离线',
  ignored: '已忽略',
};

export class ConnectionPanel {
  #actions;
  #toast;
  #root = null;
  #refs = {};

  constructor({ actions, toast }) {
    this.#actions = actions;
    this.#toast = toast;
  }

  mount(container) {
    this.#root = container;
    clear(container);

    container.append(
      el('div', { class: 'section' },
        el('div', { class: 'section-title' }, '串口'),
        el('div', { class: 'port-row' },
          el('span', { class: 'port-label', id: 'portInfo' }, '未选择串口设备'),
          el('button', { class: 'btn-sm ghost', id: 'btnSelectPort', type: 'button', onclick: () => this.#actions.selectPort() }, '选择串口…'),
          el('button', { class: 'btn-sm ghost', id: 'btnMock', type: 'button', onclick: () => this.#actions.useMock() }, '模拟设备'),
        ),
        el('div', { class: 'btn-row', style: 'margin-top:10px' },
          el('button', { class: 'btn-sm primary', id: 'btnConnect', type: 'button', onclick: () => this.#actions.connect() }, '连接'),
          el('button', { class: 'btn-sm danger', id: 'btnDisconnect', type: 'button', onclick: () => this.#actions.disconnect() }, '断开'),
          el('button', { class: 'btn-sm', id: 'btnReconnectAll', type: 'button', onclick: () => this.#actions.reconnectAll() }, '重新检测'),
        ),
        el('div', { class: 'hint-text', id: 'connInfo', style: 'margin-top:8px' }, `固定参数：${describeFixedSerial()}`),
      ),

      el('div', { class: 'section' },
        el('div', { class: 'section-title' }, '从机状态'),
        el('div', { class: 'device-list', id: 'deviceList' }),
      ),

      el('div', { class: 'section' },
        el('div', { class: 'section-title' }, '运动参数（驱动器，写入前需确认）'),
        el('div', { class: 'field-grid' },
          el('div', { class: 'field' }, el('label', {}, '定位速度 P10-32（rpm）'), el('input', { id: 'motionSpeed', type: 'number', value: '60' })),
          el('div', { class: 'field' }, el('label', {}, '加速 P10-33（ms）'), el('input', { id: 'motionAccel', type: 'number', value: '100' })),
          el('div', { class: 'field' }, el('label', {}, '减速 P10-34（ms）'), el('input', { id: 'motionDecel', type: 'number', value: '100' })),
        ),
        el('div', { class: 'field-grid', style: 'margin-top:8px' },
          el('div', { class: 'field' }, el('label', {}, '负软限位（mm）'), el('input', { id: 'softNegMm', type: 'number', value: '0' })),
          el('div', { class: 'field' }, el('label', {}, '正软限位（mm）'), el('input', { id: 'softPosMm', type: 'number', value: '30' })),
        ),
        el('div', { class: 'btn-row', style: 'margin-top:8px' },
          el('button', { class: 'btn-sm', id: 'btnReadMotion', type: 'button' }, '读取当前值'),
          el('button', { class: 'btn-sm primary', id: 'btnWriteMotion', type: 'button' }, '写入运动参数'),
          el('button', { class: 'btn-sm danger', id: 'btnWriteSoft', type: 'button' }, '写入软限位'),
          el('button', { class: 'btn-sm', id: 'btnHoming', type: 'button' }, '驱动器回零'),
        ),
        el('div', { class: 'hint-text', id: 'motionInfo', style: 'margin-top:6px' }, '读取后可看到当前速度/加减速与软限位'),
      ),

      el('div', { class: 'section' },
        el('div', { class: 'section-title' }, '出厂通信参数'),
        el('div', { class: 'hint-text' },
          el('div', {}, `${describeFixedSerial()}；站号：重量 1 / 电阻 2 / 步进 3。`),
          el('div', {}, '该参数由设备出厂固化，界面不提供修改入口；如现场确需变更，请联系厂家维护。'),
        ),
      ),
    );

    this.#refs = {
      portInfo: $('#portInfo', container),
      btnSelectPort: $('#btnSelectPort', container),
      btnMock: $('#btnMock', container),
      btnConnect: $('#btnConnect', container),
      btnDisconnect: $('#btnDisconnect', container),
      btnReconnectAll: $('#btnReconnectAll', container),
      connInfo: $('#connInfo', container),
      deviceList: $('#deviceList', container),
      motionSpeed: $('#motionSpeed', container),
      motionAccel: $('#motionAccel', container),
      motionDecel: $('#motionDecel', container),
      btnReadMotion: $('#btnReadMotion', container),
      btnWriteMotion: $('#btnWriteMotion', container),
      softNegMm: $('#softNegMm', container),
      softPosMm: $('#softPosMm', container),
      btnWriteSoft: $('#btnWriteSoft', container),
      btnHoming: $('#btnHoming', container),
      motionInfo: $('#motionInfo', container),
    };

    // 事件委托：行内的「重连 / 忽略」
    this.#refs.deviceList.addEventListener('click', (event) => {
      const button = event.target.closest('button[data-action]');
      if (!button) return;
      const key = button.dataset.key;
      if (button.dataset.action === 'reconnect') this.#actions.reconnectDevice(key);
      if (button.dataset.action === 'ignore') this.#actions.toggleIgnoreDevice(key);
    });

    this.#refs.btnReadMotion?.addEventListener('click', async () => {
      const params = await this.#actions.readMotionParams();
      if (!params) return;
      this.#refs.motionSpeed.value = String(params.speed);
      this.#refs.motionAccel.value = String(params.accel);
      this.#refs.motionDecel.value = String(params.decel);
      this.#refs.motionInfo.textContent =
        `速度 ${params.speed} rpm，加速 ${params.accel} ms，减速 ${params.decel} ms；软限位 ${params.negativeSoftLimit} ~ ${params.positiveSoftLimit}`;
    });

    this.#refs.btnWriteMotion?.addEventListener('click', async () => {
      const speed = Number(this.#refs.motionSpeed.value) || 0;
      const accel = Number(this.#refs.motionAccel.value) || 0;
      const decel = Number(this.#refs.motionDecel.value) || 0;
      if (speed < 1 || speed > 6000 || accel < 0 || decel < 0) {
        this.#toast.show('参数范围不合法（速度 1~6000 rpm，加减速 ≥0 ms）');
        return;
      }
      const ok = window.confirm(
        `写入运动参数？\n定位速度 ${speed} rpm\n加速 ${accel} ms\n减速 ${decel} ms`,
      );
      if (!ok) return;
      await this.#actions.writeMotionParams({ speed, accel, decel });
    });

    this.#refs.btnWriteSoft?.addEventListener('click', async () => {
      const negative = Number(this.#refs.softNegMm.value);
      const positive = Number(this.#refs.softPosMm.value);
      if (!Number.isFinite(negative) || !Number.isFinite(positive) || positive <= negative) {
        this.#toast.show('软限位不合法：正限位必须大于负限位');
        return;
      }
      const ok = window.confirm(
        `写入软限位？\n负限位 ${negative} mm\n正限位 ${positive} mm\n（按当前每圈指令数与导程换算成指令数）`,
      );
      if (!ok) return;
      await this.#actions.writeSoftLimits({ negativeMm: negative, positiveMm: positive });
    });

    this.#refs.btnHoming?.addEventListener('click', async () => {
      if (!window.confirm('确认驱动器回零？电机会动作')) return;
      await this.#actions.homing();
    });
  }

  render(state) {
    if (!this.#refs.deviceList) return;
    const { connection, deviceStatus } = state;
    const connected = connection.status === 'connected';
    const connecting = connection.status === 'connecting';

    setText(this.#refs.portInfo, connection.portLabel || '未选择串口设备');
    setDisabled(this.#refs.btnConnect, connected || connecting);
    setDisabled(this.#refs.btnDisconnect, !connected && connection.status !== 'error');
    setDisabled(this.#refs.btnReconnectAll, !connected);
    setDisabled(this.#refs.btnMock, connected || connecting);

    const statusText = connection.status === 'connected'
      ? `已连接（${connection.transportKind === 'mock' ? '模拟设备' : connection.portLabel}）`
      : connection.status === 'connecting'
        ? '正在连接…'
        : connection.status === 'error'
          ? `连接异常：${connection.error || '未知'}`
          : '未连接';
    setText(this.#refs.connInfo, `${statusText}　|　${describeFixedSerial()}`);
    this.#refs.connInfo.style.color = connection.status === 'error' ? '#D94040' : '#7A879C';

    clear(this.#refs.deviceList);
    for (const key of DEVICE_ORDER) {
      const device = FIXED_DEVICES[key];
      const status = deviceStatus?.[key] ?? { state: 'idle' };
      const stateClass = status.state ?? 'idle';
      const row = el('div', { class: `device-row ${stateClass}`, dataset: { key } },
        el('span', { class: 'device-dot' }),
        el('div', { class: 'device-main' },
          el('div', { class: 'device-name' },
            device.label,
            el('span', { class: 'device-slave' }, `站号 ${device.slaveId}`),
            el('span', { class: `device-state ${stateClass}` }, STATE_TEXT[stateClass] ?? stateClass),
          ),
          el('div', { class: 'device-detail' },
            status.error
              ? el('span', { class: 'device-error' }, status.error)
              : (status.detail || '—'),
          ),
          stateClass === 'offline' || stateClass === 'ignored'
            ? el('div', { class: 'device-tip' }, DEVICE_TIPS[key])
            : null,
        ),
        el('div', { class: 'device-actions' },
          el('button', {
            class: 'btn-sm ghost', type: 'button',
            dataset: { action: 'reconnect', key },
            disabled: !connected,
          }, '重连'),
          el('button', {
            class: 'btn-sm ghost', type: 'button',
            dataset: { action: 'ignore', key },
            disabled: !connected,
          }, stateClass === 'ignored' ? '启用' : '忽略'),
        ),
      );
      this.#refs.deviceList.append(row);
    }
  }
}
