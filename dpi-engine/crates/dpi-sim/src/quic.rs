//! Structural parser for a QUIC v1/v2 Initial long-header packet.
//!
//! This validates lengths and packet type only. It does not decrypt the
//! Initial payload; Stage 4 will need a real QUIC Initial encoder/decoder.

use thiserror::Error;

#[derive(Debug, Error, Clone, PartialEq, Eq)]
pub enum QuicParseError {
    #[error("truncated QUIC packet at offset {offset}")]
    Truncated { offset: usize },
    #[error("not a QUIC long-header packet")]
    NotLongHeader,
    #[error("not a QUIC Initial packet (type bits {type_bits})")]
    NotInitial { type_bits: u8 },
    #[error("unsupported QUIC version {0:#010x}")]
    UnsupportedVersion(u32),
    #[error("version negotiation packet has no Initial payload")]
    VersionNegotiation,
    #[error("invalid connection id length {0}")]
    BadCidLength(usize),
    #[error("invalid QUIC varint")]
    BadVarint,
    #[error("payload length {declared} does not match remaining {remaining}")]
    LengthMismatch { declared: usize, remaining: usize },
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct QuicInitial {
    pub first_byte: u8,
    pub version: u32,
    pub dcid: Vec<u8>,
    pub scid: Vec<u8>,
    pub token: Vec<u8>,
    pub payload: Vec<u8>,
    pub header_len: usize,
}

impl QuicInitial {
    pub fn packet_number_len(&self) -> u8 {
        (self.first_byte & 0x03) + 1
    }

    pub fn dcid_len(&self) -> usize {
        self.dcid.len()
    }
}

fn read_varint(buf: &[u8], pos: &mut usize) -> Result<u64, QuicParseError> {
    if *pos >= buf.len() {
        return Err(QuicParseError::Truncated { offset: *pos });
    }
    let first = buf[*pos];
    let len = 1usize << (first >> 6);
    if buf.len() - *pos < len {
        return Err(QuicParseError::Truncated { offset: *pos });
    }
    let mut value = (first & 0x3f) as u64;
    for b in &buf[*pos + 1..*pos + len] {
        value = (value << 8) | *b as u64;
    }
    *pos += len;
    Ok(value)
}

/// Parse the first QUIC packet in `bytes`. Trailing coalesced packets are
/// rejected; the caller should pass exactly one datagram.
pub fn parse_initial(bytes: &[u8]) -> Result<QuicInitial, QuicParseError> {
    if bytes.len() < 7 {
        return Err(QuicParseError::Truncated { offset: 0 });
    }
    let first = bytes[0];
    if first & 0x80 == 0 {
        return Err(QuicParseError::NotLongHeader);
    }
    if first & 0x40 == 0 {
        return Err(QuicParseError::NotLongHeader);
    }

    let version = u32::from_be_bytes([bytes[1], bytes[2], bytes[3], bytes[4]]);
    if version == 0 {
        return Err(QuicParseError::VersionNegotiation);
    }
    if version != 1 && version != 0x6b33_4a5a {
        return Err(QuicParseError::UnsupportedVersion(version));
    }

    let type_bits = (first >> 4) & 0x03;
    let expected_initial = if version == 1 { 0 } else { 1 };
    if type_bits != expected_initial {
        return Err(QuicParseError::NotInitial { type_bits });
    }

    let mut pos = 5usize;
    let dcid_len = *bytes
        .get(pos)
        .ok_or(QuicParseError::Truncated { offset: pos })? as usize;
    pos += 1;
    if dcid_len > 20 {
        return Err(QuicParseError::BadCidLength(dcid_len));
    }
    if bytes.len() - pos < dcid_len {
        return Err(QuicParseError::Truncated { offset: pos });
    }
    let dcid = bytes[pos..pos + dcid_len].to_vec();
    pos += dcid_len;

    let scid_len = *bytes
        .get(pos)
        .ok_or(QuicParseError::Truncated { offset: pos })? as usize;
    pos += 1;
    if scid_len > 20 {
        return Err(QuicParseError::BadCidLength(scid_len));
    }
    if bytes.len() - pos < scid_len {
        return Err(QuicParseError::Truncated { offset: pos });
    }
    let scid = bytes[pos..pos + scid_len].to_vec();
    pos += scid_len;

    let token_len = read_varint(bytes, &mut pos)? as usize;
    if bytes.len() - pos < token_len {
        return Err(QuicParseError::Truncated { offset: pos });
    }
    let token = bytes[pos..pos + token_len].to_vec();
    pos += token_len;

    let payload_len = read_varint(bytes, &mut pos)? as usize;
    let remaining = bytes.len() - pos;
    if payload_len > remaining {
        return Err(QuicParseError::Truncated { offset: pos });
    }
    if payload_len < remaining {
        return Err(QuicParseError::LengthMismatch {
            declared: payload_len,
            remaining,
        });
    }
    let payload = bytes[pos..].to_vec();

    Ok(QuicInitial {
        first_byte: first,
        version,
        dcid,
        scid,
        token,
        payload,
        header_len: pos,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn minimal_initial() -> Vec<u8> {
        let mut out = vec![0xc0, 0x00, 0x00, 0x00, 0x01];
        out.push(8); // DCID len
        out.extend_from_slice(&[1, 2, 3, 4, 5, 6, 7, 8]);
        out.push(0); // SCID len
        out.push(0); // token len
        out.push(4); // payload len (1-byte varint)
        out.extend_from_slice(&[0xde, 0xad, 0xbe, 0xef]);
        out
    }

    #[test]
    fn parses_minimal_initial() {
        let bytes = minimal_initial();
        let p = parse_initial(&bytes).expect("valid initial");
        assert_eq!(p.version, 1);
        assert_eq!(p.dcid, vec![1, 2, 3, 4, 5, 6, 7, 8]);
        assert_eq!(p.payload, vec![0xde, 0xad, 0xbe, 0xef]);
        assert_eq!(p.header_len, 17);
    }

    #[test]
    fn parses_synthetic_v2_initial_structure() {
        let mut out = vec![0xd0, 0x6b, 0x33, 0x4a, 0x5a];
        out.push(8);
        out.extend_from_slice(&[1, 2, 3, 4, 5, 6, 7, 8]);
        out.push(0);
        out.push(0);
        out.push(4);
        out.extend_from_slice(&[0xde, 0xad, 0xbe, 0xef]);
        let p = parse_initial(&out).expect("v2 Initial");
        assert_eq!(p.version, 0x6b33_4a5a);
        assert_eq!(p.dcid, vec![1, 2, 3, 4, 5, 6, 7, 8]);
    }

    #[test]
    fn rejects_truncated_and_non_initial() {
        let mut bytes = minimal_initial();
        bytes.pop();
        assert!(matches!(
            parse_initial(&bytes),
            Err(QuicParseError::Truncated { .. })
        ));

        let mut not_initial = minimal_initial();
        not_initial[0] = 0xd0; // type bits 01
        assert!(matches!(
            parse_initial(&not_initial),
            Err(QuicParseError::NotInitial { .. })
        ));
    }

    #[test]
    fn rejects_http_bytes() {
        assert!(matches!(
            parse_initial(b"GET / HTTP/1.1\r\n\r\n"),
            Err(QuicParseError::NotLongHeader)
        ));
    }
}
