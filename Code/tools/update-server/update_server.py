"""升级分发 + 截图接收服务（7001）

- GET  /            → 静态文件（version.json、APK、screenshots/ 列表）
- POST /upload      → 上传 PNG 截图，保存到 screenshots/（文件名加时间戳）
"""
import os
import re
import time
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer

ROOT = "/home/zuoendeng/duelspot/update"
SHOTS = os.path.join(ROOT, "screenshots")
os.makedirs(SHOTS, exist_ok=True)


class Handler(SimpleHTTPRequestHandler):
    def __init__(self, *args, **kwargs):
        super().__init__(*args, directory=ROOT, **kwargs)

    def do_POST(self):
        path = self.path.split("?")[0]
        if path != "/upload":
            self.send_error(404)
            return
        length = int(self.headers.get("Content-Length") or 0)
        if length <= 0 or length > 20 * 1024 * 1024:
            self.send_error(400, "bad length")
            return
        name = self.headers.get("X-Filename") or "shot.png"
        name = re.sub(r"[^A-Za-z0-9._-]", "_", name)[:80] or "shot.png"
        stamp = time.strftime("%Y%m%d-%H%M%S")
        target = os.path.join(SHOTS, f"{stamp}_{name}")
        data = self.rfile.read(length)
        with open(target, "wb") as fp:
            fp.write(data)
        self.send_response(200)
        self.send_header("Content-Type", "text/plain")
        self.end_headers()
        self.wfile.write(b"ok")

    def log_message(self, fmt, *args):
        with open(os.path.join(ROOT, "server7001.log"), "a") as fp:
            fp.write("%s %s\n" % (time.strftime("%Y-%m-%d %H:%M:%S"), fmt % args))


def main():
    server = ThreadingHTTPServer(("0.0.0.0", 7001), Handler)
    server.serve_forever()


if __name__ == "__main__":
    main()
