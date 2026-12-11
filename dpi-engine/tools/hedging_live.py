#!/usr/bin/env python3
"""Live two-strategy race overhead harness (OOB3 vs SPLIT+DISORDER)."""
from __future__ import annotations

import json
import socket
import statistics
import sys
import threading
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from socks_probe import socks5_connect

HOST = "pbs.twimg.com"
PORTS = {"oob": 1081, "explicit": 1082}
OUT = Path(__file__).resolve().parent.parent / "reports" / "hedging-live.json"


def attempt(name: str, stop: threading.Event, result: dict) -> None:
    started = time.perf_counter()
    raw = None
    try:
        raw = socks5_connect("127.0.0.1", PORTS[name], HOST, 443, 6.0)
        ctx = __import__("ssl").create_default_context()
        tls = ctx.wrap_socket(raw, server_hostname=HOST)
        tls.sendall(f"HEAD / HTTP/1.1\r\nHost: {HOST}\r\nConnection: close\r\n\r\n".encode())
        data = b""
        while not data and not stop.is_set():
            data = tls.recv(1024)
        result[name] = {
            "ok": bool(data),
            "bytes": len(data),
            "latency_ms": round((time.perf_counter() - started) * 1000, 2),
        }
        stop.set()
        tls.close()
    except Exception as exc:  # noqa: BLE001
        result[name] = {
            "ok": False,
            "bytes": 0,
            "latency_ms": round((time.perf_counter() - started) * 1000, 2),
            "error": type(exc).__name__,
        }
        stop.set()
    finally:
        if raw is not None:
            try:
                raw.close()
            except OSError:
                pass


def main() -> int:
    cycles = []
    for _ in range(20):
        stop = threading.Event()
        result: dict[str, dict] = {}
        threads = [threading.Thread(target=attempt, args=(n, stop, result), daemon=True) for n in PORTS]
        for t in threads:
            t.start()
        for t in threads:
            t.join(timeout=7)
        winner = next((n for n, r in result.items() if r.get("ok")), None)
        if winner:
            loser = "explicit" if winner == "oob" else "oob"
            w = result[winner]
            l = result.get(loser, {"bytes": 0})
            cycles.append({
                "winner": winner,
                "winner_bytes": w["bytes"],
                "winner_latency_ms": w["latency_ms"],
                "loser": loser,
                "loser_bytes": l.get("bytes", 0),
                "connections": 2,
            })
    win = [c["winner_bytes"] for c in cycles]
    lose = [c["loser_bytes"] for c in cycles]
    lat = sorted(c["winner_latency_ms"] for c in cycles)
    p = lambda q: lat[min(len(lat) - 1, int(len(lat) * q))] if lat else None
    summary = {
        "cycles": len(cycles),
        "winner": "oob" if sum(c["winner"] == "oob" for c in cycles) >= len(cycles) / 2 else "explicit",
        "winner_bytes": sum(win),
        "loser_bytes": sum(lose),
        "connections": sum(c["connections"] for c in cycles),
        "connection_multiplier": 2.0,
        "latency_p50_ms": p(0.50),
        "latency_p95_ms": p(0.95),
        "raw": cycles,
    }
    OUT.write_text(json.dumps(summary, indent=2), encoding="utf-8")
    print(json.dumps(summary, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
