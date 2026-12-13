/**
 * 主界面视图：严格对应 1024×600 平板原型的三栏布局。
 *
 * 界面只调用 actions，不直接操作协议层：
 *  - 行程/受力/保持时间 → 工艺参数（持久化）
 *  - 归零 → 回零 + 位置清零；进量 → 行程 +0.1 mm
 *  - 上升/下降 → 相对点动 ±0.1 mm；停止 → 控制字 Bit5
 *  - 开始测试 → 压接 → 保压 → 判定 → 复位 → 记录
 */
import { $, el, clear, setText, pad0, formatClock } from './dom.js';

const PHASE_TEXT = {
  idle: '待机',
  moving: '压接中',
  holding: '保持中',
  returning: '复位中',
  done: '已保存',
  error: '异常',
};

export class MainView {
  #toast;
  #onOpenComm;
  #getActions;
  #state = {
    connection: { status: 'disconnected' },
    monitor: null,
    extras: null,
    process: { travelMm: 0, forceKg: 0, holdSec: 0 },
    testRun: { phase: 'idle', message: '' },
    motion: { busy: false, phase: 'idle', message: '' },
    records: [],
  };

  constructor({ toast, onOpenComm, getActions }) {
    this.#toast = toast;
    this.#onOpenComm = onOpenComm;
    this.#getActions = getActions;
  }

  #actions() {
    return this.#getActions?.() ?? null;
  }

  mount() {
    const actions = () => this.#actions();

    // ---- 顶部 ----
    $('#btnComm')?.addEventListener('click', () => this.#onOpenComm?.('connection'));
    const tick = () => setText($('#metaTime'), formatClock());
    tick();
    setInterval(tick, 1000);

    // ---- 行程设置：归零（仅清零设定值）/ 减量 / 进量 / 直接输入 ----
    $('#btnZero')?.addEventListener('click', () => actions()?.setTravel(0));
    bindRepeatPress($('#btnTravel'), () => actions()?.adjustTravel());
    bindRepeatPress($('#btnTravelBack'), () => actions()?.stepTravel(-1));
    $('#travelInput')?.addEventListener('change', (event) => actions()?.setTravel(Number(event.target.value)));

    // ---- 电机调节：上升 / 下降（短按一步、长按连续、松开停止）----
    bindHoldJog($('#btnMotorUp'), 1, actions);
    bindHoldJog($('#btnMotorDown'), -1, actions);
    $('#stepSelect')?.addEventListener('change', (event) => actions()?.setStepMm(Number(event.target.value)));
    window.addEventListener('keydown', (event) => {
      if (event.key === 'Escape') actions()?.stopMotion();
    });

    // ---- 受力设置 ----
    bindRepeatPress($('#btnForceUp'), () => actions()?.adjustForce(0.01));
    bindRepeatPress($('#btnForceDown'), () => actions()?.adjustForce(-0.01));
    $('#btnForceZero')?.addEventListener('click', () => actions()?.zeroForce());

    // ---- 保持时间 ----
    bindRepeatPress($('#btnHoldAdd'), () => actions()?.adjustHold(0.1));
    bindRepeatPress($('#btnHoldSub'), () => actions()?.adjustHold(-0.1));
    $('#btnHoldZero')?.addEventListener('click', () => actions()?.zeroHold());

    // 受力 / 保持时间：支持键盘直接输入
    $('#forceInput')?.addEventListener('change', (event) => actions()?.setForce(Number(event.target.value)));
    $('#holdInput')?.addEventListener('change', (event) => actions()?.setHold(Number(event.target.value)));

    // 输入完成：回车收起键盘；点击其他区域也收起
    document.addEventListener('keydown', (event) => {
      if (event.key === 'Enter' && event.target instanceof HTMLInputElement) event.target.blur();
    });
    document.addEventListener('pointerdown', (event) => {
      const active = document.activeElement;
      if (active instanceof HTMLInputElement && event.target !== active) active.blur();
    });

    // ---- 操作区 ----
    $('#btnSave')?.addEventListener('click', () => actions()?.saveConditions());
    $('#btnBrowse')?.addEventListener('click', () => actions()?.browseRecords());
    $('#btnStart')?.addEventListener('click', () => actions()?.startTest());

    // 急停：按下立即执行（安全功能不做二次确认）
    $('#btnEStop')?.addEventListener('click', () => actions()?.emergencyStop());
  }

  /** 通信状态（顶部胶囊） */
  renderComm({ connection, monitor, extras }) {
    this.#state.connection = connection;
    this.#state.monitor = monitor;
    this.#state.extras = extras;
    const connected = connection?.status === 'connected';
    const dot = $('#commDot');
    const text = $('#commText');
    if (dot && text) {
      dot.className = 'dot';
      if (connection?.status === 'connecting') {
        dot.classList.add('busy');
        text.textContent = 'RS-485 连接中…';
      } else if (connected) {
        dot.classList.add('ok');
        text.textContent = 'RS-485 通信在线';
      } else if (connection?.status === 'error') {
        dot.classList.add('err');
        text.textContent = 'RS-485 通信异常';
      } else {
        text.textContent = 'RS-485 未连接';
      }
    }
    this.#renderLiveValues();
    this.#renderStatus();
  }

  /** 业务状态（工艺参数、记录、运行状态） */
  render(state) {
    this.#state = { ...this.#state, ...state };
    const process = state.process ?? this.#state.process;
    setText($('#travelTag'), `步进 ${process.stepMm ?? 0.1} mm / 次`);
    const travelInput = $('#travelInput');
    if (travelInput && document.activeElement !== travelInput) {
      travelInput.value = Number(process.travelMm).toFixed(2);
    }
    const forceInput = $('#forceInput');
    if (forceInput && document.activeElement !== forceInput) {
      forceInput.value = Number(process.forceKg).toFixed(2);
    }
    const holdInput = $('#holdInput');
    if (holdInput && document.activeElement !== holdInput) {
      holdInput.value = Number(process.holdSec).toFixed(1);
    }
    setText($('#metaSeq'), nextSeqText(state.records));

    // 步长下拉：跟随状态（切换时避免打断用户操作）
    const stepSelect = $('#stepSelect');
    if (stepSelect && document.activeElement !== stepSelect) {
      stepSelect.value = String(process.stepMm ?? 0.1);
    }

    this.#renderRecords(state.records ?? []);
    this.#renderLiveValues();
    this.#renderStatus();
  }

  #renderLiveValues() {
    const extras = this.#state.extras;
    const weight = extras?.weight;
    const resistance = extras?.resistance?.channels?.[0];
    if (weight) setText($('#forceLive'), Number(weight.kg).toFixed(3));
    if (resistance) setText($('#resLive'), resistance.ohms.toFixed(1).padStart(5, '0'));
  }

  #renderStatus() {
    const pill = $('#statusPill');
    const desc = $('#statusDesc');
    if (!pill || !desc) return;

    const state = this.#state;
    const testRun = state.testRun ?? { phase: 'idle' };
    const motion = state.motion ?? { busy: false, phase: 'idle', message: '' };
    const connected = state.connection?.status === 'connected';

    let phase = testRun.phase ?? 'idle';
    let message = testRun.message ?? '';
    if (phase === 'idle' && motion.busy) {
      phase = motion.phase === 'homing' ? 'moving' : 'moving';
      message = motion.message || (motion.phase === 'homing' ? '回零中…' : '运动中…');
    }

    const text = motion.phase === 'homing' && motion.busy ? '回零中' : (PHASE_TEXT[phase] ?? '待机');
    pill.className = `status-pill${phase === 'idle' ? '' : phase === 'done' ? ' done' : phase === 'error' ? '' : ' testing'}`;
    pill.textContent = text;

    let descText = message;
    if (!descText) {
      if (!connected) {
        descText = '压接 → 保压 → 复位，自动保存记录';
      } else {
        const monitor = state.monitor;
        const weight = state.extras?.weight;
        const resistance = state.extras?.resistance?.channels?.[0];
        descText = [
          monitor ? `轴反馈 ${monitor.positionMm.toFixed(2)} mm` : null,
          weight ? `测力 ${weight.kg.toFixed(3)} kg` : null,
          resistance ? `电阻 ${resistance.ohms.toFixed(1)} Ω` : null,
        ].filter(Boolean).join('　') || '已连接，等待开始测试。';
      }
    }
    // 运动/测试进行中提示可用 ESC 停止
    if (motion.busy || phase === 'moving' || phase === 'holding' || phase === 'returning') {
      descText = `${descText}　（按 ESC 停止）`;
    }
    setText(desc, descText);
  }

  #renderRecords(records) {
    const body = $('#recordBody');
    if (!body) return;
    clear(body);
    for (const record of records) {
      const row = el('tr', { class: record.pass ? '' : 'row-fail' },
        el('td', { text: record.seq }),
        el('td', { text: String(record.time).slice(5) }),
        el('td', { text: Number(record.travelMm).toFixed(2) }),
        el('td', { text: Number(record.forceKg).toFixed(3) }),
        el('td', { text: Number(record.holdSec).toFixed(1) }),
        el('td', { text: Number(record.pressureKg).toFixed(3) }),
        el('td', { text: Number(record.resistanceOhm).toFixed(1) }),
      );
      body.append(row);
    }
  }
}

function nextSeqText(records) {
  const max = (records ?? []).reduce((acc, item) => Math.max(acc, Number(item.seq) || 0), 0);
  return pad0(max + 1, 3);
}

/**
 * 绑定「点按一次 / 长按连续」的数值调整行为。
 * - 按下立即执行一次
 * - 按住超过 400 ms 后每 90 ms 重复一次
 * - 松开 / 移出 / 取消立即停止
 */
function bindRepeatPress(button, onStep) {
  if (!button) return;
  let delayTimer = null;
  let repeatTimer = null;

  const stop = () => {
    if (delayTimer) {
      clearTimeout(delayTimer);
      delayTimer = null;
    }
    if (repeatTimer) {
      clearInterval(repeatTimer);
      repeatTimer = null;
    }
  };

  button.addEventListener('pointerdown', (event) => {
    if (event.button != null && event.button !== 0) return;
    event.preventDefault();
    stop();
    onStep();
    delayTimer = setTimeout(() => {
      delayTimer = null;
      repeatTimer = setInterval(onStep, 90);
    }, 400);
  });
  button.addEventListener('pointerup', stop);
  button.addEventListener('pointerleave', stop);
  button.addEventListener('pointercancel', stop);
  // 指针按下时已执行过一次，避免 click 重复触发
  button.addEventListener('click', (event) => event.preventDefault());
}

/**
 * 绑定「短按一步 / 长按连续」的点动行为。
 * - 按下后 350 ms 内松开 → 单步（0.1 mm）
 * - 按住超过 350 ms → 进入连续运动，松开/移出/取消 → 停止
 */
function bindHoldJog(button, direction, getActions) {
  if (!button) return;
  let timer = null;
  let longPress = false;

  const stopLongPress = () => {
    if (timer) {
      clearTimeout(timer);
      timer = null;
    }
    if (longPress) {
      longPress = false;
      getActions()?.jogStop();
    }
  };

  button.addEventListener('pointerdown', (event) => {
    if (event.button != null && event.button !== 0) return;
    event.preventDefault();
    button.setPointerCapture?.(event.pointerId);
    longPress = false;
    timer = setTimeout(() => {
      timer = null;
      longPress = true;
      getActions()?.jogStart(direction);
    }, 350);
  });

  button.addEventListener('pointerup', () => {
    if (longPress) {
      stopLongPress();
    } else if (timer) {
      clearTimeout(timer);
      timer = null;
      // 短按：走一步
      if (direction > 0) getActions()?.jogUp();
      else getActions()?.jogDown();
    }
  });

  button.addEventListener('pointercancel', stopLongPress);
  button.addEventListener('lostpointercapture', stopLongPress);
}
