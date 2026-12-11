# ARCHITECTURE — ZapretDesyncDPI

## Identity

- applicationId: `com.boltorev.zapretdesyncdpi`
- app name: `ZapretDesyncDPI`
- internal namespace/JNI: `com.zapret.byedpi` (stable, not the application ID)

## Production path

```
App -> VpnService (TUN)
    -> hev-socks5-tunnel (tun2socks)
    -> native Rust engine (SOCKS5 on 127.0.0.1:1080)
    -> target
```

The native engine performs the TCP first-flight desync (OOB/split/etc.) and
the QUIC UDP relay/fake-Initial path. `libhev-socks5-tunnel.so` and
`libhevbridge.so` remain part of the APK.

## Removed engine

`ciadpi` / ByeDPI is no longer built, packaged or started. There is no
`libbyedpi.so`, no `ByeDpiProcess`, no protect unix socket and no engine
switch. The Android service always starts the native path
(`startNativeTunnel` -> hev -> native SOCKS).

## Components

- `app/` — Kotlin UI/service, VPN builder, per-app rules, hev bridge.
- `app/src/main/jni/hev-socks5-tunnel` + `hevbridge` — unchanged tun2socks
  bridge.
- `dpi-engine/crates/dpi-core` — SOCKS5 server, planner/primitives,
  TLS reassembly, QUIC Initial parser/decrypt, UDP relay, hedging core.
- `dpi-jni` — JNI bridge (`nativeStart`, `nativeUpdateConfig`,
  `nativeProtectFd`, native TUN diagnostics).
- `dpi-sim` — deterministic simulator and corpus.

## Stage status

- Stage 3: CLOSED (TCP/QUIC native+hev path accepted).
- Stage 4 native TUN: DEFERRED (platform IPv4 delivery limitation).
- Legacy ciadpi: removed from source, build and APK.
