/**
 * 工艺与机械参数（当前为“假设值”，现场确认后只需改这里）。
 *
 * 待现场确认的项统一标了 [假设]：
 *   - 丝杆导程 leadMm
 *   - 可用行程上限 maxTravelMm / 安全余量 safeMarginMm
 *   - 方向：verticalUpIsPositive（上升对应坐标正方向）
 *   - 判据：受力允差 forceToleranceKg、电阻合格范围
 */
export const PROCESS_DEFAULTS = Object.freeze({
  /** [假设] 丝杆导程 mm/圈（与驱动器的每圈指令数共同决定 mm ↔ 指令数） */
  leadMm: 4.0,
  /** 每圈指令数（= CL257R 的 P05-01，真机实测 1000） */
  pulsesPerRev: 1000,

  /** [假设] 可用行程上限与安全余量（mm） */
  maxTravelMm: 30,
  safeMarginMm: 2,

  /** [假设] 上升 = 坐标正方向 */
  verticalUpIsPositive: true,

  /** 长按点动：按下超过该时长开始连续运动，松开停止 */
  jogLongPressDelayMs: 350,
  /** 长按连续运动：一次下发到最大行程，按速度连续走；松开立即停止 */
  jogSpeedMmPerSec: 5,
  /** 长按一次最多允许走的行程（mm），仍受软限位/撞机保护 */
  jogTravelMm: 30,
  /** 长按停止时的减速时间（ms），越小松手后余量越小 */
  jogDecelMs: 50,

  /** 压接/返回单程固定时长（ms）：不论行程多少都按此时长走完，速度曲线慢→快→慢 */
  pressProfileMs: 2000,
  /** 压接过程中测力轮询间隔（ms） */
  forcePollMs: 120,
  /** 受力达标后快速停止的减速时间（ms） */
  fastStopDecelMs: 100,
  jogSpeedRpm: 60,
  jogMaxHoldMs: 15000,
  /** 撞机/超载保护：运动过程中【正压力】超过该值立即急停（负值=未接触/回程，不触发） */
  collisionForceKg: 5.0,
  safetyPollMs: 250,

  /** 界面步进 */
  travelStepMm: 0.1,
  forceStepKg: 0.01,
  holdStepSec: 0.1,

  /** 运动参数（P10-32/33/34 的目标值） */
  travelSpeedRpm: 60,
  accelMs: 100,
  decelMs: 100,

  /** 回零 */
  homingMode: 17,
  homingSpeedRpm: 120,
  homingTimeoutMs: 20000,

  /** 定位/回零完成等待超时 */
  moveTimeoutMs: 15000,
  inPositionPollMs: 120,

  /** [假设] 判据：受力允差（kg）、电阻合格区间（Ω） */
  forceToleranceKg: 0.05,
  resistanceMinOhm: 10.0,
  resistanceMaxOhm: 14.0,

  /** 记录保留条数 */
  maxRecords: 200,

  /** 浏览器 localStorage 键 */
  storageKey: 'duelspot.html.settings.v1',
  recordsKey: 'duelspot.html.records.v1',
});

/** 指令数 ↔ 毫米 */
export function countsToMm(counts, { pulsesPerRev, leadMm } = PROCESS_DEFAULTS) {
  if (!pulsesPerRev) return 0;
  return (counts / pulsesPerRev) * leadMm;
}

export function mmToCounts(mm, { pulsesPerRev, leadMm } = PROCESS_DEFAULTS) {
  if (!leadMm) return 0;
  return Math.round((mm / leadMm) * pulsesPerRev);
}
