# Literal PER_HOST_YT A/B — one flag only

Two copies of the same `hostRoutedStrategy` were added in the debug app:
`PER_HOST_YT` (`--auto=none`) and `PER_HOST_YT_AUTO_TORST` (`--auto=torst`).
All `-H` groups, `-K u`, `-K t`, ports and fallback are identical; only the
auto token differs.

Six alternating cycles, one Wi-Fi window, 3 runs/ATYP (6 attempts/cycle):

| Cycle | Preset | Success |
|---:|---|---:|
| 1 | PER_HOST_YT | 0/6 |
| 2 | PER_HOST_YT_AUTO_TORST | 0/6 |
| 3 | PER_HOST_YT | 0/6 |
| 4 | PER_HOST_YT_AUTO_TORST | 0/6 |
| 5 | PER_HOST_YT | 0/6 |
| 6 | PER_HOST_YT_AUTO_TORST | 0/6 |

Aggregate: **0/18 vs 0/18**, control `api.x.com` ok in all cycles.

Conclusion: **auto alone does not explain pbs 0/18 vs 18/18.** The earlier
OOB3 18/18 came from a different preset with different `-K`/`-H` groups, so the
comparison was confounded. The reviewer's correction is accepted; the earlier
"only auto differs" statement is withdrawn.

The resolver acceptance target "fixed 0/18 -> auto 18/18" is therefore not
demonstrated by this experiment and remains open.
