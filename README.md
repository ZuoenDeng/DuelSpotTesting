# 双点毛细管压接及电阻检测工装

RS485（Modbus RTU）三设备工装：**步进驱动器 CL257R-ABZ** + **电阻模块 R-X08** + **重量变送器 Y201**，
配套一台 1024×600 工业平板界面。当前以 **Web（HTML）版** 做功能验证与定版，之后移植 Android。

## 当前状态

| 能力 | 状态 |
|---|---|
| 三设备通信（站号 3 / 2 / 1，9600 8N1） | ✅ 真机验证 |
| 从机状态显示、失联弹窗与处置（重连 / 忽略 / 日志） | ✅ |
| 实时监控（状态字、位置、电压、重量、电阻） | ✅ |
| 运动控制（归零 / 进量 / 短按一步 / 长按连续 / ESC 停止） | ✅ 模拟验证 |
| 测试流程（压接 → 保压 → 判定 → 复位 → 记录） | ✅ 模拟验证 |
| 测试记录持久化 + CSV 导出 | ✅ |
| 真机运动与判定标定 | ⏳ 待现场参数确认 |
| Android APK（v0.2.0，debug 签名，功能对齐 Web） | ✅ 已构建，见 `Code/android/build-apk.cmd` |
| Android 界面移植 | ⏳ HTML 定版后进行 |

**验证计数**：协议/驱动单测 **40/40**、浏览器全流程 **46/46**、Android JVM 驱动（CL257R / 电阻 / Y201）**18/18 / 8/8 / 8/8**、真机联调 **11/11 + 5/5**。

## 目录结构

```
Code/
  web/                 HTML 验证版（Web Serial / 模拟设备）
    js/core/           Modbus RTU（CRC、帧、主站事务队列、帧间隔）
    js/transport/      Web Serial / 模拟设备 / 模拟总线（三从机）
    js/driver/         CL257R、R-X08、Y201 设备层
    js/config/         出厂固定参数 + 工艺/机械假设值
    js/data/           测试记录持久化、CSV 导出
    js/ui/             界面（主界面、抽屉、弹窗、三个页签）
    tests/             Node 单测（40 项）、浏览器冒烟（46 项）
    docs/screenshots/  界面截图
  android/             Kotlin/JVM 多模块工程（core-modbus / driver-* / transport-serial / app）
  tools/pc-probe/      pyserial 排障脚本
Doc/
  双点毛细管压接工装-项目说明与当前进展.md   项目主文档（含协议、验证、排障记录）
  设备资料索引.md                            厂家资料索引
```

## 快速开始（Web 版）

1. 双击 `Code/web/start-web.cmd`（本地 8099 端口），用 **Chrome / Edge** 打开。
2. 把三台设备 485+/485-/GND 并联接到 USB-RS485 转换器，确认都已上电。
3. 页面右上角「RS-485 未连接」→「选择串口…」→「连接」。参数出厂固定：**9600 8N1，站号 重量 1 / 电阻 2 / 步进 3**。
4. 没有硬件时点「模拟设备」→「连接」，可完整跑通测试流程。
5. 主界面：进量/受力/保持调整工艺参数 →「开始测试」自动完成 压接 → 保压 → 判定 → 复位 → 记录。

```powershell
# 单测 / 浏览器冒烟（需先起本地服务器并安装 puppeteer-core）
node Code\web\tests\run-tests.mjs
node Code\web\tests\ui-smoke.mjs
```

## 关键参数（当前为假设值，见 `Code/web/js/config/process-config.js`）

| 参数 | 值 |
|---|---|
| 丝杆导程 | 4.0 mm/圈（0.1 mm = 25 指令） |
| 每圈指令数 | 1000 P/r（`P05-01`） |
| 行程上限 / 安全余量 | 30 mm / 2 mm |
| 方向 | 上升 = 正方向 |
| 受力允差 | ±0.05 kg |
| 电阻合格区间 | 10.0 ~ 14.0 Ω |

## 安装包（APK）

```bat
Code\android\build-apk.cmd        # 一键构建（需本机 .tmp 工具链，见 Code/android/README.md）
```

产物：`dist/DuelSpotStepper-v0.2.0-debug.apk`（9.3 MB，arm64-v8a/armeabi-v7a/x86_64，minSdk 24，targetSdk 34，可用于 Android 11 平板）。

## 文档

- [项目说明与当前进展](Doc/双点毛细管压接工装-项目说明与当前进展.md)
- [设备资料索引](Doc/设备资料索引.md)
- [Web 版说明](Code/web/README.md) ・ [Android 工程说明](Code/android/README.md) ・ [PC 排障脚本](Code/tools/pc-probe/README.md)

> `Doc/参考资料/`（约 330 MB 厂家手册与调试软件）未入库，保留在本地。
