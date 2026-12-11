//! Deterministic substitute for a libFuzzer run on platforms where ASan is
//! unavailable. The real cargo-fuzz target is in `fuzz/`.

#[test]
fn parsers_survive_structured_and_random_input() {
    let mut state = 0x1234_5678_9abc_def0u64;
    let mut next = || {
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        state
    };
    for len in 0..2048usize {
        let mut buf = vec![0u8; len];
        for b in &mut buf {
            *b = next() as u8;
        }
        let _ = dpi_core::tls::parse_client_hello(&buf);
        let _ = dpi_core::quic::decrypt_initial(&buf);
        let mut reassembler = dpi_core::tls::TlsReassembler::new();
        let _ = reassembler.feed(&buf);
    }
    for _ in 0..20_000 {
        let len = (next() as usize) % 2048;
        let mut buf = vec![0u8; len];
        for b in &mut buf {
            *b = next() as u8;
        }
        let _ = dpi_core::quic::decrypt_initial(&buf);
        let _ = dpi_core::tls::parse_client_hello(&buf);
    }
}
