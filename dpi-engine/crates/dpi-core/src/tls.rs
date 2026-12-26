//! Strict TLS ClientHello parser and TCP record reassembler.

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
    pub random: [u8; 32],
    pub session_id: Vec<u8>,
    pub cipher_suites: Vec<u16>,
    pub compression_methods: Vec<u8>,
    pub extensions: Vec<TlsExtension>,
    pub sni: Option<String>,
    /// Absolute byte offset of the SNI host_name inside the record, if present.
    pub sni_offset: Option<usize>,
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
            detail: "expected ClientHello".into(),
        });
    }
    if r.u24()? != r.remaining() {
        return Err(ParseError::BadLength {
            detail: "handshake length mismatch".into(),
        });
    }
    let handshake_version = r.u16()?;
    let random: [u8; 32] = r.take(32)?.try_into().expect("random is 32 bytes");
    let session_len = r.u8()? as usize;
    if session_len > 32 {
        return Err(ParseError::BadLength {
            detail: "session id too long".into(),
        });
    }
    let session_id = r.take(session_len)?.to_vec();

    let suites_len = r.u16()? as usize;
    if suites_len < 2 || suites_len % 2 != 0 {
        return Err(ParseError::BadLength {
            detail: "bad cipher suites length".into(),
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
        let total = r.u16()? as usize;
        if total != r.remaining() {
            return Err(ParseError::BadLength {
                detail: "extensions length mismatch".into(),
            });
        }
        let mut er = Reader::new(r.take(total)?);
        while er.remaining() > 0 {
            if er.remaining() < 4 {
                return Err(ParseError::Truncated { offset: er.pos });
            }
            let kind = er.u16()?;
            let len = er.u16()? as usize;
            extensions.push(TlsExtension {
                kind,
                data: er.take(len)?.to_vec(),
            });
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
                sni = Some(parse_sni(&ext.data)?);
            }
            0x0010 => alpn = parse_alpn(&ext.data)?,
            _ => {}
        }
    }

    let sni_offset = sni.as_ref().and_then(|host| find_sni_offset(bytes, host));
    Ok(TlsClientHello {
        record_version,
        handshake_version,
        random,
        session_id,
        cipher_suites,
        compression_methods,
        extensions,
        sni,
        sni_offset,
        alpn,
    })
}

fn find_sni_offset(bytes: &[u8], host: &str) -> Option<usize> {
    let needle = host.as_bytes();
    if needle.is_empty() || needle.len() > bytes.len() {
        return None;
    }
    bytes
        .windows(needle.len())
        .position(|window| window == needle)
}

/// Resolve the absolute SNI host_name offset from a complete ClientHello.
pub fn resolve_sni_offset(bytes: &[u8]) -> Result<Option<usize>, ParseError> {
    Ok(parse_client_hello(bytes)?.sni_offset)
}

fn parse_sni(data: &[u8]) -> Result<String, ParseError> {
    if data.len() < 2 {
        return Err(ParseError::Truncated { offset: 0 });
    }
    let list_len = u16::from_be_bytes([data[0], data[1]]) as usize;
    if list_len != data.len() - 2 {
        return Err(ParseError::BadSni {
            detail: "server_name_list length mismatch".into(),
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
        if name_type != 0 || name.is_some() {
            return Err(ParseError::BadSni {
                detail: "unsupported/duplicate name type".into(),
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
            detail: "ALPN list length mismatch".into(),
        });
    }
    let mut r = Reader::new(&data[2..]);
    let mut out = Vec::new();
    while r.remaining() > 0 {
        let len = r.u8()? as usize;
        let raw = r.take(len)?;
        out.push(
            std::str::from_utf8(raw)
                .map_err(|_| ParseError::BadAlpn)?
                .to_string(),
        );
    }
    Ok(out)
}

pub fn validate_hostname(name: &str) -> Result<(), ParseError> {
    if name.is_empty() || name.len() > 253 || name.ends_with('.') {
        return Err(ParseError::BadSni {
            detail: "invalid hostname length/trailing dot".into(),
        });
    }
    for label in name.split('.') {
        if label.is_empty() || label.len() > 63 {
            return Err(ParseError::BadSni {
                detail: "empty/oversized label".into(),
            });
        }
        if label.starts_with('-') || label.ends_with('-') {
            return Err(ParseError::BadSni {
                detail: "hyphen at label edge".into(),
            });
        }
        for b in label.bytes() {
            if !(b.is_ascii_alphanumeric() || b == b'-' || b == b'_') {
                return Err(ParseError::BadSni {
                    detail: format!("invalid byte 0x{b:02x}"),
                });
            }
        }
    }
    Ok(())
}

/// Reassembles TLS records split across arbitrary TCP reads.
#[derive(Debug, Default)]
pub struct TlsReassembler {
    buf: Vec<u8>,
}

impl TlsReassembler {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn buffered_len(&self) -> usize {
        self.buf.len()
    }

    pub fn feed(&mut self, data: &[u8]) -> Result<Vec<TlsClientHello>, ParseError> {
        self.buf.extend_from_slice(data);
        let mut out = Vec::new();
        loop {
            if self.buf.len() < 5 {
                break;
            }
            if self.buf[0] != 0x16 || self.buf[1] != 0x03 {
                return Err(ParseError::NotTls);
            }
            let len = u16::from_be_bytes([self.buf[3], self.buf[4]]) as usize;
            if self.buf.len() < 5 + len {
                break;
            }
            let record = self.buf[..5 + len].to_vec();
            self.buf.drain(..5 + len);
            out.push(parse_client_hello(&record)?);
        }
        Ok(out)
    }
}

/// Build a fake ClientHello from the real first flight.
///
/// This mirrors ByeDPI's `-n` (fake SNI) and `-Q rand` (randomized TLS fields)
/// without changing the original cipher list or extension order. The fake
/// packet never reaches the server; it only has to look like a valid
/// ClientHello to the DPI parser.
pub fn forge_client_hello(
    bytes: &[u8],
    sni: Option<&str>,
    randomize: bool,
) -> Result<Vec<u8>, ParseError> {
    let hello = parse_client_hello(bytes)?;
    let replacement_sni = match sni {
        Some(name) => {
            validate_hostname(name)?;
            Some(name.to_ascii_lowercase())
        }
        None => hello.sni.clone(),
    };

    let mut random = hello.random;
    let mut session_id = hello.session_id.clone();
    if randomize {
        let mut state = fnv1a64(bytes) | 1;
        for byte in random.iter_mut() {
            *byte = xorshift_byte(&mut state);
        }
        for byte in session_id.iter_mut() {
            *byte = xorshift_byte(&mut state);
        }
    }

    let mut extensions = hello.extensions.clone();
    if let Some(name) = replacement_sni.as_deref() {
        let Some(ext) = extensions.iter_mut().find(|ext| ext.kind == 0x0000) else {
            return Err(ParseError::BadSni {
                detail: "fake SNI requested for ClientHello without SNI".into(),
            });
        };
        let raw_name = name.as_bytes();
        let mut sni_data = Vec::with_capacity(raw_name.len() + 5);
        sni_data.extend_from_slice(&((raw_name.len() + 3) as u16).to_be_bytes());
        sni_data.push(0);
        sni_data.extend_from_slice(&(raw_name.len() as u16).to_be_bytes());
        sni_data.extend_from_slice(raw_name);
        ext.data = sni_data;
    }

    let mut ext_bytes = Vec::new();
    for ext in &extensions {
        if ext.data.len() > u16::MAX as usize {
            return Err(ParseError::BadLength {
                detail: "extension too long".into(),
            });
        }
        ext_bytes.extend_from_slice(&ext.kind.to_be_bytes());
        ext_bytes.extend_from_slice(&(ext.data.len() as u16).to_be_bytes());
        ext_bytes.extend_from_slice(&ext.data);
    }
    if ext_bytes.len() > u16::MAX as usize {
        return Err(ParseError::BadLength {
            detail: "extensions block too long".into(),
        });
    }

    let mut body = Vec::new();
    body.extend_from_slice(&hello.handshake_version.to_be_bytes());
    body.extend_from_slice(&random);
    body.push(session_id.len() as u8);
    body.extend_from_slice(&session_id);
    let suites_len = hello.cipher_suites.len() * 2;
    if suites_len > u16::MAX as usize {
        return Err(ParseError::BadLength {
            detail: "cipher suites block too long".into(),
        });
    }
    body.extend_from_slice(&(suites_len as u16).to_be_bytes());
    for suite in &hello.cipher_suites {
        body.extend_from_slice(&suite.to_be_bytes());
    }
    body.push(hello.compression_methods.len() as u8);
    body.extend_from_slice(&hello.compression_methods);
    if !extensions.is_empty() {
        body.extend_from_slice(&(ext_bytes.len() as u16).to_be_bytes());
        body.extend_from_slice(&ext_bytes);
    }

    if body.len() > 0x00ff_ffff {
        return Err(ParseError::BadLength {
            detail: "handshake too long".into(),
        });
    }
    let mut handshake = Vec::with_capacity(4 + body.len());
    handshake.push(0x01);
    handshake.push((body.len() >> 16) as u8);
    handshake.push((body.len() >> 8) as u8);
    handshake.push(body.len() as u8);
    handshake.extend_from_slice(&body);
    if handshake.len() > u16::MAX as usize {
        return Err(ParseError::BadLength {
            detail: "record too long".into(),
        });
    }
    let mut record = Vec::with_capacity(5 + handshake.len());
    record.push(0x16);
    record.extend_from_slice(&hello.record_version.to_be_bytes());
    record.extend_from_slice(&(handshake.len() as u16).to_be_bytes());
    record.extend_from_slice(&handshake);
    Ok(record)
}

fn fnv1a64(bytes: &[u8]) -> u64 {
    let mut hash = 0xcbf2_9ce4_8422_2325u64;
    for byte in bytes {
        hash ^= u64::from(*byte);
        hash = hash.wrapping_mul(0x0000_0100_0000_01b3);
    }
    hash
}

fn xorshift_byte(state: &mut u64) -> u8 {
    let mut x = *state;
    x ^= x << 13;
    x ^= x >> 7;
    x ^= x << 17;
    *state = x;
    (x >> 24) as u8
}

/// Deterministic test ClientHello; tests only.
pub fn build_test_client_hello(sni: &str) -> Vec<u8> {
    fn ext(kind: u16, data: &[u8]) -> Vec<u8> {
        let mut out = Vec::new();
        out.extend_from_slice(&kind.to_be_bytes());
        out.extend_from_slice(&(data.len() as u16).to_be_bytes());
        out.extend_from_slice(data);
        out
    }
    let name = sni.as_bytes();
    let mut sni_data = Vec::new();
    sni_data.extend_from_slice(&((name.len() + 3) as u16).to_be_bytes());
    sni_data.push(0);
    sni_data.extend_from_slice(&(name.len() as u16).to_be_bytes());
    sni_data.extend_from_slice(name);
    let exts = [
        ext(0x0000, &sni_data),
        ext(0x000a, &[0, 2, 0x00, 0x1d]),
        ext(0x000b, &[1, 0]),
    ]
    .concat();

    let mut body = Vec::new();
    body.extend_from_slice(&0x0303u16.to_be_bytes());
    body.extend_from_slice(&[7u8; 32]);
    body.push(0);
    body.extend_from_slice(&2u16.to_be_bytes());
    body.extend_from_slice(&0x1301u16.to_be_bytes());
    body.push(1);
    body.push(0);
    body.extend_from_slice(&(exts.len() as u16).to_be_bytes());
    body.extend_from_slice(&exts);

    let mut hs = vec![0x01];
    let l = body.len();
    hs.extend_from_slice(&[(l >> 16) as u8, (l >> 8) as u8, l as u8]);
    hs.extend_from_slice(&body);
    let mut rec = vec![0x16, 0x03, 0x01];
    rec.extend_from_slice(&(hs.len() as u16).to_be_bytes());
    rec.extend_from_slice(&hs);
    rec
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reassembles_split_record() {
        let hello = build_test_client_hello("api.x.com");
        let mut r = TlsReassembler::new();
        assert!(r.feed(&hello[..3]).unwrap().is_empty());
        assert!(r.feed(&hello[3..11]).unwrap().is_empty());
        let got = r.feed(&hello[11..]).unwrap();
        assert_eq!(got.len(), 1);
        assert_eq!(got[0].sni.as_deref(), Some("api.x.com"));
    }

    #[test]
    fn reassembles_two_records() {
        let a = build_test_client_hello("a.example");
        let b = build_test_client_hello("b.example");
        let mut joined = a.clone();
        joined.extend_from_slice(&b);
        let mut r = TlsReassembler::new();
        let got = r.feed(&joined).unwrap();
        assert_eq!(got.len(), 2);
        assert_eq!(got[0].sni.as_deref(), Some("a.example"));
        assert_eq!(got[1].sni.as_deref(), Some("b.example"));
    }

    #[test]
    fn resolves_sni_offset_inside_record() {
        let hello = build_test_client_hello("api.x.com");
        let offset = resolve_sni_offset(&hello).unwrap().unwrap();
        assert_eq!(&hello[offset..offset + "api.x.com".len()], b"api.x.com");
        assert_eq!(
            offset,
            hello.windows(9).position(|w| w == b"api.x.com").unwrap()
        );
    }

    #[test]
    fn rejects_bad_sni() {
        assert!(validate_hostname("e    E-freshwork").is_err());
        assert!(validate_hostname("api.x.com").is_ok());
    }

    #[test]
    fn forged_client_hello_replaces_sni_and_keeps_wire_lengths_valid() {
        let real = build_test_client_hello("api.x.com");
        let parsed_real = parse_client_hello(&real).unwrap();
        let fake = forge_client_hello(&real, Some("www.google.com"), true).unwrap();
        let parsed_fake = parse_client_hello(&fake).unwrap();
        assert_eq!(parsed_fake.sni.as_deref(), Some("www.google.com"));
        assert_ne!(parsed_fake.random, parsed_real.random);
        assert_eq!(parsed_fake.handshake_version, parsed_real.handshake_version);
        assert_eq!(parsed_fake.cipher_suites, parsed_real.cipher_suites);
        assert_eq!(fake[0], 0x16);
        let record_len = u16::from_be_bytes([fake[3], fake[4]]) as usize;
        assert_eq!(record_len, fake.len() - 5);
    }

    #[test]
    fn forged_client_hello_can_keep_fields_unchanged() {
        let real = build_test_client_hello("api.x.com");
        let fake = forge_client_hello(&real, Some("api.x.com"), false).unwrap();
        let parsed_real = parse_client_hello(&real).unwrap();
        let parsed_fake = parse_client_hello(&fake).unwrap();
        assert_eq!(parsed_fake.random, parsed_real.random);
        assert_eq!(parsed_fake.session_id, parsed_real.session_id);
        assert_eq!(fake, real);
    }
}
