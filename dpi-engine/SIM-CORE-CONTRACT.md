# sim <-> core contract

## What the scenarios actually call

`crates/dpi-sim` loads TOML scenarios and drives its own `sim.rs` virtual
network plus `model.rs` behaviours (rotation, hot swap oracle, circuit breaker,
hedging). It does **not** call `dpi_core` except for the shared backoff
implementation.

## Shared code

- `model::Backoff` is now `pub use dpi_core::backoff::Backoff`; scenario F
  exercises the production implementation, not a copy.
- Everything else in `model.rs` is an oracle: it encodes old and required
  behaviour so a scenario can distinguish them. It is not the production
  engine.

## Scenario B

`B_rotation` is marked `oracle_only = true` and described as `[ORACLE-ONLY]`.
It proves the hot-swap contract; Stage 2 must replace it with the real engine.

## CI gate

The simulator matrix is a CI gate by command, not by a `dpi-core` unit test
(that would create a dev-dependency cycle):

```
cargo run --quiet -p dpi-sim -- run-all crates/dpi-sim/scenarios --json reports/verdict.json
```

`reports/verdict.json` must be 14/14. Stage 2 will switch scenario execution
from `sim.rs`/`model.rs` to `dpi_core` and keep the same TOML expectations.
