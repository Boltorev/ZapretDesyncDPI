#!/usr/bin/env python3
"""Extract every UDP/443 frame for the four Chrome client ports, by 4-tuple.

Unlike `extract_quic_initial.py`, this does not deduplicate by DCID and does not
drop retransmissions. Each connection gets a compact `frames.bin` plus a
flight manifest with frame index, timestamp, direction, long-header type,
DCID/SCID, token length and PN offset.
"""
from __future__ import annotations

import argparse
import json
import struct
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
from extract_clienthello import ipv4_payload, ipv6_payload  # noqa: E402
from extract_quic_initial import udp_payload  # noqa: E402
from quic_provenance import read_pcapng_timed  # noqa: E402


def varint(buf: bytes, pos: int):
    first = buf[pos]
    size = 1 << (first >> 6)
    value = first & 0x3F
    for b in buf[pos + 1 : pos + size]:
        value = (value << 8) | b
    return value, pos + size


def parse_long(buf: bytes):
    if len(buf) < 7 or not (buf[0] & 0x80):
        return None
    version = struct.unpack_from("!I", buf, 1)[0]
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
    if typ == 3:
        return {
            "type": "retry",
            "version": version,
            "dcid": dcid.hex(),
            "scid": scid.hex(),
            "token_len": None,
            "pn_offset": None,
            "packet_len": len(buf),
        }
    try:
        token_len, p2 = varint(buf, p)
        p2 += token_len
        payload_len, pn_offset = varint(buf, p2)
    except Exception:
        return {
            "type": f"long_{typ}",
            "version": version,
            "dcid": dcid.hex(),
            "scid": scid.hex(),
            "token_len": None,
            "pn_offset": None,
            "packet_len": len(buf),
        }
    return {
        "type": "initial" if typ == 0 else f"long_{typ}",
        "version": version,
        "dcid": dcid.hex(),
        "scid": scid.hex(),
        "token_len": token_len,
        "payload_len": payload_len,
        "pn_offset": pn_offset,
        "packet_len": pn_offset + payload_len if pn_offset + payload_len <= len(buf) else len(buf),
    }


def ips(pkt: bytes) -> tuple[str, str] | None:
    if len(pkt) < 34 or pkt[12:14] != b"\x08\x00":
        return None
    return ".".join(map(str, pkt[26:30])), ".".join(map(str, pkt[30:34]))


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("capture")
    ap.add_argument("out_dir")
    ap.add_argument("--ports", default="64348,65471,57319,51784")
    args = ap.parse_args()
    ports = {int(x) for x in args.ports.split(",")}
    packets = read_pcapng_timed(Path(args.capture))
    groups: dict[tuple, list[dict]] = {}
    for index, (ts, pkt) in enumerate(packets):
        parsed = ipv4_payload(pkt) or ipv6_payload(pkt)
        if not parsed or parsed[0] != 17:
            continue
        udp = udp_payload(parsed[1])
        if not udp:
            continue
        sp, dp, payload = udp
        if sp != 443 and dp != 443:
            continue
        client_port = sp if dp == 443 else dp
        if client_port not in ports:
            continue
        direction = "c2s" if dp == 443 else "s2c"
        addr = ips(pkt)
        if not addr:
            continue
        src_ip, dst_ip = addr
        client_ip, server_ip = (src_ip, dst_ip) if direction == "c2s" else (dst_ip, src_ip)
        long = parse_long(payload)
        groups.setdefault((client_ip, server_ip, client_port), []).append(
            {
                "frame_index": index,
                "timestamp": ts,
                "direction": direction,
                "src_ip": src_ip,
                "dst_ip": dst_ip,
                "src_port": sp,
                "dst_port": dp,
                "payload": payload,
                "long": long,
            }
        )

    out = Path(args.out_dir)
    out.mkdir(parents=True, exist_ok=True)
    connections = []
    for (client_ip, server_ip, client_port), frames in sorted(groups.items()):
        # 4-tuple: client port is stable; server is port 443. Split only if a
        # future pcap has different peer IPs; this capture has one peer per port.
        conn = out / f"port_{client_port}"
        conn.mkdir(exist_ok=True)
        blob = bytearray()
        manifest = []
        first_initial = None
        retry = None
        post_retry_pn0 = None
        for seq, f in enumerate(frames):
            offset = len(blob)
            blob.extend(f["payload"])
            long = f["long"] or {}
            entry = {
                "seq": seq,
                "frame_index": f["frame_index"],
                "timestamp": f["timestamp"],
                "direction": f["direction"],
                "src_ip": f["src_ip"],
                "dst_ip": f["dst_ip"],
                "src_port": f["src_port"],
                "dst_port": f["dst_port"],
                "type": long.get("type", "short_or_other"),
                "version": long.get("version"),
                "dcid": long.get("dcid"),
                "scid": long.get("scid"),
                "token_len": long.get("token_len"),
                "pn_offset": long.get("pn_offset"),
                "payload_len": len(f["payload"]),
                "offset": offset,
            }
            manifest.append(entry)
            if f["direction"] == "c2s" and entry["type"] == "initial":
                if first_initial is None:
                    first_initial = entry
                if retry is not None and post_retry_pn0 is None:
                    post_retry_pn0 = entry
            if f["direction"] == "s2c" and entry["type"] == "retry":
                retry = entry
        (conn / "frames.bin").write_bytes(bytes(blob))
        meta = {
            "connection": conn.name,
            "client_ip": client_ip,
            "server_ip": server_ip,
            "client_port": client_port,
            "frame_count": len(frames),
            "first_initial": first_initial,
            "retry": retry,
            "post_retry_initial_candidate": post_retry_pn0,
            "frames": manifest,
        }
        (conn / "flight.json").write_text(json.dumps(meta, indent=2), encoding="utf-8")
        connections.append(
            {
                "connection": conn.name,
                "client_port": client_port,
                "frame_count": len(frames),
                "first_initial_frame": first_initial["frame_index"] if first_initial else None,
                "first_initial_dcid": first_initial["dcid"] if first_initial else None,
                "retry_frame": retry["frame_index"] if retry else None,
            }
        )
    (out / "connections.json").write_text(
        json.dumps({"selection": "all UDP/443 frames for client ports " + ",".join(map(str, sorted(ports))), "connections": connections}, indent=2),
        encoding="utf-8",
    )
    print(json.dumps(connections, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
