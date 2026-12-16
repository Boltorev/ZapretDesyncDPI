# RELEASE-FACTS — published GitHub releases

All facts checked via GitHub API on 2026-12-16 and local `apksigner`.

## Current successor releases

| Tag | Published (UTC) | Notes |
|---|---|---|
| `v2.0.4` | 2026-12-12T04:42:30Z | latest published |
| `v2.0.1` | 2026-12-12T04:20:03Z | Telegram proxy fix |
| `v2.0.0` | 2026-12-11T17:40:03Z | first RustRoute release |

`v2.0.2` and `v2.0.3` were never published. `v2.0.5` has not been published.
All three successor releases are `draft=false`, default branch `successor`.

- v2.0.4: https://github.com/Boltorev/ZapretDesyncDPI/releases/tag/v2.0.4
- v2.0.1: https://github.com/Boltorev/ZapretDesyncDPI/releases/tag/v2.0.1
- v2.0.0: https://github.com/Boltorev/ZapretDesyncDPI/releases/tag/v2.0.0

## v2.0.4 assets (latest)

| Asset | Bytes | SHA256 (GitHub digest) |
|---|---:|---|
| `SHA256SUMS.txt` | 511 | `437aa626cc8d2325cca1c454ce96c36bc47da579ee972f21a2de5a07c319c737` |
| `ZapretDesyncDPI-2.0.4-arm64-v8a.apk` | 8803625 | `288f8802beebda252d612a1d6f3c95a0253d6740cfcd975792cbef2d1b0421f4` |
| `ZapretDesyncDPI-2.0.4-armeabi-v7a.apk` | 7583803 | `51e6af8d1d8baff04ffbf4e99e6c89ee7c0b8a9d36d669fc22b9dfaa661ca09a` |
| `ZapretDesyncDPI-2.0.4-universal.apk` | 14558174 | `bc02ea8a870bfe39f120fd5d7bf49e7ddb151aa6c33ccafeb2c05ebeb87af004` |
| `ZapretDesyncDPI-2.0.4-x86.apk` | 6696258 | `f5b23e517cd66c0cbc756f7a48bbe9411f50e053bbf9104d72ce306d1bea043b` |
| `ZapretDesyncDPI-2.0.4-x86_64.apk` | 6627258 | `11317e22d28967212705ba924481145b088fd5008eb94f2aedca3e8833aed704` |

## Signing

All 5 v2.0.4 APKs verified locally with `apksigner verify --print-certs`:

```
Signer #1 certificate SHA-256 digest:
2d4789a1a4ba04568a88e2bb7b673b01e181c8a9251a204bf11d95d69065541b
```

The same certificate is used by v2.0.0 and v2.0.1. Release keystore is
`keystore/release.keystore` (not committed); it is required for future updates.

## Legacy tags still present

`v0.7.4.5`, `v0.7.3.5`, `v0.7.2.1`, `v0.7.1`, `v0.7.0`, `v0.6.7`, `v0.6.6`,
`v0.6.4`, `v0.6.2` — old ZapretByeDPI history, preserved. The new successor
releases are separate; old and new app IDs can coexist.

## Known limitations in release notes / README

- README has a `## Известные ограничения` section (X on LTE, i.ytimg previews,
  DNS residue, Stage 4 deferred, Stage 5 blocked).
- v2.0.4 release notes include the X limitation; i.ytimg/DNS limitations are
  recorded in README and this file. Any 2.0.5 release must include all of them.
