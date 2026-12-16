# PMTUD / MSS diagnosis — Stage 5 follow-up

**Date:** 2026-12-16 · **Device:** Xiaomi 22071212AG (Android 15), Mobile LTE,
Wi-Fi disabled · **App:** 2.0.4 debug + local flags (not released)

## Flags added (default off)

- `engine.mss_clamp` (default 0/off): `TCP_MAXSEG` on each native target socket.
- `engine.tun_mtu` (default 1280): overrides `VpnService.Builder.setMtu`.
- Current v2.0.4 had `TUN MTU=1280` already; this was verified from the old
  `VpnConfig.MTU` and from the new log.

## MSS sweep — TUN MTU 1280, Mobile LTE

Command (for each value; debug app, VPN on):

```
python dpi-engine/tools/socks_probe.py --proxy-port 1080 --runs 1 \
  --hosts x.com,i.ytimg.com,example.com --control-host pbs.twimg.com
```

Actual results (all runs; `x.com`/`i.ytimg.com` 0/2 transports):

| MSS | x.com | i.ytimg.com | control example.com |
|---|---|---|---|
| off (0) | 0/2 | 0/2 | 2/2 |
| 1220 | 0/2 | 0/2 | 2/2 |
| 1200 | 0/2 | 0/2 | 2/2 |
| 1160 | 0/2 | 0/2 | 2/2 |

Log confirms the clamp was applied, e.g.:

```
I/Zapret/VpnService: TUN MTU=1280
I/Zapret/VpnService: MSS clamp=1220
```

## TUN MTU sweep — MSS off, Mobile LTE

| TUN MTU | x.com | i.ytimg.com | control example.com |
|---|---|---|---|
| 1280 | 0/2 | 0/2 | 2/2 |
| 1360 | 0/2 | 0/2 | 2/2 |
| 1400 | 0/2 | 0/2 | 2/2 |
| 1500 | 0/2 | 0/2 | 2/2 |

Log confirms the value reached the platform, e.g.:

```
I/Zapret/VpnService: TUN MTU=1500
```

**Conclusion: the PMTUD/MSS hypothesis is rejected.** Neither MSS clamping nor
TUN MTU changes x.com or i.ytimg.com on this LTE path. No 2.0.5 release was
made on this hypothesis. Flags remain default off; no planner/desync changes.

## Direct TLS control without VPN (Priority 2)

Debug-only `DebugTlsHttpReceiver` (not production) does a TLS 1.3/1.2 handshake
with HTTPS hostname verification and `GET /vi/abc/0.jpg`. Run with VPN stopped
on Mobile LTE:

```
am broadcast -n com.boltorev.zapretdesyncdpi/.debug.DebugTlsHttpReceiver \
  -a com.zapret.byedpi.DEBUG_TLS_HTTP --es host i.ytimg.com --es path /vi/abc/0.jpg
```

Actual result:

```
E/Zapret/TlsHttpProbe: direct TLS/HTTP failed: Read timed out
```

The handshake did **not** complete. Therefore the direct path fails too; the
failure is not limited to the native relay. The earlier `nc i.ytimg.com 443`
result was only TCP connect, not TLS.

## No-desync strategy confirmation (Priority 2)

Debug config `default=[]`, no media host rules; actual native log:

```
I/Zapret/DebugSwap: nativeUpdateConfig rc=0 hosts=default=[] hosts=[]
```

Probe with that strategy:

```
control example.com: ok
i.ytimg.com: 0/2 ok (0 transport), tls=None
```

So the failure persists with **no desync and no host rules**; the previous
media rules did not cause the 0/4 result.

## Not verified / limits

- Direct TLS was tested only for `i.ytimg.com`; no direct x.com TLS control in
  this pass.
- No pcap; no root.
- No 2.0.5 release: hypothesis rejected.


## Raw artifacts

- `reports/pmtud-mss/mss-*.json`, `mtu-*.json` — probe results.
- `reports/pmtud-mss/direct-tls-iytimg-no-vpn.txt` — direct control.
- `reports/pmtud-mss/no-desync-config.toml`, `no-desync-ytimg.json`,
  `no-desync-config-log.txt` — actual no-desync strategy.
- `reports/pmtud-mss/cargo-tests.txt` — 122-test output.


## x.com decisive test (2026-12-16)

### Direct TLS without VPN (Mobile LTE)

`DebugTlsHttpReceiver` with VPN stopped, host `x.com`, path `/`, HTTPS hostname
verification:

```
E/Zapret/TlsHttpProbe: direct TLS/HTTP failed: Read timed out
```

### Through engine, no-desync

Debug config `default=[]`, no host rules. Actual log:

```
DebugSwap: nativeUpdateConfig rc=0 hosts=default=[] hosts=[]
control example.com: ok
x.com: 0/2 ok (0 transport), tls=None
```

**Verdict: branch "both hosts carrier-side".** Direct x.com TLS fails without
VPN, same as i.ytimg.com; control host passes. Engine no-desync also produces
0/2. No body-phase instrumentation is justified by these data, and no engine
fix is claimed. Stage 5 remains blocked pending a user-provided generic egress
endpoint.
