use dpi_core::quic::decrypt_initial_with_key_dcid;
use std::path::Path;

fn hex(s: &str) -> Vec<u8> {
    (0..s.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&s[i..i + 2], 16).unwrap())
        .collect()
}

fn main() {
    let dir = std::env::args().nth(1).expect("fixture dir");
    let keys = [
        "78e79846bbf37984",
        "1048cb64d3b960ef",
        "f048cb64d3b960ef",
        "2943753dc9a7a5fa",
        "e943753dc9a7a5fa",
        "a442b8e8fb589bab",
        "e442b8e8fb589bab",
        "61eca992426c015e",
    ];
    for entry in std::fs::read_dir(Path::new(&dir)).unwrap() {
        let path = entry.unwrap().path();
        if path.extension().and_then(|e| e.to_str()) != Some("bin") {
            continue;
        }
        let bytes = std::fs::read(&path).unwrap();
        let mut hits = Vec::new();
        for key in keys {
            if let Ok(out) = decrypt_initial_with_key_dcid(&bytes, Some(&hex(key))) {
                hits.push(format!(
                    "{} pn={} pn_offset={} crypto_off={} sni={:?}",
                    key, out.packet_number, out.pn_offset, out.crypto_offset, out.sni
                ));
            }
        }
        println!(
            "{}\n  {}",
            path.file_name().unwrap().to_string_lossy(),
            hits.join("\n  ")
        );
    }
}
