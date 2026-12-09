# PC 端调试脚本（pyserial）

App 或 Web 版连不上时，用这个脚本排除接线/拨码/参数问题。默认只读（功能码 0x03）。

```powershell
# 依赖
python -m pip install pyserial

# 1) 全组合扫描：所有串口 × 4 档波特率 × 4 种帧格式 × 站号 1~31
python cl257r_probe.py --scan-all

# 2) 指定串口扫描站号
python cl257r_probe.py --port COM4 --baud 115200 --scan

# 3) 读状态字（含母线电压、DI/DO、错误码）
python cl257r_probe.py --port COM4 --slave 1 --status

# 4) 读位置/速度
python cl257r_probe.py --port COM4 --slave 1 --monitor --lead 4

# 5) 读单个参数
python cl257r_probe.py --port COM4 --slave 1 --read P0B-12

# 6) 实时监听（现场改接线时用：一直扫，接对就立刻打印命中）
python watch_cl257r.py --port COM4
python watch_cl257r.py --port COM4 --baud 115200   # 只盯一档，响应更快

# 7) 电阻采集模块（R-X08）实时监听：9600 / 站号 2，读 0x06A4 起 16 个寄存器
python watch_resistance.py --port COM4 --slave 2
python watch_resistance.py --port COM4 --slave 2 --interval 0.2
```

参数说明：

| 参数 | 说明 |
|---|---|
| `--port` | 串口名，例如 `COM4` |
| `--baud` | 115200 / 38400 / 19200 / 9600 |
| `--parity` | `N` 无校验、`E` 偶校验、`O` 奇校验 |
| `--stop` | 1 或 2 |
| `--slave` | 站号 1~31 |
| `--lead` | 丝杆导程 mm/圈，仅用于把指令单位换算成 mm |

## 现场排障顺序

1. **没有寄存器上电？** 驱动器 24~50 V 主电源、面板灯。
2. **A/B 接反** —— 症状是完全没有应答（脚本 0 命中）。互换 `485+`/`485-` 再试。
3. **站号/波特率对不上** —— `--scan-all` 会把命中的组合打印出来，直接照抄到 App。
4. **校验位对不上** —— `P02-22` 决定（0 无校验 1 停止位；1 无校验 2 停止位；2 偶校验；3 奇校验），改完要重新上电。
5. **总线末端电阻** —— 最后一台 SW8=ON（120 Ω）；线长超过 30 m 或干扰大时降到 9600。
6. **驱动器报 Err6** —— 485 上存在 Modbus 错误帧，基本就是波特率/校验不一致。
