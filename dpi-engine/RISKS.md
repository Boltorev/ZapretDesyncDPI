# RISKS

## R-001: simulator is not the network

The simulator is a model. It can reproduce the *classes* of failure A–J, but it
cannot prove that a strategy works on a specific carrier. Any Stage-1 claim must
be confirmed through the ADB harness on a real device.

## R-002: retrospective baseline is biased

The seven reports span three devices, Wi-Fi/cellular, six app versions and
several days. Two 0.9.1 reports are the same session 77 s apart. Per-host rates
are symptom evidence, not a controlled baseline. TTFB and p50/p95 latency are
absent.

## R-003: TLS corpus is small

Only two real ClientHello records were captured
(`www.google.com`, `kws4-1.web.telegram.org`). There is no fragmented
ClientHello, no TLS 1.2-only client, no ECH, no GREASE from a mobile browser.
Stage 1 needs a larger corpus and fuzzing.

## R-004: QUIC parser is structural only

`quic.rs` validates the long header and payload length, not the encrypted
Initial. A packet with a valid header and arbitrary payload is accepted. That is
adequate for fixture validation, not for Stage 4 QUIC work. The previous
`assets/quic_initial.bin` is a ciadpi fake blob, not a real Initial, and must not
be used as ground truth.

**Update 2026-12-16:** Keep `assets/quic_initial.bin` — it is intentionally a
ciadpi-compatible fake Initial used to send 11 decoys before the real Initial
(`-a 11` parity), confirmed by live YouTube Level 2. It must NOT be used as
QUIC parser ground truth and must NOT be "fixed" by deleting it.


## R-004a: QUIC corpus is incomplete until captured

Desktop Chrome and mobile Chrome use different QUIC stacks/profiles. A corpus
with only a desktop capture is not enough to claim mobile coverage. The mobile
capture requires a phone or an emulator with Chrome and a packet path; it is
blocked while no device is attached.

## R-005: ADB harness is untested on the device

`appops set ... ACTIVATE_VPN allow` may not bypass the system VPN consent dialog
on HyperOS. `am startservice` for `ACTION_RESTART` may be restricted. The
autodetect regex expects `socks5: 127.0.0.1:<port>` or `SOCKS5 ожидается на
127.0.0.1:<port>`; a future log format change silently falls back to 1080. The
harness fails closed (`status=blocked_no_device` / non-zero), but a green device
run has not been observed yet.

**Update 2026-12-16:** Green device runs are now observed (ADB install/start,
SOCKS probes, screenshots, logcat). The harness remains a local Windows gate;
CI on Linux does not cover it.


## R-005a: CI does not cover the Windows linker path

GitHub Actions runs on Ubuntu and cannot exercise
`x86_64-pc-windows-gnu`/MinGW or the PowerShell harness. The CI gate covers
Rust tests, clippy, fmt and the simulator matrix only. Windows build and ADB
harness remain local gates.

## R-006: `adb forward` port conflict

The harness forwards TCP 1080 from PC to device. If another local process uses
1080, the forward fails. `DeviceSocksPort` is a parameter; the app may choose a
dynamic port when 1080 is busy, in which case the harness must be given that
port.

## R-007: build environment is local

The Rust build uses `stable-x86_64-pc-windows-gnu` and MinGW-w64 from
`_tmp\mingw`. It is not a pinned CI image. A clean machine needs the same
toolchain or an MSVC build environment. This is a Stage-0 convenience, not a
shipping decision.

## R-008: no fuzzing yet

`cargo-fuzz` is not installed and no fuzz campaign has run. The fixture parser is
tested against hand-written negatives only. Stage 1's criterion explicitly
requires fuzzing without panics/UB; do not claim it before running it.

**Update 2026-12-16 — CLOSED:** fuzzing ran with address sanitizer on
`tls_and_quic`; short run 498 523 runs, long run 2 213 512 runs / 301 s,
0 crashes, 0 artifacts (`reports/fuzz-summary.json`, `reports/fuzz-long.txt`).
This closes the Stage-1 fuzz criterion for that target, not all possible
inputs.


## R-009: no Android integration

There is no `.so`, JNI bridge, `protect()` path, dynamic port or hot-swap runtime
in this repository. Stage 2 must prove that switching strategy does not close the
listener or kill established streams on a real device.

**Update 2026-12-16 — superseded:** `.so`, JNI bridge, `protect()`, dynamic
port and hot-swap runtime exist and were exercised on-device; see
`REPORT-STAGE2-final.md`, `REPORT-STAGE3-final.md` and `REPORT-SUCCESSOR.md`.


## R-010: accidental scope creep

`model.rs` contains hot-swap and legacy-restart oracles. They are test models,
not production implementations. Do not ship them as the engine or claim that
hot swap is implemented.


**Update 2026-12-16:** hot-swap is implemented in `dpi-core` (`HotSwapRouter`,
`nativeUpdateConfig`) and was confirmed by live download probes; do its
existing evidence at face value. Do not claim it only from test models.


## R-011: Stage 5 egress is CLOSED — blocked by protocol/resource

The existing Telegram WS proxy is an MTProto proxy with a Telegram DC table,
not an HTTP CONNECT/WS generic tunnel. It cannot carry x.com/i.ytimg.com.
Stage 5 is stopped at Gate 0; no per-host proxy runtime exists. A future
generic egress needs a new endpoint and explicit owner approval, and would
expose target hostnames/timing/volume to that operator (TLS content remains
encrypted). Never stuff arbitrary traffic into the Telegram-only proxy.
**2026-12-16 closure:** owner has no generic endpoint; Stage 5 is CLOSED —
blocked by resource. No Stage 5 code and no 2.0.5 release.


## R-012: no runtime rollback to ciadpi

ciadpi/ByeDPI was removed. Rollback is only installing the old separate app
(`com.zapret.byedpi`), not a runtime fallback in the new app. The new app has
no `engine.native` switch.

## R-013: open mobile edge cases

X app on some mobile LTE networks shows «Нет подключения»; YouTube previews
(`i.ytimg.com`) can remain grey. Direct TLS to i.ytimg.com without VPN also
timed out on the tested LTE path (2026-12-16). PMTUD/MSS sweep did not change
either result; these remain open unless an external egress is approved.

## R-014: Stage 4 platform limitation

Native TUN dataplane remains deferred; Android VpnService/kernel on the test
device did not deliver IPv4 to the native TUN fd. hev-socks5-tunnel remains in
the chain.

## R-015: DNS residue

Background Chromium analytics can log `ERR_NAME_NOT_RESOLVED`; main traffic is
not affected. Do not present this as a fixed state.

## R-016: new applicationId — no seamless update

`com.boltorev.zapretdesyncdpi` is a new app. There is no migration of settings
from `com.zapret.byedpi`; both icons can coexist until the old app is removed.


## R-017: release keystore is not in the repository

`keystore/release.keystore` and `keystore.properties` are local and ignored by
git. Losing them means future APKs cannot be installed over 2.0.x; all 2.0.0,
2.0.1 and 2.0.4 use the same certificate. Back up the keystore and passwords
separately from the repository.


## R-018: Gate 1 generic egress endpoint unavailable

The owner currently has no generic SOCKS5/HTTP CONNECT endpoint. The debug probe
supports one, but Gate 1 cannot be run; Stage 5 remains blocked and no 2.0.5 is
released. Do not substitute the Telegram MTProto proxy or a public proxy.


**R-013 update 2026-12-16 — limited OOB/fake sweep:** on LTE, x.com was 0/2
for oob, fake(TTL=8, payload 00), and oob+fake (control example.com ok);
i.ytimg.com was **2/2 HTTP responses with OOB** (the probe path returned 404,
so preview rendering/HTTP 200 is not yet proven), and 0/2 for fake and
oob+fake. This is a candidate for a future local 2.0.5, not a released fix.
No further local lever without external egress.

**R-019: MSS/MTU diagnostic flags are not a fix:** `engine.mss_clamp` and
`engine.tun_mtu` are default-off diagnostic flags. The PMTUD/MSS hypothesis
was rejected, measured benefit is zero, and they must not be presented as a
fix or enabled by default.


**R-018 update 2026-12-16 A/B:** ByeDPI 0.7.4.5 (OOB3 `-o 3+s`) and RustRoute
2.0.4 (`.x.com` TLSREC) were both tested on the same LTE device/session. ByeDPI
browser x.com -> ERR_TIMED_OUT (30 s); RustRoute -> ERR_CONNECTION_CLOSED (6.5 s).
Both fail; no regression, carrier-side. `2.0.5` not released.
