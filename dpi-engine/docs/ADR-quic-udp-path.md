# ADR: UDP path for QUIC desync





## Context





Native mode currently desyncs only TCP through `serve_connection_*`. QUIC is


UDP. `hev-socks5-tunnel` is configured with `socks5.udp: udp`; it therefore


opens a SOCKS5 UDP association to the native listener. The native


`socks5::accept_handshake` accepts only `CONNECT` and rejects `UDP ASSOCIATE`


(Command error). That is why native QUIC fails while TCP gates are green.





Live check: YouTube/Cronet in native mode gives


`net::ERR_CONNECTION_CLOSED` for `rr2---sn-...googlevideo.com`.





## Decision





Choose **route (a): native SOCKS5 UDP ASSOCIATE**, not a custom TUN stack.





Reasons:





1. hev already has `socks5.udp: udp`; no hev fork or TUN ownership change.


2. The UDP relay can live in `dpi-core` next to the existing TCP SOCKS server.


3. `quic.rs` already has Initial decrypt, CRYPTO reassembly, `(path,dcid)`


   cache and Retry fixtures; the relay can call them before forwarding.


4. A custom TUN stack is Stage 4 scope and would duplicate hev.





Route (b) remains a Stage 4 option if UDP ASSOCIATE proves insufficient.





## Design sketch (no code in this ADR)





1. Parse `UDP ASSOCIATE` in `socks5.rs`; reply with a bound relay address.


2. Per association:


   - one protected UDP socket to targets;


   - one UDP socket for the client relay;


   - demultiplex SOCKS5 UDP datagrams (`RSV|FRAG|ATYP|ADDR|PORT|DATA`).


3. Outbound to port 443:


   - parse QUIC Initial;


   - use existing `quic.rs` decrypt/reassembly/cache;


   - apply fake/fragmentation of the first CRYPTO frame;


   - send fake and/or split datagrams to target.


4. Inbound responses: normal UDP relay to client, no rewriting.


5. Protect every UDP socket through the existing protect callback.


6. Cache key `(target path, dcid)`; Retry/Initial keys from `quic.rs`.


7. Limits: per-association queue, datagram size, association count, idle


   timeout; no unbounded buffering.





## Acceptance





- Native-mode YouTube/Cronet stops returning `ERR_CONNECTION_CLOSED` for the


  QUIC host.


- A local aioquic Initial corpus shows the modified datagram sequence and a


  live QUIC host shows a changed measurable outcome.


- TCP path and ByeDPI fallback remain unchanged.





## Safety decision until this lands





- Native mode stays **opt-in** (`engine.native=false` default); it is not a


  user default while QUIC is broken.


- Hedging is **disabled by default** (`[hedging] enabled=false`) until benefit


  is demonstrated; the gate and code remain available.


- ciadpi fallback is not removed.





## Mechanism decision (before code)





First step is **fake QUIC Initial replay**, matching ciadpi


`-K u -a 11 -l quic_initial.bin`: send the known asset


`assets/quic_initial.bin` (copied by `prepareQuicFakeAsset()`) as an extra


datagram before/with the real first Initial. This is parity, not a new


invention.





Refragmentation of the real Initial (decrypt, re-split CRYPTO, re-encrypt)


is a later enhancement, not the first step.





## Acceptance levels





**Level 1 — relay:** native UDP ASSOCIATE works, datagrams reach the target,


`ERR_CONNECTION_CLOSED` disappears. This does **not** prove desync.





**Level 2 — desync:** on a blocked QUIC host the handshake completes and the


outcome changes measurably. Both levels are required; Level 1 alone is not


success.





## DNS cross-check





Next to the QUIC/Cronet failure, `ERR_NAME_NOT_RESOLVED` appears for


analytics. Before claiming a QUIC-only issue, native-mode DNS must be checked


separately; a broken DNS path would also produce connection failures.





## Implementation result





The UDP relay + fake Initial replay was built and tried live:





- `ERR_CONNECTION_CLOSED` no longer appears;


- Cronet/YouTube still gives `SocketTimeoutException`;


- `ERR_NAME_NOT_RESOLVED` appears for analytics, so native DNS is also not


  healthy.





Level 1 status: **partially proven** — UDP ASSOCIATE is accepted, local


bidirectional echo through the relay passes, and `ERR_CONNECTION_CLOSED`


disappeared. Live target responses/handshake are still not proven; Level 2 is


not reached. DNS must be checked separately.





## After 11 fake Initials





The native relay now sends 11 fake Initials before the real Initial (ciadpi


`-a 11` parity). Live YouTube still gives `SocketTimeoutException`;


`ERR_CONNECTION_CLOSED` is gone, `ERR_NAME_NOT_RESOLVED` remains. Local UDP


echo proves the relay is bidirectional on loopback; live QUIC still times out,


so the open question is target/DPI/DNS, not the basic relay. Level 1 is


partial; Level 2 is not reached.






## After two-socket fix

Relay uses two protected sockets. The target-facing socket is `0.0.0.0`;
protect returns true/true. The decisive fix was also binding the client-facing
socket to `0.0.0.0` (reply still `127.0.0.1`), because hev may send the UDP
association from a non-loopback source.




## Wildcard client relay result

The client-facing UDP socket was changed from `127.0.0.1:0` to `0.0.0.0:0`
(reply address still 127.0.0.1). After this, native YouTube loads and plays
video (MediaCodec Render frames), with no `ERR_CONNECTION_CLOSED` or
`SocketTimeoutException` in the late log. This is the Level 2-positive live
outcome. `ERR_NAME_NOT_RESOLVED` remains for some Chromium sync/analytics
requests, so DNS is a separate residual issue, not the QUIC handshake.

---

**Superseded 2026-12-16 (legacy removal commit `bc57012`, ADR-0014):** ciadpi/ByeDPI has been removed; there is no `engine.native=false` switch and no runtime ciadpi fallback. Current path: `app -> VpnService -> hev -> RustRoute`. See `REPORT-SUCCESSOR.md`, `STATE.md`, and `RELEASE-FACTS.md` (repo root). Original text above is historical.
