#!/usr/bin/env python3
"""Rate-limited local 12 MB HTTP source for the hot-swap download probe."""
from __future__ import annotations

import http.server
import time

SIZE = 12 * 1024 * 1024
CHUNK = 64 * 1024
DELAY = 0.06  # ~1 MB/s; server-side pacing, not client throttling


class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(200)
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Content-Length", str(SIZE))
        self.end_headers()
        sent = 0
        block = b"x" * CHUNK
        while sent < SIZE:
            n = min(CHUNK, SIZE - sent)
            self.wfile.write(block[:n])
            self.wfile.flush()
            sent += n
            time.sleep(DELAY)

    def log_message(self, *args):
        pass


if __name__ == "__main__":
    http.server.ThreadingHTTPServer(("0.0.0.0", 8081), Handler).serve_forever()
