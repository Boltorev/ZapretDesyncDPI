use std::path::Path;

#[test]
fn flight_corpus_keeps_six_connections_and_order() {
    let path = Path::new(env!("CARGO_MANIFEST_DIR"))
        .join("../dpi-sim/fixtures/quic-flights/connections.json");
    let text = std::fs::read_to_string(path).unwrap();
    let flights: serde_json::Value = serde_json::from_str(&text).unwrap();
    let list = flights.as_array().unwrap();
    assert_eq!(list.len(), 6);
    for conn in list {
        let packets = conn["packets"].as_array().unwrap();
        assert!(packets.len() >= 30);
        for (last, p) in packets.iter().enumerate() {
            let idx = p["index"].as_u64().unwrap() as usize;
            assert_eq!(idx, last);
            if let Some(file) = p["file"].as_str() {
                assert!(!file.is_empty());
            }
        }
    }
}
