#!/usr/bin/env python3
"""Capture a local QUIC Retry flight through a recording UDP proxy.

Server: aioquic with `retry=True` (address validation).
Client: aioquic, certificate verification disabled.
Proxy: records every datagram in both directions and forwards it.
"""
from __future__ import annotations

import argparse
import asyncio
import datetime as dt
import json
import socket
import ssl
import struct
from pathlib import Path

from aioquic.asyncio import connect, serve
from aioquic.asyncio.protocol import QuicConnectionProtocol
from aioquic.quic.configuration import QuicConfiguration
from aioquic.quic.events import ProtocolNegotiated
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID


def make_cert(path: Path):
    key = ec.generate_private_key(ec.SECP256R1())
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "localhost")])
    now = dt.datetime.now(dt.timezone.utc)
    cert = (
        x509.CertificateBuilder()
        .subject_name(name)
        .issuer_name(name)
        .public_key(key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(now - dt.timedelta(days=1))
        .not_valid_after(now + dt.timedelta(days=1))
        .add_extension(x509.SubjectAlternativeName([x509.DNSName("localhost")]), critical=False)
        .sign(key, hashes.SHA256())
    )
    (path / "cert.pem").write_bytes(cert.public_bytes(serialization.Encoding.PEM))
    (path / "key.pem").write_bytes(
        key.private_bytes(
            serialization.Encoding.PEM,
            serialization.PrivateFormat.TraditionalOpenSSL,
            serialization.NoEncryption(),
        )
    )


def varint(buf: bytes, pos: int):
    first = buf[pos]
    size = 1 << (first >> 6)
    value = first & 0x3F
    for b in buf[pos + 1 : pos + size]:
        value = (value << 8) | b
    return value, pos + size


def parse(buf: bytes):
    if len(buf) < 7 or not (buf[0] & 0x80):
        return {"type": "short", "version": None, "dcid": None, "scid": None, "token_len": None, "pn_offset": None}
    version = struct.unpack_from("!I", buf, 1)[0]
    typ = (buf[0] >> 4) & 3
    p = 5
    dlen = buf[p]
    p += 1
    dcid = buf[p : p + dlen].hex()
    p += dlen
    slen = buf[p]
    p += 1
    scid = buf[p : p + slen].hex()
    p += slen
    if typ == 3:
        return {"type": "retry", "version": version, "dcid": dcid, "scid": scid, "token_len": None, "pn_offset": None}
    try:
        token_len, p = varint(buf, p)
        p += token_len
        payload_len, pn_offset = varint(buf, p)
    except Exception:
        return {"type": f"long_{typ}", "version": version, "dcid": dcid, "scid": scid, "token_len": None, "pn_offset": None}
    return {
        "type": "initial" if typ == 0 else f"long_{typ}",
        "version": version,
        "dcid": dcid,
        "scid": scid,
        "token_len": token_len,
        "payload_len": payload_len,
        "pn_offset": pn_offset,
    }


def pn_len(first: int) -> int:
    return (first & 3) + 1


class ServerProtocol(QuicConnectionProtocol):
    def quic_event_received(self, event):
        if isinstance(event, ProtocolNegotiated):
            print("server negotiated", event.alpn_protocol, flush=True)


async def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out_dir")
    ap.add_argument("--server-port", type=int, default=4433)
    ap.add_argument("--proxy-port", type=int, default=4434)
    args = ap.parse_args()
    out = Path(args.out_dir)
    out.mkdir(parents=True, exist_ok=True)
    make_cert(out)

    records = []
    server_cfg = QuicConfiguration(
        is_client=False,
        alpn_protocols=["hq-29"],
        certificate=str(out / "cert.pem"),
        private_key=str(out / "key.pem"),
    )
    client_cfg = QuicConfiguration(is_client=True, alpn_protocols=["hq-29"])
    client_cfg.verify_mode = ssl.CERT_NONE

    loop = asyncio.get_running_loop()
    proxy = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    proxy.bind(("127.0.0.1", args.proxy_port))
    proxy.setblocking(False)
    server_addr = ("127.0.0.1", args.server_port)
    client_addr = None
    stop = asyncio.Event()

    async def proxy_loop():
        nonlocal client_addr
        while not stop.is_set():
            try:
                data, addr = await asyncio.wait_for(loop.sock_recvfrom(proxy, 65535), 0.1)
            except asyncio.TimeoutError:
                continue
            if addr == server_addr:
                direction, target = "s2c", client_addr
            else:
                client_addr = addr
                direction, target = "c2s", server_addr
            if target is None:
                continue
            records.append(
                {
                    "time": loop.time(),
                    "direction": direction,
                    "from": list(addr),
                    "to": list(target),
                    "data": data,
                }
            )
            await loop.sock_sendto(proxy, data, target)

    server = await serve(
        "127.0.0.1",
        args.server_port,
        configuration=server_cfg,
        retry=True,
        create_protocol=ServerProtocol,
    )
    proxy_task = asyncio.create_task(proxy_loop())
    try:
        try:
            async with connect("127.0.0.1", args.proxy_port, configuration=client_cfg) as client:
                await client.wait_connected()
                print("client connected", flush=True)
                await asyncio.sleep(0.3)
                client.close()
                await asyncio.sleep(0.2)
        except Exception as e:
            # TLS may fail after the Retry exchange; the flight is still valid.
            print(f"client stopped: {type(e).__name__}: {e}", flush=True)
            await asyncio.sleep(0.5)
    finally:
        stop.set()
        await proxy_task
        proxy.close()
        server.close()

    blob = bytearray()
    manifest = []
    for i, r in enumerate(records):
        off = len(blob)
        blob.extend(r["data"])
        info = parse(r["data"])
        manifest.append(
            {
                "frame_index": i,
                "time_monotonic": r["time"],
                "direction": r["direction"],
                "from": r["from"],
                "to": r["to"],
                "offset": off,
                "length": len(r["data"]),
                "first_byte": r["data"][0],
                "pn_len": pn_len(r["data"][0]) if info["type"] == "initial" else None,
                **info,
            }
        )
    (out / "frames.bin").write_bytes(bytes(blob))
    retry = next((m for m in manifest if m["type"] == "retry"), None)
    post = next(
        (m for m in manifest if m["type"] == "initial" and m["direction"] == "c2s" and (m["token_len"] or 0) > 0),
        None,
    )
    result = {
        "schema": 1,
        "server": "aioquic retry=True",
        "frames": manifest,
        "retry": retry,
        "post_retry_initial": post,
        "positive": bool(retry and post),
    }
    (out / "flight.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
    print(f"frames={len(manifest)} retry={bool(retry)} post_retry={bool(post)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(asyncio.run(main()))
