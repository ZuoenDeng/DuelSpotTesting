"""CL257R 写寄存器实测：验证驱动器是否应答 FC06 / FC16。

只写安全值：
  - P10-32 定位速度 = 60（原值，不改变行为）
  - P0D-00 控制字   = 0（无动作）
不触发任何运动。
"""
import sys
import time

import serial

PORT = sys.argv[1] if len(sys.argv) > 1 else "COM4"
SLAVE = 3


def crc16(data: bytes) -> bytes:
    crc = 0xFFFF
    for byte in data:
        crc ^= byte
        for _ in range(8):
            if crc & 1:
                crc = (crc >> 1) ^ 0xA001
            else:
                crc >>= 1
    return bytes([crc & 0xFF, (crc >> 8) & 0xFF])


def frame(payload: bytes) -> bytes:
    return payload + crc16(payload)


def read_regs(ser, address, quantity):
    req = frame(bytes([SLAVE, 0x03, address >> 8, address & 0xFF, 0, quantity]))
    return exchange(ser, req)


def write_single(ser, address, value):
    req = frame(bytes([SLAVE, 0x06, address >> 8, address & 0xFF, value >> 8, value & 0xFF]))
    return exchange(ser, req)


def write_multi(ser, address, values):
    body = bytes([SLAVE, 0x10, address >> 8, address & 0xFF, 0, len(values), len(values) * 2])
    for v in values:
        body += bytes([v >> 8, v & 0xFF])
    return exchange(ser, frame(body))


def exchange(ser, req, timeout=0.35):
    ser.reset_input_buffer()
    ser.write(req)
    ser.flush()
    deadline = time.time() + timeout
    got = b""
    while time.time() < deadline:
        chunk = ser.read(64)
        if chunk:
            got += chunk
            if len(got) >= 5:
                break
        time.sleep(0.02)
    return req.hex(" ").upper(), got.hex(" ").upper() if got else "(无应答)"


def main():
    try:
        ser = serial.Serial(PORT, 9600, bytesize=8, parity="N", stopbits=1, timeout=0.1)
    except Exception as exc:  # noqa: BLE001
        print(f"打开 {PORT} 失败：{exc}")
        return 1

    with ser:
        time.sleep(0.15)
        ser.reset_input_buffer()
        print("1) 读 0x0B07 状态字（应正常）")
        print("   ", read_regs(ser, 0x0B07, 1))

        print("2) 读 0x1032 定位速度（应正常）")
        print("   ", read_regs(ser, 0x1032, 1))

        print("3) FC06 写 0x1032 = 60（原值，不改变行为）")
        print("   ", write_single(ser, 0x1032, 60))

        print("4) FC06 写 0x0D00 = 0（控制字，无动作）")
        print("   ", write_single(ser, 0x0D00, 0))

        print("5) FC16 写 0x1032 = 60（换一种写方式）")
        print("   ", write_multi(ser, 0x1032, [60]))

        print("6) 再次读 0x1032 确认")
        print("   ", read_regs(ser, 0x1032, 1))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
