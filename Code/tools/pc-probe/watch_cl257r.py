"""CL257R 实时监听：持续轮询，任何一次收到字节就立刻打印。

用途：现场改接线（例如 A/B 互换）时不用反复手动扫描，
      脚本一直在跑，接对的那一瞬间就会打印 [命中]。

用法：
    python watch_cl257r.py --port COM4                                  # 全组合轮询（约 7 秒一轮）
    python watch_cl257r.py --port COM4 --baud 115200 --slave 1 --parity N   # 固定参数，约 20 次/秒

说明：
    * 收到字节但 CRC 不对时会打印 [异常字节]，这通常意味着接线通了、但波特率/校验不匹配；
    * 完全没有任何字节 → 物理链路（A/B、转换器、供电）问题。
"""
from __future__ import annotations

import argparse
import time

import serial
from serial.tools import list_ports

PARITY = {'N': serial.PARITY_NONE, 'E': serial.PARITY_EVEN, 'O': serial.PARITY_ODD}
STATUS_BITS = ['到位', '回零完成', '电机运行', '故障', '使能', '正限位', '负限位']


def crc16(data: bytes) -> int:
    crc = 0xFFFF
    for byte in data:
        crc ^= byte
        for _ in range(8):
            crc = (crc >> 1) ^ 0xA001 if crc & 1 else crc >> 1
    return crc & 0xFFFF


def build_read(slave: int, address: int = 0x0B07) -> bytes:
    body = bytes([slave, 0x03, address >> 8, address & 0xFF, 0x00, 0x01])
    crc = crc16(body)
    return body + bytes([crc & 0xFF, crc >> 8])


def crc_ok(frame: bytes) -> bool:
    return len(frame) >= 5 and frame[-2] == crc16(frame[:-2]) & 0xFF and frame[-1] == crc16(frame[:-2]) >> 8


def probe(port: serial.Serial, slave: int, timeout: float) -> bytes:
    port.reset_input_buffer()
    port.write(build_read(slave))
    port.flush()
    buffer = bytearray()
    deadline = time.time() + timeout
    while time.time() < deadline:
        pending = port.in_waiting
        if pending:
            buffer += port.read(pending)
            if len(buffer) >= 7:
                break
            deadline = time.time() + 0.02
        else:
            time.sleep(0.001)
    return bytes(buffer)


def describe_status(value: int) -> str:
    return '、'.join(STATUS_BITS[i] for i in range(7) if value >> i & 1) or '无位有效'


def main() -> int:
    parser = argparse.ArgumentParser(description='CL257R RS485 实时监听')
    parser.add_argument('--port', default='COM4')
    parser.add_argument('--baud', type=int, help='只盯这一档波特率，不填则四档轮询')
    parser.add_argument('--parity', choices=['N', 'E', 'O'], help='只盯这一种校验，不填则 N/E/O 轮询')
    parser.add_argument('--slave', type=int, help='只探测这个站号，不填则 1~31 轮询')
    parser.add_argument('--timeout', type=float, default=0.05, help='单次应答等待时间（秒）')
    parser.add_argument('--idle', type=float, default=0.05, help='每轮之间的间隔（秒）')
    args = parser.parse_args()

    print('可用串口：', [p.device for p in list_ports.comports()])
    bauds = [args.baud] if args.baud else [115200, 38400, 19200, 9600]
    parities = [args.parity] if args.parity else ['N', 'E', 'O']
    addresses = [args.slave] if args.slave else list(range(1, 32))
    combos = [(baud, parity) for baud in bauds for parity in parities]

    summary = ' + '.join(f'{b} 8{p}1' for b, p in combos)
    slave_text = f'站号 {args.slave}' if args.slave else '站号 1~31'
    print(f'开始监听 {args.port}：{summary}，{slave_text}，单次超时 {args.timeout * 1000:.0f} ms')
    print('接线正确后会立刻打印 [命中]；收到乱码字节会打印 [异常字节]。Ctrl+C 结束。\n')

    round_index = 0
    attempt_total = 0
    while True:
        round_index += 1
        hit_in_round = 0
        bytes_in_round = 0
        for baud, parity in combos:
            try:
                port = serial.Serial(args.port, baud, bytesize=8, parity=PARITY[parity],
                                     stopbits=1, timeout=0.02, write_timeout=0.3)
            except Exception as exc:  # noqa: BLE001
                print(f'[端口打不开] {args.port} {baud} 8{parity}1：{exc}')
                time.sleep(1)
                continue
            try:
                for slave in addresses:
                    attempt_total += 1
                    response = probe(port, slave, args.timeout)
                    if not response:
                        continue
                    bytes_in_round += 1
                    ok = crc_ok(response)
                    status_text = ''
                    if ok and len(response) >= 5 and response[1] == 0x03:
                        hit_in_round += 1
                        status = (response[3] << 8) | response[4]
                        status_text = f' 状态字 0x{status:04X}（{describe_status(status)}）'
                        print(f'[{time.strftime("%H:%M:%S")}] [命中] {baud} 8{parity}1 站号 {slave}'
                              f' rx={response.hex(" ")}{status_text}')
                    else:
                        print(f'[{time.strftime("%H:%M:%S")}] [异常字节] {baud} 8{parity}1 站号 {slave}'
                              f' crc_ok={ok} rx={response.hex(" ")}')
            finally:
                port.close()
        if hit_in_round == 0 and bytes_in_round == 0:
            if round_index % 20 == 0:
                print(f'[{time.strftime("%H:%M:%S")}] 已探测 {attempt_total} 次（第 {round_index} 轮），无应答，继续监听…')
        time.sleep(args.idle)


if __name__ == '__main__':
    try:
        raise SystemExit(main())
    except KeyboardInterrupt:
        print('\n已停止监听。')
