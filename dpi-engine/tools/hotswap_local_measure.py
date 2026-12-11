#!/usr/bin/env python3
import json, socket, subprocess, sys, threading, time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TOOLS = ROOT / "tools"
REPORTS = ROOT / "reports"
ADB = Path(r"C:\Users\heads\Documents\deepseek-harness\default-workspace\_desktop-fix-20261120\_android_sdk\platform-tools\adb.exe")


def monitor(stop, out):
    while not stop.is_set():
        t0 = time.perf_counter()
        try:
            with socket.create_connection(("127.0.0.1", 1080), 0.25):
                ok = True
        except OSError:
            ok = False
        out.append({"t_ms": round((time.perf_counter() - t0) * 1000.0, 2), "ok": ok})
        time.sleep(0.02)


def main():
    dl = subprocess.Popen(
        [
            sys.executable,
            str(TOOLS / "hotswap_http_download.py"),
            "--proxy-port", "1080", "--host", "127.0.0.1",
            "--target-port", "18080", "--duration", "20",
            "--out", str(REPORTS / "hotswap-http.json"),
        ],
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
    )
    stop = threading.Event()
    samples = []
    th = threading.Thread(target=monitor, args=(stop, samples), daemon=True)
    th.start()
    started = time.perf_counter()
    time.sleep(6)
    swap_ms = round((time.perf_counter() - started) * 1000.0, 2)
    rc = subprocess.run(
        [str(ADB), "shell", "am", "broadcast", "-n",
         "com.boltorev.zapretdesyncdpi/com.zapret.byedpi.debug.DebugSwapReceiver", "-a",
         "com.zapret.byedpi.DEBUG_SWAP"],
        capture_output=True, text=True,
    )
    time.sleep(15)
    stop.set()
    th.join(2)
    out, _ = dl.communicate(timeout=10)
    (REPORTS / "restart_monitor.json").write_text(json.dumps({"samples": samples}, indent=2), encoding="utf-8")
    d = json.loads((REPORTS / "hotswap-http.json").read_text())
    after = [s for s in d["samples"] if s["t_ms"] >= swap_ms]
    summary = {
        "swap_at_ms": swap_ms,
        "swap_rc": rc.returncode,
        "download_bytes": d["bytes_total"],
        "download_max_gap_ms": d["max_gap_ms"],
        "download_error": d["error"],
        "bytes_after_swap": after[-1]["total"] - after[0]["total"] if after else 0,
        "monitor_samples": len(samples),
        "monitor_failures": sum(1 for s in samples if not s["ok"]),
        "monitor_max_ms": max((s["t_ms"] for s in samples), default=None),
        "download_stdout": out.strip().splitlines()[-2:],
    }
    (REPORTS / "hotswap-summary.json").write_text(json.dumps(summary, indent=2), encoding="utf-8")
    print(json.dumps(summary, indent=2))


if __name__ == "__main__":
    main()
