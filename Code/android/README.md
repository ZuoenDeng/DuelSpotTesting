# Android 工程（Kotlin + Compose）

最终交付形态：双点毛细管压接及电阻检测工装的安卓平板 App。
当前实现 **第 1 步：RS485 连接 CL257R-ABZ 步进驱动器**（连接、自检、监控、日志、读参数、站号扫描）。

> 本机尚未安装 JDK / Android SDK / Gradle，工程还没有实际编译过。
> 装好工具链后（或直接在 Android Studio 里打开）先跑一次 `assembleDebug`，再逐项对齐界面细节。

## 1. 模块划分（与 Web 版一一对应）

```
android/
├── core-modbus/        纯 Kotlin/JVM：CRC16、RTU 帧、ModbusMaster（超时/重试/统计/回显）
├── driver-cl257r/      纯 Kotlin/JVM：步进驱动器（寄存器表、状态字/控制字、参数、扫描、模拟从站）
├── driver-resistance/  纯 Kotlin/JVM：电阻采集模块（单路/8 路型号、通道解码、模拟设备）
├── driver-y201/        纯 Kotlin/JVM：重量变送器（毛重/量程/分度/置零、模拟设备）
├── transport-serial/   Android 库：/dev/ttyS* 原生串口（termios + select，JNI）
└── app/                Compose 界面：主工装界面 + 通信抽屉（连接/监控/日志/参数）
```

依赖方向：`app → driver-cl257r → core-modbus`、`app → driver-resistance → core-modbus`、`app → driver-y201 → core-modbus`、`app → transport-serial → core-modbus`。
`core-modbus` 与 `driver-cl257r` 不依赖 Android，可在 JVM 上跑单元测试：

```bash
./gradlew :core-modbus:test :driver-cl257r:test
```

## 2. 构建

要求：JDK 17、Android SDK（compileSdk 34）、NDK（transport-serial 的 CMake 编译）、Gradle 8.9+。

本工程没有提交 `gradle-wrapper.jar`，两种做法任选：

- 用 Android Studio 打开本目录，按提示 Sync（会自动生成 wrapper）；
- 或本机装 Gradle 后执行 `gradle wrapper` 生成，再 `./gradlew assembleDebug`。

生成的 APK：`app/build/outputs/apk/debug/app-debug.apk`。

## 3. 串口节点（`/dev/ttyS*`）

工业平板的 485 口一般在 `/dev/ttyS1`、`/dev/ttyS3`、`/dev/ttyHSL0`、`/dev/ttyMSM0` 等节点：

```bash
adb shell ls -l /dev/ttyS*
# 期望看到 crw-rw-rw-（App 可直接读写）
# 若为 crw------- 或 crw-rw----，需要系统镜像放开权限，或 root 后 chmod 666 /dev/ttyS3
```

App 的「连接」页会列出**当前可读写**的节点；无权限的节点会单独提示。
`adb shell dumpsys` 之类看不到 485 口时，也可以用串口调试助手（USB 转 485 接同一总线）先确认站号/波特率。

## 4. 界面

- 主界面按 `Doc/工装平板UI原型 1024×600 (5).html` 与参考图实现：顶部标题 + RS-485 状态 + 流水号 + 时钟；
  左栏行程/受力/保持时间/操作，中栏电机调节与测力/电阻/运行状态，右栏测试数据记录。
- 右上角 RS-485 状态胶囊点击打开通信抽屉（连接 / 监控 / 日志 / 参数），与 Web 版功能一致。
- 第一步只做通信；「开始测试」「上升/下降」等按钮会提示功能将在后续步骤接入。

## 5. 待办（按步骤推进）

2. 运动控制：控制字 `P0D-00` 的 JOG/定位/回零/停止，参数 `P10-30 ~ P10-3C`。
3. 测力与电阻采集、校准、阈值判定。
4. 测试流程、记录持久化（Room/SQLite）、CSV/U 盘导出。
5. 界面像素级对齐原型（颜色、间距、字号），横屏锁定与断线重连策略。
