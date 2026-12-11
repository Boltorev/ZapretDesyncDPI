#!/usr/bin/env python3
"""Generate deterministic TLS fixture variants for the Stage-0 corpus.

The bytes are structurally valid TLS 1.3 ClientHello records. `bad_sni.bin`
deliberately contains the broken hostname seen in the old logs. The real
captured QUIC Initial is copied separately from the app assets.
"""
from __future__ import annotations

import struct
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "crates" / "dpi-sim" / "fixtures" / "tls"
OUT.mkdir(parents=True, exist_ok=True)


def u16(v: int) -> bytes:
    return struct.pack("!H", v)


def u24(v: int) -> bytes:
    return bytes(((v >> 16) & 0xFF, (v >> 8) & 0xFF, v & 0xFF))


def ext(kind: int, data: bytes) -> bytes:
    return u16(kind) + u16(len(data)) + data


def sni_ext(sni: str) -> bytes:
    name = sni.encode("utf-8")
    body = u16(len(name) + 3) + b"\x00" + u16(len(name)) + name
    return ext(0x0000, body)


def alpn_ext(protocols: list[bytes]) -> bytes:
    body = b"".join(bytes((len(p),)) + p for p in protocols)
    return ext(0x0010, u16(len(body)) + body)


def key_share_ext() -> bytes:
    share = u16(0x001D) + u16(32) + bytes((i * 7 + 3) & 0xFF for i in range(32))
    return ext(0x0033, u16(len(share)) + share)


def build(sni: str | None) -> bytes:
    body = bytearray()
    body += u16(0x0303)
    body += bytes((i * 13 + 1) & 0xFF for i in range(32))
    body += bytes((32,))
    body += bytes((i * 3 + 9) & 0xFF for i in range(32))

    suites = [
        0x1301, 0x1302, 0x1303, 0xC02B, 0xC02F, 0xC02C, 0xC030, 0xCCA9,
        0xCCA8, 0xC013, 0xC014, 0x009C, 0x009D, 0x002F, 0x0035, 0x000A, 0x0005,
    ]
    body += u16(len(suites) * 2)
    for s in suites:
        body += u16(s)
    body += bytes((1, 0))

    exts = bytearray()
    if sni is not None:
        exts += sni_ext(sni)
    exts += ext(0x0017, b"")
    exts += ext(0xFF01, b"\x00")
    exts += ext(0x000A, bytes((0, 6, 0x00, 0x1D, 0x00, 0x17, 0x00, 0x18)))
    exts += ext(0x000B, bytes((1, 0)))
    exts += ext(0x0023, b"")
    exts += alpn_ext([b"h2", b"http/1.1"])
    exts += ext(0x0005, bytes((1, 0, 0, 0, 0)))
    exts += ext(
        0x000D,
        bytes((0, 16, 0x04, 0x03, 0x08, 0x04, 0x04, 0x01, 0x05, 0x03,
               0x08, 0x05, 0x05, 0x01, 0x08, 0x06, 0x06, 0x01)),
    )
    exts += ext(0x0012, b"")
    exts += key_share_ext()
    exts += ext(0x002D, bytes((1, 1)))
    exts += ext(0x002B, bytes((4, 0x03, 0x04, 0x03, 0x03)))
    exts += ext(0x001B, bytes((2, 0x00, 0x02)))

    body += u16(len(exts)) + exts

    hs = b"\x01" + u24(len(body)) + body
    return b"\x16\x03\x01" + u16(len(hs)) + hs


def main() -> None:
    valid = build("api.x.com")
    (OUT / "valid.bin").write_bytes(valid)
    (OUT / "truncated.bin").write_bytes(valid[:-7])
    (OUT / "bad_sni.bin").write_bytes(build("e    E-freshwork"))
    (OUT / "no_sni.bin").write_bytes(build(None))
    (OUT / "garbage.bin").write_bytes(
        b"CONNECT e    E-freshwork:443 HTTP/1.1\r\nHost: e    E-freshwork\r\n\r\n"
    )
    print(f"wrote 5 fixtures to {OUT}")


if __name__ == "__main__":
    main()
