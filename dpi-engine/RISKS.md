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

## R-009: no Android integration

There is no `.so`, JNI bridge, `protect()` path, dynamic port or hot-swap runtime
in this repository. Stage 2 must prove that switching strategy does not close the
listener or kill established streams on a real device.

## R-010: accidental scope creep

`model.rs` contains hot-swap and legacy-restart oracles. They are test models,
not production implementations. Do not ship them as the engine or claim that
hot swap is implemented.


## R-011: Stage 5 egress is blocked by protocol

The existing Telegram WS proxy is an MTProto proxy with a Telegram DC table,
not an HTTP CONNECT/WS generic tunnel. It cannot carry x.com/i.ytimg.com.
Stage 5 is stopped at Gate 0; no per-host proxy runtime exists. A future
generic egress needs a new endpoint and explicit owner approval, and would
expose target hostnames/timing/volume to that operator (TLS content remains
encrypted). Never stuff arbitrary traffic into the Telegram-only proxy.
