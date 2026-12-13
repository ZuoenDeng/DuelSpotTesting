#!/usr/bin/env python3
"""平板远程调试中继。

- 7001：平板 App 主动连入（先发 HELLO <token>）
- 127.0.0.1:7002：控制口（只允许本机），一行命令，回包以 #END 结尾

用法：
    python3 relay.py [--port 7001] [--ctl 7002] [--token duelspot2026]
本机命令：
    python3 relay.py --cmd "PORTS"
"""
import argparse
import asyncio
import sys

TABLET = None          # 当前平板连接
TABLET_LINES = None    # 平板 -> 中继 的行队列
LOCK = asyncio.Lock()


async def handle_tablet(reader, writer):
    global TABLET, TABLET_LINES
    peer = writer.get_extra_info("peername")
    line = await reader.readline()
    hello = line.decode(errors="replace").strip()
    parts = hello.split()
    if len(parts) < 2 or parts[0] != "HELLO" or parts[1] != TOKEN:
        print(f"[relay] 拒绝 {peer}：{hello[:60]}", flush=True)
        writer.close()
        return
    async with LOCK:
        TABLET = writer
        TABLET_LINES = asyncio.Queue()
    print(f"[relay] 平板已连接 {peer}：{hello}", flush=True)
    try:
        while True:
            data = await reader.readline()
            if not data:
                break
            text = data.decode(errors="replace").rstrip("\r\n")
            print(f"[tablet] {text}", flush=True)
            await TABLET_LINES.put(text)
    except Exception as error:  # noqa: BLE001
        print(f"[relay] 平板读取异常：{error}", flush=True)
    finally:
        print("[relay] 平板断开", flush=True)
        async with LOCK:
            TABLET = None
        writer.close()


async def handle_control(reader, writer):
    global TABLET
    line = await reader.readline()
    command = line.decode(errors="replace").strip()
    print(f"[ctl] {command}", flush=True)
    async with LOCK:
        tablet = TABLET
    if tablet is None:
        writer.write("ERR 平板未连接\n#END\n".encode())
        await writer.drain()
        writer.close()
        return
    try:
        tablet.write((command + "\n").encode())
        await tablet.drain()
    except Exception as error:  # noqa: BLE001
        writer.write(f"ERR 发送失败：{error}\n#END\n".encode())
        await writer.drain()
        writer.close()
        return

    deadline = asyncio.get_event_loop().time() + TIMEOUT
    while True:
        remaining = deadline - asyncio.get_event_loop().time()
        if remaining <= 0:
            writer.write("ERR 超时\n#END\n".encode())
            break
        try:
            item = await asyncio.wait_for(TABLET_LINES.get(), timeout=min(remaining, 1.0))
        except asyncio.TimeoutError:
            continue
        writer.write((item + "\n").encode())
        await writer.drain()
        if item.strip() == "#END":
            break
    writer.close()


async def main():
    global TOKEN
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=7001)
    parser.add_argument("--ctl", type=int, default=7002)
    parser.add_argument("--token", default="duelspot2026")
    parser.add_argument("--timeout", type=float, default=20.0)
    args = parser.parse_args()
    TOKEN = args.token
    global TIMEOUT
    TIMEOUT = args.timeout

    tablet_server = await asyncio.start_server(handle_tablet, "0.0.0.0", args.port)
    control_server = await asyncio.start_server(handle_control, "127.0.0.1", args.ctl)
    print(f"[relay] 平板端口 {args.port}，控制口 127.0.0.1:{args.ctl}", flush=True)
    async with tablet_server, control_server:
        await asyncio.gather(tablet_server.serve_forever(), control_server.serve_forever())


async def one_shot(command: str):
    reader, writer = await asyncio.open_connection("127.0.0.1", CTL)
    writer.write((command + "\n").encode())
    await writer.drain()
    try:
        while True:
            line = await asyncio.wait_for(reader.readline(), timeout=SAFE_TIMEOUT)
            if not line:
                break
            text = line.decode(errors="replace").rstrip("\r\n")
            print(text)
            if text == "#END":
                break
    finally:
        writer.close()


if __name__ == "__main__":
    if len(sys.argv) >= 2 and sys.argv[1] == "--cmd":
        import os

        CTL = int(os.environ.get("RELAY_CTL", "7002"))
        SAFE_TIMEOUT = 120.0
        asyncio.run(one_shot(" ".join(sys.argv[2:])))
    else:
        TOKEN = ""
        TIMEOUT = 20.0
        asyncio.run(main())
