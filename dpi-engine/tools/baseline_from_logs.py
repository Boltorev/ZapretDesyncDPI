#!/usr/bin/env python3
"""Extract a retrospective baseline from the diagnostic reports on disk.

This is NOT a substitute for the ADB harness. It is the best available
evidence when no device is attached: the files contain AppLog probe results,
ciadpi connection logs, DNS failures, reset counts, and ciadpi restart events.

Outputs JSON; the Markdown report is generated from that JSON.
"""
from __future__ import annotations

import json
import re
import sys
from collections import Counter, defaultdict
from pathlib import Path

LOG_GLOB = "zapret-log-*.txt"
TIME_RE = re.compile(r"^(\d{2}):(\d{2}):(\d{2})\s+\w+\s+([^:]+):\s+(.*)$")
PROBE_OK_RE = re.compile(r"SOCKS-host (?:TLS |HTTP )?probe ([A-Za-z0-9._-]+):443(?:/\S*)? -> (OK|HTTP (\d+))")
PROBE_FAIL_RE = re.compile(r"SOCKS-host (?:TLS |HTTP )?probe ([A-Za-z0-9._-]+):443(?:/\S*)? failed: (\w+)")
HOST_RE = re.compile(r"^host: (\S+) \((\d+)\)")
NEW_CONN_RE = re.compile(r"^new conn: fd=(-?\d+), pair=(-?\d+), addr=([^\s:]+):(\d+)")
CLOSE_RE = re.compile(r"^close: fd=(-?\d+) \(pair=(-?\d+)\), recv: (\d+)")
DNS_FAIL_RE = re.compile(r"not resolved: (\S+)")
ROUTE_FAIL_RE = re.compile(r"(?:sendto|connect): Network is unreachable")
SPLIT_CANCEL_RE = re.compile(r"split cancel: pos=0--1")
RESET_RE = re.compile(r"recv: Connection reset by peer")
START_RE = re.compile(r"^=== ciadpi start (\d+) ===")
SECTION_RE = re.compile(r"^=== (.+?) ===")


def parse_header(text: str) -> dict:
    out = {}
    patterns = {
        "version": r"^version: (.+)$",
        "manufacturer": r"^manufacturer: (.+)$",
        "model": r"^model: (.+)$",
        "android": r"^android: (.+)$",
        "network": r"^network: (.+)$",
        "dns": r"^dns: (.+)$",
        "route": r"^route: (.+)$",
        "socks5": r"^socks5: (.+)$",
        "rotations": r"^rotations: (.+)$",
        "startedAt": r"^startedAt: (.+)$",
        "generated": r"^generated: (.+)$",
        "error": r"^error: (.+)$",
    }
    for key, pat in patterns.items():
        m = re.search(pat, text, re.MULTILINE)
        if m:
            out[key] = m.group(1).strip()
    return out


def split_sections(lines: list[str]) -> list[tuple[str, list[str]]]:
    sections = []
    name = "prefix"
    buf = []
    for line in lines:
        m = SECTION_RE.match(line.strip())
        if m:
            sections.append((name, buf))
            name = m.group(1)
            buf = []
        else:
            buf.append(line)
    sections.append((name, buf))
    return sections


def add_probe(
    per_host: dict,
    host: str,
    outcome: str,
    detail: str = "",
    status: int | None = None,
) -> None:
    h = per_host.setdefault(host, {
        "app_probe_attempts": 0,
        "app_probe_ok": 0,
        "app_probe_timeout": 0,
        "app_probe_reset": 0,
        "app_probe_tls_ok_no_http": 0,
        "app_probe_http_200": 0,
        "app_probe_http_4xx": 0,
        "app_probe_http_5xx": 0,
        "app_probe_local_proxy_refused": 0,
        "app_probe_target_refused": 0,
        "app_probe_other": 0,
        "app_probe_http_error": 0,
        "app_probe_dns": 0,
        "app_probe_http_codes": {},
        "ciadpi_attempts": 0,
        "ciadpi_closed_ok": 0,
        "ciadpi_closed_no_data": 0,
        "ciadpi_reset": 0,
        "ciadpi_dns_failure": 0,
        "ciadpi_no_route": 0,
    })
    h["app_probe_attempts"] += 1
    if outcome == "OK":
        h["app_probe_ok"] += 1
        h["app_probe_tls_ok_no_http"] += 1
    elif outcome == "HTTP":
        # TLS completed and the target answered. 2xx/3xx/4xx are a transport
        # success; 4xx is also recorded as a subset. Only 5xx is a target
        # failure. HTTP 200 must not be dumped into the error bucket.
        if status is not None:
            h["app_probe_http_codes"][str(status)] = (
                h["app_probe_http_codes"].get(str(status), 0) + 1
            )
        if status is not None and status < 500:
            h["app_probe_ok"] += 1
            if 200 <= status < 300:
                h["app_probe_http_200"] += 1
            if 400 <= status < 500:
                h["app_probe_http_4xx"] += 1
        else:
            h["app_probe_http_5xx"] += 1
            h["app_probe_http_error"] += 1
    elif outcome == "RESET":
        h["app_probe_reset"] += 1
    elif outcome == "TIMEOUT":
        h["app_probe_timeout"] += 1
    elif outcome in {"DNS", "UNRESOLVED"}:
        h["app_probe_dns"] += 1
    elif "ECONNREFUSED" in detail and "127.0.0.1" in detail:
        h["app_probe_local_proxy_refused"] += 1
    elif "target" in detail.lower() and "refused" in detail.lower():
        h["app_probe_target_refused"] += 1
    else:
        h["app_probe_other"] += 1


def parse_logbook(path: Path) -> dict:
    text = path.read_text(encoding="utf-8", errors="replace")
    header = parse_header(text)
    lines = text.splitlines()
    per_host: dict[str, dict] = {}
    totals = defaultdict(int)
    rotation_downtimes: list[int] = []
    last_stop_seconds: int | None = None

    for section_name, section_lines in split_sections(lines):
        if section_name.startswith("AppLog"):
            for line in section_lines:
                m = TIME_RE.match(line)
                if not m:
                    continue
                hh, mm, ss, tag, msg = m.groups()
                seconds = int(hh) * 3600 + int(mm) * 60 + int(ss)
                if "SOCKS-host" in msg:
                    ok = PROBE_OK_RE.search(msg)
                    if ok:
                        host, value, status = ok.groups()
                        if value == "OK":
                            add_probe(per_host, host, "OK")
                        else:
                            add_probe(per_host, host, "HTTP", f"HTTP {status}", int(status))
                    else:
                        fail = PROBE_FAIL_RE.search(msg)
                        if fail:
                            host, kind = fail.groups()
                            add_probe(per_host, host, kind.upper(), msg)
                if "ciadpi остановлен" in msg:
                    last_stop_seconds = seconds
                    totals["ciadpi_stop_events"] += 1
                elif "Запуск:" in msg:
                    totals["ciadpi_start_events"] += 1
                    if last_stop_seconds is not None:
                        # Timestamps have 1-second granularity. Keep the
                        # observed resolution explicit in the report.
                        delta = (seconds - last_stop_seconds) % 86400
                        rotation_downtimes.append(delta * 1000)
                        last_stop_seconds = None

        if section_name.startswith("ciadpi"):
            # Only the sections after the first explicit `ciadpi start` are
            # complete process lifetimes. The tail before it is partial.
            if not START_RE.match(f"=== {section_name} ==="):
                continue
            fd_host: dict[int, str] = {}
            fd_closed: set[int] = set()
            last_new_fd: int | None = None
            for line in section_lines:
                line = line.strip()
                new = NEW_CONN_RE.match(line)
                if new:
                    fd = int(new.group(1))
                    fd_host[fd] = ""
                    last_new_fd = fd
                    totals["ciadpi_new_conn"] += 1
                    continue
                host = HOST_RE.match(line)
                if host:
                    name = host.group(1)
                    fd = last_new_fd
                    if fd is not None:
                        fd_host[fd] = name
                        totals["ciadpi_host_lines"] += 1
                        per_host.setdefault(name, {}).setdefault("ciadpi_attempts", 0)
                        per_host[name]["ciadpi_attempts"] += 1
                    continue
                close = CLOSE_RE.match(line)
                if close:
                    fd = int(close.group(1))
                    recv = int(close.group(3))
                    name = fd_host.get(fd, "")
                    if name and fd not in fd_closed:
                        fd_closed.add(fd)
                        if name not in per_host:
                            per_host[name] = {}
                        per_host[name]["ciadpi_closes"] = per_host[name].get("ciadpi_closes", 0) + 1
                        if recv > 0:
                            per_host[name]["ciadpi_closed_ok"] = per_host[name].get("ciadpi_closed_ok", 0) + 1
                        else:
                            per_host[name]["ciadpi_closed_no_data"] = per_host[name].get("ciadpi_closed_no_data", 0) + 1
                    continue
                if RESET_RE.search(line):
                    totals["ciadpi_reset_lines"] += 1
                    if last_new_fd is not None:
                        name = fd_host.get(last_new_fd, "")
                        if name:
                            per_host.setdefault(name, {}).setdefault("ciadpi_reset", 0)
                            per_host[name]["ciadpi_reset"] += 1
                    continue
                dns = DNS_FAIL_RE.search(line)
                if dns:
                    name = dns.group(1)
                    totals["dns_failures"] += 1
                    per_host.setdefault(name, {}).setdefault("ciadpi_dns_failure", 0)
                    per_host[name]["ciadpi_dns_failure"] += 1
                    continue
                if ROUTE_FAIL_RE.search(line):
                    totals["no_route"] += 1
                    continue
                if SPLIT_CANCEL_RE.search(line):
                    totals["split_cancel"] += 1
                    continue
                if "ECONNREFUSED" in line:
                    totals["econnrefused"] += 1
                    continue
                if "io timeout" in line:
                    totals["io_timeout"] += 1

    return {
        "file": path.name,
        "header": header,
        "text_len": len(text),
        "totals": dict(totals),
        "rotation_downtime_ms": rotation_downtimes,
        "per_host": per_host,
    }


def percentile(values: list[int], p: float) -> float | None:
    if not values:
        return None
    ordered = sorted(values)
    idx = min(len(ordered) - 1, max(0, int(round((p / 100.0) * (len(ordered) - 1)))))
    return float(ordered[idx])


def main() -> int:
    root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("C:/Users/heads/Desktop/zapretByeDPI")
    out_dir = Path(sys.argv[2]) if len(sys.argv) > 2 else Path("baseline")
    out_dir.mkdir(parents=True, exist_ok=True)
    logs = sorted(root.glob(LOG_GLOB))
    if not logs:
        print(f"no {LOG_GLOB} under {root}", file=sys.stderr)
        return 2

    raw_logs = [parse_logbook(p) for p in logs]
    # The two 0.9.1 reports are the same session 77 s apart: same device,
    # version and startedAt. Keep the larger capture once.
    unique: dict[tuple, dict] = {}
    for log in raw_logs:
        h = log["header"]
        key = (
            h.get("version"),
            h.get("model"),
            h.get("startedAt") or h.get("generated"),
        )
        current = unique.get(key)
        if current is None or log["text_len"] > current["text_len"]:
            unique[key] = log
    logs_data = list(unique.values())
    deduplicated = len(raw_logs) - len(logs_data)

    aggregate_hosts: dict[str, dict] = {}
    all_downtimes: list[int] = []
    totals = Counter()
    for log in logs_data:
        totals.update(log["totals"])
        all_downtimes.extend(log["rotation_downtime_ms"])
        for host, values in log["per_host"].items():
            dst = aggregate_hosts.setdefault(host, defaultdict(int))
            for k, v in values.items():
                if isinstance(v, int):
                    dst[k] += v

    per_host = {}
    for host, values in sorted(aggregate_hosts.items()):
        attempts = values.get("app_probe_attempts", 0)
        ciadpi_attempts = values.get("ciadpi_attempts", 0)
        per_host[host] = {
            "app_probe_attempts": attempts,
            "app_probe_ok": values.get("app_probe_ok", 0),
            "app_probe_success_rate": round(values.get("app_probe_ok", 0) / attempts, 4) if attempts else None,
            "app_probe_timeout": values.get("app_probe_timeout", 0),
            "app_probe_timeout_share": round(values.get("app_probe_timeout", 0) / attempts, 4) if attempts else None,
            "app_probe_reset": values.get("app_probe_reset", 0),
            "app_probe_reset_share": round(values.get("app_probe_reset", 0) / attempts, 4) if attempts else None,
            "app_probe_tls_ok_no_http": values.get("app_probe_tls_ok_no_http", 0),
            "app_probe_http_200": values.get("app_probe_http_200", 0),
            "app_probe_http_4xx": values.get("app_probe_http_4xx", 0),
            "app_probe_http_5xx": values.get("app_probe_http_5xx", 0),
            "app_probe_local_proxy_refused": values.get(
                "app_probe_local_proxy_refused", 0
            ),
            "app_probe_target_refused": values.get("app_probe_target_refused", 0),
            "app_probe_other": values.get("app_probe_other", 0),
            "app_probe_http_error": values.get("app_probe_http_error", 0),
            "app_probe_dns": values.get("app_probe_dns", 0),
            "ciadpi_attempts": ciadpi_attempts,
            "ciadpi_closes": values.get("ciadpi_closes", 0),
            "ciadpi_success_rate": round(values.get("ciadpi_closed_ok", 0) / ciadpi_attempts, 4) if ciadpi_attempts else None,
            "ciadpi_no_data_share": round(values.get("ciadpi_closed_no_data", 0) / ciadpi_attempts, 4) if ciadpi_attempts else None,
            "ciadpi_reset": values.get("ciadpi_reset", 0),
            "ciadpi_dns_failure": values.get("ciadpi_dns_failure", 0),
        }

    app_total = sum(v.get("app_probe_attempts", 0) for v in aggregate_hosts.values())
    app_ok = sum(v.get("app_probe_ok", 0) for v in aggregate_hosts.values())
    app_timeout = sum(v.get("app_probe_timeout", 0) for v in aggregate_hosts.values())
    app_reset = sum(v.get("app_probe_reset", 0) for v in aggregate_hosts.values())
    app_tls_ok = sum(
        v.get("app_probe_tls_ok_no_http", 0) for v in aggregate_hosts.values()
    )
    app_http_200 = sum(v.get("app_probe_http_200", 0) for v in aggregate_hosts.values())
    app_http_4xx = sum(v.get("app_probe_http_4xx", 0) for v in aggregate_hosts.values())
    app_http_5xx = sum(v.get("app_probe_http_5xx", 0) for v in aggregate_hosts.values())
    app_local_refused = sum(
        v.get("app_probe_local_proxy_refused", 0)
        for v in aggregate_hosts.values()
    )
    app_target_refused = sum(
        v.get("app_probe_target_refused", 0) for v in aggregate_hosts.values()
    )
    app_other = sum(v.get("app_probe_other", 0) for v in aggregate_hosts.values())
    if app_ok != app_tls_ok + app_http_200 + app_http_4xx:
        raise SystemExit(
            "success decomposition does not add up: "
            f"success={app_ok} tls_ok={app_tls_ok} http200={app_http_200} "
            f"http4xx={app_http_4xx}"
        )
    partition = (
        app_ok
        + app_timeout
        + app_reset
        + app_local_refused
        + app_target_refused
        + app_other
    )
    if partition != app_total:
        raise SystemExit(
            f"outcome partition does not add up: total={app_total} partition={partition}"
        )
    http_codes = Counter()
    for log in logs_data:
        for values in log["per_host"].values():
            for code, count in values.get("app_probe_http_codes", {}).items():
                http_codes[str(code)] += int(count)

    payload = {
        "schema": 1,
        "method": "retrospective diagnostic logs, not live ADB",
        "live_adb": False,
        "sources": logs_data,
        "deduplicated_sessions": deduplicated,
        "aggregate": {
            "logs": len(logs_data),
            "raw_logs": len(raw_logs),
            "deduplicated_sessions": deduplicated,
            "totals": dict(totals),
            "app_probe_total": app_total,
            "app_probe_ok": app_ok,
            "app_probe_transport_ok": app_ok + app_http_5xx,
            "app_probe_transport_success_rate": round(
                (app_ok + app_http_5xx) / app_total, 4
            ) if app_total else None,
            "app_probe_timeout": app_timeout,
            "app_probe_reset": app_reset,
            "app_probe_tls_ok_no_http": app_tls_ok,
            "app_probe_http_200": app_http_200,
            "app_probe_http_4xx": app_http_4xx,
            "app_probe_http_5xx": app_http_5xx,
            "app_probe_local_proxy_refused": app_local_refused,
            "app_probe_target_refused": app_target_refused,
            "app_probe_other": app_other,
            "app_probe_partition_total": partition,
            "app_probe_http_codes": dict(http_codes),
            "app_probe_success_rate": round(app_ok / app_total, 4) if app_total else None,
            "rotation_downtime_ms_samples": all_downtimes,
            "rotation_downtime_ms_p50": percentile(all_downtimes, 50),
            "rotation_downtime_ms_p95": percentile(all_downtimes, 95),
            "ttfb_ms": None,
            "latency_p50_ms": None,
            "latency_p95_ms": None,
            "notes": [
                "AppLog timestamps are second-resolution; rotation downtime is quantized to 1000 ms and is NOT used as the accepted metric.",
                "No per-request TTFB is present in these reports; TTFB must come from the ADB harness.",
                "HTTP 400/404 counts as success: TLS completed and the target answered.",
                "ciadpi close recv>0 is used as a success proxy; recv==0 as no-data.",
                "Duplicate sessions are removed by (version, model, startedAt), keeping the larger capture.",
            ],
        },
        "per_host": per_host,
    }
    out = out_dir / "retrospective.json"
    out.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"wrote {out}")
    print(
        f"raw_logs={len(raw_logs)} unique_logs={len(logs_data)} "
        f"deduplicated_sessions={deduplicated} hosts={len(per_host)}"
    )
    print(f"totals={dict(totals)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
