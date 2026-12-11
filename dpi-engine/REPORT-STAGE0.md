# ОТЧЁТ — ЭТАП 0: живой baseline и остаточные блокеры

commit: `ec16098` | diffstat: 42 файла, +5019 строк, -100 строк (Stage 0 close + Stage 1 core)  
Базовая точка 0.9.30: commit `3cd7945`, tag `stage0-baseline-2026-12-10`  
Debug-only restart receiver: branch `live-probe`, commit `eaf4e59` (не в release)  
Вердикт этапа: **ЗАКРЫТ с caveats**. Мобильный QUIC Initial перенесён в Stage 4,
реальный v2 не требуется (синтетики достаточно), download-stall — критерий
Stage 2. Живой baseline, ручной прогон, три пасса/хост на Wi-Fi и cellular
зафиксированы.

## 1. Что сделано в этот прогон

| Пункт | Статус | Факт |
|---|---|---|
| Устройство | done | Xiaomi 22071212AG, Android 15, serial `FIHELJQW5L6DQCOV`, app 0.9.30 debug |
| Wi-Fi, 3×на хост | done | 3 harness-пасса, 90 попыток, 52 успеха (57.78%) |
| Cellular, 3×на хост | done | 3 прямых пасса, 90 попыток, 28 успехов (31.11%) |
| Ручной прогон кнопки | done | 16:46:16.321 `Пользователь нажал «Выключить»`; 16:46:16.985 `VPN остановлен` |
| TTFB split | done | `t_socks`, `t_dns`, `t_tls_first_byte`, `t_first_app_byte` в каждом attempt |
| Port autodetect | done | приложение уходило на 1080/41095/37663/45443; harness определял фактический |
| Monitor downtime | done | 512.69 мс |
| Continuous download | partial | 325510 байт, 93 chunk, max gap 771.30 мс; сокет-буфер нельзя исключить |
| Debug restart | done | broadcast receiver в `src/debug`, не в release |
| Mobile QUIC | **not done** | нужен packet path с телефона/эмулятора Chrome |

## 2. Живой baseline

### Wi-Fi

| Host | Success | TTFB p50 | IPv4 | Domain |
|---|---:|---:|---:|---:|
| `api.x.com` | 18/18 = 100% | 531.28 ms | 9/9 | 9/9 |
| `youtubei.googleapis.com` | 16/18 = 88.89% | 496.14 ms | 8/9 | 8/9 |
| `discord.com` | 18/18 = 100% | 420.94 ms | 9/9 | 9/9 |
| `pbs.twimg.com` | 0/18 = 0% | — | 0/9 | 0/9 |
| `redirector.googlevideo.com` | 0/18 = 0% | — | 0/9 | 0/9 |
| **Итого** | **52/90 = 57.78%** | | | |

### Cellular

| Host | Success | TTFB p50 | IPv4 | Domain |
|---|---:|---:|---:|---:|
| `api.x.com` | 10/18 = 55.56% | 629.23 ms | **1/9** | **9/9** |
| `youtubei.googleapis.com` | 0/18 = 0% | — | 0/9 | 0/9 |
| `discord.com` | 18/18 = 100% | 500.02 ms | 9/9 | 9/9 |
| `pbs.twimg.com` | 0/18 = 0% | — | 0/9 | 0/9 |
| `redirector.googlevideo.com` | 0/18 = 0% | — | 0/9 | 0/9 |
| **Итого** | **28/90 = 31.11%** | | | |

Ключевой факт: на cellular `api.x.com` через **domain** 9/9, через **IPv4**
1/9. Это ровно тот per-IP/address-family класс, который старый per-domain
autopilot не различает. `discord.com` 18/18 на обоих ATYP.

### Restart

Debug-broadcast `ACTION_RESTART` во время 10 мс listener monitor и throttled
`x.com/settings` download:

```
monitor: failures=1, first_failure_ms=3449.08, recovered_ms=3961.77,
         downtime_ms=512.69, samples=798
download: bytes_total=325510, chunks=93, max_gap_ms=771.30,
          stalled_after_ms=100.75, error=null
```

Monitor даёт 512.69 мс. Счётчик байт не остановился, но 325 KB могли быть
прочитаны из сокет-буфера; это не доказательство непрерывного on-wire потока.
Для Stage 2 нужен target, который заведомо больше буфера, либо запись на wire.

## 3. Caveats, зафиксированные при закрытии

1. **Мобильный QUIC Initial** перенесён в Stage 4. Chrome desktop (8 real
   Initial, client→server) принят как Stage-0 корпус; мобильный capture не
   требуется для закрытия Stage 0.
2. **Реальный QUIC v2 Initial** не требуется; v2 покрыт синтетическим
   unit-тестом, реальный v1 — сценарием D.
3. **Download-stall** перенесён в критерии Stage 2: нужен общий монотонный
   timeline, `SO_RCVBUF=4096`, тело >8 MB без client-side throttling.
4. **5xx injection-check невозможен**: в корпусе 0 сырых 5xx, 61 — HTTP 200,
   38 — HTTP 404. Подставной 503-страницы нет.

## 4. Проверки, которые уже зелёные

```
cargo test --all-targets
# 35 unit + 1 no-panic + 3 scenario = 39 passed, 0 failed

cargo fmt --check              exit 0
cargo clippy --all-targets -- -D warnings   exit 0
VERDICT: 14/14 scenarios passed, 0 failed
```

Scenario N: `verdict=ERROR` для неверного порта, матрица PASS.
Scenario C: verbatim ECONNREFUSED 16:02:57, `service_counter=false`.

## 5. Tag, fresh checkout, .so/keystore

`git status --porcelain` на 0.9.30 пуст на `stage0-baseline-2026-12-10`.
Fresh `git worktree` тега собрался:

```
BUILD SUCCESSFUL in 4m 28s
48 actionable tasks: 48 executed
```

`.gitignore` не содержит `.so`/keystore-паттернов. Два
`jniLibs/*/libtgwsproxy.so` отслеживаются намеренно; `.keystore`/`.jks` нет.

## 6. Партиция 185 и 5xx

```
Transport success 154
  TLS OK, no HTTP  55
  HTTP 200         61
  HTTP 4xx         38 (success subset)
Timeout            23
Reset               7
LocalProxyRefused   1
TargetRefused       0
Other               0
TOTAL             185
```

Transport success = 154/185 = **83.24%**. Сырые коды: `200:61`, `404:38`,
`5xx:0`. Строки «5 сырых 5xx» в файлах нет; 61 — это 200. Проверка инъекции
503 по этому корпусу невозможна. HTTP 4xx — подмножество success, не отдельная
строка.

## 7. Code inventory

Tracked text: **28797** строк (включая live-evidence); source/prose only **8652**
строк, `crates/dpi-core` — **1880**. Top-5:

| File | Lines |
|---|---:|
| `baseline/retrospective.json` | 6386 |
| `baseline/live-restart-active/restart_monitor.json` | 4018 |
| `reports/verdict.json` | 1230 |
| `baseline/live-cellular-a/probe.json` | 780 |
| `baseline/live-cellular-b/probe.json` | 779 |

Dead code: `cargo clippy --workspace --all-targets -- -D warnings` exit 0.

## 8. Post-close backlog (не блокирует Stage 0)

1. Мобильный Chrome QUIC Initial — Stage 4.
2. Restart-download с общим timeline, `SO_RCVBUF=4096`, телом >8 MB — Stage 2.
3. Реальный v2 Initial не требуется; synthetic unit-test достаточен.
4. Stage 1: `dpi-core`, replay-лог, QUIC Initial decrypt RFC 9001, fuzz.

## 9. Состояние репозиториев

- `dpi-engine`: `master`, Stage-0/1 review commit (см. `REPORT-STAGE1.md`),
  рабочее дерево чистое.
- `ZapretByeDPI`: `live-probe` `60a3a47` (debug receiver + runtime-args log);
  tag `stage0-baseline-2026-12-10` -> чистый `3cd7945`; release не содержит
  debug receiver.
- Ничего не пушилось.

## 10. Риски

- Debug receiver в `src/debug` не попадёт в release, но требует дисциплины при
  сборке.
- Живой cellular-прогон показал 31.11% transport success: baseline слабый,
  особенно YouTube/redirector. Это не улучшение движка, а факт сети/стратегии.
- Download test с буфером может создать ложное впечатление, что ротация не
  рвёт поток. Не считать его доказательством Stage 2.

## 11. Stage 1 — закрыт

`dpi-core` реализован: Tokio SOCKS5/relay/server, TLS parser + TCP reassembly,
TOML-стратегии, split/disorder/oob/fake/tlsrec, taxonomy, tracing, backoff,
replay-лог ADR-0009, QUIC Initial decrypt RFC 9001, fuzz target.
ASan/libFuzzer выполнен на MSVC: short 498 523 runs, long 2 213 512 runs,
0 crashes; cmin-корпус 168 файлов. Матрица симулятора — CI-гейт.
Stage 1 **ЗАКРЫТ**; Stage 2 начат (`tls::resolve_sni_offset`,
`HotSwapRouter`). См. `REPORT-STAGE1.md`.

## Приложения

- `baseline/live-summary.json` — сводка Wi-Fi/cellular.
- `baseline/live-wifi-1..3/probe.json`, `verdict.json`.
- `baseline/live-cellular-a..c/probe.json`.
- `baseline/live-restart-active/restart_monitor.json`, `restart_download.json`.
- `baseline/live-manual-button.txt` — ручное нажатие.
- `reports/verdict.json`, `reports/test-output.txt`, `reports/clippy.txt`.
