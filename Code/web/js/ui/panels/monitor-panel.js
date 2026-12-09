/**
 * 监控页：状态字位、位置/速度/电压等实时数据、换算参数、通信质量。
 */
import { el, clear, $, setText, setDisabled, syncInput } from '../dom.js';
import { STATUS_BIT_LABELS } from '../../driver/cl257r-codec.js';

export class MonitorPanel {
  #actions;
  #refs = {};

  constructor({ actions }) {
    this.#actions = actions;
  }

  mount(container) {
    clear(container);
    container.append(
      el('div', { class: 'section' },
        el('div', { class: 'section-title' }, '轮询'),
        el('div', { class: 'btn-row', style: 'align-items:center' },
          el('label', { class: 'hint-text', style: 'display:flex;align-items:center;gap:6px' },
            el('input', { id: 'pollEnabled', type: 'checkbox', onchange: (e) => this.#actions.setPolling(e.target.checked) }),
            '启用周期刷新',
          ),
          el('select', {
            id: 'pollInterval', class: 'btn-sm', style: 'height:32px',
            onchange: (e) => this.#actions.setPollInterval(Number(e.target.value)),
          },
          el('option', { value: '200' }, '200 ms'),
          el('option', { value: '500', selected: true }, '500 ms'),
          el('option', { value: '1000' }, '1000 ms'),
          ),
          el('span', { class: 'pill', id: 'pollState' }, '未连接'),
        ),
        el('div', { class: 'hint-text', id: 'pollInfo', style: 'margin-top:6px' }, '连接后可周期读取 P0B 监控参数。'),
      ),

      el('div', { class: 'section' },
        el('div', { class: 'section-title' }, '驱动状态字（P0B-07）'),
        el('div', { class: 'status-chips', id: 'statusChips' }),
      ),

      el('div', { class: 'section' },
        el('div', { class: 'section-title' }, '实时数据'),
        el('div', { class: 'kv', id: 'monitorKv' }),
      ),

      el('div', { class: 'section' },
        el('div', { class: 'section-title' }, '重量（Y201 变送器）'),
        el('div', { class: 'kv', id: 'weightKv' }),
      ),

      el('div', { class: 'section' },
        el('div', { class: 'section-title' }, '电阻（R-X08 模块）'),
        el('div', { class: 'kv', id: 'resistanceKv' }),
      ),

      el('div', { class: 'section' },
        el('div', { class: 'section-title' }, '位置换算'),
        el('div', { class: 'field-grid' },
          el('div', { class: 'field' },
            el('label', {}, '每圈指令数（P05-01，P/r）'),
            el('input', { id: 'calPpr', type: 'number', min: '1', step: '100', onchange: (e) => this.#actions.setCalibration({ pulsesPerRev: Number(e.target.value) }) }),
          ),
          el('div', { class: 'field' },
            el('label', {}, '丝杆导程（mm/圈）'),
            el('input', { id: 'calLead', type: 'number', min: '0.01', step: '0.5', onchange: (e) => this.#actions.setCalibration({ leadMm: Number(e.target.value) }) }),
          ),
        ),
        el('div', { class: 'hint-text', style: 'margin-top:6px' }, '反馈位置（指令单位）→ 毫米：mm = 指令数 ÷ 每圈指令数 × 导程。导程按实际丝杆填写。'),
      ),

      el('div', { class: 'section' },
        el('div', { class: 'section-title' }, '通信质量'),
        el('div', { class: 'kv', id: 'statKv' }),
        el('div', { class: 'hint-text', style: 'margin-top:6px' }, '超时/CRC 错误持续增加时，先检查 A/B 接线与波特率、校验设置是否与驱动器一致。'),
      ),
    );

    this.#refs = {
      pollEnabled: $('#pollEnabled', container),
      pollInterval: $('#pollInterval', container),
      pollState: $('#pollState', container),
      pollInfo: $('#pollInfo', container),
      statusChips: $('#statusChips', container),
      monitorKv: $('#monitorKv', container),
      weightKv: $('#weightKv', container),
      resistanceKv: $('#resistanceKv', container),
      calPpr: $('#calPpr', container),
      calLead: $('#calLead', container),
      statKv: $('#statKv', container),
    };

    // 状态位 chips 只需建一次
    for (const item of STATUS_BIT_LABELS) {
      this.#refs.statusChips.append(
        el('span', { class: `status-chip${item.bit === 3 ? ' alarm' : ''}`, dataset: { bit: item.bit } }, item.label),
      );
    }

    // 实时数据行（固定顺序）
    const rows = [
      ['状态字', 'mStatusWord'],
      ['给定位置', 'mGiven'],
      ['反馈位置', 'mFeedback'],
      ['编码器位置', 'mEncoder'],
      ['位置误差', 'mError'],
      ['速度指令', 'mSpeedCmd'],
      ['速度反馈', 'mSpeedFb'],
      ['母线电压', 'mVoltage'],
      ['DI 输入', 'mDi'],
      ['DO 输出', 'mDo'],
      ['错误码', 'mErrCode'],
      ['更新时间', 'mUpdated'],
    ];
    for (const [label, id] of rows) {
      this.#refs.monitorKv.append(el('div', { class: 'k' }, label), el('div', { class: 'v', id }, '—'));
    }

    const statRows = [
      ['请求 / 应答', 'sReqResp'],
      ['成功率', 'sRate'],
      ['超时 / CRC 错', 'sErrors'],
      ['从站异常 / 重试', 'sRetry'],
      ['最近往返耗时', 'sRtt'],
    ];
    for (const [label, id] of statRows) {
      this.#refs.statKv.append(el('div', { class: 'k' }, label), el('div', { class: 'v', id }, '—'));
    }
  }

  render(state) {
    if (!this.#refs.pollState) return;
    const { connection, monitor, stats, polling, calibration } = state;
    const connected = connection.status === 'connected';

    syncInput(this.#refs.pollInterval, polling.intervalMs);
    if (this.#refs.pollEnabled && this.#refs.pollEnabled.checked !== !!polling.enabled) {
      this.#refs.pollEnabled.checked = !!polling.enabled;
    }
    syncInput(this.#refs.calPpr, calibration.pulsesPerRev);
    syncInput(this.#refs.calLead, calibration.leadMm);

    const pill = this.#refs.pollState;
    pill.className = 'pill';
    if (!connected) {
      pill.textContent = '未连接';
      setText(this.#refs.pollInfo, '连接后可周期读取 P0B 监控参数。');
    } else if (polling.failures >= 3) {
      pill.classList.add('err');
      pill.textContent = '通信异常';
      setText(this.#refs.pollInfo, `连续 ${polling.failures} 次读取失败，请检查接线/参数。`);
    } else if (polling.enabled) {
      pill.classList.add('ok');
      pill.textContent = '刷新中';
      setText(this.#refs.pollInfo, `每 ${polling.intervalMs} ms 读取一次监控数据。`);
    } else {
      pill.classList.add('info');
      pill.textContent = '已暂停';
      setText(this.#refs.pollInfo, '周期刷新已暂停，可点击「自检」手动读取一次。');
    }

    // 状态位
    const status = monitor?.status;
    for (const chip of this.#refs.statusChips.querySelectorAll('.status-chip')) {
      const bit = Number(chip.dataset.bit);
      const map = ['inPosition', 'homingDone', 'running', 'fault', 'enabled', 'positiveLimit', 'negativeLimit'];
      chip.classList.toggle('on', !!status?.[map[bit]]);
    }

    // 数据
    const set = (id, text) => setText(document.getElementById(id), text);
    if (monitor) {
      set('mStatusWord', `0x${monitor.statusWord.toString(16).toUpperCase().padStart(4, '0')}　(${monitor.statusWord.toString(2).padStart(7, '0')})`);
      set('mGiven', `${monitor.givenPosition}`);
      set('mFeedback', `${monitor.feedbackPosition}　≈ ${monitor.positionMm.toFixed(3)} mm`);
      set('mEncoder', `${monitor.encoderPosition}`);
      set('mError', `${monitor.positionError}`);
      set('mSpeedCmd', `${monitor.speedCommand} rpm / ${monitor.speedCommandPulse} p/s`);
      set('mSpeedFb', `${monitor.speedFeedback} rpm / ${monitor.speedFeedbackPulse} p/s`);
      set('mVoltage', `${monitor.busVoltage.toFixed(1)} V`);
      set('mDi', `0x${monitor.di.toString(16).toUpperCase().padStart(4, '0')}`);
      set('mDo', `0x${monitor.do.toString(16).toUpperCase().padStart(4, '0')}`);
      set('mErrCode', `${monitor.errorCode}　${monitor.errorText}`);
      set('mUpdated', new Date(monitor.at).toLocaleTimeString('zh-CN', { hour12: false }));
    } else {
      for (const id of ['mStatusWord', 'mGiven', 'mFeedback', 'mEncoder', 'mError', 'mSpeedCmd', 'mSpeedFb', 'mVoltage', 'mDi', 'mDo', 'mErrCode', 'mUpdated']) {
        set(id, '—');
      }
    }

    // 统计
    const total = stats.requests || 0;
    const ok = stats.responses || 0;
    set('sReqResp', `${total} / ${ok}`);
    set('sRate', total ? `${((ok / total) * 100).toFixed(1)}%` : '—');
    set('sErrors', `${stats.timeouts} / ${stats.crcErrors}`);
    set('sRetry', `${stats.exceptions} / ${stats.retries}`);
    set('sRtt', stats.lastRttMs === null ? '—' : `${stats.lastRttMs.toFixed(1)} ms`);

    this.#renderExtras(state.extras);
  }

  /** 重量 / 电阻两块数据 */
  #renderExtras(extras) {
    const weight = extras?.weight;
    const weightError = extras?.weightError;
    if (this.#refs.weightKv) {
      clear(this.#refs.weightKv);
      if (weight) {
        this.#refs.weightKv.append(
          el('div', { class: 'k' }, '毛重'),
          el('div', { class: 'v' }, `${weight.text}（分度 ${weight.divisionText}）`),
          el('div', { class: 'k' }, '原始值'),
          el('div', { class: 'v' }, `${weight.raw}`),
          el('div', { class: 'k' }, '更新时间'),
          el('div', { class: 'v' }, new Date(weight.at).toLocaleTimeString('zh-CN', { hour12: false })),
        );
      } else if (weightError) {
        this.#refs.weightKv.append(
          el('div', { class: 'k' }, '状态'),
          el('div', { class: 'v', style: 'color:#D94040' }, weightError),
        );
      } else {
        this.#refs.weightKv.append(el('div', { class: 'k' }, '状态'), el('div', { class: 'v' }, '—'));
      }
    }

    const resistance = extras?.resistance;
    const resistanceError = extras?.resistanceError;
    if (this.#refs.resistanceKv) {
      clear(this.#refs.resistanceKv);
      if (resistance) {
        const channels = resistance.channels ?? [];
        this.#refs.resistanceKv.append(
          el('div', { class: 'k' }, '通道数'),
          el('div', { class: 'v' }, `${resistance.channelCount ?? channels.length}（${resistance.complete ? '完整' : '不完整'}）`),
        );
        for (const channel of channels) {
          this.#refs.resistanceKv.append(
            el('div', { class: 'k' }, `通道 ${channel.index}`),
            el('div', { class: 'v' }, `${channel.ohms.toFixed(1)} Ω（原始 ${channel.raw}）`),
          );
        }
      } else if (resistanceError) {
        this.#refs.resistanceKv.append(
          el('div', { class: 'k' }, '状态'),
          el('div', { class: 'v', style: 'color:#D94040' }, resistanceError),
        );
      } else {
        this.#refs.resistanceKv.append(el('div', { class: 'k' }, '状态'), el('div', { class: 'v' }, '—'));
      }
    }
  }
}
