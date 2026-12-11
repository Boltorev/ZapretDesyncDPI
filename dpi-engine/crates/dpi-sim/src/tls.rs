//! Strict, panic-free reference parser for a single TLS ClientHello record.
//!
//! Stage 0 uses this parser only to validate the golden fixture corpus and to
//! prove that garbage/truncated input is rejected instead of producing a fake
//! SNI such as the observed `e    E-freshwork`. The production parser in
//! Stage 1 may reuse this code, but its public API is not frozen yet.

use thiserror::Error;

#[derive(Debug, Error, Clone, PartialEq, Eq)]
pub enum ParseError {
    #[error("not a TLS handshake record")]
    NotTls,
    #[error("truncated input at offset {offset}")]
    Truncated { offset: usize },
    #[error("bad length: {detail}")]
    BadLength { detail: String },
    #[error("bad handshake: {detail}")]
    BadHandshake { detail: String },
    #[error("bad SNI: {detail}")]
    BadSni { detail: String },
    #[error("trailing bytes after record: {count}")]
    TrailingBytes { count: usize },
    #[error("duplicate SNI extension")]
    DuplicateSni,
    #[error("invalid UTF-8 in ALPN")]
    BadAlpn,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TlsExtension {
    pub kind: u16,
    pub data: Vec<u8>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TlsClientHello {
    pub record_version: u16,
    pub handshake_version: u16,
    pub session_id: Vec<u8>,
    pub cipher_suites: Vec<u16>,
    pub compression_methods: Vec<u8>,
    pub extensions: Vec<TlsExtension>,
    pub sni: Option<String>,
    pub alpn: Vec<String>,
}

impl TlsClientHello {
    pub fn has_sni(&self) -> bool {
        self.sni.is_some()
    }
}

struct Reader<'a> {
    buf: &'a [u8],
    pos: usize,
}

impl<'a> Reader<'a> {
    fn new(buf: &'a [u8]) -> Self {
        Self { buf, pos: 0 }
    }

    fn remaining(&self) -> usize {
        self.buf.len().saturating_sub(self.pos)
    }

    fn take(&mut self, n: usize) -> Result<&'a [u8], ParseError> {
        if self.remaining() < n {
            return Err(ParseError::Truncated { offset: self.pos });
        }
        let out = &self.buf[self.pos..self.pos + n];
        self.pos += n;
        Ok(out)
    }

    fn u8(&mut self) -> Result<u8, ParseError> {
        Ok(self.take(1)?[0])
    }

    fn u16(&mut self) -> Result<u16, ParseError> {
        let b = self.take(2)?;
        Ok(u16::from_be_bytes([b[0], b[1]]))
    }

    fn u24(&mut self) -> Result<usize, ParseError> {
        let b = self.take(3)?;
        Ok(((b[0] as usize) << 16) | ((b[1] as usize) << 8) | b[2] as usize)
    }
}

/// Parse a TLS record that must contain exactly one ClientHello handshake.
pub fn parse_client_hello(bytes: &[u8]) -> Result<TlsClientHello, ParseError> {
    if bytes.len() < 5 {
        return Err(ParseError::Truncated { offset: 0 });
    }
    if bytes[0] != 0x16 {
        return Err(ParseError::NotTls);
    }
    let record_version = u16::from_be_bytes([bytes[1], bytes[2]]);
    if record_version >> 8 != 0x03 {
        return Err(ParseError::NotTls);
    }
    let record_len = u16::from_be_bytes([bytes[3], bytes[4]]) as usize;
    if record_len > bytes.len() - 5 {
        return Err(ParseError::Truncated { offset: 5 });
    }
    if record_len < bytes.len() - 5 {
        return Err(ParseError::TrailingBytes {
            count: bytes.len() - 5 - record_len,
        });
    }

    let mut r = Reader::new(&bytes[5..]);
    if r.u8()? != 0x01 {
        return Err(ParseError::BadHandshake {
            detail: "expected ClientHello (0x01)".into(),
        });
    }
    let hs_len = r.u24()?;
    if hs_len != r.remaining() {
        return Err(ParseError::BadLength {
            detail: format!("handshake length {hs_len} != body {}", r.remaining()),
        });
    }

    let handshake_version = r.u16()?;
    let _random = r.take(32)?;

    let session_len = r.u8()? as usize;
    if session_len > 32 {
        return Err(ParseError::BadLength {
            detail: format!("session_id length {session_len} > 32"),
        });
    }
    let session_id = r.take(session_len)?.to_vec();

    let suites_len = r.u16()? as usize;
    if suites_len < 2 || suites_len % 2 != 0 {
        return Err(ParseError::BadLength {
            detail: format!("cipher suites length {suites_len}"),
        });
    }
    let suites_raw = r.take(suites_len)?;
    let cipher_suites = suites_raw
        .chunks_exact(2)
        .map(|c| u16::from_be_bytes([c[0], c[1]]))
        .collect();

    let compression_len = r.u8()? as usize;
    if compression_len == 0 {
        return Err(ParseError::BadLength {
            detail: "zero compression methods".into(),
        });
    }
    let compression_methods = r.take(compression_len)?.to_vec();

    let mut extensions = Vec::new();
    if r.remaining() > 0 {
        let ext_total = r.u16()? as usize;
        if ext_total != r.remaining() {
            return Err(ParseError::BadLength {
                detail: format!("extensions length {ext_total} != {}", r.remaining()),
            });
        }
        let ext_bytes = r.take(ext_total)?;
        let mut er = Reader::new(ext_bytes);
        while er.remaining() > 0 {
            if er.remaining() < 4 {
                return Err(ParseError::Truncated { offset: er.pos });
            }
            let kind = er.u16()?;
            let len = er.u16()? as usize;
            let data = er.take(len)?.to_vec();
            extensions.push(TlsExtension { kind, data });
        }
    }

    let mut sni = None;
    let mut alpn = Vec::new();
    let mut seen_sni = false;
    for ext in &extensions {
        match ext.kind {
            0x0000 => {
                if seen_sni {
                    return Err(ParseError::DuplicateSni);
                }
                seen_sni = true;
                sni = Some(parse_server_name(&ext.data)?);
            }
            0x0010 => {
                alpn = parse_alpn(&ext.data)?;
            }
            _ => {}
        }
    }

    Ok(TlsClientHello {
        record_version,
        handshake_version,
        session_id,
        cipher_suites,
        compression_methods,
        extensions,
        sni,
        alpn,
    })
}

fn parse_server_name(data: &[u8]) -> Result<String, ParseError> {
    if data.len() < 2 {
        return Err(ParseError::Truncated { offset: 0 });
    }
    let list_len = u16::from_be_bytes([data[0], data[1]]) as usize;
    if list_len != data.len() - 2 {
        return Err(ParseError::BadSni {
            detail: format!("server_name_list length {list_len} != {}", data.len() - 2),
        });
    }
    let mut r = Reader::new(&data[2..]);
    let mut name = None;
    while r.remaining() > 0 {
        if r.remaining() < 3 {
            return Err(ParseError::Truncated { offset: r.pos });
        }
        let name_type = r.u8()?;
        let len = r.u16()? as usize;
        let raw = r.take(len)?;
        if name_type != 0 {
            // Only host_name is defined for SNI.
            return Err(ParseError::BadSni {
                detail: format!("unsupported name_type {name_type}"),
            });
        }
        if name.is_some() {
            return Err(ParseError::BadSni {
                detail: "multiple host_name entries".into(),
            });
        }
        let text = std::str::from_utf8(raw).map_err(|_| ParseError::BadSni {
            detail: "host_name is not UTF-8".into(),
        })?;
        validate_hostname(text)?;
        name = Some(text.to_ascii_lowercase());
    }
    name.ok_or_else(|| ParseError::BadSni {
        detail: "empty server_name_list".into(),
    })
}

fn parse_alpn(data: &[u8]) -> Result<Vec<String>, ParseError> {
    if data.len() < 2 {
        return Err(ParseError::Truncated { offset: 0 });
    }
    let list_len = u16::from_be_bytes([data[0], data[1]]) as usize;
    if list_len != data.len() - 2 {
        return Err(ParseError::BadLength {
            detail: format!("ALPN list length {list_len} != {}", data.len() - 2),
        });
    }
    let mut r = Reader::new(&data[2..]);
    let mut out = Vec::new();
    while r.remaining() > 0 {
        let len = r.u8()? as usize;
        let raw = r.take(len)?;
        let s = std::str::from_utf8(raw).map_err(|_| ParseError::BadAlpn)?;
        out.push(s.to_string());
    }
    Ok(out)
}

/// Hostname validator used after SNI extraction. It rejects the exact failure
/// class that produced garbage SNI in the old logs: whitespace and non-LDH
/// bytes inside a host label.
pub fn validate_hostname(name: &str) -> Result<(), ParseError> {
    if name.is_empty() || name.len() > 253 {
        return Err(ParseError::BadSni {
            detail: format!("hostname length {}", name.len()),
        });
    }
    if name.ends_with('.') {
        return Err(ParseError::BadSni {
            detail: "trailing dot".into(),
        });
    }
    for label in name.split('.') {
        if label.is_empty() {
            return Err(ParseError::BadSni {
                detail: "empty label".into(),
            });
        }
        if label.len() > 63 {
            return Err(ParseError::BadSni {
                detail: format!("label length {}", label.len()),
            });
        }
        if label.starts_with('-') || label.ends_with('-') {
            return Err(ParseError::BadSni {
                detail: format!("label starts/ends with hyphen: {label}"),
            });
        }
        for b in label.bytes() {
            let ok = b.is_ascii_alphanumeric() || b == b'-' || b == b'_';
            if !ok {
                return Err(ParseError::BadSni {
                    detail: format!("invalid byte 0x{b:02x} in label {label:?}"),
                });
            }
        }
    }
    Ok(())
}

/// A non-panicking probe used by the split heuristic: is this byte stream
/// plausibly a TLS record at all?
pub fn looks_like_tls_record(bytes: &[u8]) -> bool {
    bytes.len() >= 5 && bytes[0] == 0x16 && bytes[1] == 0x03 && (0x01..=0x03).contains(&bytes[2])
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::fixture::build_client_hello;

    #[test]
    fn parses_valid_client_hello() {
        let bytes = build_client_hello("api.x.com");
        let hello = parse_client_hello(&bytes).expect("valid hello");
        assert_eq!(hello.sni.as_deref(), Some("api.x.com"));
        assert_eq!(hello.handshake_version, 0x0303);
        assert!(hello.alpn.iter().any(|p| p == "h2"));
        assert!(hello.has_sni());
    }

    #[test]
    fn rejects_garbage_without_panicking() {
        for garbage in [
            b"GET / HTTP/1.1\r\nHost: e    E-freshwork\r\n\r\n".as_slice(),
            &[0u8; 0],
            &[0x16, 0x03, 0x01],
            &[0x17, 0x03, 0x03, 0, 1, 0],
        ] {
            let err = parse_client_hello(garbage).unwrap_err();
            assert_ne!(
                err,
                ParseError::BadSni {
                    detail: String::new()
                }
            );
        }
    }

    #[test]
    fn rejects_truncated_record() {
        let mut bytes = build_client_hello("discord.com");
        bytes.truncate(bytes.len() - 7);
        assert!(matches!(
            parse_client_hello(&bytes),
            Err(ParseError::Truncated { .. })
        ));
    }

    #[test]
    fn rejects_trailing_bytes() {
        let mut bytes = build_client_hello("discord.com");
        bytes.push(0);
        assert!(matches!(
            parse_client_hello(&bytes),
            Err(ParseError::TrailingBytes { .. })
        ));
    }

    #[test]
    fn rejects_invalid_sni() {
        assert!(validate_hostname("e    E-freshwork").is_err());
        assert!(validate_hostname("api..x.com").is_err());
        assert!(validate_hostname("-api.x.com").is_err());
        assert!(validate_hostname("api.x.com.").is_err());
        assert!(validate_hostname("api.x.com").is_ok());
    }
}
