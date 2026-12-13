import socket
import sys

s = socket.create_connection(("127.0.0.1", 7001), timeout=5)
s.sendall(b"HELLO duelspot2026 FAKE Android11\n")
buf = b""
while True:
    data = s.recv(256)
    if not data:
        break
    buf += data
    while b"\n" in buf:
        cmd, buf = buf.split(b"\n", 1)
        cmd = cmd.decode().strip()
        if not cmd:
            continue
        if cmd == "PING":
            s.sendall(b"PONG\n#END\n")
        elif cmd == "PORTS":
            s.sendall(b"PORTS /dev/ttyS0;/dev/ttyS4\n#END\n")
        elif cmd == "QUIT":
            s.sendall(b"OK bye\n#END\n")
            s.close()
            sys.exit(0)
        else:
            s.sendall(("ERR unknown " + cmd + "\n#END\n").encode())
