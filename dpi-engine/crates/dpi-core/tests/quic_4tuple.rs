use std::path::Path;

#[test]
fn four_tuple_flights_keep_all_frames_and_order() {
    let root =
        Path::new(env!("CARGO_MANIFEST_DIR")).join("../dpi-sim/fixtures/quic-flights-4tuple");
    let index: serde_json::Value =
        serde_json::from_str(&std::fs::read_to_string(root.join("connections.json")).unwrap())
            .unwrap();
    let conns = index["connections"].as_array().unwrap();
    assert_eq!(conns.len(), 4);
    let mut total = 0u64;
    for conn in conns {
        let dir = root.join(conn["connection"].as_str().unwrap());
        let flight: serde_json::Value =
            serde_json::from_str(&std::fs::read_to_string(dir.join("flight.json")).unwrap())
                .unwrap();
        let frames = flight["frames"].as_array().unwrap();
        let count = conn["frame_count"].as_u64().unwrap();
        assert_eq!(frames.len() as u64, count);
        assert!(dir.join("frames.bin").is_file());
        let mut last = None;
        for frame in frames {
            let idx = frame["frame_index"].as_u64().unwrap();
            if let Some(prev) = last {
                assert!(idx > prev, "frame order");
            }
            last = Some(idx);
            if frame["direction"] == "c2s" && frame["type"] == "initial" {
                let dcid = frame["dcid"].as_str().unwrap();
                assert!(!dcid.is_empty());
            }
        }
        total += count;
    }
    assert_eq!(total, 2078, "all UDP/443 frames for the four ports");
}
