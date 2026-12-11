# ADR-0011: dpi-core boundary

Status: accepted (Stage 1)

## Decision

`crates/dpi-core` is the production-facing crate. It does not depend on
`dpi-sim`; the simulator is a dev-only oracle and a CI gate.

Modules: strategy, primitives, TLS parser/reassembly, SOCKS5, relay/server,
QUIC Initial decrypt, replay, backoff, taxonomy.

The first-flight primitive *writer* and Android `protect()`/JNI are deliberately
Stage 2. Stage 1 proves the pure plan and the parsers.

## Consequences

- The simulator cannot accidentally become a runtime dependency.
- Stage 2 must add the Android writer and hot-swap; the pure core stays testable
  on Windows GNU.
- QUIC decryption is unit-tested against RFC 9001 A.2 and real Chrome v1
  fixtures. One pcap fixture (e442...) is anomalous (AEAD failure) and is
  reported, not hidden.
