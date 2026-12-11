#!/usr/bin/env python3
"""Extract real QUIC Initial datagrams from a pktmon pcapng capture.

Only structurally valid v1/v2 Initial packets are kept. The encrypted payload
is not decoded; Stage 0 needs the real header/DCID/version distribution, not
the keys. Filenames include the client label, version and DCID prefix.
"""
from __future__ import annotations

import argparse
import json
import struct
import sys
from pathlib import Path

from extract_clienthello import ipv4_payload, ipv6_payload, read_pcapng


def udp_payload(ip_payload: bytes) -> tuple[int, int, bytes] | None:
    if len(ip_payload) < 8:
        return None
    src, dst, length = struct.unpack_from("!HHH", ip_payload, 0)
    if dst != 443 and src != 443:
        return None
    end = min(len(ip_payload), 8 + max(0, length - 8))
    return src, dst, ip_payload[8:end]


def read_varint(buf: bytes, pos: int) -> tuple[int, int]:
    if pos >= len(buf):
        raise ValueError("truncated varint")
    first = buf[pos]
    size = 1 << (first >> 6)
    if pos + size > len(buf):
        raise ValueError("truncated varint")
    value = first & 0x3F
    for b in buf[pos + 1 : pos + size]:
        value = (value << 8) | b
    return value, pos + size


def parse_initial(buf: bytes) -> dict | None:
    if len(buf) < 7:
        return None
    first = buf[0]
    if first & 0x80 == 0 or first & 0x40 == 0:
        return None
    version = struct.unpack_from("!I", buf, 1)[0]
    if version == 0:
        return None
    if version not in (1, 0x6B334A5A):
        return None
    type_bits = (first >> 4) & 0x03
    if version == 1 and type_bits != 0:
        return None
    if version == 0x6B334A5A and type_bits != 1:
        return None
    p = 5
    dcid_len = buf[p]
    p += 1
    if dcid_len > 20 or p + dcid_len > len(buf):
        return None
    dcid = buf[p : p + dcid_len]
    p += dcid_len
    scid_len = buf[p]
    p += 1
    if scid_len > 20 or p + scid_len > len(buf):
        return None
    scid = buf[p : p + scid_len]
    p += scid_len
    token_len, p = read_varint(buf, p)
    if p + token_len > len(buf):
        return None
    p += token_len
    payload_len, p = read_varint(buf, p)
    remaining = len(buf) - p
    if payload_len > remaining:
        return None
    # A client Initial can be coalesced with a Handshake/0-RTT packet in the
    # same UDP datagram. Keep the Initial packet exactly; the trailing
    # coalesced bytes are not part of this fixture.
    packet_len = p + payload_len
    return {
        "version": version,
        "dcid": dcid,
        "scid": scid,
        "dcid_len": dcid_len,
        "scid_len": scid_len,
        "packet_len": packet_len,
        "payload_len": payload_len,
        "datagram": buf[:packet_len],
    }


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("capture")
    ap.add_argument("out_dir")
    ap.add_argument("--label", default="client")
    ap.add_argument("--manifest", default="")
    args = ap.parse_args()

    packets = read_pcapng(Path(args.capture))
    seen: dict[tuple[int, bytes], tuple[bytes, int, int]] = {}
    for pkt in packets:
        parsed = ipv4_payload(pkt) or ipv6_payload(pkt)
        if not parsed or parsed[0] != 17:
            continue
        udp = udp_payload(parsed[1])
        if not udp:
            continue
        src_port, dst_port, payload = udp
        # A client Initial has destination port 443. Server Initials have
        # source port 443 and are explicitly rejected here.
        if dst_port != 443:
            continue
        info = parse_initial(payload)
        if not info:
            continue
        key = (info["version"], info["dcid"])
        seen.setdefault(key, (info["datagram"], src_port, dst_port))

    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    manifest = []
    for (version, dcid), (datagram, src_port, dst_port) in sorted(seen.items()):
        vname = "v2" if version == 0x6B334A5A else "v1"
        dcid_hex = dcid.hex() or "empty"
        path = out_dir / f"real_quic_{args.label}_{vname}_{dcid_hex[:12]}.bin"
        path.write_bytes(datagram)
        info = parse_initial(datagram)
        manifest.append(
            {
                "file": path.name,
                "label": args.label,
                "version": vname,
                "dcid": dcid_hex,
                "dcid_len": info["dcid_len"],
                "scid_len": info["scid_len"],
                "src_port": src_port,
                "dst_port": dst_port,
                "direction": "client_to_server",
                "packet_len": len(datagram),
            }
        )
        print(
            f"{vname} dcid={dcid_hex} dcid_len={info['dcid_len']} "
            f"scid_len={info['scid_len']} packet_len={len(datagram)} -> {path.name}"
        )
    if args.manifest:
        Path(args.manifest).write_text(
            json.dumps(manifest, indent=2, ensure_ascii=False), encoding="utf-8"
        )
    print(f"extracted {len(seen)} unique QUIC Initial datagrams from {len(packets)} packets")
    return 0 if seen else 1


if __name__ == "__main__":
    raise SystemExit(main())
