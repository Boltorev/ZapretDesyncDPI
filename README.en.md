# ZapretDesyncDPI

[![Latest release](https://img.shields.io/github/v/release/Boltorev/ZapretDesyncDPI?display_name=tag&sort=semver)](https://github.com/Boltorev/ZapretDesyncDPI/releases/latest)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Platforms](https://img.shields.io/badge/platforms-Android%20%7C%20Windows%20%7C%20macOS%20%7C%20Linux-2ea043)](#download)
[![RustRoute engine](https://img.shields.io/badge/engine-RustRoute-000000?logo=rust)](https://github.com/Boltorev/RustRoute)

A cross-platform GUI for DPI bypass on **Android, Windows, macOS and Linux**.
Powered by the native [RustRoute](https://github.com/Boltorev/RustRoute) engine,
with no root required on Android and one-button startup.

[Русская версия](README.md)

<p align="center">
  <img src="docs/screenshots/android-home.png" width="205" alt="Home screen">
  <img src="docs/screenshots/android-telegram.png" width="205" alt="Telegram WS proxy">
  <img src="docs/screenshots/android-settings.png" width="205" alt="Settings">
  <img src="docs/screenshots/android-domains.png" width="205" alt="Domain lists">
</p>

## Features

- **One engine for every platform** — [RustRoute](https://github.com/Boltorev/RustRoute):
  TCP/TLS desynchronization, OOB/Disorder/Fake/TLS record fragmentation,
  QUIC Initial handling (v1/v2), per-host rules and adaptive fallbacks.
- **Android** — no root, one-button VPN, automatic strategy selection across
  6 host groups, hot-swap configuration, Per-App VPN, domain allow/block lists
  and a Supercell game DNS option.
- **Windows, macOS and Linux** — the same engine and UI: VPN (TUN) through
  `hev-socks5-tunnel` or SOCKS5-only mode on `127.0.0.1:1080`. The desktop
  window is resizable and maximizable.
- **macOS** — the app launches as the regular user; VPN (TUN) starts via the
  native administrator password prompt, without Terminal.
- **Telegram WS proxy** — local MTProto → WebSocket proxy with automatic
  channel selection (TLS 443 / HTTP 80), manual choice and protection against
  switching to a dead channel.
- **UI in Russian, English and Chinese**, color themes plus Material You
  dynamic colors and a day/night schedule, home screen widget, logs with live
  network/DNS/proxy diagnostics and a strategy check, log filters, settings
  search, settings and preset backup.

## Personalization

<p align="center">
  <img src="docs/screenshots/android-personalization.png" width="205" alt="Personalization">
  <img src="docs/screenshots/theme-midnight.png" width="205" alt="Midnight theme">
  <img src="docs/screenshots/theme-ocean.png" width="205" alt="Ocean theme">
  <img src="docs/screenshots/theme-sunset.png" width="205" alt="Sunset theme">
</p>

- **10 color themes** — Emerald, Midnight, Ocean, Ruby, AMOLED (pure black),
  Sunset, Lavender, Sky, Rose and Wallpaper colors (Material You on Android 12+).
- **Auto day/night** — choose a day theme and a night theme and let the app
  switch automatically by time of day.
- **Living power button** — every theme has its own gradient and glow for
  off / on / busy states.
- **Theme-aware accents** — active labels, status indicators, notifications and
  the home-screen widget recolor immediately without restarting services.
- Windows, macOS and Linux include 11 themes (including Graphite and Mint) and the auto day/night schedule.

## Download

Get the latest builds from the **[Releases](https://github.com/Boltorev/ZapretDesyncDPI/releases/latest)** page.

| Platform | Asset | Notes |
|---|---|---|
| Android | `ZapretDesyncDPI-2.5.0-universal.apk` | Works on almost any device |
| Android | `ZapretDesyncDPI-2.5.0-arm64-v8a.apk` | Modern ARM64 phones |
| Android | `ZapretDesyncDPI-2.5.0-armeabi-v7a.apk` | Older 32-bit ARM devices |
| Android | `ZapretDesyncDPI-2.5.0-x86_64.apk`, `...-x86.apk` | x86/x86_64 devices and emulators |
| Windows x64 | `ZapretDesyncDPI-2.5.0-windows-x64.zip` | Extract and run `ZapretDesyncDPI.exe` |
| macOS universal | `ZapretDesyncDPI-2.5.0-macOS-universal.zip` | Apple Silicon + Intel, `.app` inside |
| Linux x64 | `ZapretDesyncDPI-2.5.0-linux-x64.tar.gz` | Includes `start-tun.sh` and SOCKS5 mode |
| Checksums | `SHA256SUMS.txt` | SHA-256 hashes for every release asset |

## Quick start

### Android

1. Install the APK (`universal` or `arm64-v8a` if unsure).
2. Open the app and tap the big power button.
3. Confirm the Android VPN prompt — DPI bypass starts automatically.

### Windows

1. Extract the whole archive.
2. Start `ZapretDesyncDPI.exe` as administrator and tap the power button. The
   app can prompt for UAC elevation itself.

### macOS

1. Extract the archive and move `ZapretDesyncDPI.app` to `Applications`.
2. If needed, clear the quarantine flag:
   `xattr -dr com.apple.quarantine "/Applications/ZapretDesyncDPI.app"`.
3. Launch the app — it prompts for the macOS administrator password and
   relaunches with the required privileges.

### Linux

```sh
tar -xzf ZapretDesyncDPI-2.5.0-linux-x64.tar.gz
cd ZapretDesyncDPI-2.5.0-linux-x64
./start-tun.sh          # VPN/TUN mode, asks for sudo
./ZapretDesyncDPI       # SOCKS5-only mode on 127.0.0.1:1080
```

## Telegram WS proxy

The **Telegram** tab starts a local proxy on `127.0.0.1:1443` and can apply it
to Telegram with one tap. The Cloudflare channel is chosen automatically for
the current network (TLS 443 or HTTP 80); when idle, the proxy verifies an
alternative channel without remembering a dead one.

## Antivirus and trust

DPI-bypass and VPN-like tools sometimes trigger heuristic antivirus alerts.
All builds are open source, contain no telemetry, use one release signing key
and ship with `SHA256SUMS.txt`.

See [`docs/ANTIVIRUS.md`](docs/ANTIVIRUS.md) (Russian) for checksum
verification, building from source and handling false positives.

## Known limitations

- This is a DPI-bypass tool, not an anonymity VPN: it does not hide your IP
  address and does not replace a full VPN.
- Some destinations (for example `x.com` or `i.ytimg.com` on certain LTE
  networks) may be limited by the network/CDN rather than the engine.
- The Telegram WS proxy works only with Telegram; use VPN mode for other apps.
- Logs and settings are stored locally. When reporting an issue, attach them
  from the Logs screen or the app data directory.

## Build from source

```sh
# Android (JDK 17+ and Android SDK required)
./gradlew assembleRelease

# Desktop (Rust 1.82+)
cd desktop
cargo build --release
```

The engine lives in a separate repository,
**[Boltorev/RustRoute](https://github.com/Boltorev/RustRoute)**, and is tested
with `cargo test --workspace --all-targets`.

## Release verification

Releases built by the GitHub Actions `Release` workflow ship with
`SHA256SUMS.txt` and build provenance attestations for every release file.
Verify a downloaded release with:

```sh
VERSION=2.5.0   # replace with the release version
sha256sum -c SHA256SUMS.txt
gh attestation verify "ZapretDesyncDPI-${VERSION}-universal.apk" --repo Boltorev/ZapretDesyncDPI
apksigner verify --print-certs "ZapretDesyncDPI-${VERSION}-universal.apk"
```

Expected APK signing certificate SHA-256 fingerprint:

`2d4789a1a4ba04568a88e2bb7b673b01e181c8a9251a204bf11d95d69065541b`

The `v2.3.0` release was built before the release workflow was introduced and
has no attestations; SHA-256 checksums and the APK signature can still be
verified. Starting with `v2.3.1`, releases are built by the workflow and ship
with attestations. Maintainer commands and the secrets checklist are in
[`docs/RELEASING.md`](docs/RELEASING.md) (Russian).

## Support the project

If ZapretDesyncDPI helps you, star the repository, share it with friends and
report issues in [Issues](https://github.com/Boltorev/ZapretDesyncDPI/issues) or
[Discussions](https://github.com/Boltorev/ZapretDesyncDPI/discussions). A star
on [RustRoute](https://github.com/Boltorev/RustRoute) also helps the engine
reach Rust developers.

## Repository layout

- `app/` — Android application (Kotlin, JNI);
- `desktop/` — desktop application (Rust, egui/eframe);
- `dpi-engine/` — RustRoute engine (also available as a standalone repository);
- `docs/` — documentation and screenshots;
- `docs/releases/` — release notes.

## License and credits

MIT. See [`LICENSE`](LICENSE) and [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

Prior art and components: [zapret](https://github.com/bol-van/zapret),
[ByeDPI / ciadpi](https://github.com/hufrea/byedpi),
[hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel),
[TgWsProxy / Flowseal](https://github.com/Flowseal/tg-ws-proxy).
