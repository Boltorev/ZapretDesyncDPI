use dpi_core::quic::decrypt_initial_with_key_dcid;

fn hex(s: &str) -> Vec<u8> {
    (0..s.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&s[i..i + 2], 16).unwrap())
        .collect()
}

fn main() {
    let file = std::env::args().nth(1).expect("file");
    let key = std::env::args().nth(2).expect("key dcid");
    let bytes = std::fs::read(&file).unwrap();
    match decrypt_initial_with_key_dcid(&bytes, Some(&hex(&key))) {
        Ok(out) => println!(
            "ok pn={} pn_offset={} crypto_off={} crypto_len={} sni={:?}",
            out.packet_number, out.pn_offset, out.crypto_offset, out.crypto_len, out.sni
        ),
        Err(e) => {
            println!("fail {e}");
            std::process::exit(1);
        }
    }
}
