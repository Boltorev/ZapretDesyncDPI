# CODE-INVENTORY

Updated 2026-12-10 after Stage-1 review fixes.

- Git-tracked files: 129.
- Tracked text lines (rs/py/ps1/kt/md/toml/json/yml/xml/txt): **28797**.
- Source/prose only (rs/py/ps1/kt/md/toml): **8652**.
- `crates/dpi-core`: **1880** lines.

Generated evidence dominates the raw text count.

## Top files

| File | Lines |
|---|---:|
| `baseline/retrospective.json` | 6386 |
| `baseline/live-restart-active/restart_monitor.json` | 4018 |
| `reports/verdict.json` | 1230 |
| `baseline/live-cellular-a/probe.json` | 780 |
| `baseline/live-cellular-b/probe.json` | 779 |
| `baseline/live-cellular-c/probe.json` | 778 |
| `baseline/live-wifi-1/probe.json` | 772 |
| `baseline/live-wifi-3/probe.json` | 771 |

## Notes

- Stage-0 retrospective JSONs and live probe evidence are data, not source.
- `crates/dpi-core/fuzz/corpus/tls_and_quic` has 16 golden seeds.
- `crates/dpi-sim/fixtures/quic-flights` has 205 pcap-derived flight files.
- Dead code: `cargo clippy --workspace --all-targets -- -D warnings` exit 0.
