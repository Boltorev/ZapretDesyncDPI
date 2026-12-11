# Full QUIC flight corpus (pcap-derived)

`connections.json` has six UDP connections from the `quic-chrome-v2` pktmon
capture, in packet order: client/server Initials, 0-RTT (`long_1`), Handshake
(`long_2`), 0x00/0x01 client datagrams, and server Initials. `chrome-v2/` holds
every client Initial datagram, numbered in flight order.

The capture has **no Retry packet** (`type=3`). The token-bearing and
DCID-alternate packets in `../quic-connections/connections.json` are a separate
per-packet set; they are not derived from this pcap. Do not conflate the two
sets, and do not call the token-0 pairs "post-Retry".
