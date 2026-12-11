#!/usr/bin/env python3
"""Cross-check flight.json frame indices with an independent scapy parse."""
from __future__ import annotations

import json
import sys
from pathlib import Path

from scapy.all import IP, IPv6, UDP, PcapReader


def dcid_of(payload: bytes):
    if len(payload) < 16 or not (payload[0] & 0x80):
        return None
    p = 5
    dlen = payload[p]
    p += 1
    return p, dlen, payload[p : p + dlen].hex()


def main() -> int:
    capture, flights = Path(sys.argv[1]), Path(sys.argv[2])
    index = json.loads((flights / "connections.json").read_text())

    packets = {}
    with PcapReader(str(capture)) as reader:
        for number, pkt in enumerate(reader, start=1):
            if IP in pkt:
                ip, udp = pkt[IP], pkt[UDP]
            elif IPv6 in pkt:
                ip, udp = pkt[IPv6], pkt[UDP]
            else:
                continue
            if udp.sport != 443 and udp.dport != 443:
                continue
            payload = bytes(udp.payload)
            info = dcid_of(payload)
            if not info:
                continue
            off, dlen, dcid = info
            packets[number] = {
                "number": number,
                "sport": int(udp.sport),
                "dport": int(udp.dport),
                "dcid": dcid,
                "dcid_len": dlen,
            }

    ok = True
    for conn in index["connections"]:
        port = conn["client_port"]
        flight = json.loads((flights / conn["connection"] / "flight.json").read_text())
        first = next(
            f
            for f in flight["frames"]
            if f["direction"] == "c2s" and f["type"] == "initial"
        )
        # flight.json is 0-based; scapy frame.number is 1-based.
        expected = first["frame_index"] + 1
        got = packets.get(expected)
        if not got:
            print(f"{port}: scapy frame {expected} not a QUIC long packet")
            ok = False
            continue
        same = got["sport"] == port and got["dcid"] == first["dcid"]
        print(
            f"{port}: flight idx={first['frame_index']} -> scapy frame {expected}, "
            f"sport={got['sport']}, dcid={got['dcid']} {'OK' if same else 'MISMATCH'}"
        )
        ok &= same
    return 0 if ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
