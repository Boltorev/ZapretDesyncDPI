# ОТЧЁТ — ЭТАП 2: ЗАКРЫТ (с caveats)

**Вердикт: ЭТАП 2 ЗАКРЫТ.**

БЛОКЕР 1 (нативный путь/OOB), БЛОКЕР 2 (hot-swap), БЛОКЕР 3 (нативный
селектор правил), БЛОКЕР 4 (регрессия Wi-Fi + cellular) закрыты.
Caveats — в секции 7.

---

## 1. БЛОКЕР 1 — RESOLVED: нативный путь для заблокированных хостов

### ROOT CAUSE FOUND — OOB split byte was dropped

Сравнение с ciadpi.log (OOB3, pbs.twimg.com):

```
split: pos=0-128, m: DESYNC_OOB
send: pos=128-517
```

ciadpi после urgent-байта отправляет нормальный suffix **с позиции split**,
поэтому исходный байт остаётся в потоке. Native до фикса:

```
send(len=129, oob=true)
send(len=388, oob=false)   # suffix начинался с pos+1 — байт потерян
```

Один потерянный байт делал TLS-запись невалидной; отсюда timeout и редкий
`SSLEOFError: UNEXPECTED_EOF_WHILE_READING`.

**Фикс:** `writer::write_raw_segments` вызывает
`send_oob(prefix, &segment.data)`; `LiveTransport::send_oob` отправляет
`prefix + 'a'` одним `MSG_OOB`, затем полный suffix с исходным байтом.

| Host | До | После |
|---|---:|---:|
| api.x.com | timeout | ok |
| pbs.twimg.com | 0/4 | 4/4 |
| pbs повторно (3 прогона) | — | **6/6** |

`SSLEOFError`: 0/6 после фикса. Артефакты:
`baseline/native-original-byte.json`, `baseline/native-fixed-oob-r3.json`,
`baseline/ciadpi-ref-send-trace.txt`.

Старые ошибочные наблюдения: «pbs timeout» — RESOLVED; «OOB byte 'a' ломает
TLS» — RESOLVED (a — urgent-байт, original остаётся в потоке);
TCP_NODELAY/коалесинг корнем не были.

---

## 2. БЛОКЕР 2 — ЗАКРЫТ: hot-swap live

Один прогон: native listener 1080, локальный 12 МБ HTTP source,
`SO_RCVBUF=4096`, монитор каждые 20 мс, swap через `nativeUpdateConfig`
(debug broadcast) на ~6 с.

```
download_bytes:      12 583 070   (>8 МБ)
bytes_after_swap:     6 029 312   (established connection survived)
chunks:               211
download_max_gap_ms:  76.12
monitor_samples:      684       (same 684 samples in restart_monitor.json)
monitor_failures:     0
downtime_new_conn:    0 ms      (failures=0)
max_connect_latency:  30.83 ms  (это latency, НЕ downtime)
baseline:             512.69 ms (отдельная величина для сравнения)
```

Установленная загрузка пережила смену стратегии; новых соединений с отказом
нет. **Downtime новых соединений = 0** (0/684 отказов), 30.83 мс — худшая
latency одного connect. В более раннем прогоне был port transition
1080→1081: `new_ok=true`, 53.75 мс, downtime 0.

Caveat: swap — `nativeUpdateConfig`, не OS-рестарт; источник локальный
синтетический. Артефакты: `reports/hotswap-summary.json`,
`reports/restart_monitor.json`, `reports/restart_download.json`.

---

## 3. БЛОКЕР 3 — ЗАКРЫТ: нативный селектор правил

### Конфиг нативного движка

`nativeConfigHosts` после `nativeUpdateConfig`:

```
default=["split"]
hosts=["redirector.googlevideo.com=[\"split\", \"disorder\"]",
       "googlevideo.com=[\"split\"]"]
```

### Нативный trace Wi-Fi

Файл `reports/native-rule-wifi.txt`:

```
lastRule=rr1---sn-c5p35a-p3ue.googlevideo.com -> googlevideo.com
       | target redirector.googlevideo.com -> redirector.googlevideo.com [split+disorder]
```

### Нативный trace cellular

Файл `reports/native-rule-cellular.txt`:

```
lastRule=target redirector.googlevideo.com -> redirector.googlevideo.com [split+disorder]
```

Это native trace применённого правила: redirector получает **SPLIT+DISORDER**,
suffix — **только SPLIT**. Не OOB и не default.

### Живой результат и расхождение

`redirector.googlevideo.com`: 0/2 live, 0/18 Wi-Fi. Хост не проходит TLS, но
правило применяется — trace выше.

Важно: **cellular 18/18 в B4 получен на default OOB3**, не на explicit
SPLIT+DISORDER. Это не паритет по правилу, а другое объяснение успеха;
зафиксировано как расхождение. С explicit-правилом redirector live = 0/2.
B3 закрыт по нативному trace селектора, а не по success.

### Unit

- `native_config_selects_explicit_redirector_group`
- `native_config_suffix_group_is_split_only`
- `explicit_group_before_suffix_wins_in_literal_order`

Все зелёные; проверяют конфиг, а не только IndexMap. Терминология:
реализован **per-host literal order**; глобальные `-K u`/`-K t` не входят в
Primitive-набор и здесь не заявляются.

---

## 4. БЛОКЕР 4 — ЗАКРЫТ: Wi-Fi + cellular

3 пасса × 2 ATYP × 3 попытки = **18/хост**, native OOB3, pbs и redirector
отдельно.

### Wi-Fi

| Host | Transport |
|---|---:|
| pbs.twimg.com | **18/18** |
| redirector.googlevideo.com | **0/18** |
| api.x.com | **18/18** |
| youtubei.googleapis.com | **17/18** |
| discord.com | **18/18** |
| **Итого** | **71/90** |

Цель Wi-Fi >=52/90 — выполнена.

### Cellular (LTE)

| Host | Transport |
|---|---:|
| pbs.twimg.com | **18/18** |
| redirector.googlevideo.com | **18/18** (default OOB3) |
| api.x.com | **12/18** |
| youtubei.googleapis.com | **5/18** |
| discord.com | **18/18** |
| **Итого** | **71/90** |

Цель cellular >=28/90 — выполнена.

### Сравнение с базлайном ciadpi

- ciadpi OOB3: api.x.com ok, pbs 4/4 в том же окне.
- `BASELINE live-cellular`: redirector **0/18**.
- Native cellular (default OOB3): redirector 18/18; это улучшение относительно
  baseline, но **не** заслуга explicit-правила B3.
- Wi-Fi redirector native 0/18 — совпадает с baseline 0/18.
- Полный 90/90 OOB3-baseline на обоих режимах не снимался; это caveat.

Артефакты: `baseline/gate-wifi-summary.json`,
`baseline/gate-cellular-summary.json`, `baseline/gate-*-pass*.json`.

---

## 5. ANR — RESOLVED

Полный bugreport: `/data/anr/anr_2026-12-10-22-47-04-201`:

```
Subject: Context.startForegroundService() did not then call
Service.startForeground(): ...ZapretVpnService...

"main" prio=5 tid=1 Native
  __epoll_pwait
  android::Looper::pollOnce
  android.os.Looper.loop
```

Main thread был idle; ANR — 5-секундный FGS-дедлайн. Native-ветка
возвращалась до `startForegroundOrFail()`. Фикс: foreground вызывается сразу
после `DnsResolver.clear()`, до native/strategy; поздний дубль удалён.
`LogExporter.write` дополнительно `suspend` + `Dispatchers.IO`.

Проверка: 3×10 с — `anr=0`; экспорт отчёта 614 776 байт — `anr=0`;
example.com/www.google.com native — 4/4, без ANR. Артефакты:
`reports/anr-foreground-service.txt`, `reports/anr-check.txt`,
`reports/report-export-anr.txt`, `baseline/native-anr-smoke-fixed.json`.

---

## 6. Тесты и CI

```
dpi-core: 45 unit + 19 integration = 64
dpi-sim:  35 unit + 1 no-panic + 3 scenarios = 39
TOTAL:    103 passed, 0 failed
```

Три новых теста:

- `strategy::tests::native_config_selects_explicit_redirector_group`
- `strategy::tests::native_config_suffix_group_is_split_only`
- `hotswap::tests::switched_strategy_is_used_by_next_connection_only`

Свежий список: `reports/stage2-tests-all.txt` (64).
CI: `reports/ci-run.txt` — fmt/clippy/test/simulator/hygiene, exit 0.

---

## 7. Caveats

1. B2: swap — `nativeUpdateConfig`, не OS-рестарт; источник локальный 12 МБ.
   Downtime новых соединений 0; 30.83 мс — max connect latency, не downtime.
2. B3: нативный trace подтверждает **применение** explicit SPLIT+DISORDER на
   Wi-Fi и cellular, но сам redirector не проходит TLS (0/2). Cellular 18/18
   в B4 был получен default OOB3, не explicit-правилом; это расхождение,
   а не доказательство успеха explicit-группы.
3. B4: Wi-Fi и cellular — 71/90 каждый; pbs 18/18; redirector Wi-Fi 0/18,
   cellular 18/18 на default OOB3. Полный 90/90 baseline ciadpi не снимался.
4. Гейт: 5 хостов × 18 попыток; расширение списка не выполнялось.

---

## 8. Артефакты и репозитории

- `REPORT-STAGE2-final.md` — этот отчёт.
- `reports/hotswap-summary.json`, `reports/restart_monitor.json`,
  `reports/restart_download.json`.
- `baseline/gate-wifi-summary.json`,
  `baseline/gate-cellular-summary.json`.
- `reports/native-rule-wifi.txt`, `reports/native-rule-cellular.txt`.
- `reports/anr-*.txt`.
- `dpi-engine`: ветка `master`, commit `e1d251d`.
- `ZapretByeDPI`: ветка `live-probe`, commit `45ad981`.
- Release manifest не тронут; remote CI не запускался.
