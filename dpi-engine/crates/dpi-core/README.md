# dpi-core

Stage-1 production-facing core. Independent of `dpi-sim`; the simulator is a
dev-only oracle (`tests/sim_gate.rs`).

Implemented:

- TOML strategies (`strategies/per_host_yt.toml`) with suffix host rules.
- Pure primitive plans: split, disorder, OOB, fake, TLS record split.
- Strict TLS ClientHello parser and TCP record reassembler.
- Tokio SOCKS5 handshake and TCP relay/server.
- RFC 9001 QUIC Initial decryption (v1/v2), CRYPTO reassembly, SNI extraction.
- Replay JSONL (ADR-0009), 13-value taxonomy, tracing, bounded backoff.
- `fuzz/` cargo-fuzz target for TLS/QUIC parsers.

Not wired yet (Stage 2): Android `protect()`, JNI/`.so`, first-flight primitive
writer, hot swap, and the live download timeline.
