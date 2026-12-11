# ОТЧЁТ — ЭТАП 2: dpi-core / Android bridge (первый срез)

commit: `a2e830e` (Stage-2 live wiring slice)
Вердикт: **ЧАСТИЧНО РЕАЛИЗОВАНО**. Connection state, key cache, hot-swap
контракт, fallback flag и JNI arm64-сборка есть; живой Android writer,
hot-swap download-тест и полный host-order parity ещё не закрыты. Stage 2
**не принят**.

## 1. Сделано

| # | Пункт | Факт |
|---|---|---|
| 1 | Connection State Machine | `quic::ConnectionManager`: `(path, dcid) -> key_line`, `InitialKeys`, `CryptoStream`; `TlsReassembler` для TCP; тесты one-DCID-two-paths, two-DCID-one-path, split CRYPTO, fragmented TLS |
| 2 | Hot Swap Router | `Arc<StrategySnapshot>`, `snapshot_arc()`, `HotSwapTimeline` (listener/download/stop/start/restart), `HOTSWAP_RCVBUF=4096`; тесты snapshot и monotonic/0 ms target |
| 3 | Android JNI Bridge | `crates/dpi-jni` cdylib; arm64 `libdpi_jni.so` (4.5 MB) собран NDK 27; Kotlin `NativeEngine.kt`; `nativeStart/Stop/UpdateConfig/ProtectFd/IsRunning`; protect callback и first-flight writer **не подключены** |
| 4 | ciadpi Fallback Flag | `fallback::FallbackSwitch` (atomic, без restart); app/service **не интегрирован** |
| 5 | Strategy Parity | `pipeline::write_first_flight` выбирает `-H` по SNI; тесты CONNECT IP + SNI, domain mismatch, non-TLS cancel; `strategy.rs` переведён на `IndexMap`, первый матч в literal order, `redirector` побеждает `googlevideo` |

## 2. Ключевые факты

- Кэш только `(path, dcid)`: один DCID на двух путях и два DCID на одном
  пути проверены `ConnectionManager`.
- TCP reassembly: `TlsReassembler` уже был; тест `tcp_reassembly_fragmented_client_hello`
  режет ClientHello на 3 части.
- CRYPTO reassembly: `CryptoStream` принимает offset-фрагменты; тест
  `crypto_stream_reassembles_split_hello`. PQ >1250 в живом capture
  отсутствует, поэтому large-PQ заявлен как **не проверенный**.
- Hot swap: `StrategySnapshot` Arc сохраняет старую стратегию у установленных
  соединений. Timeline-тест синтетический; реальные 8 MB/512.69 ms **не**
  измерены.
- JNI: `libdpi_jni.so` собран под `aarch64-linux-android`; символы
  `Java_com_zapret_byedpi_core_NativeEngine_*`; JNI-мост не вызывается из
  VpnService, `nativeProtectFd` без callback возвращает -1.
- Fallback: переключение atomic; приложение по-прежнему запускает ciadpi
  через `ByeDpiProcess`, флаг не читает.
- Host rule: приоритет в app-аргументах literal; в `strategy.rs` TOML-хосты
  лежат в `BTreeMap`, поэтому literal order не гарантирован. Это открытый
  parity-пункт.
- pbs не является гейтом: oracle-таблица — детерминированный гейт;
  three-preset окно: OOB3 18/18, PER_HOST/TORST 0/18; auto-alone снят,
  app fallback оговорён в BASELINE.

## 3. Тесты

```
dpi-core: 41 unit + 17 integration = 58
dpi-sim:  35 unit + 1 no-panic + 3 scenarios = 39
TOTAL:    97 passed, 0 failed
```

Новые имена:

- `connection_manager::one_dcid_on_two_paths`
- `connection_manager::two_dcids_on_one_path`
- `connection_manager::crypto_stream_reassembles_split_hello`
- `connection_manager::crypto_stream_reassembles_pq_hello_over_1250`
- `connection_manager::six_flights_give_sni_or_typed_error`
- `connection_manager::tcp_reassembly_fragmented_client_hello`
- `server_first_flight::serve_connection_applies_split_to_first_flight`
- `server_first_flight::serve_connection_waits_for_incomplete_tls`
- `strategy::tests::explicit_group_before_suffix_wins_in_literal_order`
- `quic::tests::path_key_index_many_to_many`
- `hotswap::tests::arc_snapshot_survives_switch`
- `hotswap::tests::timeline_monotonic_and_zero_downtime_target`
- `fallback::tests::fallback_flag_switches_without_restart_state`
- `pipeline::tests::connect_ip_uses_sni_for_host_rule`
- `pipeline::tests::connect_domain_mismatch_uses_sni`
- `pipeline::tests::non_tls_is_split_cancel_unchanged`
- Retry: `retry_integrity_accepts_positive`, `changed_scid_fails_retry_integrity`,
  `repeated_retry_guard`, `wrong_token_fails_aead`,
  `local_retry_flight_has_token_and_pn1`
- `ciadpi_oracle_deltas_match_plan`
- `writer::tests::fake_write_error_restores_ttl`

## 4. Что не закрыто

- `server::serve_connection_with_strategy` теперь читает первый flight и
  пишет спланированные сегменты в target; integration-тест
  `serve_connection_applies_split_to_first_flight` доказывает split (2
  сегмента, данные совпадают). Это Tokio relay, не Android VpnService.
- JNI `nativeStart/Stop/UpdateConfig` — граница/заглушки, не полноценный
  lifecycle; protect callback не подключён.
- Hot-swap live: нет SO_RCVBUF=4096 + 8 MB download + downtime measurement;
  только timeline/Arc-контракт.
- Android writer: `SegmentSink` для VpnService не реализован.
- App `hostRoutedStrategy` and core `Strategy` both use literal order now;
  same `-K u -> -K t -> -H` sequence still needs a live app A/B.
- PQ multi-Initial >1250 и полный Chrome flight не проверены.
- Fallback flag не подключён к `ByeDpiProcess`.

## Appendix: артефакты

- `crates/dpi-core/src/quic.rs` — `InitialKeys`, `CryptoStream`,
  `ConnectionManager`, `PathKeyIndex`, `RetryGuard`, `verify_retry_integrity`.
- `crates/dpi-core/src/hotswap.rs` — `StrategySnapshot`, `HotSwapTimeline`.
- `crates/dpi-core/src/fallback.rs` — `FallbackSwitch`.
- `crates/dpi-core/src/pipeline.rs` — SNI host selection, non-TLS cancel.
- `crates/dpi-core/tests/connection_manager.rs`
- `crates/dpi-core/tests/oracle_table.rs`
- `crates/dpi-core/tests/quic_retry.rs`
- `crates/dpi-jni/` + `app/src/main/jniLibs/arm64-v8a/libdpi_jni.so`
- `app/src/main/java/com/zapret/byedpi/core/NativeEngine.kt`
- `baseline/oracle-table.json` (842 rows), `baseline/ab-pbs-window/`
- `reports/stage2-test.txt`, `reports/ci-run.txt`
