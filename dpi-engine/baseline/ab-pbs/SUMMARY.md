> **SUPERSEDED**: this OOB3 vs PER_HOST_YT comparison changed more than auto.
> The literal one-flag A/B is aseline/ab-pbs-literal/SUMMARY.md; it shows 0/18 vs 0/18.

# pbs.twimg.com A/B — one primitive, one network window

Date: 2026-12-10, Wi-Fi, Xiaomi 22071212AG, manual mode.

Both presets use the **same** pbs primitive `-o 3+s`; only the auto mode
differs:

| Preset | pbs runtime group | Auto |
|---|---|---|
| `PER_HOST_YT` | `-o 3+s` | `--auto=none` |
| `OOB3` | `-o 3+s` | `--auto=torst` |

Six alternating cycles in one window, 3 runs per ATYP each (6 attempts per
cycle):

| Cycle | Preset | Success |
|---:|---|---:|
| 1 | PER_HOST_YT | 0/6 |
| 2 | OOB3 | 6/6 |
| 3 | PER_HOST_YT | 0/6 |
| 4 | OOB3 | 6/6 |
| 5 | PER_HOST_YT | 0/6 |
| 6 | OOB3 | 6/6 |

Aggregate: `PER_HOST_YT` **0/18**, `OOB3` **18/18**; control `api.x.com` ok in
all six cycles. This is not a primitive-selection effect (both `-o 3+s`); it is
an auto/position-resolution effect. The earlier review hypothesis "`-s 1` vs
`-o 3+s`" is not supported by the runtime rules; the diagnostic header was
stale.

Verdict: pbs is **preset/auto-sensitive**, not hard-blocked. The controlled A/B
does not isolate a fixed-vs-auto position value because both presets pin
`3+s`; it isolates the auto mode around the same position token.

