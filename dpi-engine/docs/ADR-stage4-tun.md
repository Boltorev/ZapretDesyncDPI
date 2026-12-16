# ADR: Stage 4 native TUN dataplane (draft)

**Status: DEFERRED (NOT ACCEPTED).**

## Decision (deferred)

Stage 4 is deferred on the current device: Android VpnService/kernel does not
deliver IPv4 packets to the native TUN fd. All engine-side checks are clean
(builder/route, fd, poll/read, smoltcp IPv4+IPv6, protect). hev remains the
main path; native TUN stays opt-in and is not a user default.

Reopen only under the option-2 conditions: another device/firmware,
additional VpnService/TUN parameters, or an alternative TUN creation method.

Historical implementation intent follows.

Implement **option 1: native TUN dataplane**. Roll it out using **option 2:
behind a flag**, with hev fallback and untouched ciadpi fallback. Native mode
must not become default in Stage 4 without parity and rollback evidence.

## Why

Stage 3 proves the native path works, but `TUN -> hev -> native SOCKS` splits
UDP ownership, latency and failure attribution across two projects. Native TUN
gives one reader, one UDP path and direct DNS/QUIC control.

This is the largest stage: it is effectively our own tun2socks — TUN read,
IPv4 parsing, TCP reassembly, UDP extraction, DNS, protect, and forwarding
into the existing `serve_connection` / `serve_udp_associate` paths.

TCP/IP layer: use **smoltcp** (or an equivalent mature stack), not a
hand-written TCP stack. smoltcp owns TUN packet processing, TCP state and
UDP demux; the existing native `serve_connection` / `serve_udp_associate`
remain the desync/relay layer above it.

## Shadow/canary mechanism (single TUN reader)

A TUN fd has exactly one reader. "Native reads but does not forward while hev
also reads" is impossible; it would either steal packets or lose them.

Therefore:

- **No simultaneous two-reader shadow.**
- Baseline is a **full window in hev mode**: all traffic goes through hev.
- Canary is a **full window in native TUN mode**: native owns the TUN fd and
  handles BOTH TCP and UDP (UDP via `serve_udp_associate`). Hev is off for
  the whole canary window.
- Windows alternate; hev and native never read the same TUN fd, and are not
  mixed inside one window.
- Native TUN is the sole reader. On every packet:
  - IPv4 TCP -> reassemble -> existing native TCP path
    (`serve_connection`-equivalent);
  - IPv4 UDP -> extract datagram -> existing `serve_udp_associate`
    (QUIC relay already works there);
  - DNS -> native DNS subtask below;
  - unsupported -> counted and logged, not silently dropped.
- Compare native logs/counters and latency with the hev baseline from the
  alternating window. There is no "read-only shadow" phase.

## DNS subtask (explicit)

Native TUN ownership means the engine also owns DNS:

- resolve/forward DNS itself (UDP 53 first; TCP fallback);
- preserve DoT/DoH semantics where configured;
- preserve Supercell DNS (`dns.nullsproxy.com`) mapping;
- keep DNS failures visible (`ERR_NAME_NOT_RESOLVED` debt from Stage 3);
- acceptance includes DNS resolution and QUIC host reachability, not just
  packet counters.

## IPv6

`VpnConfig.ENABLE_IPV6` remains the source of truth:

- Stage 4 canary scope is IPv4 TCP/UDP.
- If IPv6 is enabled, native TUN must either forward IPv6 or explicitly
  disable the IPv6 route with a visible log; it must not silently drop it.
- IPv6 forwarding is a separate phase; no silent loss.

## Rollout phases

0. Architecture/ADR acceptance (this document).
1. Native TUN owner, IPv4 TCP canary; native also owns UDP forwarding via
   `serve_udp_associate`, so UDP/QUIC is not lost; hev off; flag.
2. DNS subtask and UDP/DNS canary.
3. QUIC/YouTube canary; compare with hev.
4. Optional IPv6 phase.
5. Default only after acceptance; keep rollback to hev/ciadpi.

## First implementation step (after this ADR)

Native TUN owner reads IPv4 packets and forwards:
TCP -> reassembled stream into the existing working path;
UDP -> `serve_udp_associate` datagrams. Both are handled in the same native
window; hev does not hold UDP in parallel because it cannot share the TUN
reader. Measure latency and CPU against a separate full hev window on the
same device, alternating.

## Acceptance

- TCP planner/oracle parity unchanged.
- DNS resolves; UDP echo and QUIC host pass.
- YouTube video plays in native TUN mode without
  `ERR_CONNECTION_CLOSED` / `SocketTimeoutException`.
- Latency and CPU not worse than hev in the alternating window.
- hev fallback and ciadpi fallback still work; native remains opt-in.

## Non-goals

- No native-default switch, no ciadpi removal.
- No overlap, hedging or N-frag rework.
- No code before ADR acceptance.

## Implementation status (first canary)

smoltcp via `netstack-smoltcp` is integrated; `tun.rs` owns a duplicated TUN
fd, builds TCP/UDP netstack, and bridges TCP streams to the existing native
SOCKS/desync path. The Android service has an opt-in `engine.native_tun`
branch that starts the TUN loop instead of hev.

Live first-run status: **not accepted**. With Chrome (not the Xiaomi browser),
native TUN reported active, but no TUN packets reached the bridge (`protect
calls=0`, no `dpi-tun` read/accept logs), so no TCP host traversed it and no
hev parity number exists. This is a startup/plumbing bug in the first canary,
not a parity result. Native mode remains opt-in; hev/ciadpi fallbacks intact.

## Follow-up control result

HEV control has traffic (protect=23). Native TUN now reads IPv4 packets,
accepts TCP (e.g. 172.217.112.4:443), and protect is called (calls=5), but the
Chrome page is still blank/ERR_NETWORK_CHANGED; no host has completed and no
hev parity is claimed. This narrows the remaining bug to the bridge/handshake
or Chrome network transition, not TUN fd routing.

## Stable-reload result

After 12 s stabilization and Chrome force-stop, only the initial IPv6 packet
reached TUN; no IPv4 TCP/connect/send/recv. Previous run reached tcp accept and
protect, so this is intermittent Chrome/VPN timing, not a stable host pass.
No parity is claimed; next diagnostic is Chrome network-change/per-app timing.

## Chrome first-run result

After clearing Chrome and waiting, only one IPv6 frame reached TUN; Chrome
stayed on splash, no IPv4 TCP/handshake. This is not a bridge failure log:
the bridge was never reached. Next diagnostic is Chrome/VPN DNS/network
transition (and whether Chrome sandbox is subject to per-app rules), not
desync.

## Non-Chrome result

Xiaomi browser and YouTube app under native TUN emitted only an IPv6 router
solicitation; no IPv4 app traffic reached TUN. Bridge/handshake was not
reached, so no host pass/parity. Chrome is no longer used for diagnosis.

## In-app probe result

A real app socket (included in VPN) to 1.1.1.1:443 times out from 10.10.10.10;
TUN receives no IPv4 SYN. Route table has default dev tun0. Bridge/handshake
is not reached. Next focus: why IPv4 packets do not appear on the TUN fd
(read/poll/forwarding), before any desync work.

## Route vs reader

Route table is correct (`default dev tun0`, src 10.10.10.10), but IPv4 SYN
still does not appear in TUN read logs. Focus is now TUN fd read/poll or
VpnService forwarding, not establishTunnel builder (same builder as hev).

## All-in-one diagnostic result

Builder, route, fd flags, netstack protocols and protect are all correct.
The only missing link is IPv4 delivery to the TUN reader; smoltcp never sees
an IPv4 packet, so interface setup cannot be the cause. No host pass/parity.

## Poll result

Poll wakes for the initial IPv6 RS, then no IPv4 readiness arrives; in-app TCP
probe times out from 10.10.10.10. All engine-side checks are clean, so this is
an Android VpnService/kernel IPv4 delivery issue for this fd, not a smoltcp or
bridge bug. No host/parity.

---

**Superseded 2026-12-16 (legacy removal commit `bc57012`, ADR-0014):** ciadpi/ByeDPI has been removed; there is no `engine.native=false` switch and no runtime ciadpi fallback. Current path: `app -> VpnService -> hev -> RustRoute`. See `REPORT-SUCCESSOR.md`, `STATE.md`, and `RELEASE-FACTS.md` (repo root). Original text above is historical.
