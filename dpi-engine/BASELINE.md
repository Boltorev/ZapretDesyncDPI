# BASELINE — ciadpi/hev, retrospective

**Status: Stage 0 ЗАКРЫТ с caveats.** Живой baseline снят 2026-12-10 на Xiaomi
22071212AG (Android 15), Wi-Fi и cellular. Мобильный QUIC Initial перенесён в
Stage 4; download-stall — критерий Stage 2; реальный v2 не требуется.
Ретроспективная часть ниже оставлена как исторический контекст.

Raw data: [`baseline/retrospective.json`](baseline/retrospective.json).
Extractor: [`tools/baseline_from_logs.py`](tools/baseline_from_logs.py).

## 1. Conditions

| Field | Value |
|---|---|
| Evidence | 7 `zapret-log-*.txt` reports, deduplicated to **6 sessions** |
| Deduplication | key `(version, model, startedAt)`; kept the larger capture of two 0.9.1 reports from the same session 77 s apart |
| Devices | Xiaomi 22071212AG (Android 15), Xiaomi 25069PTEBG (Android 16), Samsung SM-A556E (Android 14) |
| Networks | Wi-Fi and cellular, mixed across reports |
| App versions | 0.5.4, 0.6.5, 0.7.1, 0.7.3.2, 0.7.4.3, 0.7.4.4, 0.9.1 |
| Engine | ciadpi + hev-socks5-tunnel, SOCKS5 on 127.0.0.1 (1080 or dynamic) |
| Live ADB | no |
| TTFB split | not present in the reports; `null` |
| Instrumented downtime | not measured; AppLog one-second samples are not used |

## 2. Method

1. `AppLog` lines `SOCKS-host TLS probe ... -> OK`,
   `SOCKS-host HTTP probe ... -> HTTP <code>` and
   `SOCKS-host probe ... failed: <TYPE>` are counted per host.
2. **Transport success** = TLS handshake completed and at least one application
   byte received. HTTP 2xx/3xx/4xx are transport success. Only 5xx and missing
   application bytes are target failures. HTTP 4xx is a **subset** of success,
   not a separate outcome bucket.
3. `ciadpi` `new conn`, `host:`, `close ... recv:` are correlated by fd to
   estimate volume and no-data closes. This is a lower-bound proxy, not a
   reliable success metric.
4. `not resolved:`, `recv: Connection reset by peer`,
   `split cancel: pos=0--1`, `Network is unreachable`, `ECONNREFUSED`,
   `io timeout` are counted globally and, where an fd is available, per host.
5. The one `ECONNREFUSED` probe line pointing at `127.0.0.1:42963` is
   `LocalProxyRefused`, not a strategy failure. It is counted explicitly.
6. AppLog restart samples are retained as historical context only; they have
   1 s granularity and are not the downtime metric.

Reproduce:

```
python tools/baseline_from_logs.py C:\Users\heads\Desktop\zapretByeDPI baseline
```

Actual output:

```
raw_logs=7 unique_logs=6 deduplicated_sessions=1 hosts=201
totals={'ciadpi_start_events': 16, 'ciadpi_stop_events': 25,
        'ciadpi_new_conn': 2303, 'ciadpi_host_lines': 1509,
        'dns_failures': 58, 'ciadpi_reset_lines': 33, 'split_cancel': 74}
```

## 3. Outcome partition (must sum to 185)

| Outcome | Count | Share |
|---|---:|---:|
| Transport success | **154** | **83.24%** |
| — of which TLS OK, no HTTP code | 55 | 29.73% |
| — of which HTTP 200 | 61 | 32.97% |
| — of which HTTP 4xx (success subset) | 38 | 20.54% |
| Timeout | 23 | 12.43% |
| Reset | 7 | 3.78% |
| LocalProxyRefused (`ECONNREFUSED 127.0.0.1:42963`) | 1 | 0.54% |
| TargetRefused | 0 | 0% |
| Other | 0 | 0% |
| **Total** | **185** | **100%** |

The previous `93+23+7+61=184` partition was wrong for two reasons:

* 61 `HTTP 200` lines were dumped into the error bucket; they are transport
  success. This is why the old table looked like "61 5xx".
* one `IO ConnectException ... ECONNREFUSED (127.0.0.1:42963)` line had no
  explicit category and was silently dropped.

Success decomposition must add up:

```
154 = 55 TLS OK/no HTTP + 61 HTTP 200 + 38 HTTP 4xx
```

Raw HTTP status codes in the six unique sessions:

```
200: 61
404: 38
5xx: 0
```

There are **no raw 5xx lines** in this corpus. The review's "5 raw 5xx lines"
hypothesis does not match the files; the 61 lines are `HTTP 200`, not 5xx.
Therefore no 503-substitution/injection check is possible from this corpus.
The correct separate metrics are:

* **transport success** = 154/185 = 83.24%;
* **service health signal** = timeouts 23, resets 7, local proxy refusal 1;
* no 5xx target pages, so no evidence of a censored 503 page.

## 4. Aggregate metrics

| Metric | Value | Note |
|---|---:|---|
| App-level probes | 185 | `SOCKS-host` canaries after dedupe |
| Transport success | 154 (83.24%) | TLS + application bytes |
| HTTP 200 | 61 | transport success |
| HTTP 4xx | 38 (20.54%) | success subset, mostly `api.x.com` 404 |
| HTTP 5xx | 0 | none in the corpus |
| Timeout | 23 (12.43%) | `TIMEOUT SocketTimeoutException` |
| Reset | 7 (3.78%) | `RESET SSLHandshakeException` |
| LocalProxyRefused | 1 (0.54%) | `ECONNREFUSED 127.0.0.1:42963` |
| TargetRefused | 0 | no target-port refusal in the app probes |
| DNS failures in ciadpi | 58 | `not resolved:` lines |
| ciadpi reset lines | 33 | `recv: Connection reset by peer` |
| `split cancel: pos=0--1` | 74 | non-TLS auto=torst heuristic |
| ciadpi new connections | 2303 | includes DNS-over-TLS and ambient traffic |
| ciadpi host lines | 1509 | parsed ClientHello/host |
| ciadpi start / stop events | 16 / 25 | includes probe processes |
| Historical restart samples | 10 | 1 s resolution; not accepted |
| TTFB split | **not measured** | 4 fields defined in `socks_probe.py` |
| Instrumented downtime | **not measured** | no device; 10 ms monitor ready |

The old p50=0 downtime number is removed. A 0 ms sample from one-second AppLog
timestamps cannot distinguish a hot swap from a failed measurement.

## 5. Per-host baseline

Counts are exact from the parsed reports; percentages are `count / attempts`.

| Host | Probes | Success | 200 | 404 | Timeout | Reset | LocalProxy | Success rate | RST share | ciadpi host lines |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `api.x.com` | 47 | 43 | 5 | 38 | 3 | 0 | 1 | 91.49% | 0% | 163 |
| `youtubei.googleapis.com` | 49 | 48 | 48 | 0 | 1 | 0 | 0 | 97.96% | 0% | 154 |
| `discord.com` | 46 | 27 | 25 | 0 | 15 | 4 | 0 | 58.70% | 8.70% | 191 |
| `abs.twimg.com` | 36 | 36 | 36 | 0 | 0 | 0 | 0 | 100% | 0% | 110 |
| `gateway.discord.gg` | 5 | 0 | 0 | 0 | 2 | 3 | 0 | 0% | 60.00% | 12 |
| `redirector.googlevideo.com` | 2 | 0 | 0 | 0 | 2 | 0 | 0 | 0% | 0% | 60 |
| `pbs.twimg.com` | 0 | 0 | 0 | 0 | 0 | 0 | 0 | n/a | n/a | 81 |

What this shows:

* `api.x.com` is a reachable target returning mostly 404; 38 of 43 successes are
  4xx. Counting 404 as a failure previously made this host look broken.
* `youtubei.googleapis.com` is 97.96% successful; `redirector.googlevideo.com`
  is 0/2, so API and media must not share one per-domain verdict.
* `discord.com` is 27/46 (58.70%): 25 HTTP 200, 15 timeouts, 4 resets.
  `gateway.discord.gg` is 0/5 with 60% RST.
* `abs.twimg.com` is 36/36 HTTP 200: transport success, not a failure.
* DNS failures (58) are still not attributable to a strategy.

## 6. Live baseline — 2026-12-10

**Baseline profile: `PER_HOST_YT` pinned preset, Xiaomi 22071212AG (Android 15),
Wi-Fi and cellular, app 0.9.30 debug, manual mode.** Device serial
`FIHELJQW5L6DQCOV`. The app was put into manual mode so auto-rotation could not
change the port mid-pass.

Per-host **runtime** rules actually applied by `PER_HOST_YT` in this build
(taken from the `Кандидат ... runtime:` log, not from the diagnostic header):

Global groups in the literal runtime line, in order:

1. `-i 127.0.0.1 -p <session> -x 1 --protect-path ... -X -V 443`
2. `-K u -a 11 -l .../quic_initial.bin --auto=none -V 443` — QUIC fake, UDP
3. `-K t -V 443 --auto=none -V 443` — TCP exclusions group
4. per-host groups below

Per-host **runtime** rules (from the literal 0.9.30 `Кандидат ... runtime:` line):

| Host | Runtime rule | Observed `m:` |
|---|---|---|
| `api.x.com` | `-o 3+s` | `DESYNC_OOB` |
| `youtubei.googleapis.com` | `-o 3+s` | `DESYNC_OOB` |
| `discord.com` | `-o 3+s` | `DESYNC_OOB` |
| `pbs.twimg.com` | `-o 3+s` | `DESYNC_OOB` |
| `redirector.googlevideo.com` | explicit `-s 1+s -d 1+s` | one non-empty `DESYNC_SPLIT` + zero-length `DESYNC_DISORDER` |
| `abs.twimg.com` | `-o 3+s` | not measured in this pass; earlier pass had DISORDER, do not mix |
| `googlevideo.com` (suffix group) | `-s 1` | present, but not effective for redirector in this run |

`-K t` is the TCP exclusions group; `-K u` is the QUIC fake group. Both are
present; the earlier BASELINE line claiming only `-K t` was incomplete.

Fresh isolated probe (`redirector-mode-fresh`) produced:
`split pos=0-131 (131), m: DESYNC_SPLIT` then
`split pos=131-131 (0), m: DESYNC_DISORDER`. The second is zero-length; if only
non-empty splits are counted, this looks like "one split" and could be misread
as `-s 1`. The literal runtime has both `-s 1+s` and `-d 1+s`, and the observed
zero-length DISORDER is exactly the `-d 1+s` operation. The explicit group is
effective in this 0.9.30 run; the `googlevideo.com -s 1` suffix group is present
but does not override it. The diagnostic header was stale (`-s 1` for pbs);
runtime pbs is `-o 3+s`.

Manual button run (required once):

```
16:46:16.321 I/Zapret/MainActivity: Пользователь нажал «Выключить»
16:46:16.985 I/Zapret/VpnService: VPN остановлен
```

Each network has three passes; each pass probes every host with both
`ATYP=ipv4` and `ATYP=domain`, three attempts per ATYP (18 attempts/host).

### Wi-Fi

| Host | Success | Rate | TTFB p50 | IPv4 | Domain |
|---|---:|---:|---:|---:|---:|
| `api.x.com` | 18/18 | 100% | 531.28 ms | 9/9 | 9/9 |
| `youtubei.googleapis.com` | 16/18 | 88.89% | 496.14 ms | 8/9 | 8/9 |
| `discord.com` | 18/18 | 100% | 420.94 ms | 9/9 | 9/9 |
| `pbs.twimg.com` | 0/18 | 0% | — | 0/9 | 0/9 |
| `redirector.googlevideo.com` | 0/18 | 0% | — | 0/9 | 0/9 |
| **Total** | **52/90** | **57.78%** | | | |

### Cellular

| Host | Success | Rate | TTFB p50 | IPv4 | Domain |
|---|---:|---:|---:|---:|---:|
| `api.x.com` | 10/18 | 55.56% | 629.23 ms | **1/9** | **9/9** |
| `youtubei.googleapis.com` | 0/18 | 0% | — | 0/9 | 0/9 |
| `discord.com` | 18/18 | 100% | 500.02 ms | 9/9 | 9/9 |
| `pbs.twimg.com` | 0/18 | 0% | — | 0/9 | 0/9 |
| `redirector.googlevideo.com` | 0/18 | 0% | — | 0/9 | 0/9 |
| **Total** | **28/90** | **31.11%** | | | |

The ATYP split is material: on cellular `api.x.com` works 9/9 via domain but
only 1/9 via IPv4. That is the per-IP/per-address-family problem, not a
per-domain problem.

### Restart measurement

Debug-only broadcast (`com.zapret.byedpi.DEBUG_RESTART`) triggered one
`ACTION_RESTART` while a 10 ms listener monitor and a throttled `x.com/settings`
download were running:

```
monitor: samples=798, failures=1, first_failure_ms=3449.08,
         recovered_ms=3961.77, downtime_ms=512.69
download: bytes_total=325510, chunks=93, max_gap_ms=771.30,
          stalled_after_ms=100.75, error=null
```

The listener gap is 512.69 ms. The byte counter did not stop, which is the
desired Stage-2 direction, but 325 KB could have been socket-buffered; this is
not yet an unambiguous proof of a continuous on-wire stream. Keep the caveat.

### pbs.twimg: literal one-flag A/B

The earlier `PER_HOST_YT` vs `OOB3` comparison was **confounded**: OOB3 lacks
`-K u`/`-K t`/`-H` groups, so it changed more than `--auto`.

Two literal A/Bs, one Wi-Fi window:

| Preset | auto | attempts | success |
|---|---|---:|---:|
| `PER_HOST_YT` | none | 18 | **0** |
| `PER_HOST_YT_AUTO_TORST` | torst | 18 | **0** |
| `OOB3` (same window) | torst | 18 | **18** |

Conclusion: **auto alone does not explain pbs** (0/18 both). The window is not
the cause: OOB3 passes in the same window. Preset-sensitive is real, but the
active variable is the pbs rule/group set, not auto. Caveat: when a manual
preset fails its own YouTube probe, the app launches fallback `PER_HOST_YT`
(`auto=none`), so the 0/18 arms are not a clean isolated preset measurement.
pbs is therefore **removed from the resolver gate**; the deterministic oracle
table is the gate. Exact option bisect is still open.
Details: `baseline/ab-pbs-window/SUMMARY.md`.

`pbs.twimg.com` runtime is `-o 3+s`; `redirector.googlevideo.com` remains 0/18.
Details: `baseline/ab-pbs-literal/SUMMARY.md`.

## 7. Known limitations after close

* No mobile-browser QUIC Initial; deferred to Stage 4.
* No real QUIC v2 Initial; synthetic parser coverage only.
* No 5xx page in the corpus, so no injection/censorship-page check.
* Restart download byte counter did not stop, but 325 KB could be socket
  buffered; this is a Stage-2 criterion, not a Stage-0 blocker.
* No per-IP matrix, only per-ATYP. `api.x.com` on cellular is 1/9 via IPv4 and
  9/9 via domain.
* No control for carrier/ISP changes beyond one Wi-Fi and one cellular session.
* No phone pcap.

## 8. Post-close backlog

1. Mobile Chrome QUIC Initial capture -> Stage 4.
2. Restart download with `SO_RCVBUF=4096`, body >8 MB, shared timeline -> Stage 2.
3. Optional real v2 Initial.
4. Keep `probe.json`, `verdict.json`, `live-summary.json` as Stage-0 evidence.

Stage 0 verdict: **ЗАКРЫТ с caveats** (not "НЕ ЗАКРЫТ").


## Stage 5 proxy egress

No proxy measurements were taken: Gate 0 found the existing WS proxy is
Telegram-only MTProto, so no generic per-host egress route exists to benchmark.
