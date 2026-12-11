#!/usr/bin/env python3
"""Extract real TLS ClientHello records from a pktmon pcapng capture.

pktmon is built into Windows; no Npcap/Wireshark dependency. The capture is
made on the host NIC while curl opens real TLS connections. Only complete
records are kept; split records are skipped (the ADB harness can capture more
with a larger snaplen if needed).
"""
from __future__ import annotations

import struct
import sys
from pathlib import Path


def read_pcapng(path: Path) -> list[bytes]:
    data = path.read_bytes()
    packets: list[bytes] = []
    pos = 0
    endian = "<"
    while pos + 12 <= len(data):
        block_type = struct.unpack_from(endian + "I", data, pos)[0]
        total_len = struct.unpack_from(endian + "I", data, pos + 4)[0]
        if total_len < 12 or pos + total_len > len(data):
            break
        body = data[pos + 8:pos + total_len - 4]
        if block_type == 0x0A0D0D0A and len(body) >= 12:
            magic = body[0:4]
            if magic == b"\x4d\x3c\x2b\x1a":
                endian = "<"
            elif magic == b"\x1a\x2b\x3c\x4d":
                endian = ">"
        elif block_type == 6 and len(body) >= 20:
            # Enhanced Packet Block
            _iface, _ts_hi, _ts_lo, cap_len, _orig_len = struct.unpack_from(endian + "IIIII", body, 0)
            pkt = body[20:20 + cap_len]
            packets.append(pkt)
        elif block_type == 3 and len(body) >= 4:
            # Simple Packet Block
            orig_len = struct.unpack_from(endian + "I", body, 0)[0]
            pkt = body[4:4 + orig_len]
            packets.append(pkt)
        pos += total_len
    return packets


def ipv4_payload(pkt: bytes) -> tuple[int, bytes] | None:
    if len(pkt) < 14 or pkt[12:14] != b"\x08\x00":
        return None
    ip = pkt[14:]
    if len(ip) < 20 or (ip[0] >> 4) != 4:
        return None
    ihl = (ip[0] & 0x0F) * 4
    if ip[9] not in (6, 17) or len(ip) < ihl + 20:
        return None
    total = struct.unpack_from("!H", ip, 2)[0]
    return ip[9], ip[ihl:total]


def ipv6_payload(pkt: bytes) -> tuple[int, bytes] | None:
    if len(pkt) < 14 or pkt[12:14] != b"\x86\xdd":
        return None
    ip = pkt[14:]
    if len(ip) < 40 or (ip[0] >> 4) != 6:
        return None
    nxt = ip[6]
    if nxt not in (6, 17):
        return None
    plen = struct.unpack_from("!H", ip, 4)[0]
    return nxt, ip[40:40 + plen]


def tcp_payload(ip_payload: bytes) -> bytes | None:
    if len(ip_payload) < 20:
        return None
    off = (ip_payload[12] >> 4) * 4
    if off < 20 or len(ip_payload) < off:
        return None
    return ip_payload[off:]


def parse_sni(record: bytes) -> str | None:
    if len(record) < 5 or record[0] != 0x16 or record[1] != 0x03:
        return None
    rec_len = struct.unpack_from("!H", record, 3)[0]
    if len(record) < 5 + rec_len:
        return None
    body = record[5:5 + rec_len]
    if len(body) < 4 or body[0] != 1:
        return None
    hs_len = (body[1] << 16) | (body[2] << 8) | body[3]
    if len(body) < 4 + hs_len:
        return None
    p = 4
    if len(body) < p + 34:
        return None
    p += 2 + 32  # version + random
    sid_len = body[p]
    p += 1 + sid_len
    cs_len = struct.unpack_from("!H", body, p)[0]
    p += 2 + cs_len
    comp_len = body[p]
    p += 1 + comp_len
    if p + 2 > len(body):
        return None
    ext_total = struct.unpack_from("!H", body, p)[0]
    p += 2
    end = min(len(body), p + ext_total)
    while p + 4 <= end:
        kind, ln = struct.unpack_from("!HH", body, p)
        p += 4
        if p + ln > end:
            return None
        ext = body[p:p + ln]
        p += ln
        if kind == 0 and len(ext) >= 5:
            list_len = struct.unpack_from("!H", ext, 0)[0]
            q = 2
            while q + 3 <= min(len(ext), 2 + list_len):
                name_type = ext[q]
                name_len = struct.unpack_from("!H", ext, q + 1)[0]
                q += 3
                if name_type == 0 and q + name_len <= len(ext):
                    name = ext[q:q + name_len].decode("ascii", errors="replace")
                    if " " not in name and name:
                        return name
                q += name_len
    return None


def main() -> int:
    if len(sys.argv) < 3:
        print("usage: extract_clienthello.py <capture.pcapng> <out-dir>", file=sys.stderr)
        return 2
    capture = Path(sys.argv[1])
    out_dir = Path(sys.argv[2])
    out_dir.mkdir(parents=True, exist_ok=True)
    seen: dict[str, bytes] = {}
    packets = read_pcapng(capture)
    for pkt in packets:
        parsed = ipv4_payload(pkt) or ipv6_payload(pkt)
        if not parsed or parsed[0] != 6:
            continue
        payload = tcp_payload(parsed[1])
        if not payload:
            continue
        idx = payload.find(b"\x16\x03\x01")
        if idx < 0:
            continue
        record = payload[idx:]
        if len(record) < 5:
            continue
        rec_len = struct.unpack_from("!H", record, 3)[0]
        if len(record) < 5 + rec_len:
            continue
        record = record[:5 + rec_len]
        sni = parse_sni(record)
        if sni and sni not in seen:
            seen[sni] = record
    for i, (sni, record) in enumerate(sorted(seen.items())):
        safe = "".join(c if c.isalnum() or c in ".-" else "_" for c in sni)
        path = out_dir / f"real_{safe}.bin"
        path.write_bytes(record)
        print(f"{sni}: {len(record)} bytes -> {path.name}")
    print(f"extracted {len(seen)} unique ClientHello records from {len(packets)} packets")
    return 0 if seen else 1


if __name__ == "__main__":
    raise SystemExit(main())
