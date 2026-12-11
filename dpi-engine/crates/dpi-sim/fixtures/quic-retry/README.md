# Local QUIC Retry flight (Stage 2 hard-criterion corpus)

Provenance: **local**, not Google. `tools/quic_retry_capture.py` starts an
`aioquic` server with `retry=True` (address validation), a recording UDP proxy,
and an `aioquic` client. The TLS handshake is intentionally incomplete; the
QUIC Retry flight is complete.

Captured flight (`frames.bin`, `flight.json`):

| # | direction | type | DCID | token | PN |
|---:|---|---|---|---:|---:|
| 0 | c2s | Initial | `cafaa5998021b801` | 0 | 0 |
| 1 | s2c | **Retry** | `07aad33287287b5f` (SCID `66ea9b05760cd980`) | — | — |
| 2 | c2s | **post-Retry Initial** | `66ea9b05760cd980` | **256** | **1** |
| 3 | s2c | Initial | `07aad33287287b5f` (SCID `9a918f8023d6e08a`) | 0 | — |

## PN after Retry is not reset to 0

The post-Retry Initial has **PN=1**, not 0. QUIC packet numbers are per packet
number space and are not reset by Retry. `test quic_retry` asserts PN=1 and
AEAD-authenticates the packet. Therefore the earlier review criterion
"post-Retry PN must be 0" is **not** a valid acceptance condition; the valid
condition is: Retry seen, next client Initial carries a non-empty token, new
DCID/SCID relationship is correct, and the client uses the matching Initial
keys.

The captured post-Retry packet authenticates with key **`66ea9b05760cd980`**
(the new DCID), not with the original `cafaa5998021b801`. This is a key-cache
input: on Retry the client key line changes to the Retry SCID.

## Negatives (synthetic, labelled)

`negative/wrong_token.bin` (token byte flipped), `negative/repeated_retry.bin`
(duplicate Retry), `negative/changed_scid.bin` (SCID byte flipped). These are
synthetic mutations, not captured traffic.

`quic_retry` verifies:

- `verify_retry_integrity` accepts the positive Retry (RFC 9001 5.8 fixed
  AES-128 key/nonce);
- `changed_scid` **fails the integrity tag**, so the Retry is discarded and
  keys are not rotated;
- `RetryGuard` accepts only one Retry; the repeated Retry is discarded;
- wrong token fails AEAD.

## Reproduce

```
pip install aioquic
python tools/quic_retry_capture.py crates/dpi-sim/fixtures/quic-retry
```

The script records four datagrams and writes `frames.bin`/`flight.json`. It is
the source of the committed corpus; CI can re-run it where aioquic is available.
