# ADR: Overlap primitive on non-root Android

## Decision

Do not implement `Primitive::Overlap` in the Stage 3 writer. Record it as an
ADR; the current architecture cannot produce a true overlapping retransmission
without controlling TCP sequence numbers.

## Why

Overlap requires sending `[N-K, M)` after `[0, N)` with duplicate sequence
space. A normal `SOCK_STREAM` `send()` cannot set or rewind sequence numbers.
Options:

1. Raw sockets (`IPPROTO_TCP`) — require root/CAP_NET_RAW; unavailable in the
   app process.
2. TUN-level packet injection — possible through the VPN fd, but hev-socks5-
   tunnel owns the TUN and rewriting its TCP stack is out of scope.
3. `TCP_REPAIR` — Linux-only, requires `CAP_NET_ADMIN`; not available.
4. Duplicate application bytes via normal send — this is not overlap; it
   changes the byte stream and would be rejected by TLS.

## Alternative

- `Primitive::Disorder` (reorder, no overlap) is implementable and already
  covered.
- N-fragmentation with jitter can emulate some desync effects without
  sequence-number control.
- A future root/privileged variant or a custom TUN stack could implement
  overlap; both are outside Stage 3.

## Consequences

No `overlap_produces_correct_byte_sequence` test is added because no
implementation exists; adding a test for a fake concatenation would be
misleading.
