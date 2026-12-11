//! Golden-fixture helpers.
//!
//! `build_client_hello` produces a structurally valid TLS 1.3 ClientHello with
//! the extension set a modern browser sends. It is deliberately deterministic.
//! The real captured fixtures live under `fixtures/` and are loaded from disk;
//! this builder exists so tests can create variants without shipping secrets.

use std::path::Path;

pub fn read_fixture(path: impl AsRef<Path>) -> std::io::Result<Vec<u8>> {
    std::fs::read(path)
}

fn push_u16(out: &mut Vec<u8>, value: usize) {
    out.extend_from_slice(&(value as u16).to_be_bytes());
}

fn push_u24(out: &mut Vec<u8>, value: usize) {
    out.push(((value >> 16) & 0xff) as u8);
    out.push(((value >> 8) & 0xff) as u8);
    out.push((value & 0xff) as u8);
}

fn extension(kind: u16, data: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(4 + data.len());
    out.extend_from_slice(&kind.to_be_bytes());
    push_u16(&mut out, data.len());
    out.extend_from_slice(data);
    out
}

fn sni_extension(sni: &str) -> Vec<u8> {
    let name = sni.as_bytes();
    let mut data = Vec::with_capacity(5 + name.len());
    data.extend_from_slice(&((name.len() + 3) as u16).to_be_bytes());
    data.push(0); // host_name
    push_u16(&mut data, name.len());
    data.extend_from_slice(name);
    extension(0x0000, &data)
}

fn alpn_extension(protocols: &[&[u8]]) -> Vec<u8> {
    let mut list = Vec::new();
    for p in protocols {
        list.push(p.len() as u8);
        list.extend_from_slice(p);
    }
    let mut data = Vec::new();
    push_u16(&mut data, list.len());
    data.extend_from_slice(&list);
    extension(0x0010, &data)
}

fn key_share_extension() -> Vec<u8> {
    let mut share = Vec::with_capacity(36);
    share.extend_from_slice(&0x001du16.to_be_bytes());
    push_u16(&mut share, 32);
    for i in 0..32u8 {
        share.push(i.wrapping_mul(7).wrapping_add(3));
    }
    let mut data = Vec::new();
    push_u16(&mut data, share.len());
    data.extend_from_slice(&share);
    extension(0x0033, &data)
}

/// Build a realistic modern ClientHello (TLS 1.3 + TLS 1.2 fallback).
pub fn build_client_hello(sni: &str) -> Vec<u8> {
    let mut body = Vec::new();
    body.extend_from_slice(&0x0303u16.to_be_bytes()); // legacy_version
    for i in 0..32u8 {
        body.push(i.wrapping_mul(13).wrapping_add(1));
    }
    // TLS 1.3 middlebox-compatibility session id.
    body.push(32);
    for i in 0..32u8 {
        body.push(i.wrapping_mul(3).wrapping_add(9));
    }

    let suites: [u16; 17] = [
        0x1301, 0x1302, 0x1303, 0xc02b, 0xc02f, 0xc02c, 0xc030, 0xcca9, 0xcca8, 0xc013, 0xc014,
        0x009c, 0x009d, 0x002f, 0x0035, 0x000a, 0x0005,
    ];
    push_u16(&mut body, suites.len() * 2);
    for s in suites {
        body.extend_from_slice(&s.to_be_bytes());
    }
    body.push(1);
    body.push(0); // null compression

    let mut exts = Vec::new();
    exts.extend_from_slice(&sni_extension(sni));
    exts.extend_from_slice(&extension(0x0017, &[])); // extended_master_secret
    exts.extend_from_slice(&extension(0xff01, &[0])); // renegotiation_info
    exts.extend_from_slice(&extension(
        0x000a,
        &[0, 6, 0x00, 0x1d, 0x00, 0x17, 0x00, 0x18],
    )); // supported_groups
    exts.extend_from_slice(&extension(0x000b, &[1, 0])); // ec_point_formats
    exts.extend_from_slice(&extension(0x0023, &[])); // session_ticket
    exts.extend_from_slice(&alpn_extension(&[b"h2", b"http/1.1"]));
    exts.extend_from_slice(&extension(0x0005, &[1, 0, 0, 0, 0])); // status_request
    exts.extend_from_slice(&extension(
        0x000d,
        &[
            0, 16, 0x04, 0x03, 0x08, 0x04, 0x04, 0x01, 0x05, 0x03, 0x08, 0x05, 0x05, 0x01, 0x08,
            0x06, 0x06, 0x01,
        ],
    ));
    exts.extend_from_slice(&extension(0x0012, &[])); // signed_certificate_timestamp
    exts.extend_from_slice(&key_share_extension());
    exts.extend_from_slice(&extension(0x002d, &[1, 1])); // psk_key_exchange_modes
    exts.extend_from_slice(&extension(0x002b, &[4, 0x03, 0x04, 0x03, 0x03])); // supported_versions
    exts.extend_from_slice(&extension(0x001b, &[2, 0x00, 0x02])); // compress_certificate

    push_u16(&mut body, exts.len());
    body.extend_from_slice(&exts);

    let mut handshake = Vec::with_capacity(4 + body.len());
    handshake.push(0x01);
    push_u24(&mut handshake, body.len());
    handshake.extend_from_slice(&body);

    let mut record = Vec::with_capacity(5 + handshake.len());
    record.push(0x16); // handshake
    record.extend_from_slice(&0x0301u16.to_be_bytes()); // TLS 1.0 record version
    push_u16(&mut record, handshake.len());
    record.extend_from_slice(&handshake);
    record
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::tls::parse_client_hello;

    #[test]
    fn generated_hello_round_trips() {
        let bytes = build_client_hello("youtubei.googleapis.com");
        let hello = parse_client_hello(&bytes).unwrap();
        assert_eq!(hello.sni.as_deref(), Some("youtubei.googleapis.com"));
        assert_eq!(hello.cipher_suites.len(), 17);
        assert!(hello.extensions.len() >= 10);
    }

    #[test]
    fn generated_hello_is_deterministic() {
        assert_eq!(
            build_client_hello("discord.com"),
            build_client_hello("discord.com")
        );
        assert_ne!(
            build_client_hello("discord.com"),
            build_client_hello("api.x.com")
        );
    }
}
