# Fixture provenance

## TLS

| File | Origin | Notes |
|---|---|---|
| `tls/real_www.google.com.bin` | Windows `pktmon` capture, 2026-12-10 | Real ClientHello, TLS 1.3, SNI `www.google.com` |
| `tls/real_kws4-1.web.telegram.org.bin` | Windows `pktmon` capture, 2026-12-10 | Real ClientHello, SNI from the Telegram WS proxy path |
| `tls/valid.bin` | `tools/gen_fixtures.py` | Structurally valid modern ClientHello, SNI `api.x.com` |
| `tls/truncated.bin` | `valid.bin[:-7]` | Negative: truncated record |
| `tls/bad_sni.bin` | `tools/gen_fixtures.py` | Negative: `e    E-freshwork`, the field bug |
| `tls/no_sni.bin` | `tools/gen_fixtures.py` | Valid ClientHello without SNI |
| `tls/garbage.bin` | hand-written HTTP CONNECT | Negative: not TLS, must not produce a split position |

The pktmon capture was taken on the PC NIC while `curl.exe` opened real TLS
connections. `tools/extract_clienthello.py` keeps only complete records that fit
in one TCP segment. A fragmented ClientHello is a Stage-1 fixture gap.

## QUIC

Captured with Windows `pktmon` on 2026-12-10 from **Google Chrome for Testing
160.0.8195.19** (`--headless=new --enable-quic
--origin-to-force-quic-on=...`). `tools/extract_quic_initial.py` keeps only
structurally valid Initial datagrams with `dst_port=443` (client->server) and
strips coalesced trailing packets. The full machine-readable provenance is
`quic/PROVENANCE.json`.

| File | Version | DCID | src port | dst port | Direction | Length |
|---|---|---:|---:|---:|---|---:|
| `quic/real_quic_chrome_v1_1048cb64d3b9.bin` | v1 | 8 | ephemeral | 443 | client->server | 1250 |
| `quic/real_quic_chrome_v1_2943753dc9a7.bin` | v1 | 8 | ephemeral | 443 | client->server | 1250 |
| `quic/real_quic_chrome_v1_61eca992426c.bin` | v1 | 8 | ephemeral | 443 | client->server | 1250 |
| `quic/real_quic_chrome_v1_78e79846bbf3.bin` | v1 | 8 | ephemeral | 443 | client->server | 1200 |
| `quic/real_quic_chrome_v1_a442b8e8fb58.bin` | v1 | 8 | ephemeral | 443 | client->server | 1250 |
| `quic/real_quic_chrome_v1_e442b8e8fb58.bin` | v1 | 8 | ephemeral | 443 | client->server | 1250 |
| `quic/real_quic_chrome_v1_e943753dc9a7.bin` | v1 | 8 | ephemeral | 443 | client->server | 1250 |
| `quic/real_quic_chrome_v1_f048cb64d3b9.bin` | v1 | 8 | ephemeral | 443 | client->server | 1250 |
| `quic/derived_quic_chrome_v1_1048_truncated.bin` | v1 | 8 | ephemeral | 443 | negative | 1245 |

The old `assets/quic_initial.bin` is **not** used as a real Initial. It is a
ciadpi fake blob; the previous `real_initial.bin`/`truncated_initial.bin` pair
was removed. All eight real Initials are used in scenario D; the earlier report
used only three because that was a sample, not because the others were invalid.

A real mobile-browser capture is still missing: it requires a phone/emulator
with Chrome and a packet path. Chrome for Testing only negotiated QUIC v1 in
this capture; the v2 parser path is covered by a synthetic unit test, not by a
real v2 fixture.

