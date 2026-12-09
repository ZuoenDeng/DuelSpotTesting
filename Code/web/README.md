# Web 验证版（PC 浏览器 + Web Serial）

第 1 步功能先在 PC 上逐项验证，验证通过的协议/驱动逻辑再对照移植到 Android。

## 运行

双击 `start-web.cmd`（起本地静态服务器并打开 `http://localhost:8099/`）。
**必须用 Chrome 或 Edge**（Web Serial 只在 Chromium 内核、且页面通过 `http://localhost` 或 https 打开时可用）。

没有硬件时，把「传输方式」切到 **模拟设备**，可以完整演练界面、监控、日志、参数读取与异常提示。

## 文件结构

```
web/
├── index.html                      视图骨架（1024×600，与平板原型一致）
├── assets/app.css                  样式
├── start-web.cmd                   启动本地服务器
├── js/
│   ├── core/                       协议层（不依赖浏览器）
│   │   ├── utils.js                hex/时间工具
│   │   ├── modbus/crc16.js         CRC16
│   │   ├── modbus/rtu.js           RTU 帧构造/解析/异常/日志摘要
│   │   ├── modbus/master.js        事务排队、超时、重试、回显处理、统计
│   │   └── log/event-bus.js, ring-log.js
│   ├── transport/                  传输层
│   │   ├── transport.js            接口、串口参数预设
│   │   ├── web-serial-transport.js Web Serial 实现
│   │   ├── mock-transport.js       虚拟 CL257R（无硬件演练/单测）
│   │   ├── mock-resistance-transport.js  虚拟 R-X08 电阻模块
│   │   ├── mock-y201-transport.js        虚拟 Y201 重量变送器
│   │   └── mock-bus-transport.js         模拟 485 总线（多设备按站号路由）
│   ├── config/                     固定配置（出厂参数 / 工艺与机械假设值）
│   │   ├── device-config.js        9600 8N1、站号 1/2/3（出厂固化，界面不可改）
│   │   └── process-config.js       导程/行程上限/方向/判据等（当前为假设值）
│   ├── data/records-store.js       测试记录持久化 + CSV 导出
│   ├── driver/                     设备层
│   │   ├── cl257r-registers.js     寄存器与参数目录
│   │   ├── cl257r-codec.js         状态字/控制字/32 位整数/位置换算
│   │   ├── cl257r-driver.js        设备 API：probe/监控快照/参数/扫描
│   │   ├── y201-registers.js      Y201 重量变送器寄存器（0x0050 毛重等）
│   │   ├── y201-codec.js          32 位补码 / 分度换算 / 重量格式化
│   │   ├── y201-driver.js         重量读取 / 设置读取 / 置零动作
│   │   ├── resistance-registers.js R-X08 寄存器（0x06A4 起 16 字，8 通道）
│   │   ├── resistance-codec.js     通道解码（高字在前，原始值 ÷10 = Ω）
│   │   └── resistance-driver.js    电阻模块 API：readChannels/readChannel/probe
│   ├── ui/                         界面层
│   │   ├── state-store.js          状态仓库
│   │   ├── modal.js                通用弹窗（失联提示 / 浏览数据）
│   │   ├── main-view.js            主界面绑定
│   │   ├── drawer.js               通信抽屉
│   │   └── panels/*.js             连接/监控/日志/参数
│   └── app.js                      组合根（AppController）
└── tests/run-tests.mjs             Node 自测（40 项：CL257R + 电阻 + Y201 + 运动控制 + 帧间隔）
```

## 自测

```powershell
node Code/web/tests/run-tests.mjs
```

覆盖：CRC、请求帧、应答解析、超时重试、从站异常、回显处理、32 位拼接、状态字/控制字、电阻模块单路/8 路与宽松解析、Y201 补码与分度换算、模拟总线多设备，
以及**运动控制**（相对/绝对定位、回零、停止、mm↔指令换算）。

## 使用顺序（现场）

通信参数**出厂固化**（9600 / 8N1；站号：重量 1 / 电阻 2 / 步进 3），界面不提供修改入口。

1. 把三台设备的 485+/485-/GND 并联接到 USB-RS485 转换器；确认设备都已上电。
2. 打开页面 → 点右上角「RS-485 未连接」→「选择串口…」选择转换器。
3. 点「连接」：程序会依次探测三台从机，「从机状态」逐台显示 在线/离线 与实时读数。
4. 某台无响应会弹窗提示，可选择：重试失联设备 / 仅使用在线设备 / 查看日志；状态行也有「重连 / 忽略」。
5. 「监控」页看驱动器状态位/位置/电压、重量与电阻；「日志」页看每一帧收发。
6. 没有硬件时可点「模拟设备」→「连接」，三台虚拟设备会给出示例读数，并可完整跑通测试流程。
7. 主界面：进量/受力/保持调整工艺参数 → 「开始测试」自动完成 压接 → 保压 → 判定 → 复位 → 记录；
   「浏览数据」可查看记录并导出 CSV；「保存条件」持久化工艺参数。

## 已知限制

- Web Serial 需要用户手势授权；页面刷新后浏览器会记住授权，但仍需确认是同一设备。
- 浏览器不暴露串口节点名以外的信息，USB VID/PID 只在支持时显示。
- 运动控制（JOG/定位/回零）在第二步接入，`cl257r-driver.js` 已保留 `writeU16/writeU32` 接口。
