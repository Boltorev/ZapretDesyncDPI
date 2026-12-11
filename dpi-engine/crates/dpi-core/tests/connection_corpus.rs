use std::path::Path;

#[test]
fn retry_token_and_pn_offsets_are_recorded() {
    let root = Path::new(env!("CARGO_MANIFEST_DIR")).join("../dpi-sim/fixtures");
    let manifest: serde_json::Value =
        serde_json::from_str(&std::fs::read_to_string(root.join("quic/manifest.json")).unwrap())
            .unwrap();
    let packets = manifest["packets"].as_array().unwrap();
    assert_eq!(packets.len(), 8);
    let mut direct_ok = 0;
    let mut continuation = 0;
    let mut retry = 0;
    for p in packets {
        let file = p["file"].as_str().unwrap();
        let bytes = std::fs::read(root.join("quic").join(file)).unwrap();
        let token_len = p["token_len"].as_u64().unwrap();
        assert_eq!(
            token_len,
            if file.starts_with("real_quic_chrome_v1_61ec") {
                70
            } else {
                0
            },
            "{file}"
        );
        if token_len > 0 {
            retry += 1;
        }
        let key_hex = p["key_dcid"]
            .as_str()
            .unwrap_or_else(|| p["dcid"].as_str().unwrap());
        let key = hex(key_hex);
        let out = dpi_core::quic::decrypt_initial_with_key_dcid(&bytes, Some(&key))
            .unwrap_or_else(|e| panic!("{file}: {e}"));
        if token_len > 0 {
            // AEAD success proves this PN is the nonce input; no token>0
            // packet with PN=0 exists in this corpus.
            assert_eq!(out.packet_number, 1, "{file}");
        }
        if p["direct_decrypt"].as_bool().unwrap() {
            assert!(dpi_core::quic::decrypt_initial(&bytes).is_ok(), "{file}");
            direct_ok += 1;
        } else {
            assert!(dpi_core::quic::decrypt_initial(&bytes).is_err(), "{file}");
        }
        assert_eq!(
            out.packet_number,
            p["packet_number"].as_u64().unwrap(),
            "{file}"
        );
        assert_eq!(
            out.crypto_offset,
            p["crypto_offset"].as_u64().unwrap() as usize,
            "{file}"
        );
        if out.crypto_offset > 0 {
            continuation += 1;
        }
    }
    assert_eq!(direct_ok, 5);
    assert_eq!(continuation, 3);
    assert_eq!(retry, 1);
}

fn hex(s: &str) -> Vec<u8> {
    (0..s.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&s[i..i + 2], 16).unwrap())
        .collect()
}
