# ОТЧЁТ — ЭТАП 4: НЕ ПРИНЯТ (ОТЛОЖЕН)

**Статус: НЕ ПРИНЯТ (ОТЛОЖЕН).**

**Stage 4 native TUN отложен по ограничению Android VpnService/kernel
на текущем устройстве.**

Решение: **вариант 1 — отложить Stage 4**. Причина — ограничение
Android `VpnService`/kernel на текущем устройстве: IPv4-пакеты не
доставляются на TUN fd. hev остаётся основным рабочим путём.

Дальнейшая диагностика кода движка не ведётся: все проверки чистые.

---

## 1. Что проверено

- `createTunnel()`: `addr=10.10.10.10/32`, `route=0.0.0.0/0`,
  `ipv6=false`; тот же builder, что у hev.
- `ip route`: `default dev tun0 table 1330`,
  `1.1.1.1 dev tun0 src 10.10.10.10`.
- TUN fd: `run start fd=224`, `dup fd=230`, flags
  `before=0x20802 after=0x20002` (`O_NONBLOCK` снят).
- Reader: `reader thread start`, `poll revents=0x1`, затем только
  `read 76 bytes v6 ...` (IPv6 router solicitation).
- smoltcp: `tcp=true udp=true mtu=1500 ipv4+ipv6 stack`.
- In-app TCP probe к `1.1.1.1:443`: source `10.10.10.10`,
  `SocketTimeoutException`; IPv4 SYN в read() не появился.
- `protect()` внешнего UDP: `protected=true response=61 from=8.8.8.8:53`.
- HEV control: `protect calls=23`, `sendTrace` присутствует — hev-путь
  работает.

## 2. Вывод

Код `tun.rs`, smoltcp setup, bridge, `createTunnel`, `protect` — корректны.
IPv4-пакет не ставится в очередь TUN fd на границе Android
VpnService/kernel. Это не баг движка и не десинк/планировщик.

## 3. Что не заявляется

- паритет с hev — **не заявляется**;
- native TUN не дефолт;
- десинк/планировщик/стратегии не менялись;
- Stage 4 не принят.

## 4. Безопасность и предохранители (проверено)

- `engine.native=false` — default в `ZapretVpnService`;
- `engine.native_tun=false` — default (`Prefs.getBool(..., false)`);
- `[hedging] enabled=false` — default native config;
- ciadpi fallback (`startTunnel`) не удалён;
- hev остаётся основным путём;
- native TUN не дефолт;
- Stage 3 — CLOSED, Stage 4 — DEFERRED.

**Superseded 2026-12-16 (legacy removal commit `bc57012`, ADR-0014):** ciadpi/ByeDPI has been removed; there is no `engine.native=false` switch and no runtime ciadpi fallback. Current path: `app -> VpnService -> hev -> RustRoute`. See `REPORT-SUCCESSOR.md`, `STATE.md`, and `RELEASE-FACTS.md` (repo root). Original text above is historical.


## 5. Условия возврата к Stage 4

Только по варианту 2:

1. проверить native TUN на другом устройстве/прошивке;
2. изучить дополнительные параметры `VpnService`/TUN;
3. альтернативный способ создания TUN.

До этого Stage 4 не переоткрывается.

## Артефакты

- [`ADR-stage4-tun.md`](ZapretByeDPI/dpi-engine/docs/ADR-stage4-tun.md) — deferred.
- [`stage4-tun-first-run.txt`](ZapretByeDPI/dpi-engine/reports/stage4-tun-first-run.txt).
- [`REPORT-STAGE3-final.md`](ZapretByeDPI/dpi-engine/REPORT-STAGE3-final.md) — CLOSED.

Репозиторий: `dpi-engine` `c968f91` (финальный статус и предохранители).
