# Successor App — ZapretDesyncDPI

**Status: identity migrated; latest published v2.0.4.**

Latest published release is v2.0.4; v2.0.0 and v2.0.1 are also published; v2.0.2/v2.0.3 were never published. See `RELEASE-FACTS.md`.

## Android identity

- Application ID: `com.boltorev.zapretdesyncdpi`
- App name: `ZapretDesyncDPI`
- `versionCode=200`, `versionName=2.0.0`.
- Kotlin/Java namespace remains `com.zapret.byedpi` intentionally: it is the
  internal JNI/class namespace, not the installed application ID. Native
  method names (`Java_com_zapret_byedpi_core_NativeEngine_*`) stay stable.

The app installs as a separate package. The old `com.zapret.byedpi` remains
installed until the user removes it; there is no seamless update and no
shared preferences migration.

## Repository

- GitHub repository renamed to
  `Boltorev/ZapretDesyncDPI` (API rename completed).
- `README.md` now uses `# ZapretDesyncDPI`, the RustRoute description and the
  old-version warning.
- `UpdateChecker` release URLs point to the new repository.

## Release profile

`dpi-engine/Cargo.toml`:

```toml
[profile.release]
opt-level = "z"
lto = true
codegen-units = 1
strip = true
panic = "abort"
```

## Verification

- `./gradlew assembleDebug` — SUCCESS.
- New package installed:
  `pkg=Package{... com.boltorev.zapretdesyncdpi}`.
- Live TCP through new package: `pbs.twimg.com 2/2 ok`,
  `t_socks=114.33ms t_tls=255.36ms t_app=399.83ms`.
- v2.0.0 release published:
  https://github.com/Boltorev/ZapretDesyncDPI/releases/tag/v2.0.0
- Stage 3 CLOSED; Stage 4 native TUN DEFERRED.

## Checks

- No FileProvider authority with the old app ID exists.
- SharedPreferences are app-ID scoped, so the successor starts clean.
- `android:label` uses `@string/app_name` (no hardcoded label).
- Debug adb scripts that pin the old application ID are test tooling, not
  production code; they must pass the new package explicitly.

## Remote state

- GitHub repository renamed to `Boltorev/ZapretDesyncDPI` (API).
- New orphan-successor branch pushed as `successor`:
  `a6d184a` (before final identity docs commit).
- `main` still points to the released 0.7.4.5 history (`4d279d9`); it was not
  force-overwritten. GitHub Release v2.0.0 was later created from the
`successor` branch.
- Merge/default-branch decision remains with the owner.

## Release profile build

`cargo build -j 1 -p dpi-jni --target aarch64-linux-android --release`
finished successfully with the size/LTO/strip/abort profile.

## Final identity checks

- APK: `package name='com.boltorev.zapretdesyncdpi'`, `application-label='ZapretDesyncDPI'`.
- New package installs separately from `com.zapret.byedpi`; TCP smoke 2/2.
- GitHub repository `Boltorev/ZapretDesyncDPI`, default branch `successor`.
- GitHub Release v2.0.0 created with 5 signed APKs + SHA256SUMS.
- Internal Kotlin/JNI namespace `com.zapret.byedpi` is intentionally retained;
  it is not the application ID and does not collide with the old installed app.

## UI branding fix

Main-screen strings no longer mention ByeDPI:

- subtitle: `Обход DPI на Android · движок RustRoute`
- running hint: `VPN активен · трафик идёт через RustRoute`
- footer: `RustRoute · hev 2.20.0 · TG WS Proxy`
- EN/ZH localized strings updated;
- theme renamed `Theme.ZapretDesyncDPI`.

Verified on device (new package):
`found:ZapretDesyncDPI`, `found:RustRoute`; no `ByeDPI`/`движок ByeDPI`
in the UI dump.

Remote successor branch now at `dc5041f`; GitHub default branch `successor`.

## v2.0.0 GitHub Release

- URL: https://github.com/Boltorev/ZapretDesyncDPI/releases/tag/v2.0.0
- Release id: `478599545`, tag `v2.0.0`, draft=false, prerelease=false.
- Assets: `arm64-v8a` 8.80 MB, `armeabi-v7a` 7.58 MB, `x86_64` 6.63 MB,
  `x86` 6.70 MB, `universal` 14.56 MB, plus `SHA256SUMS.txt`.
- All five APKs are signed by the same release certificate:
  `2d4789a1a4ba04568a88e2bb7b673b01e181c8a9251a204bf11d95d69065541b`.
