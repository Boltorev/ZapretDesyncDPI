#!/usr/bin/env python3
"""Continuous download probe for strategy-rotation acceptance.

The probe opens SOCKS5 + TLS, requests a large body, and records every chunk
with a monotonic timestamp. During a hot swap the byte counter must keep
moving; a process restart stops it. The harness starts this probe and the 10 ms
listener monitor together, then triggers ACTION_RESTART once.

This is a measurement tool, not a production client. It is deliberately
separate from socks_probe.py so a failing download cannot hide a healthy
listener (and vice versa).
"""
from __future__ import annotations

import argparse
import json
import socket
import ssl
import time
from pathlib import Path

from socks_probe import socks5_connect


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--proxy-host", default="127.0.0.1")
    ap.add_argument("--proxy-port", type=int, default=1080)
    ap.add_argument("--host", default="speed.cloudflare.com")
    ap.add_argument("--path", default="/__down?bytes=5000000")
    ap.add_argument("--duration", type=float, default=12.0)
    ap.add_argument("--timeout", type=float, default=8.0)
    ap.add_argument("--chunk-delay-ms", type=int, default=0)
    ap.add_argument("--requests", type=int, default=1)
    ap.add_argument("--rcvbuf", type=int, default=0)
    ap.add_argument("--out", default="restart_download.json")
    args = ap.parse_args()

    started = time.perf_counter()
    samples = []
    total = 0
    error = None
    status = None
    tls = None
    raw = None
    try:
        raw = socks5_connect(
            args.proxy_host, args.proxy_port, args.host, 443, args.timeout
        )
        if args.rcvbuf > 0:
            raw.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, args.rcvbuf)
        ctx = ssl.create_default_context()
        tls = ctx.wrap_socket(raw, server_hostname=args.host)
        request = (
            f"GET {args.path} HTTP/1.1\r\nHost: {args.host}\r\n"
            "Connection: keep-alive\r\nUser-Agent: curl/8.0\r\n\r\n"
        ).encode("ascii")
        for _ in range(max(1, args.requests)):
            tls.sendall(request)
        header = b""
        while b"\r\n\r\n" not in header and len(header) < 16384:
            chunk = tls.recv(4096)
            if not chunk:
                break
            header += chunk
            total += len(chunk)
            samples.append(
                {"t_ms": round((time.perf_counter() - started) * 1000.0, 2), "total": total}
            )
        if header.startswith(b"HTTP/"):
            try:
                status = int(header.split(b" ")[1])
            except (IndexError, ValueError):
                status = None
        deadline = started + args.duration
        while time.perf_counter() < deadline:
            chunk = tls.recv(65536)
            if not chunk:
                break
            total += len(chunk)
            samples.append(
                {"t_ms": round((time.perf_counter() - started) * 1000.0, 2), "total": total}
            )
            if args.chunk_delay_ms > 0:
                time.sleep(args.chunk_delay_ms / 1000.0)
    except BaseException as exc:  # noqa: BLE001
        error = f"{type(exc).__name__}: {exc}"
    finally:
        if tls is not None:
            try:
                tls.close()
            except OSError:
                pass
        elif raw is not None:
            try:
                raw.close()
            except OSError:
                pass

    gaps = []
    previous = 0.0
    for sample in samples:
        gaps.append(sample["t_ms"] - previous)
        previous = sample["t_ms"]
    max_gap = max(gaps) if gaps else None
    last_t = samples[-1]["t_ms"] if samples else None
    end_t = round((time.perf_counter() - started) * 1000.0, 2)
    payload = {
        "schema": 1,
        "host": args.host,
        "path": args.path,
        "duration_ms": args.duration * 1000.0,
        "http_status": status,
        "bytes_total": total,
        "chunks": len(samples),
        "first_chunk_ms": samples[0]["t_ms"] if samples else None,
        "last_chunk_ms": last_t,
        "end_ms": end_t,
        "max_gap_ms": round(max_gap, 2) if max_gap is not None else None,
        "stalled_after_ms": (
            round(end_t - last_t, 2) if last_t is not None else None
        ),
        "error": error,
        "samples": samples,
    }
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        f"download: bytes={total} chunks={len(samples)} "
        f"max_gap={payload['max_gap_ms']}ms error={error}"
    )
    print(f"wrote {out}")
    return 0 if total > 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
