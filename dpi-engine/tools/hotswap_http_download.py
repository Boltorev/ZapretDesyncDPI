#!/usr/bin/env python3
"""SOCKS5 plain-HTTP download for hot-swap measurement, with SO_RCVBUF=4096."""
from __future__ import annotations

import argparse
import json
import socket
import time
from pathlib import Path

from socks_probe import socks5_connect


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--proxy-port", type=int, default=1080)
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--target-port", type=int, default=18080)
    ap.add_argument("--path", default="/")
    ap.add_argument("--duration", type=float, default=20.0)
    ap.add_argument("--out", required=True)
    args = ap.parse_args()
    started = time.perf_counter()
    total = 0
    samples = []
    error = None
    sock = None
    try:
        sock = socks5_connect("127.0.0.1", args.proxy_port, args.host, args.target_port, 8.0)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 4096)
        req = (
            f"GET {args.path} HTTP/1.1\r\nHost: {args.host}\r\n"
            "Connection: keep-alive\r\n\r\n"
        ).encode()
        sock.sendall(req)
        deadline = started + args.duration
        while time.perf_counter() < deadline:
            chunk = sock.recv(65536)
            if not chunk:
                break
            total += len(chunk)
            samples.append(
                {"t_ms": round((time.perf_counter() - started) * 1000.0, 2), "total": total}
            )
    except BaseException as e:
        error = f"{type(e).__name__}: {e}"
    finally:
        if sock is not None:
            try:
                sock.close()
            except OSError:
                pass
    payload = {
        "bytes_total": total,
        "chunks": len(samples),
        "max_gap_ms": max(
            (b["t_ms"] - a["t_ms"] for a, b in zip(samples, samples[1:])), default=None
        ),
        "error": error,
        "samples": samples,
    }
    Path(args.out).write_text(json.dumps(payload, indent=2), encoding="utf-8")
    print(f"download bytes={total} error={error}")
    return 0 if total > 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
