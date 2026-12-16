# STATE — 2026-12-16

## Current

- **Gate 1 — CLOSED (no endpoint).** `DebugTlsHttpReceiver` supports debug-only SOCKS5/HTTP CONNECT + IP pinning; build successful; upstream not tested because owner has no endpoint. Stage 5 remains blocked.
- **Stage 5 proxy egress — CLOSED (blocked by resource, no owner endpoint).** Existing TG WS proxy is
  Telegram-only MTProto, not a generic host:port tunnel; no Stage 5 code.
  See `REPORT-STAGE5-GATE0.md` and `docs/ADR-proxy-egress.md`.
- **Latest published release — v2.0.4** (2026-12-12). v2.0.0, v2.0.1 and
  v2.0.4 are published; v2.0.2/v2.0.3 were never published; no v2.0.5.
  Facts: `RELEASE-FACTS.md`.
- **x.com direct/no-desync test — carrier-side:** direct TLS without VPN to x.com times out at handshake; no-desync engine `default=[] hosts=[]` also gives 0/2 while control example.com is ok. Same branch as i.ytimg.com; no engine fix claimed.
- **PMTUD/MSS hypothesis — REJECTED** on Mobile LTE: MSS 0/1220/1200/1160 and
  TUN MTU 1500/1400/1360/1280 all leave x.com and i.ytimg.com at 0/2 while
  control example.com is 2/2. Direct TLS to i.ytimg.com without VPN also
  times out at handshake. Details: `REPORT-PMTUD-MSS.md`. The MSS/MTU flags
  were added default-off for the test; no release was made.
- **Stage 3 — CLOSED.** Native+hev TCP/QUIC path accepted; QUIC Level 2
  confirmed by YouTube video frames.
- **Stage 4 native TUN — DEFERRED.** Android VpnService/kernel on this device
  did not deliver IPv4 to the native TUN fd; see `REPORT-STAGE4-final.md`.
- **Successor identity — MIGRATED.** applicationId `com.boltorev.zapretdesyncdpi`,
  app name `ZapretDesyncDPI`; repository renamed to `Boltorev/ZapretDesyncDPI`.
  v2.0.4 GitHub Release published with signed APKs for all ABIs.
- **Legacy ciadpi — REMOVED.** Source, ELF build task, binary, process
  launcher, protect socket, engine switch, Autopilot process probes and
  ciadpi log sections are gone.

## Active path

`App -> VpnService TUN -> hev-socks5-tunnel -> native Rust SOCKS5 -> target`

`engine.native` is no longer a switch; the service always starts the native
path. `engine.native_tun=false` remains the default; native TUN is deferred.

## Safety

- native+hev path is the only production path;
- `engine.native_tun=false` default;
- `[hedging] enabled=false` default;
- no ciadpi fallback remains;
- hev/ciadpi-related old files removed, `libhev-socks5-tunnel.so` retained.

## Verification

- `./gradlew assembleDebug` succeeds;
- APK contains `libhev-socks5-tunnel.so`, `libhevbridge.so`, `libdpi_jni.so`;
  no `libbyedpi.so`;
- live TCP smoke `pbs.twimg.com` / `api.x.com` passes;
- `ciadpi` does not appear as a process or log tag;
- tests: `dpi-core` 83 + `dpi-sim` suite (see `reports/`).


## Current next step

1. Stage 5 is CLOSED (blocked by resource). Resume only if the owner provides
   a generic SOCKS5/HTTP CONNECT endpoint; no endpoint = no live acceptance.
   The Gate 0 evidence and Phase 1 design are frozen for that resumption.
2. Mobile X and i.ytimg.com remain open; PMTUD/MSS is ruled out for this LTE
   path. Next diagnostic would require an external generic egress or a
   non-local network control, not another local MTU guess.
3. A future 2.0.5, if made, must include the known limitations in README and
   release notes (X on LTE, i.ytimg previews, DNS residue).

## Verification (current)

- `cargo test --workspace --offline -j 1`: **dpi-core 83 + dpi-sim 39 =
  122 passed, 0 failed**. No tests were deleted/weakened.
- Stage 3 report's 58 unit + 25 integration and the current 59 unit + 24
  integration are the same 83 total; one test grouping moved between reports,
  not a test removal. See `reports/stage5-gate0-tests.txt`.
- Release verification for v2.0.4 used `./gradlew assembleRelease`,
  `apksigner verify --print-certs` and SHA256SUMS asset checks; not
  `assembleDebug`. Hashes/certificate: `RELEASE-FACTS.md` (repo root).


## Gate 1 update (2026-12-16)

Owner reports no generic endpoint. Debug probe supports `socks5`/`http_connect` and
`ip` pinning but no upstream test was run. No Stage 5 code, no 2.0.5 release.
See `REPORT-GATE1.md`.


## Stage 5 closure (2026-12-16)

Owner has no generic endpoint. Stage 5 is CLOSED — blocked by resource; code = 0.
Limited oob/fake sweep on LTE: x.com 0/2 for oob/fake/oob+fake; i.ytimg.com 2/2
HTTP responses with OOB (probe path 404), fake and oob+fake 0/2; control
example.com ok. Candidate only; no 2.0.5 released. Latest published = v2.0.4.


## x.com A/B (2026-12-16, LTE)

ByeDPI 0.7.4.5 selected OOB3 `-o 3+s` after its 9-candidate autopilot; browser
x.com -> `ERR_TIMED_OUT` (30000 ms). RustRoute 2.0.4 with `.x.com` TLSREC ->
browser x.com `ERR_CONNECTION_CLOSED` (6493 ms). Both fail on the same LTE path;
no regression. 0.9.30 APK was not available locally; 0.7.4.5 used as instructed.
See `REPORT-X-AB.md` and `reports/x-ab/`.


## WiFi A/B (2026-12-16)

ByeDPI 0.7.4.5 x.com browser: FINISH_LOAD nav=2532 ms. RustRoute 2.0.4
production (default MTU 1280) x.com: FINISH_LOAD nav=1374 ms. A diagnostic
`engine.tun_mtu=1500` run failed (ERR_CONNECTION_CLOSED) and resetting 1280
restored FINISH_LOAD. No WiFi regression; LTE both fail (carrier-side).
