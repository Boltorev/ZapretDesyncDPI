# ОТЧЁТ — Stage 5 CLOSED (blocked by resource) + one OOB/fake sweep

**commit:** `9995e02`/`12e2172` Gate 1 debug + docs, plus current docs commit (see git log)  
**Вердикт:** Stage 5 **CLOSED — blocked by resource (no owner endpoint)**. No Stage 5 code. No `2.0.5` released.

## 1. Gate 1 / resource

Owner has no generic SOCKS5/HTTP CONNECT endpoint. No endpoint was invented,
no server started, no public proxy used, Telegram MTProto untouched.

`DebugTlsHttpReceiver` supports debug-only `socks5`, `http_connect`, and `ip`
pinning; debug build successful. Upstream test not run because endpoint absent.

## 2. Limited no-server sweep (one run, then stopped)

Mobile LTE, Wi-Fi off, VPN on. Debug configs only; no new code.
Actual planner config from `DebugSwap`:

```
hosts=default=[] hosts=[".x.com=[\"oob\"]", ".ytimg.com=[\"oob\"]"]
hosts=default=[] hosts=[".x.com=[\"fake\"]", ".ytimg.com=[\"fake\"]"]
hosts=default=[] hosts=[".x.com=[\"oob\", \"fake\"]", ".ytimg.com=[\"oob\", \"fake\"]"]
```

Results (`socks_probe`, 1 run, 2 attempts/ATYP; control `example.com`):

| Strategy | x.com | i.ytimg.com | control example.com |
|---|---|---|---|
| oob | 0/2 | **2/2 HTTP 404** | ok |
| fake(TTL=8, payload 00) | 0/2 | 0/2 | ok |
| oob+fake | 0/2 | 0/2 | ok |

`i.ytimg.com` OOB details: TLS succeeded, HTTP response was **404** for the
probe path `/vi/abc/0.jpg`; this is a candidate for a future local 2.0.5, but
preview rendering/HTTP 200 is **not** proven. `x.com` did not pass any strategy.
The sweep was stopped after this single run.

## 3. Verdict

- x.com: no local strategy passed.
- i.ytimg.com: OOB is a candidate (HTTP response), not a released fix.
- Stage 5: CLOSED by resource; Gate 1 not verified.
- No `2.0.5` release on this evidence.

## 4. Tests

```
cargo test --workspace --offline -j 1
```

`dpi-core: 83 passed; dpi-sim: 39 passed; total: 122 passed; 0 failed.`
No tests deleted/weakened; planner/primitive code unchanged.

## 5. Raw evidence

- [`egress-oob.json`](reports/pmtud-mss/egress-oob.json)
- [`egress-fake.json`](reports/pmtud-mss/egress-fake.json)
- [`egress-oobfake.json`](reports/pmtud-mss/egress-oobfake.json)
- [`egress-debugswap.log`](reports/pmtud-mss/egress-debugswap.log)
- [`verdict.json`](reports/pmtud-mss/verdict.json)

## 6. Docs debts

- REPORT-CONNECTIVITY/REPORT-THUMBNAILS/REPORT-SUCCESSOR point to `RELEASE-FACTS.md` and latest v2.0.4.
- Superseded notes (date, `bc57012`, ADR-0014, RELEASE-FACTS/SUCCESSOR) are in Stage 3 §7, Stage 4 §4, ADR-stage4-tun, ADR-quic-udp-path.
- RISKS R-011/R-013/R-019 updated; R-004..R-010/R-012..R-018 corrected.
- STATE: Stage 5 CLOSED (resource), latest v2.0.4, 122 tests.

## 7. Release

**No 2.0.5.** Latest published is v2.0.4. Any future release must include all
limitations: X on LTE, i.ytimg previews, DNS residue, Stage 4 deferred,
Stage 5 closed.

## 8. Stop

**ОСТАНОВКА.** Resume Stage 5 only after the owner supplies a generic
SOCKS5/HTTP CONNECT endpoint; no further local endpoint/proxy invention.
