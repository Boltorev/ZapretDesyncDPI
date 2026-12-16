# ОТЧЁТ — ЭТАП 3: ЗАКРЫТ

**Статус: ЭТАП 3 ЗАКРЫТ.**

Level 2 QUIC/UDP подтверждён живым воспроизведением видео через native
engine. TCP-блокеры, planner parity, chain/oracle, hedging-механизм,
N-frag-решение и overlap ADR закрыты/зафиксированы.

---

## 1. QUIC/UDP: Level 1 и Level 2

### Level 1 — UDP ASSOCIATE и релей

- `socks5.rs` принимает `UDP ASSOCIATE` (command 3);
- `server::serve_udp_associate`: SOCKS5 UDP demux
  `RSV|FRAG|ATYP|ADDR|PORT|DATA`;
- два UDP-сокета: client-facing и target-facing, оба protected;
- лимиты: 64 ассоциации, idle 60 s, datagram 65535;
- `protect()` фактические значения на обоих: `true/true`.

**Корень Level 2:** client relay был привязан к `127.0.0.1:0`, а hev
присылает UDP-ассоциацию не всегда с loopback. Исправлено:
client relay bind `0.0.0.0:0`, в SOCKS-ответе `127.0.0.1:port`. После
этого ответы сервера доходят обратно через TUN.

### Level 2 — живой QUIC

Native mode, YouTube:

- `ERR_CONNECTION_CLOSED` исчез;
- `SocketTimeoutException` в позднем логе нет;
- YouTube загружается и **видео играет**: MediaCodec Render frames,
  client `com.google.android.youtube`.

Fake replay: 11 Initial (`-a 11` parity) перед реальным. DNS-остаток:
`ERR_NAME_NOT_RESOLVED` для части Chromium sync/analytics — отдельный
вопрос, не блокирует QUIC-десинк.

---

## 2. Планировщик, chain и oracle

- sequential planner с абсолютными позициями;
- `pos == cursor` — только Disorder zero-at-cursor;
- live `-s 5+s -d 9+s`: `[135, 4, 1379]`, абсолютный якорь,
  порядок `[left, middle, tail]`;
- chain: 673/673, skip=0;
- single-oracle: 883 строки;
- multi-primitive oracle проходит.

---

## 3. Hedging

- `HedgingRouter`: cap 3, first success wins, abort losers, per-host
  TTL/cooldown, phase purity, planner/strategy-invalid не эскалируют.
- `HEDGE_GATE` и тест
  `hedge_gate_requires_success_recent_failure_and_cooldown`.
- `serve_connection_hedged` + `serve_with_router_hedged`; Android service
  вызывает hedged-путь при флаге.
- **Hedging выключен по умолчанию** (`[hedging] enabled=false`): польза не
  доказана, healthy pbs `attempts=1, gated=false, sent_loser_bytes=0`;
  A-fail/B-pass хост не найден.
- `sent_loser_bytes` считается по отправленным байтам.

Статус: механизм закрыт, ценность — оборонительная, не доказана.

---

## 4. N-frag

`SplitN` + jitter, `LiveTransport::delay()`:
N=4 **0/8** против OOB3 **8/8** после включения задержки. Приоритет
понижен, не висит как открытая конфигурация.

---

## 5. Overlap

ADR [`ADR-overlap.md`](ZapretByeDPI/dpi-engine/docs/ADR-overlap.md):
не реализуем на non-root Android; нужен sequence-number control/raw/TUN.
Закрыто-отклонено.

---

## 6. Тесты/CI

```
dpi-core: 58 unit + 25 integration = 83
```

[`stage2-tests-all.txt`](ZapretByeDPI/dpi-engine/reports/stage2-tests-all.txt)
— 83.
CI [`ci-run.txt`](ZapretByeDPI/dpi-engine/reports/ci-run.txt) — exit 0.

---

## 7. Безопасность до Stage 4

- native mode остаётся **opt-in** (`engine.native=false` default);
- hedging выключен по умолчанию;
- ciadpi fallback не удалён.

Пересмотр этих решений — только на Stage 4.

**Superseded 2026-12-16 (legacy removal commit `bc57012`, ADR-0014):** ciadpi/ByeDPI has been removed; there is no `engine.native=false` switch and no runtime ciadpi fallback. Current path: `app -> VpnService -> hev -> RustRoute`. See `REPORT-SUCCESSOR.md`, `STATE.md`, and `RELEASE-FACTS.md` (repo root). Original text above is historical.


---

## 8. Артефакты

- [`ADR-quic-udp-path.md`](ZapretByeDPI/dpi-engine/docs/ADR-quic-udp-path.md)
- [`ADR-overlap.md`](ZapretByeDPI/dpi-engine/docs/ADR-overlap.md)
- [`ADR-stage4-tun.md`](ZapretByeDPI/dpi-engine/docs/ADR-stage4-tun.md) — draft, no code
- [`quic-native-check.txt`](ZapretByeDPI/dpi-engine/reports/quic-native-check.txt)
- [`hedge-benefit-summary.json`](ZapretByeDPI/dpi-engine/baseline/hedge-benefit-summary.json)
- [`nfrag2-summary.json`](ZapretByeDPI/dpi-engine/baseline/nfrag2-summary.json)
- [`custom-offset-trace.txt`](ZapretByeDPI/dpi-engine/reports/custom-offset-trace.txt)

Репозитории: `dpi-engine` `f36dbee`, `ZapretByeDPI` `0263e9b`.
