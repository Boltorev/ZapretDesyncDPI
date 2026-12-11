# ОТЧЁТ — ЭТАП 1: dpi-core (review fix pass)

commit: `a085793` | Stage 0 close + Stage 1 review fixes + Stage 2 pbs/oracle/parity  
Вердикт: **ЗАКРЫТ** (с caveat: удалённый GitHub/Linux CI не исполнялся; ASan
fuzz выполнен локально на Windows MSVC, вариант B).

Fuzz: 498523 runs за 61 c, 8172 exec/s, cov 876, features 1725, corpus 196,
0 crashes, 0 artifacts. Полный лог: `reports/fuzz-run.txt`; сводка:
`reports/fuzz-summary.json`.

## 1. Stage 0: закрытие и добор

Stage 0 **закрыт с caveats** (мобильный QUIC -> Stage 4, v2 synthetic,
download-stall -> Stage 2).

| # | Пункт | Факт |
|---|---|---|
| 1 | Полный локальный CI | fmt, clippy, test, matrix, py_compile, harness dry-run — все exit 0 (`reports/ci-run.txt`). GitHub runner не подключён. |
| 2 | 154 = 55 + 61 + 38 | `tls_ok_no_http=55`, `http_200=61`, `http_4xx=38`; assert в парсере |
| 3 | Control-host / TargetRefused | control в каждом SOCKS-прогоне; TargetRefused реклассифицируется; taxonomy test |
| 4 | Baseline label + runtime rules | `PER_HOST_YT`, Xiaomi 22071212AG, Wi-Fi/cellular; runtime-правила в `BASELINE.md` |
| 4b | pbs A/B | literal: 0/18 vs 0/18; OOB3 18/18 in same window; auto not the cause |
| 4c | oracle table | 842 rows from logs; `ciadpi_oracle_deltas_match_plan` |
| 4d | Retry security | integrity/guard/changed SCID/repeated/wrong token tests |

## 2. pbs: three presets in one window

Nine alternating cycles, same Wi-Fi window, 3 runs/ATYP (6 attempts/cycle):

| Preset | auto | attempts | success |
|---|---|---:|---:|
| `PER_HOST_YT` | none | 18 | 0 |
| `PER_HOST_YT_AUTO_TORST` | torst | 18 | 0 |
| `OOB3` | torst | 18 | 18 |

Control `api.x.com` ok in all cycles. The network window is not the cause:
OOB3 passes in the same window. But **auto is not the variable** (none and
torst are both 0/18); OOB3 differs in its pbs rule (`-o 3+s` vs PER_HOST's
default split/disorder) and has no `-K`/`-H` groups. Exact option is still
being bisected. The app falls back to PER_HOST_YT when a manual preset fails
its own probe, so this A/B is not a clean resolver gate either. Resolver pbs
acceptance is **removed**; the deterministic oracle table is the gate.
Details: `baseline/ab-pbs-window/SUMMARY.md`.

## 3. sim <-> core contract

- Scenarios call `dpi-sim::sim` + `model`; not `dpi_core`.
- `model::Backoff` is now `pub use dpi_core::backoff::Backoff`; scenario F
  exercises the production implementation.
- B `B_rotation` is `oracle_only = true` and `[ORACLE-ONLY]`.
- Matrix is a CI gate by command, not a `dpi-core` dev test (avoids the
  dev-dependency cycle): `reports/verdict.json` 14/14.

Full text: `SIM-CORE-CONTRACT.md`.

## 4. Tests

```
dpi-core: 37 unit + 10 integration (connection, flight, 4-tuple, retry x5,
          oracle, fuzz smoke) = 47
dpi-sim:  35 unit + 1 parser_no_panic + 3 scenarios = 39
TOTAL:    86 passed, 0 failed
```

Primitive edge coverage: split/disorder/oob/fake/tlsrec, `pos=0`, `pos=len`,
`pos>len`, empty buffer, TTL 0/1/254/255, fake repeats=0, non-TLS tlsrec,
unresolved position vs explicit fallback.

```
cargo fmt --check                                      exit 0
cargo clippy --workspace --all-targets -- -D warnings  exit 0
VERDICT: 14/14 scenarios passed, 0 failed
```

## 5. Primitive writer contract

`writer.rs` adds `SegmentSink` (`write_segment`, `set_ttl`, `delay`).
Fake-socket tests freeze order before Android:

- fake: `TTL -> write fake -> TTL restore -> write real`
- oob: first normal, second `oob=true`
- split: writes in plan order

`STAGE2-CRITERIA.md` records the same order.

## 6. Position policy

`PositionPolicy` is first-class: `fixed`, `auto`, `oracle`,
`fallback_no_desync`. Raw `plan_with_policy` errors on unresolved
`auto`/`oracle`; the live path uses the resolved variant:

```
server::serve_connection
  -> strategy.for_host(SNI from ClientHello)
  -> tls::resolve_sni_offset
  -> plan_with_resolved_sni
  -> pipeline::write_first_flight
  -> writer::write_segments
```

TOML default is `position_policy = "auto"`; pbs `oob pos=3`.
`3+s == sni_offset + 3` (logs 125->128, 95->96, 61->62). CONNECT IP uses the
SNI rule; CONNECT domain != SNI uses SNI. Non-TLS is split-cancel: bytes pass
unchanged. The pbs gate is removed; oracle table is the deterministic gate.

## 7. QUIC corpus by connection — item 6 result

- `fixtures/quic-flights/connections.json`: 6 pcap-derived connections, packet
  order preserved (Initials, 0-RTT, Handshake, server Initials), 205 files.
- `fixtures/quic-connections/connections.json`: **per-packet manifest**, not
  pairs. Retry token length parsed from wire: **`61ec...` = 70** (one real
  post-Retry packet), all others 0. The three token-0 same-port pairs are not
  Retry; their old label was removed. Token 0 does not prove separate
  connections: `decrypt_initial` verifies the AEAD tag, and cross-DCID success
  proves a shared Initial-key line, so one connection with DCID change remains
  possible.
- Provenance: all 8 fixtures are byte-identical to pcap frames; frame indices
  and timestamps are in `crates/dpi-sim/fixtures/quic/manifest.json`. No
  fixture-mutation script exists.
  The three pairs share last 7 DCID bytes and differ only in byte0 high 3 bits
  (XOR E0/C0/40); this is present in the pcap. Marked
  **provenance-unresolved structured DCID lineage**, not a natural random DCID
  and not a proven synthetic flip. It is not used as Retry evidence.
- AEAD key probe (`reports/quic-key-probe.txt`): `78e7` key authenticates only
  `78e7`; `2943` -> `2943`+`e943`; `1048` -> `1048`+`f048`; `a442` ->
  `a442`+`e442`; `61ec` -> `61ec`. Therefore 64348 contains two key lines
  (`78e7` and `2943/e943`); the 4-tuple is not one connection. `2943/e943` are
  retransmission/continuation, not Retry.
- 4-tuple corpus (`fixtures/quic-flights-4tuple`): all 2078 UDP/443 frames for
  the four ports, no dedup, order preserved. PN0 frame indices are **different**
  per port: 64348=0, 51784=220, 65471=468, 57319=1900. Scapy cross-check
  (`quic-4tuple-crosscheck.txt`) maps them to frame.number 1/221/469/1901 with
  matching `udp.srcport` and `quic.dcid`; this is not an extractor duplication
  bug. The first Initial on every port is `78e79846bbf37984`, PN0/off0, and
  all four payloads are byte-identical (`F458...C50A`), so this is duplicate
  capture / one Initial raced on four sockets, not four connections. Port 51784
  also has `61ec` token70 PN1/off0, but **no server Retry type3** in the pcap.
- **Connection identity fact:** AEAD probe proves `78e7` does not authenticate
  `2943/e943`; the 4-tuple is not one connection. This is a key-line fact, not
  a hypothesis. See `reports/quic-key-probe.txt` and `reports/pn0-ports.txt`.
- **Local Retry corpus:** `fixtures/quic-retry` is captured with aioquic
  `retry=True`: Initial(PN0) -> Retry -> post-Retry Initial(token256, **PN1**)
  -> server Initial. It is local, not Google, and closes the positive-flight
  corpus gap. PN is **not reset** after Retry; the post-Retry packet
  authenticates with the new DCID (`66ea...`), not the original (`cafaa...`).
  Negative fixtures: wrong token, repeated Retry, changed SCID. `quic_retry`
  test asserts PN1/token and wrong-token AEAD failure.
- PN offset is **18** for token 0 and **89** for token 70 (the earlier
  diagnostic printed 16/17 because it stopped after the token-length varint and
  omitted token bytes + the Length varint). Core parser returns the same 18/89;
  AEAD success confirms the PN used in the nonce.
- Actual PN / CRYPTO offset: `1048: pn=1/off=1508`, `f048: pn=3/off=0`,
  `2943: pn=1/off=1118`, `e943: pn=3/off=0`, `a442: pn=1/off=19`,
  `e442: pn=3/off=0`, `61ec: pn=1/off=0`, `78e7: pn=0/off=0`.
- Three packets are ClientHello continuations (`off>0`); their start is absent
  only from the old 8-packet selection. The 4-tuple corpus has PN0 Initials;
  five decrypt with their own DCID, three need an explicit key DCID.
- `connection_corpus.rs` validates token 70/0, PN/offset, 5 direct + 3
  explicit-key decrypts, 3 continuations, exactly one token-bearing packet.
- Only one token-bearing packet exists, not three; `61ec` has PN=1, not 0, so
  it is not the first post-Retry Initial. PN=1 is verified by AEAD tag
  (PN feeds the nonce); no token>0 packet with PN=0 exists. A complete Retry
  flight (first Initial + Retry + second Initial) remains a Stage-2 hard
  criterion.
- All eight are QUIC v1 long-header **Initial** (`type=0`), DCID len 8, SCID
  len 0. The three same-port pairs share their **last 7 bytes** (hence last 4):
  `48cb64d3b960ef`, `43753dc9a7a5fa`, `42b8e8fb589bab`; only the first DCID
  byte differs. The key-probe proves the 4-tuple is **not one connection**:
  `78e7` does not authenticate `2943/e943`.

## 8. App diagnostics fix

`LogExporter` and `ZapretVpnService` now log actual runtime args:

```
Кандидат PER_HOST_YT runtime: -i 127.0.0.1 -p 1080 -x 1 --protect-path ... \
  -K u -a 11 -l .../quic_initial.bin ... -o 3+s
```

Build `BUILD SUCCESSFUL in 41s`; installed and the log line verified. App
branch `live-probe` commit `1abea15`; release tag `3cd7945` unchanged.

### Typed service-neutral errors

`ProbeFailure` получил `LOCAL_PROXY_REFUSED` и `ENGINE_RESTARTING`.
`ProbeResult.isServiceNeutral`; `AutoRotator` логирует их и **не** увеличивает
счётчик сервиса; `ByeDpiProcess.classifyProbeFailure` распознаёт
`connection refused` / `restarting`. App build успешен.

## 9. Fuzz — выполнен с ASan

Вариант B сработал:

- VS 2022 Build Tools 14.44 + Windows SDK 10.0.26100 установлены;
- `nightly-x86_64-pc-windows-msvc`, target MSVC, ASan runtime найден в
  `clang_rt.asan_dynamic-x86_64.dll`;
- `cargo fuzz run --target x86_64-pc-windows-msvc tls_and_quic corpus/tls_and_quic -- -max_total_time=60`.

```
Done 498523 runs in 61 second(s)
stat::number_of_executed_units: 498523
stat::average_exec_per_sec:     8172
stat::new_units_added:          687
stat::peak_rss_mb:              512
cov: 876 ft: 1725 corp: 196/62Kb
crashes: 0, artifacts: 0
```

ASan был активен: без `clang_rt.asan_dynamic-x86_64.dll` target падал с
`STATUS_DLL_NOT_FOUND`; с DLL прошёл 61 c без findings. Логи:
`reports/fuzz-run.txt`, `reports/fuzz-summary.json`.

Дополнительный длинный gate (300 c) на минимизированном корпусе:

```
Done 2213512 runs in 301 second(s)
stat::average_exec_per_sec: 7353
cov: 888 ft: 1815 corp: 180/56Kb
crashes: 0, artifacts: 0
```

`cargo fuzz cmin` уменьшил 233 → 155 файлов (cov 887); после long-run —
258 → 168 файлов (cov 902, ft 1822). Отдельный workflow:
`.github/workflows/fuzz-long.yml` (300 s).

Caveat: это не WSL/Linux и не GitHub runner; удалённый CI по-прежнему ни разу
не исполнялся. Локальный полный pipeline — `reports/ci-run.txt`.

## 10. Stage 2 criteria recorded

`STAGE2-CRITERIA.md`:

- one monotonic timeline; `SO_RCVBUF=4096`; body >8 MB; no throttle;
- established connections survive; new-connection downtime ~0 vs 512.69 ms;
- **position resolver обязателен**: SNI offset; acceptance pbs >=18/18 в
  чередующемся A/B, где fixed 0/18;
- **два разных исхода**: неполный TLS -> wait reassembly; не-TLS -> policy
  выбирает не-позиционный примитив или явный fallback; не один error;
- **ciadpi fallback flag + мгновенный откат**;
- **non-regression gate**: Wi-Fi >=52/90, cellular >=28/90, pbs/redirector
  отдельно;
- **app-side typed rotation**: LocalProxyRefused/EngineRestarting не
  увеличивают счётчик сервиса;
- connection-level Initial key cache + multi-Initial CRYPTO reassembly,
  включая полный Retry flight (один token>0 уже есть);
- writer order; `Segment.delay_ms` — Stage-4 placeholder, не покрыт.

## 11. Benchmarks

Relay microbenchmark is queued as a Stage-5 reference; no benchmark was run in
this pass. A plain `relay` round-trip test exists.

## 12. Self-review / risks

- ASan fuzz закрыт: short 498523 runs + long 2213512 runs, 0 crashes/artifacts.
  Remote CI not executed; this is stated, not hidden.
- The three token-0 pairs are not Retry; one packet (`61ec...`) has token 70.
  The old "3 post-Retry" claim was wrong and is corrected.
- Full flight ClientHello reassembly is not implemented; hard Stage-2 criterion.
- The app fix is debug-branch only; release manifest unchanged.

## Appendix

- `crates/dpi-core/` — core, tests, fuzz target, minimized corpus (168 units).
- `tls::resolve_sni_offset` and `HotSwapRouter` — Stage 2 start, tests green.
- `crates/dpi-sim/fixtures/quic-flights/` — 6 connections, 205 files.
- `crates/dpi-sim/fixtures/quic-connections/` — docs; canonical manifest is
  `crates/dpi-sim/fixtures/quic/manifest.json` (8 packets + 1 derived).
- `crates/dpi-sim/fixtures/quic-flights-4tuple/` — all 2078 UDP/443 frames for
  ports 64348/65471/57319/51784, no dedup, frame order preserved.
- `crates/dpi-sim/fixtures/quic-retry/` — local aioquic Retry flight
  (Initial -> Retry -> token Initial PN1) + 3 synthetic negatives.
- `reports/quic-key-probe.txt`, `reports/pn0-ports.txt` — key-line and
  PN0-per-port experiments.
- `SIM-CORE-CONTRACT.md`, `STAGE2-CRITERIA.md`, `baseline/ab-pbs/`.
- `reports/ci-run.txt`, `reports/stage1-test.txt`, `reports/fuzz-*.txt`.
