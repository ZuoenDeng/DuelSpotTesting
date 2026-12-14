/**
 * 浏览器 UI 冒烟测试（可选工具，需要 puppeteer-core + 本机 Chrome/Edge）。
 *
 * 用法：
 *   1) 先启动本地服务器：双击 start-web.cmd（或 python -m http.server 8099）
 *   2) cd Code/web && npm i puppeteer-core
 *   3) node tests/ui-smoke.mjs
 *
 * 环境变量：
 *   WEB_URL      默认 http://127.0.0.1:8099/
 *   BROWSER_PATH 默认 C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe
 *   SHOT_DIR     默认 ./docs/screenshots
 */
import puppeteer from 'puppeteer-core';
import path from 'node:path';
import fs from 'node:fs';

const URL = process.env.WEB_URL ?? 'http://127.0.0.1:8099/';
const BROWSER_PATH = process.env.BROWSER_PATH ?? 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const SHOT_DIR = process.env.SHOT_DIR ?? path.join(process.cwd(), 'docs', 'screenshots');
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

const results = [];
let failures = 0;

function check(name, condition, detail = '') {
  if (condition) {
    results.push(`  PASS  ${name}`);
  } else {
    failures += 1;
    results.push(`  FAIL  ${name}${detail ? `\n        ${detail}` : ''}`);
  }
}

if (!fs.existsSync(SHOT_DIR)) fs.mkdirSync(SHOT_DIR, { recursive: true });

const browser = await puppeteer.launch({
  executablePath: BROWSER_PATH,
  headless: 'new',
  args: ['--no-first-run', '--disable-gpu', '--window-size=1280,800'],
  defaultViewport: { width: 1280, height: 800 },
});

const page = await browser.newPage();
const consoleErrors = [];
const pageErrors = [];
page.on('console', (msg) => { if (msg.type() === 'error') consoleErrors.push(msg.text()); });
page.on('pageerror', (err) => pageErrors.push(err.message));
let dialogOpened = false;
page.on('dialog', async (dialog) => { dialogOpened = true; await dialog.dismiss(); });

await page.goto(URL, { waitUntil: 'networkidle2', timeout: 20000 });
await page.waitForFunction(() => !!window.__cl257rApp, { timeout: 10000 });
check('页面加载并初始化 App', true);
check('无未捕获的 JS 异常', pageErrors.length === 0, pageErrors.join('\n'));
check('无 console.error', consoleErrors.length === 0, consoleErrors.join('\n'));

const initial = await page.evaluate(() => ({
  status: window.__cl257rApp.store.get().connection.status,
  commText: document.getElementById('commText').textContent,
  tabs: Array.from(document.querySelectorAll('#drawerTabs .tab')).map((el) => el.textContent),
}));
check('初始未连接', initial.status === 'disconnected', JSON.stringify(initial));
check('顶部通信状态文案正常', initial.commText.includes('未连接'), initial.commText);
check('抽屉只有「设备/监控/日志」三个页签（无参数设置）',
  initial.tabs.length === 3 && initial.tabs.join(',') === '设备,监控,日志', initial.tabs.join(','));
await page.screenshot({ path: path.join(SHOT_DIR, '01-主界面.png') });

// 打开设备页
await page.click('#btnComm');
await sleep(300);
const panel = await page.evaluate(() => ({
  drawerVisible: !document.getElementById('drawer').hidden,
  deviceRows: document.querySelectorAll('#deviceList .device-row').length,
  idleRows: document.querySelectorAll('#deviceList .device-row.idle').length,
  connInfo: document.getElementById('connInfo').textContent,
  hasPortButtons: !!document.getElementById('btnSelectPort') && !!document.getElementById('btnMock'),
}));
check('点击顶部状态胶囊可打开设备面板', panel.drawerVisible);
check('连接按钮下方显示三台从机状态', panel.deviceRows === 3, String(panel.deviceRows));
check('未连接时三台从机显示为未连接', panel.idleRows === 3, String(panel.idleRows));
check('界面显示固定通信参数（9600 8N1）', panel.connInfo.includes('9600') && panel.connInfo.includes('无校验'), panel.connInfo);
check('串口选择与模拟设备按钮存在', panel.hasPortButtons);

const extrasUi = await page.evaluate(() => ({
  eStop: !!document.getElementById('btnEStop'),
  motionSpeed: !!document.getElementById('motionSpeed'),
  motionRead: !!document.getElementById('btnReadMotion'),
  stepSelect: !!document.getElementById('stepSelect'),
  stepOptions: document.getElementById('stepSelect')?.options.length ?? 0,
  forceInput: document.getElementById('forceInput')?.tagName ?? '',
  holdInput: document.getElementById('holdInput')?.tagName ?? '',
}));
check('主界面有急停按钮', extrasUi.eStop);
check('设备页有运动参数读写入口', extrasUi.motionSpeed && extrasUi.motionRead);
check('主界面有步长选择（0.01~5 mm）', extrasUi.stepSelect && extrasUi.stepOptions === 7);
check('受力值支持键盘输入', extrasUi.forceInput === 'INPUT');
check('保持时间支持键盘输入', extrasUi.holdInput === 'INPUT');

const motorCard = await page.evaluate(() => ({
  count: document.querySelectorAll('.motor-btns button').length,
  ids: Array.from(document.querySelectorAll('.motor-btns button')).map((button) => button.id),
}));
check('电机调节还原为原型两按钮（上升/下降）',
  motorCard.count === 2 && motorCard.ids.join(',') === 'btnMotorUp,btnMotorDown',
  JSON.stringify(motorCard));
await page.screenshot({ path: path.join(SHOT_DIR, '02-设备页.png') });

// 模拟设备连接
await page.click('#btnMock');
await sleep(200);
await page.click('#btnConnect');
await page.waitForFunction(() => window.__cl257rApp.store.get().connection.status === 'connected', { timeout: 10000 })
  .then(() => check('模拟设备连接成功', true))
  .catch(async (err) => {
    const s = await page.evaluate(() => window.__cl257rApp.store.get().connection);
    check('模拟设备连接成功', false, `${err.message}｜${JSON.stringify(s)}`);
  });

await sleep(1200);
const connected = await page.evaluate(() => {
  const s = window.__cl257rApp.store.get();
  return {
    status: s.connection.status,
    deviceStatus: s.deviceStatus,
    rows: Array.from(document.querySelectorAll('#deviceList .device-row')).map((row) => ({
      key: row.dataset.key,
      state: row.className,
      detail: row.querySelector('.device-detail')?.textContent ?? '',
    })),
    onlineRows: document.querySelectorAll('#deviceList .device-row.online').length,
    modalOpen: !document.querySelector('.modal-mask').hidden,
    commText: document.getElementById('commText').textContent,
    monitor: s.monitor,
    extras: s.extras,
    force: document.getElementById('forceLive').textContent,
    res: document.getElementById('resLive').textContent,
  };
});
check('连接成功', connected.status === 'connected', connected.status);
check('三台从机全部在线', connected.onlineRows === 3, JSON.stringify(connected.rows));
check('重量变送器状态显示读数', connected.rows.some((r) => r.key === 'weight' && r.detail.includes('kg')), JSON.stringify(connected.rows));
check('电阻模块状态显示读数', connected.rows.some((r) => r.key === 'resistance' && r.detail.includes('Ω')), JSON.stringify(connected.rows));
check('步进驱动器状态显示状态字', connected.rows.some((r) => r.key === 'stepper' && r.detail.includes('状态字')), JSON.stringify(connected.rows));
check('全部在线时不弹失联提示', connected.modalOpen === false);
check('顶部显示通信在线', connected.commText.includes('在线'), connected.commText);
check('主界面测力值显示真实重量', Math.abs(parseFloat(connected.force) - 2.34) < 0.02, connected.force);

check('主界面电阻值显示真实读数', Math.abs(parseFloat(connected.res) - 12.4) < 0.2, connected.res);
await page.screenshot({ path: path.join(SHOT_DIR, '03-已连接.png') });

// 关闭抽屉，回到主界面做运动与测试
await page.click('#drawerClose');
await sleep(300);

// 急停：按下立即执行，不应弹确认框
await page.click('#btnEStop');
await sleep(400);
check('急停按下立即执行（无确认弹窗）', dialogOpened === false);
await sleep(400);

// 长按「上升」：连续运动，松开停止（先把步长设为 5 mm，速度 = 5 mm/s）
await page.select('#stepSelect', '5');
await sleep(150);
const upHandle = await page.$('#btnMotorUp');
const upBox = await upHandle.boundingBox();
await page.mouse.move(upBox.x + upBox.width / 2, upBox.y + upBox.height / 2);
await page.mouse.down();
await sleep(900);
const duringHold = await page.evaluate(() => ({
  busy: window.__cl257rApp.store.get().motion.busy,
  message: window.__cl257rApp.store.get().motion.message,
}));
await page.mouse.up();
await sleep(700);
const afterRelease = await page.evaluate(() => ({
  busy: window.__cl257rApp.store.get().motion.busy,
  position: window.__cl257rApp.store.get().monitor?.feedbackPosition ?? null,
}));
check('长按上升进入连续运动', duringHold.busy === true && duringHold.message.includes('上升中'), JSON.stringify(duringHold));
check('长按期间位置持续增加', (afterRelease.position ?? 0) > 200, JSON.stringify(afterRelease));
check('松开后停止连续运动', afterRelease.busy === false, JSON.stringify(afterRelease));

// 归零：仅把行程设定值清零，不驱动电机
await page.click('#btnTravel');
await sleep(250);
const afterAdd = await page.evaluate(() => document.getElementById('travelInput').value);
check('加按钮按固定 0.01 mm 增加', Math.abs(Number(afterAdd) - 0.01) < 0.0005, afterAdd);

await page.click('#btnTravelBack');
await sleep(250);
const afterBack = await page.evaluate(() => document.getElementById('travelInput').value);
check('减量按钮可减少设定值', Number(afterBack) === 0, afterBack);

await page.evaluate(() => {
  const input = document.getElementById('travelInput');
  input.value = '2.5';
  input.dispatchEvent(new Event('change', { bubbles: true }));
});
await sleep(250);
const afterInput = await page.evaluate(() => window.__cl257rApp.store.get().process.travelMm);
check('行程数值可直接输入', Math.abs(afterInput - 2.5) < 0.001, String(afterInput));

await page.click('#btnZero');
await sleep(300);
const zeroState = await page.evaluate(() => ({
  travel: document.getElementById('travelInput').value,
  position: window.__cl257rApp.store.get().monitor?.feedbackPosition ?? null,
}));
check('归零只清零行程设定值', Number(zeroState.travel) === 0, JSON.stringify(zeroState));
check('归零不驱动电机（位置不变）', zeroState.position > 200, JSON.stringify(zeroState));

// 驱动器回零走设备页入口（测试里直接调用对应动作）
await page.evaluate(() => window.__cl257rApp.controller.actions.homing());
await sleep(1500);
const homedState = await page.evaluate(() => ({
  position: window.__cl257rApp.store.get().monitor?.feedbackPosition ?? null,
  homingDone: window.__cl257rApp.store.get().monitor?.status?.homingDone,
}));
check('驱动器回零后位置回到 0', homedState.position === 0, JSON.stringify(homedState));

// 把步长调回 0.1 mm，短按应为 25 指令
await page.select('#stepSelect', '0.1');
await sleep(200);

// 短按「上升」：走一步 0.1 mm（25 指令）
await page.click('#btnMotorUp');
await sleep(900);
const jogState = await page.evaluate(() => ({
  position: window.__cl257rApp.store.get().monitor?.feedbackPosition ?? null,
}));
check('短按上升后位置增加（0.1 mm）', jogState.position === 25, JSON.stringify(jogState));
await page.click('#btnZero');
await sleep(1500);

// 设置工艺参数：行程 0.5 mm、受力 0.05 kg、保持 0.1 s
await page.evaluate(() => {
  const input = document.getElementById('travelInput');
  input.value = '0.5';
  input.dispatchEvent(new Event('change', { bubbles: true }));
});
await sleep(150);
for (let i = 0; i < 5; i += 1) await page.click('#btnForceUp');
await page.click('#btnHoldAdd');
await sleep(200);
const processState = await page.evaluate(() => window.__cl257rApp.store.get().process);
check('工艺参数设置生效（0.5 mm / 0.05 kg / 0.1 s）',
  Math.abs(processState.travelMm - 0.5) < 0.01 &&
  Math.abs(processState.forceKg - 0.05) < 0.001 &&
  processState.holdSec >= 0.1,
  JSON.stringify(processState));

// 开始测试：压接 → 保压 → 判定 → 复位 → 记录
const preTestPosition = await page.evaluate(() => window.__cl257rApp.store.get().monitor?.feedbackPosition ?? null);
await page.click('#btnStart');
await page.waitForFunction(() => window.__cl257rApp.store.get().testRun.phase === 'done', { timeout: 20000 })
  .then(() => check('测试流程走完（压接/保压/判定/复位）', true))
  .catch(async () => {
    const run = await page.evaluate(() => window.__cl257rApp.store.get().testRun);
    check('测试流程走完（压接/保压/判定/复位）', false, JSON.stringify(run));
  });
await sleep(400);
const afterTest = await page.evaluate(() => ({
  records: window.__cl257rApp.store.get().records.length,
  rows: document.querySelectorAll('#recordBody tr').length,
  testRun: window.__cl257rApp.store.get().testRun,
  position: window.__cl257rApp.store.get().monitor?.feedbackPosition ?? null,
}));
check('测试后生成一条记录', afterTest.records === 1, JSON.stringify(afterTest.testRun));
check('记录表出现一行', afterTest.rows === 1, String(afterTest.rows));
check('测试后相对退回起点', afterTest.position === preTestPosition, String(afterTest.position) + ' vs ' + String(preTestPosition));

// 浏览数据：弹窗显示记录
await page.click('#btnBrowse');
await sleep(400);
const browseState = await page.evaluate(() => ({
  open: !document.querySelector('.modal-mask').hidden,
  title: document.querySelector('.modal-title')?.textContent ?? '',
}));
check('浏览数据弹窗显示测试记录', browseState.open && browseState.title.includes('测试数据'), JSON.stringify(browseState));
await page.screenshot({ path: path.join(SHOT_DIR, '07-测试完成.png') });
await page.evaluate(() => {
  const buttons = document.querySelectorAll('.modal-actions button');
  buttons[buttons.length - 1]?.click();
});
await sleep(300);

// 重新打开抽屉，继续检查监控页与日志页
await page.click('#btnComm');
await sleep(300);

// 监控页：重量 / 电阻
await page.click('[data-tab="monitor"]');
await sleep(400);
const monitorText = await page.evaluate(() => ({
  weight: document.getElementById('weightKv').textContent,
  resistance: document.getElementById('resistanceKv').textContent,
  voltage: document.getElementById('mVoltage').textContent,
}));
check('监控页显示重量读数', monitorText.weight.includes('kg'), monitorText.weight);
check('监控页显示电阻读数', monitorText.resistance.includes('Ω'), monitorText.resistance);
check('监控页驱动器电压正常', monitorText.voltage.includes('48'), monitorText.voltage);
await page.screenshot({ path: path.join(SHOT_DIR, '04-监控页.png') });

// 日志页
await page.click('[data-tab="log"]');
await sleep(300);
const logInfo = await page.evaluate(() => ({
  lines: document.querySelectorAll('#logList .log-line').length,
  hasTx: !!document.querySelector('#logList .log-line.tx'),
  hasRx: !!document.querySelector('#logList .log-line.rx'),
}));
check('日志页有收发记录', logInfo.lines > 3, JSON.stringify(logInfo));
check('日志包含 TX 与 RX', logInfo.hasTx && logInfo.hasRx, JSON.stringify(logInfo));
await page.screenshot({ path: path.join(SHOT_DIR, '05-日志页.png') });

// 失联弹窗与处置（模拟设备：把重量变送器从模拟总线移除）
await page.evaluate(() => window.__cl257rApp.simulateOffline('weight'));
await sleep(700);
const alertState = await page.evaluate(() => ({
  open: !document.querySelector('.modal-mask').hidden,
  title: document.querySelector('.modal-title')?.textContent ?? '',
  buttons: Array.from(document.querySelectorAll('.modal-actions button')).map((button) => button.textContent),
  weightState: window.__cl257rApp.store.get().deviceStatus.weight.state,
}));
check('从机失联时弹出提示', alertState.open, JSON.stringify(alertState));
check('弹窗指明失联设备', alertState.title.includes('重量变送器'), alertState.title);
check('弹窗提供处置方案（重试 / 仅用在线设备 / 日志）',
  alertState.buttons.some((item) => item.includes('重试')) &&
  alertState.buttons.some((item) => item.includes('仅使用在线设备')) &&
  alertState.buttons.some((item) => item.includes('查看日志')),
  alertState.buttons.join(' / '));
check('失联设备状态转为离线', alertState.weightState === 'offline', alertState.weightState);
await page.screenshot({ path: path.join(SHOT_DIR, '06-失联提示.png') });

// 选择「仅使用在线设备」
await page.evaluate(() => {
  const button = Array.from(document.querySelectorAll('.modal-actions button'))
    .find((item) => item.textContent.includes('仅使用在线设备'));
  button?.click();
});
await sleep(500);
const ignoredState = await page.evaluate(() => ({
  weight: window.__cl257rApp.store.get().deviceStatus.weight.state,
  onlineRows: document.querySelectorAll('#deviceList .device-row.online').length,
}));
check('忽略后重量变送器标记为已忽略', ignoredState.weight === 'ignored', ignoredState.weight);
check('其余两台从机保持在线', ignoredState.onlineRows === 2, String(ignoredState.onlineRows));

// 断开后状态复位（用 DOM 直接派发，避免弹窗/遮罩挡住点击）
await page.evaluate(() => {
  document.querySelector('[data-tab="connection"]')?.click();
  document.getElementById('btnDisconnect')?.click();
});
await sleep(500);
const afterDisconnect = await page.evaluate(() => ({
  status: window.__cl257rApp.store.get().connection.status,
  idleRows: document.querySelectorAll('#deviceList .device-row.idle').length,
}));
check('断开后连接状态复位', afterDisconnect.status === 'disconnected', afterDisconnect.status);
check('断开后三台从机回到未连接', afterDisconnect.idleRows === 3, String(afterDisconnect.idleRows));

// 关闭抽屉（断开测试后抽屉仍开着），再测长按连发
await page.click('#drawerClose');
await sleep(300);

// 长按「加」连续增加（数值调整按钮支持长按连发）
const holdBefore = await page.evaluate(() => window.__cl257rApp.store.get().process.holdSec);
const holdAddHandle = await page.$('#btnHoldAdd');
const holdAddBox = await holdAddHandle.boundingBox();
await page.mouse.move(holdAddBox.x + holdAddBox.width / 2, holdAddBox.y + holdAddBox.height / 2);
await page.mouse.down();
await sleep(1200);
await page.mouse.up();
await sleep(250);
const holdAfter = await page.evaluate(() => window.__cl257rApp.store.get().process.holdSec);
check('长按加号可连续增加数值', holdAfter - holdBefore >= 0.5, `${holdBefore} -> ${holdAfter}`);

console.log('WEB UI 冒烟测试');
console.log(results.join('\n'));
console.log(`\n共 ${results.length} 项，失败 ${failures} 项`);
if (pageErrors.length) console.log('\npageerror:\n' + pageErrors.join('\n'));
if (consoleErrors.length) console.log('\nconsole.error:\n' + consoleErrors.join('\n'));

await browser.close();
process.exit(failures === 0 ? 0 : 1);
