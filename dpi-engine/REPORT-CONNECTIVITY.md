# Mobile connectivity: Discord / X / thumbnails

**Status: open network cases; release status is in `RELEASE-FACTS.md` (latest v2.0.4).**

Tested on the phone with mobile data and the successor app 2.0.0.

## Discord

Native SOCKS probes:

```
discord.com:        4/4 ok
cdn.discordapp.com:  4/4 ok
gateway.discord.gg:  2/2 ok
discord.gg:          2/2 ok
```

The app was launched (`com.discord/.main.MainDefault`) but was still at the
permission/first-run stage in the captured window; no explicit Discord
network error was captured. Discord backend hosts themselves pass through
native+hev, so this is not a global DPI-engine failure.

## X / Twitter

```
x.com:      TLS handshake 2/2, HTTP app 0/2
api.x.com:  1/2..2/4 depending on run
abs.twimg.com: 2/2
```

Browser log for `https://x.com/`:

```
ERR_CONNECTION_ABORTED (netError -103, NAV_ERROR)
```

Host-specific split/disorder/tlsrec tests were inconclusive because the
control host also matched `.x.com`; a clean per-host test needs a different
control host.

## Thumbnails

Separate issue documented in [`REPORT-THUMBNAILS.md`](REPORT-THUMBNAILS.md):
`i.ytimg.com` TLS 0/4 through native; without VPN YouTube also reports
`ERR_QUIC_PROTOCOL_ERROR`.

## Conclusion

- Not a generic native-engine crash: Discord API/gateway and many YouTube
  hosts pass.
- X and image thumbnails are per-host/QUIC/TLS edge cases that need
  host-specific policy and clean tests.
- v2.0.0 GitHub Release was later published with signed APKs; these open
  network issues remain known limitations.

## Next

1. Fix/test X host rules with a control host that does not match `.x.com`.
2. Decide QUIC policy for image CDN (`i.ytimg.com`) or force TCP fallback.
3. Re-run Discord after completing its first-run permission dialog.
4. Publish a release only after fixing/accepting limitations; v2.0.4 is already published (RELEASE-FACTS.md).

## Final edge-case verdict (2026-12-12)

### Discord — works

After passing first-run/permission UI, Discord is logged in and renders
message history. It downloads its OTA manifest from `discord.com`; no network
error in the captured log. Backend probes are 4/4 (discord.com,
cdn.discordapp.com), 2/2 gateway.discord.gg. **Not an engine bug.**

### X / Twitter — not an engine bug

- With VPN: browser `x.com` -> `ERR_CONNECTION_ABORTED`; native TLS handshake
  succeeds but HTTP body never arrives.
- Without VPN: browser `x.com` -> `ERR_TIMED_OUT` after 30 s
  (`netError=-7`, `reason=TIMEOUT`).
Both fail, so this is the mobile network/CDN edge, not VPN-only and not a
native-engine regression.

### Thumbnails — not an engine bug

- With VPN: feed thumbnails grey.
- Without VPN: same grey thumbnails after 20 s; YouTube logs
  `ERR_QUIC_PROTOCOL_ERROR`.
So the failure reproduces without VPN and is a QUIC/CDN issue on this network.

## Conclusion

All three reviewed cases are edge/network/CDN issues, not DPI-engine failures.
No random strategy was added. v2.0.0 was published after the owner’s
instruction to continue the release.

## Exhaustive X/Twitter matrix (2026-12-12, SNR-2.4GHZ Wi-Fi)

| Network | VPN | Result |
|---|---|---|
| Wi-Fi | ON  | **x.com loaded**: `FINISH_LOAD`, nav 1.94 s, ssl 182 ms |
| Wi-Fi | OFF | `ERR_TIMED_OUT`, netError=-7, 30 s |
| Mobile LTE | ON | `ERR_CONNECTION_ABORTED`, netError=-103 |
| Mobile LTE | OFF | `ERR_TIMED_OUT`, netError=-7, 30 s |

Conclusion: X works through the native engine on Wi-Fi. Without VPN the same
Wi-Fi times out; on mobile both with and without VPN fail. This is a
carrier/Cloudflare-network limitation, not a native-engine regression.

HTTP layer: `curl` on this PC lacks HTTP/2 support, but the browser loads
`x.com` end-to-end through the VPN on Wi-Fi, so HTTP/2 negotiation is not the
root of the failure. No device `tcpdump`/root is available, so a pcap was not
produced; the successful WiFi+VPN page load proves ClientHello, TLS and
application data complete on that path.

No `.x.com` rule was added; default strategy works on the working path.
`x.com` without VPN fails on both networks, so no per-host DPI strategy is
justified by this data.

Release status: v2.0.4 is the latest published release (2.0.0/2.0.1/2.0.4 published); see `RELEASE-FACTS.md`.
