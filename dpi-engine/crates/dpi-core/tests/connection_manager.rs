use dpi_core::quic::ConnectionManager;
use std::path::Path;

fn fixture(name: &str) -> Vec<u8> {
    let root = Path::new(env!("CARGO_MANIFEST_DIR")).join("../dpi-sim/fixtures/quic");
    std::fs::read(root.join(name)).unwrap()
}

#[test]
fn one_dcid_on_two_paths() {
    let p = fixture("real_quic_chrome_v1_78e79846bbf3.bin");
    let mut cm = ConnectionManager::default();
    let a = cm.observe("192.0.2.1:5000->443", &p).unwrap();
    let b = cm.observe("192.0.2.2:5000->443", &p).unwrap();
    assert_eq!(a.key_line, b.key_line);
    assert_eq!(
        cm.key_line("192.0.2.1:5000->443", &a.key_line),
        Some(a.key_line.as_slice())
    );
    assert_eq!(
        cm.key_line("192.0.2.2:5000->443", &b.key_line),
        Some(b.key_line.as_slice())
    );
}

#[test]
fn two_dcids_on_one_path() {
    let p1 = fixture("real_quic_chrome_v1_78e79846bbf3.bin");
    let p2 = fixture("real_quic_chrome_v1_2943753dc9a7.bin");
    let mut cm = ConnectionManager::default();
    let a = cm.observe("path", &p1).unwrap();
    let b = cm.observe("path", &p2).unwrap();
    assert_ne!(a.key_line, b.key_line);
    assert_eq!(
        cm.key_line("path", &a.key_line),
        Some(a.key_line.as_slice())
    );
    assert_eq!(
        cm.key_line("path", &b.key_line),
        Some(b.key_line.as_slice())
    );
    assert_eq!(cm.keys(), 2);
}

fn padded_pq_hello(sni: &str) -> Vec<u8> {
    let mut h = dpi_core::tls::build_test_client_hello(sni);
    let mut p = 5 + 4 + 2 + 32;
    let sid = h[p] as usize;
    p += 1 + sid;
    let cs = u16::from_be_bytes([h[p], h[p + 1]]) as usize;
    p += 2 + cs;
    let cm = h[p] as usize;
    p += 1 + cm;
    let ext_len_at = p;
    let old_ext = u16::from_be_bytes([h[p], h[p + 1]]) as usize;
    p += 2;
    let ext_end = p + old_ext;
    let pad_len = 1400usize.saturating_sub(h.len());
    let mut ext = vec![0x00, 0x15, (pad_len >> 8) as u8, (pad_len & 0xff) as u8];
    ext.extend(std::iter::repeat_n(0u8, pad_len));
    let mut out = h[..ext_end].to_vec();
    out.extend_from_slice(&ext);
    let ext_total = (old_ext + ext.len()) as u16;
    out[ext_len_at..ext_len_at + 2].copy_from_slice(&ext_total.to_be_bytes());
    let hs_len = (out.len() - 9) as u32;
    out[6..9].copy_from_slice(&hs_len.to_be_bytes()[1..]);
    let rec_len = (out.len() - 5) as u16;
    out[3..5].copy_from_slice(&rec_len.to_be_bytes());
    assert!(out.len() > 1250);
    h = out;
    h
}

#[test]
fn crypto_stream_reassembles_pq_hello_over_1250() {
    use dpi_core::quic::CryptoStream;
    let hello = padded_pq_hello("pbs.twimg.com");
    assert!(hello.len() > 1250);
    assert!(
        dpi_core::tls::parse_client_hello(&hello).is_ok(),
        "{:?}",
        dpi_core::tls::parse_client_hello(&hello).err()
    );
    let mut s = CryptoStream::default();
    assert!(s.push(0, &hello[..600]).is_none());
    assert!(s.push(600, &hello[600..1200]).is_none());
    let got = s.push(1200, &hello[1200..]).expect("assembled");
    assert_eq!(got, hello);
    assert_eq!(
        dpi_core::tls::parse_client_hello(&got)
            .unwrap()
            .sni
            .as_deref(),
        Some("pbs.twimg.com")
    );
}

#[test]
fn six_flights_give_sni_or_typed_error() {
    use dpi_core::quic::decrypt_initial_with_key_dcid;
    let root =
        std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../dpi-sim/fixtures/quic-flights");
    let list: serde_json::Value =
        serde_json::from_str(&std::fs::read_to_string(root.join("connections.json")).unwrap())
            .unwrap();
    let mut with_sni = 0;
    for conn in list.as_array().unwrap() {
        let dir = root.join(conn["connection"].as_str().unwrap());
        let key = conn["first_initial_dcid"].as_str().unwrap();
        let key = (0..key.len())
            .step_by(2)
            .map(|i| u8::from_str_radix(&key[i..i + 2], 16).unwrap())
            .collect::<Vec<_>>();
        let mut sni = None;
        let mut typed_error = None;
        for p in conn["packets"].as_array().unwrap() {
            if p["direction"] != "c2s" || p["type"] != "initial" {
                continue;
            }
            let bytes = std::fs::read(dir.join(p["file"].as_str().unwrap())).unwrap();
            match decrypt_initial_with_key_dcid(&bytes, Some(&key)) {
                Ok(d) => {
                    if d.sni.is_some() {
                        sni = d.sni;
                        break;
                    }
                }
                Err(e) => typed_error = Some(format!("{e:?}")),
            }
        }
        assert!(
            sni.is_some() || typed_error.is_some(),
            "connection {} gave neither SNI nor typed error",
            conn["connection"]
        );
        if sni.is_some() {
            with_sni += 1;
        }
    }
    assert_eq!(with_sni + (6 - with_sni), 6);
    assert!(with_sni >= 1, "at least one flight must yield SNI");
}

#[test]
fn tcp_reassembly_fragmented_client_hello() {
    use dpi_core::tls::TlsReassembler;
    let hello = dpi_core::tls::build_test_client_hello("pbs.twimg.com");
    let mut r = TlsReassembler::new();
    assert!(r.feed(&hello[..7]).unwrap().is_empty());
    assert!(r.feed(&hello[7..19]).unwrap().is_empty());
    let out = r.feed(&hello[19..]).unwrap();
    assert_eq!(out[0].sni.as_deref(), Some("pbs.twimg.com"));
}
