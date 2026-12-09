"""电阻采集模块（R-X08）实时监听：9600 / 站号 2，循环读 0x06A4 起的寄存器。

用途：接传感器/接标准电阻时实时观察数值变化，确认通道映射与换算关系。
用法：
    python watch_resistance.py --port COM4 --slave 2 --interval 0.5
    python watch_resistance.py --port COM4 --slave 2 --start 0x06A4 --qty 16
"""
from __future__ import annotations

import argparse
import time

import serial

PARITY = {'N': serial.PARITY_NONE, 'E': serial.PARITY_EVEN, 'O': serial.PARITY_ODD}


def crc16(data: bytes) -> int:
    crc = 0xFFFF
    for byte in data:
        crc ^= byte
        for _ in range(8):
            crc = (crc >> 1) ^ 0xA001 if crc & 1 else crc >> 1
    return crc & 0xFFFF


def with_crc(body: bytes) -> bytes:
    crc = crc16(body)
    return body + bytes([crc & 0xFF, crc >> 8])


def crc_ok(frame: bytes) -> bool:
    return len(frame) >= 5 and frame[-2] == crc16(frame[:-2]) & 0xFF and frame[-1] == crc16(frame[:-2]) >> 8


def read_request(slave: int, function: int, address: int, qty: int) -> bytes:
    return with_crc(bytes([slave, function, address >> 8, address & 0xFF, qty >> 8, qty & 0xFF]))


def transact(port, frame, wait=0.3):
    port.reset_input_buffer()
    port.write(frame)
    port.flush()
    buffer = bytearray()
    end = time.time() + wait
    while time.time() < end:
        n = port.in_waiting
        if n:
            buffer += port.read(n)
            end = time.time() + 0.06
        else:
            time.sleep(0.001)
    return bytes(buffer)


def describe(response: bytes) -> str:
    if not response:
        return '无应答'
    if not crc_ok(response):
        return f'CRC 错误：{response.hex(" ").upper()}'
    if response[1] & 0x80:
        return f'异常应答：异常码 {response[2]}'
    count = response[2]
    data = response[3:3 + count]
    if count == 0:
        return '应答 0 字节数据'
    parts = []
    for i in range(count // 4):
        raw = int.from_bytes(data[i * 4:i * 4 + 4], 'big')
        parts.append(f'CH{i}={raw / 10:.1f}Ω')
    if not parts:
        for i in range(count // 2):
            raw = int.from_bytes(data[i * 2:i * 2 + 2], 'big')
            parts.append(f'R{i}={raw}')
    return '  '.join(parts)


def main() -> int:
    parser = argparse.ArgumentParser(description='电阻采集模块实时监听')
    parser.add_argument('--port', default='COM4')
    parser.add_argument('--slave', type=int, default=2)
    parser.add_argument('--baud', type=int, default=9600)
    parser.add_argument('--parity', choices=['N', 'E', 'O'], default='N')
    parser.add_argument('--start', default='0x06A4')
    parser.add_argument('--qty', type=int, default=16)
    parser.add_argument('--interval', type=float, default=0.5)
    args = parser.parse_args()

    start = int(args.start, 0)
    port = serial.Serial(args.port, args.baud, bytesize=8, parity=PARITY[args.parity],
                         stopbits=1, timeout=0.02, write_timeout=0.5)
    print(f"监听 {args.port}：站号 {args.slave}，读 0x{start:04X} 起 {args.qty} 个寄存器，间隔 {args.interval}s")
    print("接上标准电阻后数值变化会立即打印；Ctrl+C 结束。\n")
    try:
        while True:
            frame = read_request(args.slave, 0x03, start, args.qty)
            response = transact(port, frame)
            print(f"[{time.strftime('%H:%M:%S')}] {describe(response)}   原始={response.hex(' ').upper() if response else '无'}")
            time.sleep(args.interval)
    finally:
        port.close()


if __name__ == '__main__':
    try:
        raise SystemExit(main())
    except KeyboardInterrupt:
        print('\n已停止监听。')
