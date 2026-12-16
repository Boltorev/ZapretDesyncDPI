# ADR-proxy-egress — Stage 5 egress fallback

**Status:** **CLOSED — blocked by resource (no owner endpoint)**.
Stage 5 code = 0. Gate 0 evidence below is retained.

**Resumption condition:** the owner provides a generic **SOCKS5 or HTTP CONNECT**
endpoint (`host:port`, credentials if needed, stored locally and never logged).
Phase 1 design below is complete; resume without re-investigating Gate 0.
No endpoint means no live acceptance and no fix claim.

## Decision

Do **not** use the existing Telegram WS proxy as a general-purpose egress for
RustRoute. It is a Telegram-only MTProto proxy, not a generic WS/HTTP-CONNECT
tunnel. Stage 5 is stopped before Phase 1.

The only acceptable next step is to add a **separate generic egress endpoint**
(a new WS/HTTP CONNECT proxy or a SOCKS5/HTTP upstream), which requires owner
approval because it is a new external service and changes the privacy model.
Until approval, the per-host proxy feature is not implemented and no host is
proxied by default.

## Gate 0 evidence

The audit was code- and artifact-based; no live run was needed to reach the
verdict.

1. **Local endpoint is MTProto, not HTTP/CONNECT.**
   `TelegramProxyController.proxyLink()` constructs
   `tg://proxy?server=127.0.0.1&port=...&secret=...`.
   `TelegramPrefs.secret()` generates a 16-byte MTProto secret (32 hex chars).
   `TelegramProxyService` starts the local proxy on port 1443 and the Android UI
   says «Локальный MTProto → WebSocket» / «Применить в Telegram».
2. **No arbitrary target is accepted by the native API.**
   `TelegramNative.StartProxy(host, port, dcIps, secret, verbose)` has no target
   hostname/port parameter; `dcIps` is a Telegram data-centre list. The service
   calls it with `dcIps = ""` and the library uses its internal Telegram DC
   table.
3. **Protocol is Telegram-specific.**
   `libtgwsproxy.so` is the `amurcanov/tg-ws-proxy-android` build. Strings show
   `.web.telegram.org`, Telegram DC IPs (`149.154.*`, `91.105.192.100`),
   `Sec-WebSocket-Protocol: binary`, and the `tgwsproxy` MTProto proxy runtime.
   `THIRD_PARTY_NOTICES.md` describes it as a local MTProto proxy that forwards
   Telegram over WebSocket (CF/Worker fronting).
4. **Cloudflare fronting is only a Telegram transport.**
   The CF fallback domains are Telegram proxy fronting domains; they are not a
   generic HTTP proxy and cannot open `x.com` or `i.ytimg.com`.
5. **Remote name resolution is not exposed.**
   The only DNS names are Telegram fronting/DC names; there is no CONNECT-style
   `(target_host, target_port)` API and no generic upstream name to pass.

## Why the Stage 5 design does not fit

`ProxyWs { endpoint_id }` in the Stage 5 architecture requires a stream tunnel
that takes an arbitrary `host:port` (or CONNECT) and returns an opaque TCP
byte stream. The existing proxy accepts an MTProto client on loopback, uses a
Telegram secret, and chooses a Telegram DC; a plain TLS/HTTP client such as
X or Chrome cannot speak to it. Routing arbitrary traffic through it would be
protocol abuse and is explicitly forbidden.

## Alternatives considered

1. **Hack the MTProto proxy into a generic tunnel** — rejected. Wrong protocol,
   would require rewriting the native proxy and defeats its Telegram-only
   security model; also violates the task's "do not stuff arbitrary traffic
   into a Telegram-only tunnel" rule.
2. **Add a generic mode to the current upstream proxy project** — possible in
   principle, but it is a new protocol implementation and still needs a generic
   server endpoint. It is not present in the audited artifact.
3. **Add an upstream SOCKS5/HTTP CONNECT setting to RustRoute** — the most
   implementable approach. The app would connect to a user-approved generic
   proxy for selected hosts; direct remains the default and the feature stays
   behind a flag. Requires an endpoint that the owner supplies/approves.
4. **Bundle/deploy a new external service** — forbidden without explicit owner
   approval; not done in this stage.

## Privacy / trust implications (for the future approved feature)

A generic egress proxy would see the target hostname, timing and byte volume
(TLS content remains end-to-end encrypted), and the proxy operator could log or
quota it. It is therefore opt-in, default off, disclosure in Settings and
README, and no credentials or endpoint secrets are logged. This ADR does not
claim any privacy benefit for the existing Telegram-only proxy.

## Rollback

No Stage 5 code was added, so there is nothing to roll back. The existing
Telegram proxy remains unchanged and Telegram-only; RustRoute continues to use
the direct path. If a future generic egress is added, it must be behind a
default-off flag (`[proxy_egress] enabled=false`) and fall back to Direct.

## Approval needed

Before Phase 1:

- approve a **generic** external egress endpoint (WS/HTTP CONNECT or SOCKS5),
  or approve implementing a generic mode in a proxy service;
- confirm privacy/README wording and the domain allowlist policy;
- confirm whether the proxy is user-provided (stored locally, never logged) or
  operated by the project.


## Closure update (2026-12-16)

Owner confirmed: no generic endpoint is available. The limited no-server probe
(oob / fake / oob+fake on x.com and i.ytimg.com; control example.com) was run
once and then stopped. Result: x.com 0/2 in all three; i.ytimg.com **OOB 2/2
HTTP responses (probe path returned 404)**; fake and oob+fake 0/2. This is a
candidate for a future local 2.0.5, not a released fix; gate 1 remains
unverified. Stage 5 stays closed until an owner-provided generic endpoint exists.
