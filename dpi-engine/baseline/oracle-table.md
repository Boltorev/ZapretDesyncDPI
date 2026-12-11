# ciadpi oracle table

Generated from every available `zapret-log*.txt` under
`C:\Users\heads\Desktop\zapretByeDPI` (10 logs with host/split pairs):

| Metric | Value |
|---|---:|
| Unique `(host, sni_offset, primitive, delta)` rows | **842** |
| Logs contributing rows | 10 |
| Max SNI offset | 2130 |
| Rows at SNI >= 1700 | several (`i.ytimg.com` 1750, `play-fe.googleapis.com` 1801, redirector 1764) |
| Absolute `-s 1` rows | present (`pos=1`, primitive split) |

`i.ytimg.com` also appears at 1669/1713/1725; `play-fe.googleapis.com` at
1436 is not present in these logs, but 1484/150/1763/1801 are. The exact 1707
row is not present either; do not cite values the table does not contain.

The table test uses `delta = pos - sni_offset` for relative rows and asserts
`plan_with_resolved_sni` splits at `our_sni_offset + delta`. Absolute/negative
and oversized-SNI rows are covered by table presence, not by the auto delta
assertion.

Test: `ciadpi_oracle_deltas_match_plan` (842 rows, asserts count, SNI>=1700,
absolute `-s 1`).
