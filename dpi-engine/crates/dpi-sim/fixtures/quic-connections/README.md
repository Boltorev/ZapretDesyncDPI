# QUIC per-packet manifest (Stage 1 review item 6)

## AEAD key lines (from `quic_key_probe`, all 8 fixtures)

`decrypt_initial_with_key_dcid` verifies the AEAD tag. Only these key/DCID
combinations pass:

| Key DCID | Packets that authenticate |
|---|---|
| `78e79846bbf37984` | `78e7` only (PN 0, CRYPTO 0) |
| `2943753dc9a7a5fa` | `2943` (PN 1, CRYPTO 1118) + `e943` (PN 3, CRYPTO 0) |
| `1048cb64d3b960ef` | `1048` (PN 1, CRYPTO 1508) + `f048` (PN 3, CRYPTO 0) |
| `a442b8e8fb589bab` | `a442` (PN 1, CRYPTO 19) + `e442` (PN 3, CRYPTO 0) |
| `61eca992426c015e` | `61ec` only (token 70, PN 1, CRYPTO 0) |

So the first two "pairs" are one key line each; `78e` is a separate line and
does not authenticate `2943/e943`. `2943/e943` are a retransmission/continuation
pair, not a Retry pair. No key line has a token>0 PN=0 packet.

## Provenance: exact pcap match, no fixture mutation found

All eight files are byte-identical to UDP payloads in
`_tmp/quic-chrome/quic.pcapng`; frame indices and timestamps are in
`../quic/manifest.json`. No corpus tool mutates DCID bytes (`tools/extract_*`
only copy the UDP payload; grep for `xor|mutat|flip` finds no mutation code).

| File | frame | timestamp |
|---|---:|---:|
| `1048...` | 480 | 1796889342.343308 |
| `f048...` | 1030 | 1796889342.470004 |
| `294375...` | 11 | 1796889341.775008 |
| `e943...` | 45 | 1796889341.876695 |
| `a442...` | 1922 | 1796889343.067222 |
| `e442...` | 1992 | 1796889343.169645 |
| `61ec...` | 242 | 1796889342.126817 |
| `78e7...` | 0 | 1796889341.773075 |

The three pairs share the same source port and the last 7 DCID bytes; only the
first byte differs, and only in its high 3 bits (XOR `0xE0`, `0xC0`, `0x40`).
This pattern is present in the pcap itself, so it is **not** an unreliable
byte-0 extraction. It is also not explained by any fixture-mutation script.
It is therefore marked **provenance-unresolved structured DCID lineage**, not a
natural random DCID and not a proven synthetic bit-flip. It must not be used as
Retry evidence.

The AEAD key-probe **proves the 4-tuple is not one connection**: `78e7` does
not authenticate `2943/e943` (or any other line); `78e7` is its own key line.
See `reports/quic-key-probe.txt`.

Retry token length was parsed from the wire for all eight packets:

| File | token_len | PN offset | packet_number | CRYPTO offset | full 8-byte DCID |
|---|---:|---:|---:|---:|---|
| `1048...` | 0 | 18 | 1 | 1508 | `1048cb64d3b960ef` |
| `f048...` | 0 | 18 | 3 | 0 | `f048cb64d3b960ef` |
| `294375...` | 0 | 18 | 1 | 1118 | `2943753dc9a7a5fa` |
| `e943...` | 0 | 18 | 3 | 0 | `e943753dc9a7a5fa` |
| `a442...` | 0 | 18 | 1 | 19 | `a442b8e8fb589bab` |
| `e442...` | 0 | 18 | 3 | 0 | `e442b8e8fb589bab` |
| `61ec...` | **70** | **89** | 1 | 0 | `61eca992426c015e` |
| `78e7...` | 0 | 18 | 0 | 0 | `78e79846bbf37984` |

All eight are long-header **Initial** packets (`type=0`), QUIC v1, DCID len
8, SCID len 0. PN offset is 18 for token 0 and 89 for token 70 (token-length
varint + 70-byte token + length varint included).

The three same-port pairs share their **last 7 bytes** (hence also the last 4):
`48cb64d3b960ef`, `43753dc9a7a5fa`, `42b8e8fb589bab`; only the first DCID byte
differs. The AEAD key-probe shows each pair is one key line, but **different
pairs are not one connection**: `78e7` does not authenticate `2943/e943` (or
any other line). The old "one connection remains possible" caveat was wrong;
connection identity is now a key-line fact.

**One packet (`61ec...`) is token-bearing** (token 70, PN1). The token-0 pairs
are not Retry; the earlier "post-Retry" label for those pairs is removed.

Five packets decrypt with their own DCID; three need an explicit key DCID.
Three packets are ClientHello continuations (`crypto_offset > 0`); their start
is absent from this **old 8-packet selection**. The 4-tuple corpus contains
PN0 Initials (`78e7`) but still no Retry type-3 packet; see
`../quic-flights-4tuple/README.md`.

`61ec...` has token 70 but PN=1, not 0. A first post-Retry Initial must have
PN=0; this packet is therefore **not the first** post-Retry packet. Its PN is
not misdecoded: the AEAD tag verifies with PN=1 in the nonce. No token>0 packet
with PN=0 exists in this corpus, so a complete Retry flight (first Initial +
Retry + second Initial) remains a Stage-2 corpus requirement.

A complete Retry flight (first Initial + Retry + second Initial) is still a
Stage-2 corpus requirement.


