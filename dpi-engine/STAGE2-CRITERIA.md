# Stage 2 acceptance criteria (recorded now, implemented later)

## Required before Stage 2 can be declared complete

1. **Position resolver is mandatory.** `auto`/`oracle` resolve the SNI offset
   from the parsed ClientHello. Implemented: `tls::resolve_sni_offset` and
   `primitives::plan_with_resolved_sni`; `pos` is a **delta from the SNI
   host_name**, i.e. **`3+s == sni_offset + 3`** (confirmed by logs:
   125->128, 95->96, 61->62), matching `ciadpi --auto=torst`. Missing offset
   errors. Acceptance is the **deterministic oracle table** plus a live A/B on
   a host with measured positional sensitivity; pbs is **not** a resolver gate
   (its live A/B is 0/18 vs 0/18).
2. **Two distinct outcomes, not one error.** Incomplete TLS -> wait for
   reassembly; non-TLS -> **split cancel** by default (74 observed events,
   buffer unchanged), not primitive substitution. Substitution is opt-in.
   A single generic error is not acceptable.
3. **ciadpi fallback flag + instant rollback.** A flag must switch back to
   ciadpi immediately; no process restart and no manual UI step.
4. **Non-regression gate.** Wi-Fi >=52/90, cellular >=28/90; pbs.twimg.com and
   redirector.googlevideo.com reported separately, not hidden in totals.
5. **Typed app-side auto rotation.** `LocalProxyRefused` and
   `EngineRestarting` must not increment the service-failure counter and must
   not trigger rotation. Implemented in debug app: `ProbeFailure` values,
   `isServiceNeutral`, AutoRotator branch, failure classifier.

## Hot swap / timeline

- One monotonic timeline for: listener monitor, continuous download, restart
  broadcast, and port transition.
- Probe socket `SO_RCVBUF=4096`; body >8 MB; no client-side throttling.
- Established connections must survive a strategy switch.
- New-connection downtime target ~0 ms; baseline is 512.69 ms.
- Both monitor and download counters must be reported from the same run.

## QUIC connection state (hard criterion)

- Terms: **path** = UDP 4-tuple; **key line** = DCID whose Initial key
  authenticates. They are many-to-many: one path can carry 2 key lines
  (64348: `78e7` + `2943/e943`), one DCID can appear on 4 paths (`78e7`).
  A cache key is `(path, dcid)`, never path alone.
- One Initial observed on four paths is **client behavior** (Happy-Eyeballs
  style), not a protocol guarantee; server_ip differs per path.
- Connection-level Initial key cache keyed by the first client Initial DCID.
- Multi-Initial CRYPTO reassembly across the full handshake flight. The
  **local positive Retry flight** is captured (Initial -> Retry -> token
  Initial PN1); PQ ClientHello (>1250 bytes) is still open.
- A **local** aioquic Retry flight is now in `fixtures/quic-retry`: Initial
  (PN0) -> Retry -> post-Retry Initial (token 256, **PN1**). QUIC packet numbers
  are not reset by Retry, so the earlier "PN0 after Retry" wording was wrong;
  the corpus and `quic_retry` test assert PN1 and token>0. Negative cases:
  wrong token, repeated Retry, changed SCID.
- The post-Retry packet authenticates with the **new DCID** key, not the
  original DCID; key cache must rotate on Retry.
- 2/8 SNI from single-packet fixtures is not sufficient; a full flight must
  yield SNI (or a typed failure) for every corpus connection.

## Host-rule priority and 0.9.30 order

- ciadpi selects the **first matching `-H` group in argument order**. Evidence:
  explicit `redirector.googlevideo.com` precedes the generic
  `googlevideo.com` group and its `-s 1+s -d 1+s` is the one executed; the
  generic `-s 1` is not applied.
- `strategy.rs` must reproduce this 1:1, including global groups:
  `-K u` QUIC fake -> `-K t` TCP exclusions -> per-host groups in literal order.
- Do not replace it with an unordered map or "longest suffix" shortcut unless a
  new ciadpi version proves a different priority.
- Runtime observations are **per-pass**; do not pool modes from different
  presets. `abs.twimg.com` has no ruling from the pinned pass.

## Position policy

- `position_policy` is first-class: `fixed`, `auto`, `oracle`,
  `fallback_no_desync`.
- Unknown position must error, never silently disable desync.
- Explicit `fallback_no_desync` is the only no-desync path.

## Strategy A/B

- Deterministic gate: `ciadpi_oracle_deltas_match_plan` (842 rows).
- Live A/B only on a host with measured positional sensitivity; pbs literal
  A/B is 0/18 vs 0/18, OOB3 18/18 in the same window. The active variable is
  the preset rule/group set, not auto.
- Record N, per-run success, spread and verdict.

## Primitive writer

- `plan -> SegmentSink` order is frozen by the fake-socket tests before Android:
  write, TTL sockopt, OOB flag, TTL restore.
- `Segment.delay_ms` is a **Stage-4 placeholder**; no producer sets it and the
  delay order is not covered yet.

## Corpus

- QUIC flights are grouped by connection and preserve order; the Initial packet
  manifest is per-packet because token=0 does not prove separate connections.
- The pcap's token-bearing `61ec` (token 70, PN1) is not the first post-Retry
  Initial. The local aioquic corpus provides the complete Initial -> Retry ->
  token Initial(PN1) flight; PN is not reset by Retry.
