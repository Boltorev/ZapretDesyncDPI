#!/usr/bin/env python3
"""Provenance for QUIC fixture bytes: pcap frame index, timestamp, raw header.

No mutation is performed here. The tool matches the exact fixture datagram
against UDP payloads, then recalculates DCID from the declared offsets.
"""
from __future__ import annotations

import json
import struct
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
from extract_clienthello import ipv4_payload, ipv6_payload  # noqa: E402
from extract_quic_initial import udp_payload  # noqa: E402


def read_pcapng_timed(path: Path):
    data = path.read_bytes()
    pos = 0
    endian = "<"
    tsresol = 1e-6
    out = []
    while pos + 12 <= len(data):
        btype = struct.unpack_from(endian + "I", data, pos)[0]
        blen = struct.unpack_from(endian + "I", data, pos + 4)[0]
        if blen < 12 or pos + blen > len(data):
            break
        body = data[pos + 8 : pos + blen - 4]
        if btype == 0x0A0D0D0A and len(body) >= 12:
            magic = body[0:4]
            endian = "<" if magic == b"\x4d\x3c\x2b\x1a" else ">"
        elif btype == 1 and len(body) >= 8:
            # Interface Description Block: if_tsresol option (code 9)
            off = 8
            while off + 4 <= len(body):
                code, olen = struct.unpack_from(endian + "HH", body, off)
                val = body[off + 4 : off + 4 + olen]
                if code == 9 and val:
                    tsresol = 2.0 ** (-(val[0] & 0x7F)) if val[0] & 0x80 else 10.0 ** (-val[0])
                off += 4 + olen + ((4 - olen % 4) % 4)
        elif btype == 6 and len(body) >= 20:
            _iface, hi, lo, cap_len, _orig = struct.unpack_from(endian + "IIIII", body, 0)
            pkt = body[20 : 20 + cap_len]
            ts = ((hi << 32) | lo) * tsresol
            out.append((ts, pkt))
        pos += blen
    return out


def recalc(payload: bytes):
    if len(payload) < 8:
        return None
    p = 5
    dlen = payload[p]
    p += 1
    dcid = payload[p : p + dlen]
    return {"dcid_off": 6, "dcid_len": dlen, "dcid": dcid.hex()}


def main() -> int:
    capture = Path(sys.argv[1])
    fixtures = Path(sys.argv[2])
    files = sorted(fixtures.glob("real_quic_chrome_v1_*.bin"))
    packets = read_pcapng_timed(capture)
    manifest = []
    for f in files:
        blob = f.read_bytes()
        match = None
        for idx, (ts, pkt) in enumerate(packets):
            parsed = ipv4_payload(pkt) or ipv6_payload(pkt)
            if not parsed or parsed[0] != 17:
                continue
            udp = udp_payload(parsed[1])
            if not udp:
                continue
            if udp[2] == blob:
                match = (idx, ts, udp[0], udp[1])
                break
        info = recalc(blob)
        manifest.append(
            {
                "file": f.name,
                "first24_hex": blob[:24].hex(),
                "dcid_off": info["dcid_off"],
                "dcid_len": info["dcid_len"],
                "dcid_recalc": info["dcid"],
                "frame_index": match[0] if match else None,
                "timestamp": match[1] if match else None,
                "src_port": match[2] if match else None,
                "dst_port": match[3] if match else None,
                "exact_pcap_match": bool(match),
            }
        )
    print(json.dumps(manifest, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
