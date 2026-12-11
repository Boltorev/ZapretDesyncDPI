#!/usr/bin/env python3
"""Verify Retry token length and packet offsets for the QUIC packet manifest."""
from __future__ import annotations

import json
import struct
import sys
from pathlib import Path


def varint(buf: bytes, pos: int) -> tuple[int, int]:
    first = buf[pos]
    size = 1 << (first >> 6)
    value = first & 0x3F
    for b in buf[pos + 1 : pos + size]:
        value = (value << 8) | b
    return value, pos + size


def main() -> int:
    root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("crates/dpi-sim/fixtures")
    manifest = json.loads((root / "quic/manifest.json").read_text())
    failures = 0
    for p in manifest["packets"]:
        data = (root / "quic" / p["file"]).read_bytes()
        pos = 5
        dlen = data[pos]
        pos += 1 + dlen
        slen = data[pos]
        pos += 1 + slen
        token_len, pos = varint(data, pos)
        pos += token_len
        payload_len, pos = varint(data, pos)
        first = data[0]
        pn_len = (first & 3) + 1
        expected = p.get("token_len", 0)
        print(
            f"{p['file']}: token_len={token_len} (expected {expected}) "
            f"payload_len={payload_len} pn_len={pn_len} pn_offset={pos}"
        )
        if token_len != expected:
            failures += 1
    return 1 if failures else 0


if __name__ == "__main__":
    raise SystemExit(main())

