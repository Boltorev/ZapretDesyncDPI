#!/usr/bin/env python3
"""Aggregate live probe.json files by network and host."""
from __future__ import annotations

import json
import sys
from pathlib import Path


def pctl(values, p):
    if not values:
        return None
    ordered = sorted(values)
    idx = min(len(ordered) - 1, max(0, int(round((p / 100.0) * (len(ordered) - 1)))))
    return round(ordered[idx], 2)


def collect(paths):
    hosts = {}
    passes = []
    for path in paths:
        data = json.loads(Path(path).read_text(encoding="utf-8"))
        p = {
            "file": str(path),
            "label": data.get("label"),
            "control": data.get("control"),
            "results": [],
        }
        for result in data.get("results", []):
            attempts = result.get("attempts", [])
            successes = sum(1 for a in attempts if a.get("outcome") == "ok")
            transport = sum(1 for a in attempts if a.get("transport_ok"))
            ttfb = [
                a["t_first_app_byte_ms"]
                for a in attempts
                if a.get("t_first_app_byte_ms") is not None
            ]
            p["results"].append(
                {
                    "host": result["host"],
                    "attempts": len(attempts),
                    "successes": successes,
                    "transport_successes": transport,
                    "ttfb_p50_ms": pctl(ttfb, 50),
                    "ttfb_p95_ms": pctl(ttfb, 95),
                }
            )
            h = hosts.setdefault(
                result["host"],
                {
                    "attempts": 0,
                    "successes": 0,
                    "transport_successes": 0,
                    "ttfb": [],
                    "t_socks": [],
                    "t_tls": [],
                    "by_atyp": {},
                    "errors": {},
                },
            )
            h["attempts"] += len(attempts)
            h["successes"] += successes
            h["transport_successes"] += transport
            for a in attempts:
                if a.get("t_first_app_byte_ms") is not None:
                    h["ttfb"].append(a["t_first_app_byte_ms"])
                if a.get("t_socks_connect_ms") is not None:
                    h["t_socks"].append(a["t_socks_connect_ms"])
                if a.get("t_tls_first_byte_ms") is not None:
                    h["t_tls"].append(a["t_tls_first_byte_ms"])
                atyp = a.get("atyp", "unknown")
                ah = h["by_atyp"].setdefault(
                    atyp, {"attempts": 0, "successes": 0, "transport_successes": 0}
                )
                ah["attempts"] += 1
                ah["successes"] += 1 if a.get("outcome") == "ok" else 0
                ah["transport_successes"] += 1 if a.get("transport_ok") else 0
                outcome = a.get("outcome", "unknown")
                h["errors"][outcome] = h["errors"].get(outcome, 0) + 1
        passes.append(p)

    for h in hosts.values():
        h["success_rate"] = round(h["successes"] / h["attempts"], 4) if h["attempts"] else None
        h["transport_success_rate"] = (
            round(h["transport_successes"] / h["attempts"], 4) if h["attempts"] else None
        )
        h["ttfb_p50_ms"] = pctl(h.pop("ttfb"), 50)
        h["t_socks_p50_ms"] = pctl(h.pop("t_socks"), 50)
        h["t_tls_p50_ms"] = pctl(h.pop("t_tls"), 50)
    total_attempts = sum(h["attempts"] for h in hosts.values())
    total_success = sum(h["successes"] for h in hosts.values())
    total_transport = sum(h["transport_successes"] for h in hosts.values())
    return {
        "hosts": hosts,
        "passes": passes,
        "totals": {
            "attempts": total_attempts,
            "successes": total_success,
            "transport_successes": total_transport,
            "success_rate": round(total_success / total_attempts, 4) if total_attempts else None,
            "transport_success_rate": (
                round(total_transport / total_attempts, 4) if total_attempts else None
            ),
        },
    }


def main() -> int:
    root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("baseline")
    out = root / "live-summary.json"
    wifi = collect(
        [
            root / "live-wifi-1" / "probe.json",
            root / "live-wifi-2" / "probe.json",
            root / "live-wifi-3" / "probe.json",
        ]
    )
    cellular = collect(
        [
            root / "live-cellular-a" / "probe.json",
            root / "live-cellular-b" / "probe.json",
            root / "live-cellular-c" / "probe.json",
        ]
    )
    restart = {}
    restart_dir = root / "live-restart-active"
    monitor_path = restart_dir / "restart_monitor.json"
    if monitor_path.exists():
        m = json.loads(monitor_path.read_text(encoding="utf-8"))["monitor"]
        restart["monitor"] = {
            k: m[k]
            for k in (
                "samples_total",
                "failures",
                "first_failure_ms",
                "recovered_ms",
                "downtime_ms",
                "outcomes",
            )
        }
    download_path = restart_dir / "restart_download.json"
    if download_path.exists():
        d = json.loads(download_path.read_text(encoding="utf-8"))
        restart["download"] = {
            k: d.get(k)
            for k in (
                "bytes_total",
                "chunks",
                "max_gap_ms",
                "stalled_after_ms",
                "http_status",
                "error",
            )
        }
    payload = {
        "schema": 1,
        "live_adb": True,
        "device": {"model": "22071212AG", "android": "15", "serial": "FIHELJQW5L6DQCOV"},
        "app": {"version": "0.9.30"},
        "networks": {"wifi": wifi, "cellular": cellular},
        "restart": restart,
        "manual_button_run": True,
        "manual_button_log": "16:46:16.321 I/Zapret/MainActivity: Пользователь нажал «Выключить»; 16:46:16.985 VPN остановлен",
        "notes": [
            "Wi-Fi: three harness passes, each with dual ATYP and 3 runs per ATYP.",
            "Cellular: three direct-probe passes on the stable app port; the app was in manual mode.",
            "The restart measurement used the debug-only broadcast receiver. Monitor downtime 512.69 ms; active download continued to 325510 bytes, so socket buffering cannot be excluded.",
        ],
    }
    out.write_text(json.dumps(payload, indent=2, ensure_ascii=False), encoding="utf-8")
    print(f"wrote {out}")
    for network, data in (("wifi", wifi), ("cellular", cellular)):
        print(network, data["totals"])
        for host, h in sorted(data["hosts"].items()):
            print(
                f"  {host}: {h['successes']}/{h['attempts']} "
                f"({h['success_rate']}) ttfb50={h['ttfb_p50_ms']} "
                f"atyp={h['by_atyp']}"
            )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
