use dpi_core::quic::decrypt_initial_with_key_dcid;
use std::path::Path;

fn hex(s: &str) -> Vec<u8> {
    (0..s.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&s[i..i + 2], 16).unwrap())
        .collect()
}

#[test]
fn local_retry_flight_has_token_and_pn1() {
    let root = Path::new(env!("CARGO_MANIFEST_DIR")).join("../dpi-sim/fixtures/quic-retry");
    let manifest: serde_json::Value =
        serde_json::from_str(&std::fs::read_to_string(root.join("manifest.json")).unwrap())
            .unwrap();
    assert!(manifest["positive"]["note"]
        .as_str()
        .unwrap()
        .contains("PN=1"));
    let flight: serde_json::Value =
        serde_json::from_str(&std::fs::read_to_string(root.join("flight.json")).unwrap()).unwrap();
    let frames = flight["frames"].as_array().unwrap();
    assert_eq!(frames.len(), 4);
    let blob = std::fs::read(root.join("frames.bin")).unwrap();
    let slice = |i: usize| -> &[u8] {
        let f = &frames[i];
        let off = f["offset"].as_u64().unwrap() as usize;
        let len = f["length"].as_u64().unwrap() as usize;
        &blob[off..off + len]
    };

    let first = decrypt_initial_with_key_dcid(
        slice(0),
        Some(&hex(flight["frames"][0]["dcid"].as_str().unwrap())),
    )
    .expect("first Initial");
    assert_eq!(first.packet_number, 0);

    assert_eq!(slice(1)[0] & 0xf0, 0xf0, "Retry long header");
    let original_dcid = hex(flight["frames"][0]["dcid"].as_str().unwrap());
    assert!(dpi_core::quic::verify_retry_integrity(slice(1), &original_dcid).unwrap());
    let changed = std::fs::read(root.join("negative/changed_scid.bin")).unwrap();
    assert!(!dpi_core::quic::verify_retry_integrity(&changed, &original_dcid).unwrap());
    let mut guard = dpi_core::quic::RetryGuard::default();
    assert!(guard.accept(true));
    assert!(!guard.accept(true), "second Retry must be discarded");
    let repeated = std::fs::read(root.join("negative/repeated_retry.bin")).unwrap();
    assert!(
        !guard.accept(dpi_core::quic::verify_retry_integrity(&repeated, &original_dcid).unwrap())
    );
    let post = decrypt_initial_with_key_dcid(
        slice(2),
        Some(&hex(flight["frames"][2]["dcid"].as_str().unwrap())),
    )
    .expect("post-Retry Initial");
    assert_eq!(post.packet_number, 1);
    assert_eq!(flight["frames"][2]["token_len"], 256);

    let wrong = std::fs::read(root.join("negative/wrong_token.bin")).unwrap();
    assert!(
        decrypt_initial_with_key_dcid(
            &wrong,
            Some(&hex(flight["frames"][2]["dcid"].as_str().unwrap()))
        )
        .is_err(),
        "wrong token must fail authentication"
    );
}

#[test]
fn retry_integrity_accepts_positive() {
    let root =
        std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../dpi-sim/fixtures/quic-retry");
    let flight: serde_json::Value =
        serde_json::from_str(&std::fs::read_to_string(root.join("flight.json")).unwrap()).unwrap();
    let blob = std::fs::read(root.join("frames.bin")).unwrap();
    let f = &flight["frames"][1];
    let off = f["offset"].as_u64().unwrap() as usize;
    let len = f["length"].as_u64().unwrap() as usize;
    let odcid = hex(flight["frames"][0]["dcid"].as_str().unwrap());
    assert!(dpi_core::quic::verify_retry_integrity(&blob[off..off + len], &odcid).unwrap());
}

#[test]
fn changed_scid_fails_retry_integrity() {
    let root =
        std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../dpi-sim/fixtures/quic-retry");
    let flight: serde_json::Value =
        serde_json::from_str(&std::fs::read_to_string(root.join("flight.json")).unwrap()).unwrap();
    let odcid = hex(flight["frames"][0]["dcid"].as_str().unwrap());
    let changed = std::fs::read(root.join("negative/changed_scid.bin")).unwrap();
    assert!(!dpi_core::quic::verify_retry_integrity(&changed, &odcid).unwrap());
}

#[test]
fn repeated_retry_guard() {
    let mut guard = dpi_core::quic::RetryGuard::default();
    assert!(guard.accept(true));
    assert!(!guard.accept(true));
}

#[test]
fn wrong_token_fails_aead() {
    let root =
        std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../dpi-sim/fixtures/quic-retry");
    let flight: serde_json::Value =
        serde_json::from_str(&std::fs::read_to_string(root.join("flight.json")).unwrap()).unwrap();
    let key = hex(flight["frames"][2]["dcid"].as_str().unwrap());
    let wrong = std::fs::read(root.join("negative/wrong_token.bin")).unwrap();
    assert!(decrypt_initial_with_key_dcid(&wrong, Some(&key)).is_err());
}
