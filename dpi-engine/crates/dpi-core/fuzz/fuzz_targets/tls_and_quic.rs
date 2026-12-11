#![no_main]

use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    let _ = dpi_core::tls::parse_client_hello(data);
    let _ = dpi_core::quic::decrypt_initial(data);
    let mut reassembler = dpi_core::tls::TlsReassembler::new();
    let _ = reassembler.feed(data);
});
