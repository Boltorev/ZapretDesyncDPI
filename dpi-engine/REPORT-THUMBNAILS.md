# Thumbnail issue — diagnosis

**Status: not fixed; reproducible on the test phone.**

## Observed

- YouTube video plays through native+hev.
- Channel avatars (`yt3.ggpht.com`) load.
- Video thumbnails in the feed/shorts stay grey after scrolling.

## Measurements

- `i.ytimg.com`: 0/4 TLS transports through native SOCKS, even with
  split/disorder/tlsrec/split_n/no-desync; SOCKS reply is returned but TLS
  never completes.
- `yt3.ggpht.com`: 2/4; `img.youtube.com`: 2/4.
- Direct mobile `ping i.ytimg.com` works and direct `nc i.ytimg.com 443`
  returns 0 outside VPN.
- YouTube without VPN logs `net::ERR_QUIC_PROTOCOL_ERROR` for its Cronet
  requests; this is a QUIC/CDN issue, not a native TCP failure.

## Code changes kept

- Strategy selection is now based on **SNI**, not the target IP. Before this,
  `hosts."i.ytimg.com"` never matched because the SOCKS target was an IP.
- Native config has media host rules (`.ytimg.com`, `.ggpht.com`,
  `.googleusercontent.com`) using split1.

These are correct fixes, but they do not by themselves make `i.ytimg.com` TLS
complete on this mobile network.

## Conclusion

The thumbnail failure is at the YouTube QUIC/CDN path (`i.ytimg.com`), not a
generic TCP desync failure: video and avatars use different endpoints.
No claim that thumbnails are fixed. Next options: force TCP for image CDN
(disable QUIC), per-host DNS/IP strategy, or wait for the CDN/network issue.

## Final state

- App version on phone: `2.0.0` (`versionCode=200`),
  package `com.boltorev.zapretdesyncdpi`.
- VPN was re-enabled after diagnostics.
- Test APK:
  `artifacts/ZapretDesyncDPI-2.0.0-universal-debug.apk`
  SHA256 `79BE28EBA72D16410B87541F67BE092DBA11748F7B45710798E8EC53A1E0F455`.
- v2.0.0/2.0.1/2.0.4 releases published; details in `RELEASE-FACTS.md`.
- The issue remains open; this report is the source of truth for the
  thumbnail diagnosis and the fact that it is not fixed.
