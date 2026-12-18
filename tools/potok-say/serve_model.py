#!/usr/bin/env python3
"""Раздача файла модели по HTTP с Range (докачка) — на Mac mini в tailnet.

  python3 serve_model.py --file ~/potok-model/cortiq-potok-g.cmf \
      --bind 100.112.0.81 --port 8765

Слушаем только tailscale-интерфейс: из Wi-Fi/LAN не видно.
"""
import argparse
import os
import re

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


class RangeHandler(BaseHTTPRequestHandler):
    file_path = None
    CHUNK = 1024 * 256

    def log_message(self, fmt, *args):  # quieter log
        print("%s - %s" % (self.address_string(), fmt % args), flush=True)

    def _serve(self, head_only: bool):
        path = self.file_path
        size = os.path.getsize(path)
        rng = self.headers.get("Range")
        start, end = 0, size - 1
        partial = False
        if rng:
            m = re.match(r"bytes=(\d+)-(\d*)$", rng.strip())
            if m:
                start = int(m.group(1))
                if m.group(2):
                    end = min(int(m.group(2)), size - 1)
                if start >= size:
                    self.send_response(416)
                    self.send_header("Content-Range", f"bytes */{size}")
                    self.end_headers()
                    return
                partial = True
        length = end - start + 1
        self.send_response(206 if partial else 200)
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(length))
        if partial:
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        self.end_headers()
        if head_only:
            return
        with open(path, "rb") as fh:
            fh.seek(start)
            left = length
            while left > 0:
                chunk = fh.read(min(self.CHUNK, left))
                if not chunk:
                    break
                self.wfile.write(chunk)
                left -= len(chunk)

    def do_GET(self):
        self._serve(False)

    def do_HEAD(self):
        self._serve(True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--file", required=True)
    ap.add_argument("--bind", default="0.0.0.0")
    ap.add_argument("--port", type=int, default=8765)
    args = ap.parse_args()
    RangeHandler.file_path = os.path.expanduser(args.file)
    srv = ThreadingHTTPServer((args.bind, args.port), RangeHandler)
    print(f"serving {RangeHandler.file_path} on {args.bind}:{args.port}", flush=True)
    srv.serve_forever()


if __name__ == "__main__":
    main()
