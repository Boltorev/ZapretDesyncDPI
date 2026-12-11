# Three-preset same-window A/B

OOB3, PER_HOST_YT and PER_HOST_YT_AUTO_TORST were alternated 3x each in one
Wi-Fi window (9 cycles, 6 pbs attempts/cycle). Control api.x.com ok in all.

| Cycle | Preset | pbs successful |
|---:|---|---:|
| 1 | OOB3 | 6/6 |
| 2 | PER_HOST_YT | 0/6 |
| 3 | PER_HOST_YT_AUTO_TORST | 0/6 |
| 4 | OOB3 | 6/6 |
| 5 | PER_HOST_YT | 0/6 |
| 6 | PER_HOST_YT_AUTO_TORST | 0/6 |
| 7 | OOB3 | 6/6 |
| 8 | PER_HOST_YT | 0/6 |
| 9 | PER_HOST_YT_AUTO_TORST | 0/6 |

Aggregate: **OOB3 18/18**, **PER_HOST_YT 0/18**, **PER_HOST_YT_AUTO_TORST 0/18**.

Conclusions:
- network window is not the cause; OOB3 passes in the same window;
- preset-sensitive is real, but **auto is not the variable** (none and torst
  are both 0/18);
- OOB3 differs in pbs primitive/rule and lacks the `-K`/`-H` groups. Bisect is
  still required to name the exact option; do not attribute it to auto.
- Caveat: if a manual preset fails its own YouTube probe, the app launches
  `PER_HOST_YT` fallback with `auto=none`; the 0/18 arms are therefore not a
  clean isolated preset. This is why pbs is removed from the resolver gate.
