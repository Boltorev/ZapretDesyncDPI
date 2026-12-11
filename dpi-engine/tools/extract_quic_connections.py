#!/usr/bin/env python3
"""Group real QUIC packets into connections, preserving flight order.

The Stage-0 extractor deduplicated Initials by DCID. This tool keeps every
Initial/Retry/Handshake packet per UDP 4-tuple and records the first client
Initial DCID (the key DCID if a later Initial changes DCID; token=0 alone does
not prove Retry or connection identity).
"""
from __future__ import annotations

import argparse
import json
import struct
from pathlib import Path

from extract_clienthello import ipv4_payload, ipv6_payload, read_pcapng
from extract_quic_initial import parse_initial, udp_payload

V2 = 0x6B334A5A


def parse_long(buf: bytes):
    if len(buf) < 7 or not (buf[0] & 0x80):
        return None
    version = struct.unpack_from("!I", buf, 1)[0]
    if version == 0:
        return None
    typ = (buf[0] >> 4) & 0x03
    p = 5
    if p >= len(buf):
        return None
    dlen = buf[p]
    p += 1
    if p + dlen > len(buf) or dlen > 20:
        return None
    dcid = buf[p : p + dlen]
    p += dlen
    if p >= len(buf):
        return None
    slen = buf[p]
    p += 1
    if p + slen > len(buf) or slen > 20:
        return None
    scid = buf[p : p + slen]
    p += slen
    # Retry has no token-length/length fields after SCID.
    if typ == 3:
        return {
            "type": "retry",
            "version": version,
            "dcid": dcid,
            "scid": scid,
            "packet_len": len(buf),
        }
    try:
        initial = parse_initial(buf)
    except Exception:
        initial = None
    if initial:
        return {
            "type": "initial",
            "version": version,
            "dcid": dcid,
            "scid": scid,
            "packet_len": initial["packet_len"],
            "payload_len": initial["payload_len"],
        }
    return {
        "type": f"long_{typ}",
        "version": version,
        "dcid": dcid,
        "scid": scid,
        "packet_len": len(buf),
    }


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("capture")
    ap.add_argument("out_dir")
    ap.add_argument("--label", default="chrome")
    args = ap.parse_args()

    packets = read_pcapng(Path(args.capture))
    flows: dict[int, list[dict]] = {}
    for pkt in packets:
        parsed = ipv4_payload(pkt) or ipv6_payload(pkt)
        if not parsed or parsed[0] != 17:
            continue
        udp = udp_payload(parsed[1])
        if not udp:
            continue
        src_port, dst_port, payload = udp
        if dst_port != 443 and src_port != 443:
            continue
        client_port = src_port if dst_port == 443 else dst_port
        direction = "c2s" if dst_port == 443 else "s2c"
        info = parse_long(payload)
        if not info:
            continue
        flows.setdefault(client_port, []).append(
            {
                "direction": direction,
                "src_port": src_port,
                "dst_port": dst_port,
                "payload": payload,
                **info,
            }
        )

    out = Path(args.out_dir)
    out.mkdir(parents=True, exist_ok=True)
    manifest = []
    for client_port, flight in sorted(flows.items()):
        first_initial = next(
            (p for p in flight if p["direction"] == "c2s" and p["type"] == "initial"),
            None,
        )
        if not first_initial:
            continue
        conn = out / f"{args.label}_port{client_port}"
        conn.mkdir(exist_ok=True)
        records = []
        initial_no = 0
        retry_seen = False
        retry_scid = None
        for index, p in enumerate(flight):
            kind = p["type"]
            if p["direction"] == "s2c" and kind == "retry":
                retry_seen = True
                retry_scid = p["scid"].hex()
            if p["direction"] == "c2s" and kind == "initial":
                initial_no += 1
                name = f"{initial_no:02d}_initial_{p['dcid'].hex()[:12]}.bin"
                (conn / name).write_bytes(p["payload"])
            else:
                name = None
            records.append(
                {
                    "index": index,
                    "direction": p["direction"],
                    "type": kind,
                    "version": "v2" if p["version"] == V2 else "v1",
                    "dcid": p["dcid"].hex(),
                    "scid": p["scid"].hex(),
                    "packet_len": p["packet_len"],
                    "file": name,
                }
            )
        manifest.append(
            {
                "connection": conn.name,
                "client_port": client_port,
                "first_initial_dcid": first_initial["dcid"].hex(),
                "retry_seen": retry_seen,
                "retry_scid": retry_scid,
                "initial_count": initial_no,
                "packet_count": len(records),
                "packets": records,
            }
        )
        (conn / "flight.json").write_text(
            json.dumps(manifest[-1], indent=2), encoding="utf-8"
        )

    (out / "connections.json").write_text(
        json.dumps(manifest, indent=2), encoding="utf-8"
    )
    retries = sum(1 for c in manifest if c["retry_seen"])
    print(
        f"{len(manifest)} connections, {sum(c['initial_count'] for c in manifest)} "
        f"client Initials, {retries} with Retry"
    )
    for c in manifest:
        print(
            f"  {c['connection']}: first={c['first_initial_dcid']} "
            f"retry={c['retry_seen']} initials={c['initial_count']} "
            f"packets={c['packet_count']}"
        )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
