# DECISIONS — ADR log

## ADR-0001: standalone `dpi-engine` repository

**Decision:** the Stage-0 code lives in `ZapretByeDPI/dpi-engine` and is
committed as its own local git repository.

**Why:** the working 0.9.30 source tree has no `.git`; the canonical git
repository is the released 0.7.4.5 tree. Adding an experimental engine to the
released `main` would make the public release state ambiguous. A standalone
repository keeps the experiment reversible and lets the engine be integrated
later as a subdirectory or subtree.

**Alternatives rejected:** commit into the released 0.7.4.5 `main`; initialize a
git repo over the entire 0.9.30 tree (would create a second, divergent history).

**Consequence:** integration into `ZapretByeDPI` is a later explicit step. Nothing
is pushed to GitHub.

## ADR-0002: virtual network, not real sockets

**Decision:** the simulator uses an in-process virtual clock, in-memory
connections and a seeded PRNG. It does not open real sockets.

**Why:** the autopilot/retry/escalation logic must be tested in milliseconds and
must be reproducible. Real sockets add scheduling noise, OS-dependent errors and
carrier state. The real network remains the confirmation path.

**Alternatives rejected:** a localhost TCP proxy with injected faults; a pcap
replayer. Both are slower and less deterministic, and neither is needed before
Stage 1.

## ADR-0003: fault rules are data with explicit selectors

**Decision:** every fault is a TOML rule with `host` and/or `ip`, optional
`strategy`, optional `session` modulo, probability and an action. Rules without a
host or IP are rejected.

**Why:** the specification forbids hard-coding IPs/domains into strategy
selection. The simulator needs concrete addresses to reproduce the field cases,
but those addresses live in scenario data, not in decision logic. Explicit
selectors also make per-IP scenarios (I) possible.

## ADR-0004: golden fixtures from pktmon + bundled QUIC asset

**Decision:** use real captured TLS ClientHello records from a Windows pktmon
capture (`www.google.com`, `kws4-1.web.telegram.org`) and the app's bundled
`quic_initial.bin`. Add synthetic valid/truncated/garbage/bad-SNI variants.

**Why:** no phone pcap was available. `pktmon` is built into Windows and captures
real ClientHello bytes without Npcap. The bundled QUIC Initial is production data
from the app assets. Synthetic negatives are needed to exercise rejection paths.

**Limitation:** the TLS corpus is small (two real records) and does not include a
fragmented ClientHello. Stage 1 must add a larger capture and fuzzing.

## ADR-0005: reference parsers in Stage 0

**Decision:** `tls.rs` and `quic.rs` contain strict, panic-free parsers used to
validate fixtures. They are reference parsers, not the frozen production API.

**Why:** the Stage-0 criterion says the parser must not panic on the fixture
corpus. Without a parser, "fixtures exist" would be unverifiable. The parser is
small and testable, and gives Stage 1 a head start without committing the final
architecture.

## ADR-0006: ADB harness via `adb forward` + PC SOCKS/TLS probe

**Decision:** start the app with the existing debug intent, forward the device's
SOCKS port to the PC, and run `socks_probe.py` from the PC.

**Why:** HyperOS blocks `adb shell input`, and the app has no per-host probe
intent. `adb forward tcp:1080 tcp:1080` reaches the on-device ciadpi listener and
exercises the real VPN path without a browser or a human tap. It also measures
TTFB from the PC, which the app logs do not contain.

**Alternative rejected:** UI automation (`uiautomator`/`input tap`); blocked on the
target device and fragile across app versions.

## ADR-0007: retrospective baseline, Stage 0 not closed

**Decision:** publish a retrospective baseline from the seven diagnostic reports
on disk, clearly labelled `live_adb: false`, and mark Stage 0 as **НЕ ЗАКРЫТ**.

**Why:** `adb devices` returned no device during this session. The reports contain
real app-level probe results, DNS failures, resets, split-cancel events and
ciadpi restart timestamps, but no TTFB and only one-second timestamp resolution.
Claiming a live baseline would violate the project rule "no proof — write not
verified".

**What would close it:** attach the Xiaomi 22071212AG (Android 15), run
`tools/adb_harness.ps1 -Apk ... -Runs 3 -TestRestart`, and append the resulting
`verdict.json` plus `probe.json` to `BASELINE.md`.

## ADR-0010: QUIC Initial decryption is Stage 1, not Stage 4

**Decision:** Stage 1 includes a real QUIC Initial decryptor: RFC 9001 v1/v2
initial salt, HKDF-SHA256 with the client DCID, AES-128-GCM header protection and
payload decryption, CRYPTO-frame reassembly, and SNI extraction from the
ClientHello inside the CRYPTO stream.

**Why:** QUIC is a first-class transport for YouTube, Discord and X media. A
structural parser cannot see SNI or strategy-relevant handshake fields, so
per-SNI/per-host selection is blind for QUIC until decryption exists. Keeping
this in Stage 4 would leave the main autopilot path untestable.

**Stage-0 boundary:** this repository only stores real Initial fixtures and a
structural length/type parser. No decryption is claimed in Stage 0.

## ADR-0009: deterministic replay log (approved for Stage 1)

**Decision:** Stage 1 records one append-only replay record per connection:
seed/session id, host, SNI, candidate strategy ids, per-attempt outcome and
timings, selected strategy or escalation path, and the final typed error.

**Why:** the field failures are timing- and session-dependent (J). A replay log
turns a user report into a deterministic scenario without needing the original
carrier conditions. The log is local-only and contains no payload bytes, no TLS
keys, and no PII beyond the host/SNI already visible to the VPN.

**Constraints:** opt-in for diagnostics, not telemetry; no upload; bounded ring
buffer on Android. The schema is frozen in Stage 1 before implementation.

## ADR-0008: Windows build via MinGW-w64, not MSVC

**Decision:** build the Rust toolchain as `stable-x86_64-pc-windows-gnu` and link
with MinGW-w64 GCC. `tools/mingwcc.cmd` is the linker wrapper.

**Why:** the host has no Visual Studio/MSVC linker; Rust MSVC targets cannot link.
Zig was tried first but its `cc` driver does not resolve Rust's `-lmsvcrt` /
`-l:libpthread.a` requests when invoked as a raw linker. MinGW-w64 provides the
expected import libraries.

**Cost:** the build environment must put `mingw64\bin` and `dpi-engine\tools` on
`PATH`. This is documented in `README.md`; a future CI image should pin it.

## ADR-0014: remove legacy ciadpi (ByeDPI)

**Decision:** remove ciadpi/ByeDPI from the Android app and build. Keep
hev-socks5-tunnel as the TUN transport.

**Why:** Stage 2/3 proved the native planner and desync path, and Stage 3
proved TCP/QUIC end-to-end through hev. Keeping a second engine added a
process launcher, protect socket, log parser, engine switch and a second
strategy runtime that were no longer needed.

**Evidence:** `REPORT-STAGE3-final.md` (Stage 3 CLOSED), engine oracle/planner
tests, live TCP smoke and YouTube QUIC Level 2. Stage 4 native TUN is deferred
separately (`REPORT-STAGE4-final.md`).

**Consequence:** one production path: `App -> VpnService TUN -> hev -> native
Rust SOCKS5 -> target`. Old `ciadpi`/`ByeDpiProcess` and `libbyedpi.so` are
gone; hev/ciadpi fallback is intentionally no longer available.


## ADR-0015: successor identity (ZapretDesyncDPI)

**Decision:** ship as a new app with applicationId
`com.boltorev.zapretdesyncdpi` and app name `ZapretDesyncDPI`; do not perform a
seamless update over `com.zapret.byedpi`.

**Why:** the engine was rewritten, and the product identity changes with it.
A new application ID gives a clean install, clean app-scoped preferences and
an explicit user choice about the old app. The internal Kotlin/JNI namespace
stays `com.zapret.byedpi` so JNI symbol names and the native bridge do not
change.

**Consequence:** old and new packages can coexist; the README warns users to
remove the old version. Release profile is size/LTO/strip/abort-optimized.
v2.0.0 was published on GitHub after this ADR.


## ADR-0016: Stage 5 proxy egress blocked at Gate 0

**Decision:** do not implement per-host ProxyWs on the existing Telegram WS
proxy. It is Telegram-only MTProto, not a generic host:port tunnel.

**Evidence:** `TelegramProxyController` builds `tg://proxy` links,
`TelegramPrefs.secret()` is a 16-byte MTProto secret, `StartProxy` accepts
`dcIps` rather than a target, `libtgwsproxy.so` contains Telegram DC IPs and
`.web.telegram.org`, and the UI labels it «Локальный MTProto → WebSocket».
Details: `docs/ADR-proxy-egress.md`.

**Consequence:** Stage 5 stops before Phase 1. A future generic egress
(WS/HTTP CONNECT or SOCKS5) requires owner approval for a new external
endpoint and an explicit privacy disclosure. No code or flag was added.
