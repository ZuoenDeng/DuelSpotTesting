"""CL257R-ABZ 现场调试工具（PC 端，pyserial + Modbus RTU）。

用途：
  * 在浏览器验证之前，先用 PC 的 USB-RS485 转换器确认驱动器的
    站号 / 波特率 / 校验 / 寄存器地址是否和预期一致；
  * App 现场排障时，用同一套逻辑打印原始帧，便于与 App 日志对照。

示例：
  扫描本机所有串口的所有组合：
      python cl257r_probe.py --port COM4 --scan-all
  读状态字 + 监控数据：
      python cl257r_probe.py --port COM4 --baud 115200 --slave 1 --status
  读单个参数：
      python cl257r_probe.py --port COM4 --slave 1 --read P0B-12

注意：默认只做只读访问（功能码 0x03），不写寄存器。
"""
from __future__ import annotations

import argparse
import sys
import time

import serial
from serial.tools import list_ports

# ---------------------------------------------------------------------------
# Modbus RTU 基础
# ---------------------------------------------------------------------------


def crc16(data: bytes) -> int:
    crc = 0xFFFF
    for byte in data:
        crc ^= byte
        for _ in range(8):
            crc = (crc >> 1) ^ 0xA001 if crc & 1 else crc >> 1
    return crc & 0xFFFF


def with_crc(pdu: bytes) -> bytes:
    crc = crc16(pdu)
    return pdu + bytes([crc & 0xFF, crc >> 8])


def crc_ok(frame: bytes) -> bool:
    if len(frame) < 4:
        return False
    crc = crc16(frame[:-2])
    return frame[-2] == (crc & 0xFF) and frame[-1] == (crc >> 8)


def build_read(slave: int, start: int, qty: int) -> bytes:
    return with_crc(bytes([slave, 0x03, start >> 8, start & 0xFF, qty >> 8, qty & 0xFF]))


def parse_read(response: bytes, qty: int) -> list[int]:
    if not crc_ok(response):
        raise ValueError(f"CRC 校验失败：{response.hex(' ')}")
    if response[1] & 0x80:
        raise ValueError(f"从站异常码 {response[2]}")
    if response[2] != qty * 2:
        raise ValueError(f"字节数不匹配：期望 {qty * 2}，收到 {response[2]}")
    return [(response[3 + i * 2] << 8) | response[4 + i * 2] for i in range(qty)]


def transact(port: serial.Serial, request: bytes, expect_len: int, timeout: float = 0.25) -> bytes:
    port.reset_input_buffer()
    port.write(request)
    port.flush()
    buffer = bytearray()
    deadline = time.time() + timeout
    while time.time() < deadline:
        pending = port.in_waiting
        if pending:
            buffer += port.read(pending)
            if len(buffer) >= expect_len:
                break
            deadline = time.time() + 0.05
        else:
            time.sleep(0.002)
    return bytes(buffer)


def read_registers(port: serial.Serial, slave: int, start: int, qty: int, timeout: float = 0.25) -> list[int]:
    request = build_read(slave, start, qty)
    response = transact(port, request, 5 + qty * 2, timeout)
    if not response:
        raise TimeoutError(f"站号 {slave} 无应答（地址 0x{start:04X}，请求 {request.hex(' ')}）")
    return parse_read(response, qty)


# ---------------------------------------------------------------------------
# CL257R 参数
# ---------------------------------------------------------------------------

R_STATUS = 0x0B07
R_DI = 0x0B04
R_DO = 0x0B05
R_VOLTAGE = 0x0B06
R_ERROR = 0x0B08
R_GIVEN = 0x0B10
R_FEEDBACK = 0x0B12
R_ENCODER = 0x0B14
R_POS_ERR = 0x0B18
R_SPEED_CMD = 0x0B20
R_SPEED_FB = 0x0B23
R_PULSE_PER_REV = 0x0501
R_ENCODER_LINES = 0x0013
R_PARITY = 0x0222

STATUS_BITS = ['到位', '回零完成', '电机运行', '故障', '使能', '正限位', '负限位']
ERROR_TEXT = {0: '无故障', 1: '过流', 2: '过压', 3: '欠压', 4: '动力线错误', 5: '超差', 6: 'Modbus 错误帧'}


def join_int32(low: int, high: int) -> int:
    raw = ((high << 16) | low) & 0xFFFFFFFF
    return raw - 0x100000000 if raw >= 0x80000000 else raw


def parse_param(code: str) -> tuple[int, int]:
    """返回 (地址, 位宽)。支持 P0B-12 / 0B-12 / 0x0B12。"""
    text = code.strip().upper()
    if text.startswith('0X'):
        return int(text, 16), 16
    if text.startswith('P'):
        text = text[1:]
    group, index = text.split('-')
    addr = (int(group, 16) << 8) | int(index, 16)
    width = 32 if addr in {
        0x0B10, 0x0B12, 0x0B14, 0x0B18, 0x0B21, 0x0B24,
        0x1011, 0x1013, 0x1030, 0x103C, 0x1110,
    } else 16
    return addr, width


def open_port(args) -> serial.Serial:
    parity = {'N': serial.PARITY_NONE, 'E': serial.PARITY_EVEN, 'O': serial.PARITY_ODD}[args.parity]
    stop = serial.STOPBITS_TWO if args.stop == 2 else serial.STOPBITS_ONE
    return serial.Serial(args.port, baudrate=args.baud, bytesize=8, parity=parity,
                         stopbits=stop, timeout=0.02, write_timeout=0.3)


def cmd_status(args) -> None:
    with open_port(args) as port:
        status = read_registers(port, args.slave, R_STATUS, 1)[0]
        voltage = read_registers(port, args.slave, R_VOLTAGE, 1)[0] / 10
        error = read_registers(port, args.slave, R_ERROR, 1)[0]
        di = read_registers(port, args.slave, R_DI, 1)[0]
        do = read_registers(port, args.slave, R_DO, 1)[0]
        print(f"状态字 0x{status:04X}：" + ('、'.join(STATUS_BITS[i] for i in range(7) if status >> i & 1) or '无'))
        print(f"母线电压 {voltage:.1f} V   错误码 {error}（{ERROR_TEXT.get(error, '未知')}）")
        print(f"DI 0x{di:04X}   DO 0x{do:04X}")


def cmd_monitor(args) -> None:
    with open_port(args) as port:
        regs = read_registers(port, args.slave, R_GIVEN, 10)
        given = join_int32(regs[0], regs[1])
        feedback = join_int32(regs[2], regs[3])
        encoder = join_int32(regs[4], regs[5])
        error = join_int32(regs[8], regs[9])
        ppr = read_registers(port, args.slave, R_PULSE_PER_REV, 1)[0] or 1
        speed_cmd = read_registers(port, args.slave, R_SPEED_CMD, 1)[0]
        speed_fb = read_registers(port, args.slave, R_SPEED_FB, 1)[0]
        print(f"给定位置   {given}")
        print(f"反馈位置   {feedback}  （{feedback / ppr * args.lead:.3f} mm，每圈 {ppr} 指令，导程 {args.lead} mm）")
        print(f"编码器位置 {encoder}")
        print(f"位置误差   {error}")
        print(f"速度指令   {speed_cmd} rpm    速度反馈 {speed_fb} rpm")


def cmd_read(args) -> None:
    addr, width = parse_param(args.read)
    with open_port(args) as port:
        regs = read_registers(port, args.slave, addr, 2 if width == 32 else 1)
        value = join_int32(regs[0], regs[1]) if width == 32 else regs[0]
        print(f"{args.read}（0x{addr:04X}，{width} 位）= {value}")


def cmd_scan(args) -> None:
    with open_port(args) as port:
        hits = []
        for slave in range(args.from_id, args.to_id + 1):
            try:
                status = read_registers(port, slave, R_STATUS, 1, timeout=args.timeout)[0]
                hits.append((slave, status))
                print(f"  站号 {slave:2d}  状态字 0x{status:04X}")
            except (TimeoutError, ValueError):
                continue
        print(f"命中 {len(hits)} 个从站" if hits else "未发现从站")


def cmd_scan_all(args) -> None:
    ports = args.port or [p.device for p in list_ports.comports()]
    found = 0
    for device in ports:
        for baud in (115200, 38400, 19200, 9600):
            for parity, stop in (('N', 1), ('N', 2), ('E', 1), ('O', 1)):
                try:
                    port = serial.Serial(device, baud, bytesize=8,
                                         parity={'N': serial.PARITY_NONE, 'E': serial.PARITY_EVEN, 'O': serial.PARITY_ODD}[parity],
                                         stopbits=serial.STOPBITS_TWO if stop == 2 else serial.STOPBITS_ONE,
                                         timeout=0.02, write_timeout=0.3)
                except Exception as exc:  # noqa: BLE001
                    print(f"[跳过] {device} {baud} 8{parity}{stop}：{exc}")
                    continue
                try:
                    for slave in range(1, 32):
                        try:
                            status = read_registers(port, slave, R_STATUS, 1, timeout=0.06)[0]
                        except (TimeoutError, ValueError):
                            continue
                        found += 1
                        print(f"[命中] {device} {baud} bps 8{parity}{stop} 站号 {slave} 状态字 0x{status:04X}")
                finally:
                    port.close()
    print(f"共命中 {found} 处" if found else "所有组合均无应答：检查 A/B 接线、供电与拨码")


def main() -> int:
    parser = argparse.ArgumentParser(description='CL257R-ABZ RS485 调试工具')
    parser.add_argument('--port', help='串口，例如 COM4；--scan-all 时可给多个')
    parser.add_argument('--baud', type=int, default=115200)
    parser.add_argument('--parity', choices=['N', 'E', 'O'], default='N')
    parser.add_argument('--stop', type=int, choices=[1, 2], default=1)
    parser.add_argument('--slave', type=int, default=1)
    parser.add_argument('--from-id', type=int, default=1)
    parser.add_argument('--to-id', type=int, default=31)
    parser.add_argument('--timeout', type=float, default=0.06)
    parser.add_argument('--lead', type=float, default=4.0, help='丝杆导程 mm/圈，用于换算行程')
    parser.add_argument('--status', action='store_true', help='读状态字/电压/DI/DO')
    parser.add_argument('--monitor', action='store_true', help='读位置/速度监控数据')
    parser.add_argument('--read', metavar='PARAM', help='读单个参数，例如 P0B-12')
    parser.add_argument('--scan', action='store_true', help='扫描站号')
    parser.add_argument('--scan-all', action='store_true', help='扫描所有串口 × 波特率 × 校验 × 站号')
    args = parser.parse_args()

    if not any((args.status, args.monitor, args.read, args.scan, args.scan_all)):
        parser.print_help()
        print('\n提示：先运行 --scan-all 确认站号与波特率，再用 --status 验证连通性。')
        return 1

    if not args.port and not args.scan_all:
        print('请指定 --port，例如 --port COM4')
        return 1

    try:
        if args.scan_all:
            cmd_scan_all(args)
        elif args.scan:
            cmd_scan(args)
        elif args.status:
            cmd_status(args)
        elif args.monitor:
            cmd_monitor(args)
        elif args.read:
            cmd_read(args)
    except Exception as exc:  # noqa: BLE001
        print(f"[错误] {exc}")
        return 2
    return 0


if __name__ == '__main__':
    sys.exit(main())
