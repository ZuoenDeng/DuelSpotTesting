# Android 工程（Kotlin + Compose）

最终交付形态：双点毛细管压接及电阻检测工装的安卓平板 App。
当前实现：RS485 三设备连接（步进驱动器 / 电阻模块 / 重量变送器）、两段压接测试流程与记录导出。

> **已实际编译通过（2026-12-13）**：`app-debug.apk` 9.3 MB（v0.2.1），debug 签名，
> ABI：arm64-v8a / armeabi-v7a / x86_64；`minSdk 24`、`targetSdk 34`，可直接装到 Android 11 平板。
> 目标机限制：**Android 11、2 GB 内存** —— 界面无大图、Compose 单 Activity，运行占用较低。

## 1. 模块划分（与 Web 版一一对应）

```
android/
├── core-process/       纯 Kotlin/JVM：压接规则/状态机与运动仲裁（含单元测试）
├── core-modbus/        纯 Kotlin/JVM：CRC16、RTU 帧、ModbusMaster（超时/重试/回显）
├── driver-cl257r/      纯 Kotlin/JVM：步进驱动器（寄存器表、状态字/控制字、参数、扫描、模拟从站）
├── driver-resistance/  纯 Kotlin/JVM：电阻采集模块（单路/8 路型号、通道解码、模拟设备）
├── driver-y201/        纯 Kotlin/JVM：重量变送器（毛重/量程/分度/置零、模拟设备）
├── transport-serial/   Android 库：/dev/ttyS* 原生串口（termios + select，JNI）
└── app/                Compose 界面：主工装界面 + 通信抽屉（串口/标定/设备状态/日志）
```

依赖方向：`app → driver-cl257r → core-modbus`、`app → driver-resistance → core-modbus`、`app → driver-y201 → core-modbus`、`app → transport-serial → core-modbus`。
`core-modbus` 与 `driver-cl257r` 不依赖 Android，可在 JVM 上跑单元测试：

```bash
./gradlew :core-modbus:test :driver-cl257r:test
```

## 2. 构建（本机已跑通）

要求：JDK 17、Android SDK（compileSdk 34、build-tools 34.0.0）、NDK 26.1.10909125、CMake 3.22.1、Gradle 8.10.2。

本机工具链放在仓库 `.tmp`（不入库）：

| 组件 | 路径 |
|---|---|
| JDK 17 | `.tmp/toolchain/jdk/jdk-17.0.21.1+2` |
| Android SDK | `.tmp/android/sdk`（含 platform-tools / platforms;android-34 / build-tools;34.0.0 / ndk;26.1.10909125 / cmake;3.22.1） |
| Gradle | `.tmp/android/gradle-8.10.2` |
| Gradle 缓存 | `.tmp/android/gradle-home` |

一键构建（Windows）：

```bat
Code\android\build-apk.cmd
```

产物：`Code/android/app/build/outputs/apk/debug/app-debug.apk`，脚本会复制到 **`dist/DuelSpotStepper-debug.apk`**。

也可以直接调用：

```bat
set JAVA_HOME=...\.tmp\toolchain\jdk\jdk-17.0.21.1+2
set ANDROID_HOME=...\.tmp\android\sdk
...\.tmp\android\gradle-8.10.2\bin\gradle.bat --no-daemon :app:assembleDebug
```

### 2.1 本机 DLP 坑（重要）

本机透明加密会把 **NDK 里的头文件**（`jni.h`、clang 内置头、sysroot 头）加密成 `%TSD-Header-###%`，
clang 会报 `source file is not valid UTF-8`。构建前先解密 NDK（约 1~2 分钟）：

```bat
"C:\Users\zedeng\Desktop\文档解密工具\DocDecrypt.exe" --cli --src "%ANDROID_HOME%\ndk\26.1.10909125" --inplace 1
```

解密后 **立刻** 构建；若隔太久又被重新加密，重复一次即可。

## 3. 串口节点（`/dev/ttyS*`）

工业平板的 485 口一般在 `/dev/ttyS1`、`/dev/ttyS3`、`/dev/ttyHSL0`、`/dev/ttyMSM0` 等节点：

```bash
adb shell ls -l /dev/ttyS*
# 期望看到 crw-rw-rw-（App 可直接读写）
# 若为 crw------- 或 crw-rw----，需要系统镜像放开权限，或 root 后 chmod 666 /dev/ttyS3
```

App 的「连接」页会列出**当前可读写**的节点；无权限的节点会单独提示。
`adb shell dumpsys` 之类看不到 485 口时，也可以用串口调试助手（USB 转 485 接同一总线）先确认站号/波特率。

安装到平板：

```bash
adb install -r dist/DuelSpotStepper-debug.apk
```

## 4. 界面

- 主界面按 `Doc/工装平板UI原型 1024×600 (5).html` 与参考图实现：顶部标题 + RS-485 状态 + 流水号 + 时钟；
  左栏行程/受力/保持时间/操作，中栏电机调节与测力/电阻/运行状态，右栏测试数据记录。
- 右上角 RS-485 状态胶囊点击打开通信抽屉（设备连接 / 每圈指令数标定 / 从机状态 / 日志）；日志页可看 TX/RX 帧和关键操作记录，并上传到 VPS。
- 三从机状态与失联弹窗（重连/忽略）、运动控制（归零/短按一步/长按连续/停止）、
  测试流程（压接→保压→判定→复位→记录）、记录持久化与 CSV 导出（导出到应用外部目录，Snackbar 显示路径）。
- 交互差异：平板无 ESC 键，电机调节增加「停止」按钮（安全考虑）；长按 350 ms 进入连续运动，松开停止。
- 测力采集统一由 `AppConfig.FORCE_SAMPLE_MS` 控制（当前 500 ms，测试时可改为 200/300 ms 后重新构建）；空闲时步进/电阻数据刷新由 `AppConfig.SLOW_POLL_INTERVAL_MS` 控制。

## 5. 待办（按步骤推进）

1. 运动控制参数界面化：`P10-32~34`、回零 `P10-38~3C`、软限位 `P10-11/13`（当前按固定值下发）。
2. CSV 导出改为系统「另存为」/分享（当前写入应用外部目录）。
3. 测力与电阻采集标定、阈值判定。
4. 记录持久化（Room/SQLite）、CSV/U 盘导出。
5. 界面像素级对齐原型，横屏锁定与断线重连策略。
6. release 构建（签名 + 体积优化，2 GB 机器建议开启 R8）。
