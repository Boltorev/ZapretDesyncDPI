#!/usr/bin/env python3
"""SOCKS5 + TLS probe used by the ADB harness and by Stage 1.

Success is defined as: TLS handshake completed **and** at least one byte of
application data received. HTTP 400/404 is a reachable target and therefore a
success; only 5xx and missing application bytes are target failures.

Timings are reported separately:
  t_socks_connect_ms  start -> SOCKS5 reply
  t_dns_ms            local resolver lookup (not the proxy's DNS)
  t_tls_first_byte_ms start -> TLS handshake complete (first server byte)
  t_first_app_byte_ms start -> first HTTP response byte

Monitor mode (--monitor-duration) samples only the local SOCKS5 listener every
N ms. It is used to measure engine-restart downtime in milliseconds without
depending on second-resolution Android logs.
"""
from __future__ import annotations

import argparse
import json
import socket
import ssl
import struct
import sys
import time
from pathlib import Path

ERRNO_NO_ROUTE = 101


class LocalProxyRefused(ConnectionRefusedError):
    """The local SOCKS5 listener itself is not accepting connections."""


class TargetRefused(ConnectionRefusedError):
    """The proxy reached the target, but the target port refused."""


def recv_exact(sock: socket.socket, n: int) -> bytes:
    out = b""
    while len(out) < n:
        chunk = sock.recv(n - len(out))
        if not chunk:
            raise ConnectionResetError("SOCKS5 peer closed during handshake")
        out += chunk
    return out


def socks5_connect(
    proxy_host: str,
    proxy_port: int,
    dest_host: str,
    dest_port: int,
    timeout: float,
    atyp: str = "domain",
) -> socket.socket:
    try:
        sock = socket.create_connection((proxy_host, proxy_port), timeout=timeout)
    except ConnectionRefusedError as exc:
        raise LocalProxyRefused(str(exc)) from exc
    sock.settimeout(timeout)
    sock.sendall(b"\x05\x01\x00")
    if recv_exact(sock, 2) != b"\x05\x00":
        raise LocalProxyRefused("SOCKS5 method negotiation failed")
    if atyp == "ipv4":
        ip = socket.gethostbyname(dest_host)
        req = b"\x05\x01\x00\x01" + socket.inet_aton(ip) + struct.pack("!H", dest_port)
    else:
        name = dest_host.encode("idna")
        req = b"\x05\x01\x00\x03" + bytes((len(name),)) + name + struct.pack("!H", dest_port)
    sock.sendall(req)
    head = recv_exact(sock, 4)
    if head[0] != 5:
        raise LocalProxyRefused("bad SOCKS5 reply version")
    rep = head[1]
    if rep != 0:
        if rep == 5:
            raise TargetRefused(f"SOCKS5 target refused, rep={rep}")
        if rep in (3, 4):
            raise OSError(ERRNO_NO_ROUTE, f"SOCKS5 target unreachable, rep={rep}")
        raise LocalProxyRefused(f"SOCKS5 connect failed, rep={rep}")
    atyp = head[3]
    if atyp == 1:
        recv_exact(sock, 4 + 2)
    elif atyp == 3:
        ln = recv_exact(sock, 1)[0]
        recv_exact(sock, ln + 2)
    elif atyp == 4:
        recv_exact(sock, 16 + 2)
    else:
        raise LocalProxyRefused(f"bad SOCKS5 atyp={atyp}")
    return sock


def classify(exc: BaseException) -> str:
    if isinstance(exc, LocalProxyRefused):
        return "local_proxy_refused"
    if isinstance(exc, TargetRefused):
        return "target_refused"
    if isinstance(exc, ConnectionRefusedError):
        return "local_proxy_refused"
    if isinstance(exc, ConnectionResetError):
        return "tcp_reset"
    if isinstance(exc, ssl.SSLError):
        return "tls_failure"
    if isinstance(exc, socket.gaierror):
        return "dns_failure"
    if isinstance(exc, (socket.timeout, TimeoutError)):
        return "upstream_timeout"
    if isinstance(exc, OSError) and getattr(exc, "errno", None) == ERRNO_NO_ROUTE:
        return "no_route"
    return "unknown"


def local_dns_ms(host: str) -> float | None:
    started = time.perf_counter()
    try:
        socket.getaddrinfo(host, 443, type=socket.SOCK_STREAM)
        return round((time.perf_counter() - started) * 1000.0, 2)
    except OSError:
        return None


def one_probe(
    proxy_host: str,
    proxy_port: int,
    host: str,
    timeout: float,
    atyp: str = "domain",
) -> dict:
    started = time.perf_counter()
    dns_ms = local_dns_ms(host)
    raw = None
    tls = None
    socks_ms = None
    tls_ms = None
    phase = "dns"
    try:
        raw = socks5_connect(proxy_host, proxy_port, host, 443, timeout, atyp=atyp)
        socks_ms = (time.perf_counter() - started) * 1000.0
        phase = "tls"
        ctx = ssl.create_default_context()
        tls = ctx.wrap_socket(raw, server_hostname=host)
        tls_ms = (time.perf_counter() - started) * 1000.0
        phase = "app"
        tls.sendall(
            f"HEAD / HTTP/1.1\r\nHost: {host}\r\nConnection: close\r\n\r\n".encode("ascii")
        )
        first = tls.recv(1)
        app_ms = (time.perf_counter() - started) * 1000.0
        status = None
        if first:
            buf = first
            while b"\r\n" not in buf and len(buf) < 256:
                chunk = tls.recv(256 - len(buf))
                if not chunk:
                    break
                buf += chunk
            if buf.startswith(b"HTTP/"):
                try:
                    status = int(buf.split(b" ")[1])
                except (IndexError, ValueError):
                    status = None
        tls.close()

        # Success requires a completed handshake AND application bytes.
        # 4xx is a reachable target; only 5xx is a target failure.
        if not first:
            outcome = "target_down"
        elif status is not None and status >= 500:
            outcome = "target_down"
        else:
            outcome = "ok"

        return {
            "atyp": atyp,
            "outcome": outcome,
            "transport_ok": bool(first),
            "http_status": status,
            "t_socks_connect_ms": round(socks_ms, 2),
            "t_dns_ms": dns_ms,
            "t_tls_first_byte_ms": round(tls_ms, 2),
            "t_first_app_byte_ms": round(app_ms, 2),
            "ttfb_ms": round(app_ms, 2),
            "failure_phase": None if outcome == "ok" else "app",
            "error_type": None if outcome == "ok" else f"HTTP {status}",
            "error": None if outcome == "ok" else f"HTTP {status}",
        }
    except BaseException as exc:  # noqa: BLE001 - boundary: classify everything
        elapsed = (time.perf_counter() - started) * 1000.0
        if raw is not None:
            try:
                raw.close()
            except OSError:
                pass
        if raw is None:
            failure_phase = "dns" if dns_ms is None else "connect"
        elif tls_ms is None:
            failure_phase = "tls"
        else:
            failure_phase = "app"
        return {
            "atyp": atyp,
            "outcome": classify(exc),
            "transport_ok": False,
            "http_status": None,
            "t_socks_connect_ms": round(socks_ms, 2) if socks_ms is not None else None,
            "t_dns_ms": dns_ms,
            "t_tls_first_byte_ms": round(tls_ms, 2) if tls_ms is not None else None,
            "t_first_app_byte_ms": None,
            "ttfb_ms": None,
            "failure_phase": failure_phase,
            "error_type": type(exc).__name__,
            "error": f"{type(exc).__name__}: {exc}",
            "elapsed_ms": round(elapsed, 2),
        }


def percentile(values: list[float], p: float) -> float | None:
    if not values:
        return None
    ordered = sorted(values)
    idx = min(len(ordered) - 1, max(0, int(round((p / 100.0) * (len(ordered) - 1)))))
    return round(ordered[idx], 2)


def monitor(proxy_host: str, proxy_port: int, host: str, duration_s: float, interval_ms: int) -> dict:
    """Measure local listener availability, not target reachability.

    A direct TCP connect to the loopback SOCKS port is the cleanest signal for
    "the engine is between stop and start". No SOCKS request is sent, so a
    target-side refusal cannot be mistaken for engine downtime.
    """
    started = time.perf_counter()
    samples = []
    deadline = started + duration_s
    while time.perf_counter() < deadline:
        t_ms = round((time.perf_counter() - started) * 1000.0, 2)
        try:
            sock = socket.create_connection((proxy_host, proxy_port), timeout=0.5)
            sock.close()
            samples.append({"t_ms": t_ms, "ok": True, "outcome": "ok"})
        except BaseException as exc:  # noqa: BLE001
            samples.append(
                {
                    "t_ms": t_ms,
                    "ok": False,
                    "outcome": "local_proxy_refused",
                    "error": f"{type(exc).__name__}: {exc}",
                }
            )
        time.sleep(max(0.001, interval_ms / 1000.0))

    # Longest continuous failure window, in ms. This is the instrumented
    # restart downtime; no dependence on AppLog's one-second timestamps.
    longest = 0.0
    first_failure = None
    recovered = None
    i = 0
    while i < len(samples):
        if samples[i]["ok"]:
            i += 1
            continue
        start = samples[i]["t_ms"]
        if first_failure is None:
            first_failure = start
        j = i
        while j < len(samples) and not samples[j]["ok"]:
            j += 1
        end = samples[j]["t_ms"] if j < len(samples) else samples[-1]["t_ms"]
        longest = max(longest, end - start)
        if j < len(samples) and recovered is None:
            recovered = samples[j]["t_ms"]
        i = j

    failures = sum(1 for s in samples if not s["ok"])
    return {
        "host": host,
        "duration_ms": round(duration_s * 1000.0, 2),
        "interval_ms": interval_ms,
        "samples": samples,
        "samples_total": len(samples),
        "failures": failures,
        "first_failure_ms": first_failure,
        "recovered_ms": recovered,
        "downtime_ms": round(longest, 2),
        "outcomes": {
            k: sum(1 for s in samples if s["outcome"] == k)
            for k in (
                "local_proxy_refused",
                "engine_restarting",
                "target_refused",
                "tcp_reset",
                "upstream_timeout",
                "unknown",
            )
        },
    }



def _clean_json(x):
    if isinstance(x, dict):
        return {str(k).strip(): _clean_json(v) for k, v in x.items()}
    if isinstance(x, list):
        return [_clean_json(v) for v in x]
    if isinstance(x, str):
        return x.strip()
    return x

def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--proxy-host", default="127.0.0.1")
    ap.add_argument("--proxy-port", type=int, default=1080)
    ap.add_argument("--hosts", default="api.x.com,youtubei.googleapis.com,discord.com,pbs.twimg.com")
    ap.add_argument("--runs", type=int, default=3)
    ap.add_argument("--timeout", type=float, default=8.0)
    ap.add_argument("--out", default="baseline/probe.json")
    ap.add_argument("--label", default="ciadpi")
    ap.add_argument("--strict", action="store_true")
    ap.add_argument("--atyp", choices=("both", "domain", "ipv4"), default="both")
    ap.add_argument("--control-host", default="youtubei.googleapis.com")
    ap.add_argument("--monitor-duration", type=float, default=0.0)
    ap.add_argument("--monitor-interval-ms", type=int, default=10)
    ap.add_argument("--monitor-host", default="example.com")
    args = ap.parse_args()

    hosts = [h.strip() for h in args.hosts.split(",") if h.strip()]
    if args.monitor_duration > 0:
        data = monitor(
            args.proxy_host,
            args.proxy_port,
            args.monitor_host,
            args.monitor_duration,
            args.monitor_interval_ms,
        )
        payload = {
            "schema": 1,
            "label": args.label,
            "proxy": f"{args.proxy_host}:{args.proxy_port}",
            "mode": "monitor",
            "monitor": data,
            "generated_epoch_ms": int(time.time() * 1000),
        }
        out = Path(args.out)
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(json.dumps(_clean_json(payload), ensure_ascii=False, indent=2), encoding="utf-8")
        print(f"monitor: downtime={data['downtime_ms']}ms samples={data['samples_total']}")
        print(f"wrote {out}")
        return 0

    atyp_modes = ["ipv4", "domain"] if args.atyp == "both" else [args.atyp]
    control = None
    if args.control_host:
        control = one_probe(
            args.proxy_host, args.proxy_port, args.control_host, args.timeout, "domain"
        )
        control["attempt"] = 0
        print(f"control {args.control_host}: {control['outcome']}")

    def reclassify(attempt: dict) -> dict:
        # A target-port refusal means something only if the control host works
        # through the same proxy. If control also fails, this is a proxy/path
        # failure, not a target refusal.
        if (
            attempt.get("outcome") == "target_refused"
            and control is not None
            and not control.get("transport_ok")
        ):
            attempt["reclassified_from"] = "target_refused"
            attempt["outcome"] = control["outcome"]
            attempt["control_outcome"] = control["outcome"]
        return attempt

    results = []
    for host in hosts:
        attempts = []
        by_atyp = {}
        for atyp in atyp_modes:
            atyp_attempts = []
            for i in range(args.runs):
                attempt = one_probe(
                    args.proxy_host, args.proxy_port, host, args.timeout, atyp
                )
                attempt["attempt"] = i + 1
                attempt = reclassify(attempt)
                attempts.append(attempt)
                atyp_attempts.append(attempt)
                if attempt["outcome"] != "ok":
                    time.sleep(min(4.0, 0.5 * (2 ** i)))
            by_atyp[atyp] = {
                "attempts": len(atyp_attempts),
                "successes": sum(1 for a in atyp_attempts if a["outcome"] == "ok"),
                "transport_successes": sum(1 for a in atyp_attempts if a["transport_ok"]),
                "errors": {
                    k: sum(1 for a in atyp_attempts if a["outcome"] == k)
                    for k in (
                        "tcp_reset",
                        "tls_failure",
                        "upstream_timeout",
                        "proxy_failure",
                        "local_proxy_refused",
                        "target_refused",
                        "dns_failure",
                        "no_route",
                        "target_down",
                        "unknown",
                    )
                },
            }
        ttfb = [a["t_first_app_byte_ms"] for a in attempts if a["t_first_app_byte_ms"] is not None]
        successes = sum(1 for a in attempts if a["outcome"] == "ok")
        transport_successes = sum(1 for a in attempts if a["transport_ok"])
        results.append(
            {
                "host": host,
                "atyp_modes": atyp_modes,
                "attempts": attempts,
                "by_atyp": by_atyp,
                "successes": successes,
                "transport_successes": transport_successes,
                "success_rate": round(successes / len(attempts), 4) if attempts else 0.0,
                "transport_success_rate": round(transport_successes / len(attempts), 4) if attempts else 0.0,
                "t_socks_connect_p50_ms": percentile(
                    [a["t_socks_connect_ms"] for a in attempts if a["t_socks_connect_ms"] is not None], 50
                ),
                "t_dns_p50_ms": percentile(
                    [a["t_dns_ms"] for a in attempts if a["t_dns_ms"] is not None], 50
                ),
                "t_tls_first_byte_p50_ms": percentile(
                    [a["t_tls_first_byte_ms"] for a in attempts if a["t_tls_first_byte_ms"] is not None], 50
                ),
                "t_first_app_byte_p50_ms": percentile(ttfb, 50),
                "ttfb_p50_ms": percentile(ttfb, 50),
                "ttfb_p95_ms": percentile(ttfb, 95),
                "errors": {
                    k: sum(1 for a in attempts if a["outcome"] == k)
                    for k in (
                        "tcp_reset",
                        "tls_failure",
                        "upstream_timeout",
                        "proxy_failure",
                        "local_proxy_refused",
                        "target_refused",
                        "dns_failure",
                        "no_route",
                        "target_down",
                        "unknown",
                    )
                },
            }
        )
        print(
            f"{host}: {successes}/{len(attempts)} ok ({transport_successes} transport), "
            f"atyp={atyp_modes}, "
            f"t_socks={percentile([a['t_socks_connect_ms'] for a in attempts if a['t_socks_connect_ms'] is not None], 50)}ms "
            f"t_tls={percentile([a['t_tls_first_byte_ms'] for a in attempts if a['t_tls_first_byte_ms'] is not None], 50)}ms "
            f"t_app={percentile(ttfb, 50)}ms"
        )

    payload = {
        "schema": 1,
        "label": args.label,
        "proxy": f"{args.proxy_host}:{args.proxy_port}",
        "mode": "probe",
        "runs": args.runs,
        "atyp": args.atyp,
        "control_host": args.control_host,
        "control": control,
        "hosts": hosts,
        "results": results,
        "generated_epoch_ms": int(time.time() * 1000),
        "timing_note": (
            "t_socks_connect_ms starts before SOCKS5 TCP connect; "
            "t_dns_ms is a separate local resolver lookup; "
            "t_tls_first_byte_ms is handshake completion (first TLS server byte); "
            "t_first_app_byte_ms is the first HTTP response byte. "
            "transport_success counts TLS completion + application bytes even for HTTP 5xx."
        ),
    }
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(_clean_json(payload), ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"wrote {out}")
    if args.strict and any(r["successes"] == 0 for r in results):
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
