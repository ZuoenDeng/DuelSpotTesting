"""7001 端口合体服务：升级分发（HTTP） + 远程调试中继（relay）。

按连接首包分流：
- 首包以 "HELLO " 开头 → 中继（平板 RemoteChannel 协议）
- 其它（GET/HEAD/POST ...） → HTTP：静态文件（version.json / APK / screenshots）+ POST /upload

控制口：127.0.0.1:7002（与 relay.py 一致，一行命令，回包以 #END 结尾）。
"""
import os
import re
import socket
import socketserver
import threading
import time
import queue
import urllib.parse

ROOT = "/home/zuoendeng/duelspot/update"
SHOTS = os.path.join(ROOT, "screenshots")
os.makedirs(SHOTS, exist_ok=True)
TOKEN = "duelspot2026"
CTL_PORT = 7002
TIMEOUT = 20.0

tablet_sock = None
tablet_lock = threading.Lock()
tablet_lines = queue.Queue()

MIME = {
    ".json": "application/json; charset=utf-8",
    ".apk": "application/vnd.android.package-archive",
    ".png": "image/png",
    ".txt": "text/plain; charset=utf-8",
    ".html": "text/html; charset=utf-8",
}


class Handler(socketserver.BaseRequestHandler):
    def handle(self):
        sock = self.request
        try:
            head = sock.recv(16, socket.MSG_PEEK)
        except OSError:
            return
        if not head:
            return
        if head.startswith(b"HELLO"):
            self.relay(sock)
        else:
            self.http(sock)

    # ---------------------------- relay ----------------------------
    def relay(self, sock):
        global tablet_sock
        sock.settimeout(None)
        f = sock.makefile("rb")
        hello = f.readline().decode(errors="replace").strip()
        parts = hello.split()
        if len(parts) < 2 or parts[0] != "HELLO" or parts[1] != TOKEN:
            sock.sendall(b"ERR bad hello\n")
            sock.close()
            return
        with tablet_lock:
            tablet_sock = sock
        print("[relay] tablet connected", flush=True)
        try:
            while True:
                line = f.readline()
                if not line:
                    break
                tablet_lines.put(line.decode(errors="replace").rstrip("\r\n"))
        except Exception as error:  # noqa: BLE001
            print("[relay] read error:", error, flush=True)
        finally:
            with tablet_lock:
                if tablet_sock is sock:
                    tablet_sock = None
            print("[relay] tablet disconnected", flush=True)
            try:
                sock.close()
            except OSError:
                pass

    # ---------------------------- HTTP ----------------------------
    def http(self, sock):
        sock.settimeout(30)
        buf = b""
        while b"\r\n\r\n" not in buf:
            chunk = sock.recv(4096)
            if not chunk:
                return
            buf += chunk
        head, _, rest = buf.partition(b"\r\n\r\n")
        lines = head.decode("latin1").split("\r\n")
        try:
            method, target, _version = lines[0].split(" ")
        except ValueError:
            sock.close()
            return
        headers = {}
        for line in lines[1:]:
            if ":" in line:
                key, value = line.split(":", 1)
                headers[key.strip().lower()] = value.strip()
        path = urllib.parse.unquote(target.split("?")[0])

        if method == "POST" and path == "/upload":
            length = int(headers.get("content-length", "0") or 0)
            body = rest
            while len(body) < length:
                chunk = sock.recv(min(65536, length - len(body)))
                if not chunk:
                    break
                body += chunk
            name = headers.get("x-filename", "shot.png")
            name = re.sub(r"[^A-Za-z0-9._-]", "_", name)[:80] or "shot.png"
            stamp = time.strftime("%Y%m%d-%H%M%S")
            with open(os.path.join(SHOTS, f"{stamp}_{name}"), "wb") as fp:
                fp.write(body[:length])
            self.respond(sock, 200, b"ok", "text/plain")
            return

        if method not in ("GET", "HEAD"):
            self.respond(sock, 405, b"method not allowed", "text/plain")
            return

        rel = path.lstrip("/")
        full = os.path.normpath(os.path.join(ROOT, rel))
        if not full.startswith(ROOT):
            self.respond(sock, 403, b"forbidden", "text/plain")
            return
        if os.path.isdir(full):
            items = sorted(os.listdir(full))
            body = "<html><body><ul>" + "".join(
                f'<li><a href="{urllib.parse.quote(item)}">{item}</a></li>' for item in items
            ) + "</ul></body></html>"
            data = body.encode()
            self.respond(sock, 200, b"" if method == "HEAD" else data, "text/html; charset=utf-8", len(data))
            return
        if os.path.isfile(full):
            size = os.path.getsize(full)
            mime = MIME.get(os.path.splitext(full)[1].lower(), "application/octet-stream")
            start = 0
            status = 200
            extra = {"Accept-Ranges": "bytes"}
            range_header = headers.get("range", "")
            if range_header.startswith("bytes="):
                spec = range_header[6:].split("-", 1)[0]
                if spec.isdigit():
                    start = int(spec)
            if start > 0:
                if start >= size:
                    self.respond(sock, 416, b"", mime, 0, {"Content-Range": f"bytes */{size}"})
                    return
                status = 206
                extra["Content-Range"] = f"bytes {start}-{size - 1}/{size}"
            with open(full, "rb") as fp:
                if start:
                    fp.seek(start)
                data = fp.read()
            self.respond(sock, status, b"" if method == "HEAD" else data, mime, len(data), extra)
            return
        self.respond(sock, 404, b"not found", "text/plain")

    def respond(self, sock, code, body, mime, length=None, extra=None):
        reason = {
            200: "OK",
            206: "Partial Content",
            403: "Forbidden",
            404: "Not Found",
            405: "Method Not Allowed",
            416: "Range Not Satisfiable",
        }.get(code, "OK")
        size = len(body) if length is None else length
        header = (
            f"HTTP/1.1 {code} {reason}\r\n"
            f"Content-Type: {mime}\r\n"
            f"Content-Length: {size}\r\n"
            + "".join(f"{k}: {v}\r\n" for k, v in (extra or {}).items())
            + "Connection: close\r\n\r\n"
        )
        try:
            sock.sendall(header.encode() + body)
        except OSError:
            pass
        try:
            sock.close()
        except OSError:
            pass


class ControlHandler(socketserver.StreamRequestHandler):
    def handle(self):
        line = self.rfile.readline()
        if not line:
            return
        command = line.decode(errors="replace").strip()
        with tablet_lock:
            sock = tablet_sock
        if sock is None:
            self.wfile.write("ERR 平板未连接\n#END\n".encode())
            return
        try:
            sock.sendall((command + "\n").encode())
        except OSError as error:
            self.wfile.write(f"ERR 发送失败：{error}\n#END\n".encode())
            return
        deadline = time.time() + TIMEOUT
        while True:
            remaining = deadline - time.time()
            if remaining <= 0:
                self.wfile.write("ERR 超时\n#END\n".encode())
                return
            try:
                item = tablet_lines.get(timeout=min(remaining, 1.0))
            except queue.Empty:
                continue
            self.wfile.write((item + "\n").encode())
            self.wfile.flush()
            if item.strip() == "#END":
                return


class ThreadedTCPServer(socketserver.ThreadingTCPServer):
    allow_reuse_address = True
    daemon_threads = True


def main():
    http_server = ThreadedTCPServer(("0.0.0.0", 7001), Handler)
    ctl_server = ThreadedTCPServer(("127.0.0.1", CTL_PORT), ControlHandler)
    threading.Thread(target=ctl_server.serve_forever, daemon=True).start()
    print("[server] 7001 = HTTP + relay, control 7002", flush=True)
    http_server.serve_forever()


if __name__ == "__main__":
    main()
