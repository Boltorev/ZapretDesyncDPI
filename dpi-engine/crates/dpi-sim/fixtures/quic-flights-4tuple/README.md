# QUIC 4-tuple flights (all UDP/443 frames)

Extracted by `tools/extract_quic_flights.py` from
`_tmp/quic-chrome/quic.pcapng` for client ports **64348, 65471, 57319, 51784**.

## Selection predicate

- Every UDP datagram with source or destination port 443 whose **client port**
  is one of the four ports.
- No DCID deduplication, no retransmission filtering.
- Grouped by **4-tuple** `(client_ip, server_ip, client_port, 443)`.
- Each connection directory has `frames.bin` (concatenated raw UDP payloads, in
  frame order) and `flight.json` with frame index, timestamp, direction,
  long-header type, DCID/SCID, token length, PN offset, payload offset/length.
- `connections.json` is the top-level index.

| Connection | Frames |
|---|---:|
| `port_64348` | 258 |
| `port_65471` | 94 |
| `port_57319` | 98 |
| `port_51784` | 1628 |

The 4-tuple is **not sufficient to identify a QUIC connection**: for example
port 64348 contains a `78e7` key line (PN0/CRYPTO0) and a separate
`2943/e943` key line; 78e does not authenticate 2943. Likewise 65471 has
`78e7` + `1048/f048`, 57319 has `78e7` + `a442/e442`, and 51784 has `78e7` +
`61ec`. The key-line split is in `../quic-connections/README.md`.

## PN0 attribution per port

| Port | frame | timestamp | DCID | PN | CRYPTO | SHA256 |
|---|---:|---:|---|---:|---:|---|
| 51784 | 220 | 1796889342.1264129 | `78e79846bbf37984` | 0 | 0 | `F458...C50A` |
| 57319 | 1900 | 1796889343.066922 | `78e79846bbf37984` | 0 | 0 | `F458...C50A` |
| 64348 | 0 | 1796889341.7730749 | `78e79846bbf37984` | 0 | 0 | `F458...C50A` |
| 65471 | 468 | 1796889342.343081 | `78e79846bbf37984` | 0 | 0 | `F458...C50A` |

All four payloads are **byte-identical** (`F4589C...DAC50A`), same key/PN/SNI
(`www.google.com`), but `server_ip` is not the same for all paths:
`142.251.153.119` (64348, 51784), `142.251.13.101` (65471),
`142.250.178.106` (57319). This is one DCID/Initial sent on **four different
network paths**, not a duplicate capture. DCID and path are many-to-many; a
4-tuple cannot be used as connection identity. `78e7` is one key line on four
paths.

## Why PN=0 disappeared from the old 8

`extract_quic_initial.py` kept only client->server Initial packets and
deduplicated by `(version, DCID)`, keeping the first datagram. That discarded
retransmissions and later DCIDs. For the `2943`, `1048` and `a442` lines the
first captured packet already has PN=1 and CRYPTO offset >0 (continuation);
their PN=0 starts are not in the capture. `78e7` is PN0/CRYPTO0, but it belongs
to a separate key line, not to those packets.

## Retry status

No server Retry (long-header type 3) exists in this pcap; no token>0 packet has
PN=0. `61ec` has token 70 but PN=1, i.e. a later post-Retry packet, not the
first. A complete Retry flight is still not present; this is an open Stage-2
criterion, not a closed one.
