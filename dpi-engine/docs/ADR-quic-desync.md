# ADR: QUIC CRYPTO desync insertion point

## Question

Where can a native DPI-desync primitive modify the first QUIC Initial / CRYPTO
frame on the current Android path?

## Findings

- The native SOCKS5 server (`crates/dpi-core/src/socks5.rs`) accepts only
  `CONNECT` (TCP). `UDP ASSOCIATE` is rejected as an unsupported command.
- `hev-socks5-tunnel` carries UDP by opening its own UDP association and
  forwarding datagrams directly; those datagrams do not enter
  `serve_connection_*` and therefore never reach `LiveTransport`.
- `quic.rs` already parses/decrypts Initials, reassembles CRYPTO, caches
  `(path, dcid)`, and has Retry fixtures. That is offline/lab capability, not
  an in-path hook.
- The TUN fd is owned by hev; the native engine cannot rewrite UDP packets
  without a UDP relay or a TUN-level implementation.

## Decision

There is currently **no valid insertion point** for QUIC CRYPTO desync in the
production path. Implementing it requires one of:

1. a native SOCKS5 `UDP ASSOCIATE` relay in `dpi-core` plus hev pointing UDP
   at it;
2. a TUN-level packet path in the app/engine;
3. a change in hev to expose UDP datagrams.

None is in Stage 3. Therefore no live QUIC desync result is claimed; only
offline aioquic/quic.rs work is possible until a UDP path exists.

## Consequence

QUIC CRYPTO desync remains open, blocked on UDP path design. TCP hedging /
N-frag do not transfer to QUIC without that path.

## Live native-mode check (2026-12-11)

With `engine.native=true`, the YouTube app UI opened, but Cronet requests to
`rr2---sn-...googlevideo.com` failed with `net::ERR_CONNECTION_CLOSED`
(code=5, intcode=-100). This is evidence that the native path does **not
currently demonstrate working QUIC** for that request; UDP still bypasses the
native engine. No QUIC desync is claimed.
