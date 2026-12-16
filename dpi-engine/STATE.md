# STATE — 2026-12-16

## Current

- **Stage 5 proxy egress — BLOCKED at Gate 0.** Existing TG WS proxy is
  Telegram-only MTProto, not a generic host:port tunnel; no Stage 5 code.
  See `REPORT-STAGE5-GATE0.md` and `docs/ADR-proxy-egress.md`.
- **Stage 3 — CLOSED.** Native+hev TCP/QUIC path accepted; QUIC Level 2
  confirmed by YouTube video frames.
- **Stage 4 native TUN — DEFERRED.** Android VpnService/kernel on this device
  did not deliver IPv4 to the native TUN fd; see `REPORT-STAGE4-final.md`.
- **Successor identity — MIGRATED.** applicationId `com.boltorev.zapretdesyncdpi`,
  app name `ZapretDesyncDPI`; repository renamed to `Boltorev/ZapretDesyncDPI`.
  v2.0.0 GitHub Release published with signed APKs for all ABIs.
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
