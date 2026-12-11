#!/usr/bin/env python3
"""One-run hot-swap measurement: continuous download + listener monitor + swap."""
from __future__ import annotations

import json
import socket
import subprocess
import sys
import threading
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TOOLS = ROOT / "tools"
REPORTS = ROOT / "reports"
ADB = Path(r"C:\Users\heads\Documents\deepseek-harness\default-workspace\_desktop-fix-20261120\_android_sdk\platform-tools\adb.exe")
PROXY = ("127.0.0.1", 1080)


def monitor(stop, out):
    while not stop.is_set():
        t0 = time.perf_counter()
        try:
            with socket.create_connection(PROXY, 0.25):
                ok = True
        except OSError:
            ok = False
        out.append(
            {
                "t_ms": round((time.perf_counter() - t0) * 1000.0, 2),
                "ok": ok,
            }
        )
        time.sleep(0.02)


def main() -> int:
    REPORTS.mkdir(exist_ok=True)
    download = subprocess.Popen(
        [
            sys.executable,
            str(TOOLS / "restart_download_probe.py"),
            "--proxy-port",
            "1080",
            "--host",
            "speed.cloudflare.com",
            "--path",
            "/__down?bytes=12000000",
            "--duration",
            "20",
            "--rcvbuf",
            "4096",
            "--out",
            str(REPORTS / "restart_download.json"),
        ],
        cwd=str(TOOLS),
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
    )
    stop = threading.Event()
    samples = []
    samples_path = REPORTS / "restart_monitor.json"
    thread = threading.Thread(target=monitor, args=(stop, samples), daemon=True)
    thread.start()
    started = time.perf_counter()
    # Let the download establish and stream, then swap strategy under it.
    time.sleep(6.0)
    swap_at = round((time.perf_counter() - started) * 1000.0, 2)
    rc = subprocess.run(
        [
            str(ADB),
            "shell",
            "am",
            "broadcast",
            "-n",
            "com.boltorev.zapretdesyncdpi/com.zapret.byedpi.debug.DebugSwapReceiver",
            "-a",
            "com.zapret.byedpi.DEBUG_SWAP",
        ],
        capture_output=True,
        text=True,
    )
    time.sleep(14.0)
    stop.set()
    thread.join(timeout=2)
    try:
        stdout, _ = download.communicate(timeout=10)
    except subprocess.TimeoutExpired:
        download.kill()
        stdout, _ = download.communicate()
    samples_path.write_text(json.dumps({"samples": samples}, indent=2), encoding="utf-8")
    dl = REPORTS / "restart_download.json"
    payload = json.loads(dl.read_text()) if dl.exists() else {}
    summary = {
        "schema": 1,
        "swap_at_ms": swap_at,
        "swap_returncode": rc.returncode,
        "swap_stdout": rc.stdout.strip(),
        "download_bytes": payload.get("bytes_total"),
        "download_max_gap_ms": payload.get("max_gap_ms"),
        "download_error": payload.get("error"),
        "monitor_samples": len(samples),
        "monitor_failures": sum(1 for s in samples if not s["ok"]),
        "monitor_max_ms": max((s["t_ms"] for s in samples), default=None),
        "download_stdout": stdout.strip().splitlines()[-2:],
    }
    (REPORTS / "hotswap-summary.json").write_text(
        json.dumps(summary, indent=2), encoding="utf-8"
    )
    print(json.dumps(summary, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
