use dpi_sim::fixture::build_client_hello;
use dpi_sim::prng::DeterministicRng;
use dpi_sim::{quic, tls};

#[test]
fn parsers_do_not_panic_on_deterministic_garbage() {
    let mut rng = DeterministicRng::new(0xC0FF_EE00);
    let mut calls = 0usize;
    for len in 0..700usize {
        let mut buf = vec![0u8; len];
        for byte in &mut buf {
            *byte = rng.next_u64() as u8;
        }
        let _ = tls::parse_client_hello(&buf);
        let _ = quic::parse_initial(&buf);
        calls += 2;
    }

    let valid = build_client_hello("discord.com");
    for _ in 0..10_000 {
        let mut mutated = valid.clone();
        let idx = rng.range_u64(0, mutated.len() as u64 - 1) as usize;
        mutated[idx] ^= 1 << (rng.next_u64() % 8);
        let _ = tls::parse_client_hello(&mutated);
        calls += 1;
    }

    assert!(calls >= 11_000);
}
