//! Experimental Cloudflare WARP fallback: device registration and settings.
//!
//! The transport itself lives in `dpi_core::warp`; this module only creates a
//! local P-256 MASQUE identity, enrolls it directly with Cloudflare and returns
//! the credentials that are passed to the engine in the `[warp]` TOML section.

use crate::config::Settings;
use base64::Engine as _;
use serde_json::{json, Value};
use std::io::{self, Read, Write};
use std::net::{SocketAddr, TcpStream, ToSocketAddrs};
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

pub const DEFAULT_SNI: &str = "cloudflare.com";
pub const DEFAULT_PORTS: &str = "443,500,1701,4500,4443,8443,8095";

const API_HOST: &str = "api.cloudflareclient.com";
const API_BASE: &str = "/v0a4471";
const CLIENT_VERSION: &str = "a-6.35-4471";
const USER_AGENT: &str = "WARP for Android";
const IO_TIMEOUT: Duration = Duration::from_secs(8);

#[derive(Clone, Debug)]
pub struct WarpCredentials {
    pub endpoint: String,
    pub ports: String,
    pub sni: String,
    pub client_cert: String,
    pub client_key: String,
    pub peer_public_key: String,
    pub device_id: String,
    pub addr_v4: String,
    pub registered_at: u64,
}

#[derive(Clone, Copy, Debug)]
enum Mode {
    Direct,
    Oob3,
    Tlsrec3,
    Disoob3,
    Split1,
}

impl Mode {
    const ALL: [Mode; 5] = [
        Mode::Direct,
        Mode::Split1,
        Mode::Oob3,
        Mode::Tlsrec3,
        Mode::Disoob3,
    ];

    fn label(self) -> &'static str {
        match self {
            Mode::Direct => "direct",
            Mode::Oob3 => "oob3",
            Mode::Tlsrec3 => "tlsrec3",
            Mode::Disoob3 => "disoob3",
            Mode::Split1 => "split1",
        }
    }
}

pub fn has_config(settings: &Settings) -> bool {
    !settings.warp_endpoint.trim().is_empty()
        && !settings.warp_client_cert.trim().is_empty()
        && !settings.warp_client_key.trim().is_empty()
        && !settings.warp_peer_public_key.trim().is_empty()
}

pub fn toml_section(settings: &Settings) -> String {
    if !settings.warp_enabled || !has_config(settings) {
        return String::new();
    }
    let escape = |value: &str| value.replace('\\', "\\\\").replace('"', "\\\"");
    let ports = if settings.warp_ports.trim().is_empty() {
        DEFAULT_PORTS
    } else {
        settings.warp_ports.trim()
    };
    let stored_sni = settings.warp_sni.trim();
    let sni = if stored_sni.is_empty() || stored_sni.starts_with("consumer-masque") {
        DEFAULT_SNI
    } else {
        stored_sni
    };
    let mut section = format!(
        "\n[warp]\nenabled = true\nendpoint = \"{}\"\nports = \"{}\"\nsni = \"{}\"\nclient_cert = \"{}\"\nclient_key = \"{}\"\npeer_public_key = \"{}\"\n",
        escape(settings.warp_endpoint.trim()),
        escape(ports),
        escape(sni),
        escape(settings.warp_client_cert.trim()),
        escape(settings.warp_client_key.trim()),
        escape(settings.warp_peer_public_key.trim()),
    );
    if !settings.warp_addr_v4.trim().is_empty() {
        section.push_str(&format!("addr = \"{}\"\n", escape(settings.warp_addr_v4.trim())));
    }
    let domains = crate::config::normalize_domains(&settings.warp_force_domains);
    if !domains.is_empty() {
        let list = domains
            .iter()
            .map(|domain| format!("\"{}\"", escape(domain)))
            .collect::<Vec<_>>()
            .join(", ");
        section.push_str(&format!("force_hosts = [{list}]\n"));
    }
    section
}

/// Registers a fresh local P-256 identity directly at Cloudflare.
pub fn register() -> Result<WarpCredentials, String> {
    let identity = dpi_core::warp::generate_masque_identity()
        .map_err(|e| format!("не удалось создать локальную пару ключей: {e}"))?;
    let mut errors = Vec::new();
    for mode in Mode::ALL {
        match register_with_mode(&identity, mode) {
            Ok(creds) => return Ok(creds),
            Err(error) => errors.push(format!("{}: {error}", mode.label())),
        }
    }
    Err(errors.join("; "))
}

fn register_with_mode(
    identity: &dpi_core::warp::MasqueIdentity,
    mode: Mode,
) -> Result<WarpCredentials, String> {
    let mut stream = api_stream(mode)?;
    let registration_body = registration_body();
    let registered = api_request(
        &mut stream,
        "POST",
        &format!("{API_BASE}/reg"),
        &registration_body,
        None,
    )?;
    let device_id = registered
        .get("id")
        .and_then(Value::as_str)
        .ok_or_else(|| "Cloudflare не вернул id устройства".to_string())?
        .to_string();
    let token = registered
        .get("token")
        .and_then(Value::as_str)
        .ok_or_else(|| "Cloudflare не вернул токен регистрации".to_string())?
        .to_string();

    let enroll_body = json!({
        "key": identity.public_key_b64,
        "key_type": "secp256r1",
        "tunnel_type": "masque",
        "name": "ZapretDesyncDPI",
    });
    let enrolled = api_request(
        &mut stream,
        "PATCH",
        &format!("{API_BASE}/reg/{device_id}"),
        &enroll_body,
        Some(&token),
    )?;

    let config = enrolled
        .get("config")
        .ok_or_else(|| "Cloudflare не вернул конфигурацию".to_string())?;
    let peer = config
        .get("peers")
        .and_then(Value::as_array)
        .and_then(|peers| peers.first())
        .ok_or_else(|| "Cloudflare не вернул пира".to_string())?;
    let peer_public_key = peer
        .get("public_key")
        .and_then(Value::as_str)
        .map(|raw| {
            raw.replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .chars()
                .filter(|c| !c.is_whitespace())
                .collect::<String>()
        })
        .filter(|key| !key.is_empty())
        .ok_or_else(|| "Cloudflare не вернул ключ шлюза".to_string())?;

    let endpoint = peer
        .get("endpoint")
        .ok_or_else(|| "Cloudflare не вернул endpoint".to_string())?;
    let mut ports = vec![443u16];
    if let Some(items) = endpoint.get("ports").and_then(Value::as_array) {
        for item in items {
            if let Some(port) = item.as_u64() {
                if port > 0 && port <= u16::MAX as u64 {
                    let port = port as u16;
                    if !ports.contains(&port) {
                        ports.push(port);
                    }
                }
            }
        }
    }
    let v4_raw = endpoint
        .get("v4")
        .and_then(Value::as_str)
        .unwrap_or("");
    let mut host_v4 = v4_raw.split(':').next().unwrap_or("").to_string();
    if !is_ipv4(&host_v4) {
        let host = endpoint
            .get("host")
            .and_then(Value::as_str)
            .unwrap_or("engage.cloudflareclient.com:2408")
            .split(':')
            .next()
            .unwrap_or("engage.cloudflareclient.com");
        host_v4 = resolve_ipv4(host)
            .map(|ip| ip.to_string())
            .unwrap_or_default();
    }
    if !is_ipv4(&host_v4) {
        return Err("Cloudflare не вернул IPv4-адрес шлюза".to_string());
    }
    let addr_v4 = config
        .get("interface")
        .and_then(|v| v.get("addresses"))
        .and_then(|v| v.get("v4"))
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
    Ok(WarpCredentials {
        endpoint: format!("{host_v4}:{}", ports[0]),
        ports: ports
            .iter()
            .map(u16::to_string)
            .collect::<Vec<_>>()
            .join(","),
        sni: DEFAULT_SNI.to_string(),
        client_cert: identity.cert_der_b64.clone(),
        client_key: identity.key_der_b64.clone(),
        peer_public_key,
        device_id,
        addr_v4,
        registered_at: now_ms(),
    })
}

fn is_ipv4(value: &str) -> bool {
    let parts: Vec<&str> = value.trim().split('.').collect();
    parts.len() == 4
        && parts
            .iter()
            .all(|p| p.parse::<u8>().is_ok() && !p.is_empty())
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn pseudo_random_bytes(count: usize) -> Vec<u8> {
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos() as u64)
        .unwrap_or(0x9e3779b97f4a7c15);
    let local = &nanos as *const u64 as usize as u64;
    let mut state = nanos
        ^ ((std::process::id() as u64) << 32)
        ^ local.rotate_left(17)
        ^ 0xa0761d6478bd642f;
    let mut out = Vec::with_capacity(count);
    for _ in 0..count {
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        out.push((state & 0xff) as u8);
    }
    out
}

fn registration_body() -> Value {
    let placeholder = base64::engine::general_purpose::STANDARD.encode(pseudo_random_bytes(32));
    let serial: String = pseudo_random_bytes(8)
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect();
    let timestamp = chrono::Utc::now()
        .format("%Y-%m-%dT%H:%M:%S%.3f+00:00")
        .to_string();
    json!({
        "key": placeholder,
        "install_id": "",
        "fcm_token": "",
        "tos": timestamp,
        "model": "PC",
        "serial_number": serial,
        "os_version": "",
        "key_type": "curve25519",
        "tunnel_type": "wireguard",
        "locale": "en_US",
    })
}

fn resolve_ipv4(host: &str) -> Option<std::net::Ipv4Addr> {
    let addrs = (host, 443u16).to_socket_addrs().ok()?;
    addrs.into_iter().find_map(|addr| match addr.ip() {
        std::net::IpAddr::V4(ip) => Some(ip),
        _ => None,
    })
}

fn tls_config() -> Result<Arc<rustls::ClientConfig>, String> {
    let mut roots = rustls::RootCertStore::empty();
    roots.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
    #[allow(deprecated)]
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let config = rustls::ClientConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .map_err(|e| format!("TLS versions: {e}"))?
        .with_root_certificates(roots)
        .with_no_client_auth();
    Ok(Arc::new(config))
}

type ApiTlsStream = rustls::StreamOwned<rustls::ClientConnection, DesyncStream>;

fn api_stream(mode: Mode) -> Result<ApiTlsStream, String> {
    let addrs: Vec<SocketAddr> = (API_HOST, 443u16)
        .to_socket_addrs()
        .map_err(|e| format!("DNS {API_HOST}: {e}"))?
        .filter(|addr| addr.is_ipv4())
        .collect();
    if addrs.is_empty() {
        return Err(format!("не найден IPv4-адрес {API_HOST}"));
    }
    let mut last_error = String::new();
    let mut tcp = None;
    for addr in addrs.into_iter().take(4) {
        match TcpStream::connect_timeout(&addr, IO_TIMEOUT) {
            Ok(stream) => {
                tcp = Some(stream);
                break;
            }
            Err(error) => last_error = format!("connect {addr}: {error}"),
        }
    }
    let tcp = tcp.ok_or_else(|| last_error)?;
    let _ = tcp.set_nodelay(true);
    let _ = tcp.set_read_timeout(Some(IO_TIMEOUT));
    let _ = tcp.set_write_timeout(Some(IO_TIMEOUT));
    let stream = DesyncStream::new(tcp, mode);
    let server_name = rustls::pki_types::ServerName::try_from(API_HOST.to_string())
        .map_err(|e| format!("TLS server name: {e}"))?;
    let connection = rustls::ClientConnection::new(tls_config()?, server_name)
        .map_err(|e| format!("TLS init: {e}"))?;
    Ok(rustls::StreamOwned::new(connection, stream))
}

fn api_request(
    stream: &mut ApiTlsStream,
    method: &str,
    path: &str,
    body: &Value,
    token: Option<&str>,
) -> Result<Value, String> {
    let payload = serde_json::to_vec(body).map_err(|e| format!("JSON body: {e}"))?;
    let mut head = format!(
        "{method} {path} HTTP/1.1\r\nHost: {API_HOST}\r\nUser-Agent: {USER_AGENT}\r\nCF-Client-Version: {CLIENT_VERSION}\r\nContent-Type: application/json; charset=UTF-8\r\nAccept: application/json\r\nContent-Length: {}\r\nConnection: keep-alive\r\n",
        payload.len()
    );
    if let Some(token) = token.filter(|t| !t.is_empty()) {
        head.push_str(&format!("Authorization: Bearer {token}\r\n"));
    }
    head.push_str("\r\n");
    stream
        .write_all(head.as_bytes())
        .and_then(|_| stream.write_all(&payload))
        .and_then(|_| stream.flush())
        .map_err(|e| format!("HTTP write: {e}"))?;

    let (status, response_body) = read_http_response(stream)?;
    if !(200..300).contains(&status) {
        let text = String::from_utf8_lossy(&response_body);
        return Err(format!("HTTP {status}: {}", text.chars().take(220).collect::<String>()));
    }
    serde_json::from_slice(&response_body).map_err(|e| format!("HTTP JSON: {e}"))
}

fn read_http_response(stream: &mut ApiTlsStream) -> Result<(u16, Vec<u8>), String> {
    let mut raw = Vec::new();
    let mut buf = [0u8; 4096];
    loop {
        let read = stream.read(&mut buf);
        match read {
            Ok(0) => break,
            Ok(n) => {
                raw.extend_from_slice(&buf[..n]);
                if let Some(response) = parse_http_response(&raw, false) {
                    return Ok(response);
                }
            }
            Err(error)
                if error.kind() == io::ErrorKind::WouldBlock
                    || error.kind() == io::ErrorKind::TimedOut =>
            {
                if let Some(response) = parse_http_response(&raw, true) {
                    return Ok(response);
                }
                if raw.is_empty() {
                    return Err(format!("HTTP read timeout: {error}"));
                }
                break;
            }
            Err(error) if error.kind() == io::ErrorKind::UnexpectedEof && !raw.is_empty() => break,
            Err(error) => {
                if let Some(response) = parse_http_response(&raw, true) {
                    return Ok(response);
                }
                return Err(format!("HTTP read: {error}"));
            }
        }
    }
    parse_http_response(&raw, true).ok_or_else(|| "пустой или некорректный HTTP-ответ".to_string())
}

fn parse_http_response(raw: &[u8], eof: bool) -> Option<(u16, Vec<u8>)> {
    let split = raw.windows(4).position(|w| w == b"\r\n\r\n")?;
    let head = std::str::from_utf8(&raw[..split]).ok()?;
    let mut lines = head.split("\r\n");
    let status_line = lines.next()?;
    let mut status_parts = status_line.split_whitespace();
    let _version = status_parts.next()?;
    let status = status_parts.next()?.parse::<u16>().ok()?;
    let mut content_length: Option<usize> = None;
    let mut chunked = false;
    for line in lines {
        if let Some((name, value)) = line.split_once(':') {
            let name = name.trim().to_ascii_lowercase();
            let value = value.trim();
            if name == "content-length" {
                content_length = value.parse::<usize>().ok();
            } else if name == "transfer-encoding" && value.to_ascii_lowercase().contains("chunked") {
                chunked = true;
            }
        }
    }
    let body_start = split + 4;
    let body_raw = &raw[body_start..];
    if chunked {
        let body = decode_chunked(body_raw)?;
        return Some((status, body));
    }
    if let Some(len) = content_length {
        if body_raw.len() < len {
            return None;
        }
        return Some((status, body_raw[..len].to_vec()));
    }
    if eof {
        Some((status, body_raw.to_vec()))
    } else {
        None
    }
}

fn decode_chunked(data: &[u8]) -> Option<Vec<u8>> {
    let mut out = Vec::new();
    let mut pos = 0usize;
    loop {
        let rel = data[pos..].windows(2).position(|w| w == b"\r\n")?;
        let line = std::str::from_utf8(&data[pos..pos + rel]).ok()?;
        let hex = line.split(';').next()?.trim();
        let size = usize::from_str_radix(hex, 16).ok()?;
        pos += rel + 2;
        if size == 0 {
            return Some(out);
        }
        if pos + size + 2 > data.len() {
            return None;
        }
        out.extend_from_slice(&data[pos..pos + size]);
        pos += size;
        if data.get(pos..pos + 2)? != b"\r\n" {
            return None;
        }
        pos += 2;
    }
}

struct DesyncStream {
    inner: TcpStream,
    mode: Mode,
    first_done: bool,
}

impl DesyncStream {
    fn new(inner: TcpStream, mode: Mode) -> Self {
        Self {
            inner,
            mode,
            first_done: false,
        }
    }
}

impl Read for DesyncStream {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        self.inner.read(buf)
    }
}

impl Write for DesyncStream {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        if buf.is_empty() {
            return Ok(0);
        }
        if self.first_done {
            return self.inner.write(buf);
        }
        self.first_done = true;
        send_first_flight(&mut self.inner, buf, self.mode)?;
        Ok(buf.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        self.inner.flush()
    }
}

fn sleep_ms(ms: u64) {
    std::thread::sleep(Duration::from_millis(ms));
}

fn send_first_flight(stream: &mut TcpStream, buf: &[u8], mode: Mode) -> io::Result<()> {
    match mode {
        Mode::Direct => {
            stream.write_all(buf)?;
        }
        Mode::Split1 => {
            if buf.len() > 1 {
                stream.write_all(&buf[..1])?;
                stream.flush()?;
                sleep_ms(3);
                stream.write_all(&buf[1..])?;
            } else {
                stream.write_all(buf)?;
            }
        }
        Mode::Oob3 => {
            let pos = 3.min(buf.len());
            // Exactly like dpi-core / ciadpi: prefix + urgent byte are sent
            // together in one MSG_OOB call, then the suffix is normal data.
            send_oob_urgent(stream, &buf[..pos], 0xff)?;
            sleep_ms(1);
            if pos < buf.len() {
                stream.write_all(&buf[pos..])?;
            }
        }
        Mode::Disoob3 => {
            let pos = 3.min(buf.len());
            if pos < buf.len() {
                stream.write_all(&buf[pos..])?;
                stream.flush()?;
            }
            sleep_ms(1);
            send_oob_urgent(stream, &buf[..pos], 0xff)?;
        }
        Mode::Tlsrec3 => {
            if buf.len() >= 5 && buf[0] == 0x16 {
                let body_len = ((buf[3] as usize) << 8) | buf[4] as usize;
                if body_len >= 4 && 5 + body_len <= buf.len() {
                    let version = [buf[1], buf[2]];
                    let first_len = 3usize;
                    let rest_len = body_len - first_len;
                    let mut first = Vec::with_capacity(5 + first_len);
                    first.push(0x16);
                    first.extend_from_slice(&version);
                    first.extend_from_slice(&(first_len as u16).to_be_bytes());
                    first.extend_from_slice(&buf[5..5 + first_len]);

                    let trailing = &buf[5 + body_len..];
                    let mut second =
                        Vec::with_capacity(5 + rest_len + trailing.len());
                    second.push(0x16);
                    second.extend_from_slice(&version);
                    second.extend_from_slice(&(rest_len as u16).to_be_bytes());
                    second.extend_from_slice(&buf[5 + first_len..5 + body_len]);
                    second.extend_from_slice(trailing);

                    stream.write_all(&first)?;
                    stream.flush()?;
                    sleep_ms(2);
                    stream.write_all(&second)?;
                } else {
                    stream.write_all(buf)?;
                }
            } else {
                stream.write_all(buf)?;
            }
        }
    }
    stream.flush()
}

#[cfg(windows)]
fn send_oob_urgent(stream: &TcpStream, prefix: &[u8], urgent: u8) -> io::Result<()> {
    use std::os::windows::io::AsRawSocket;
    #[link(name = "ws2_32")]
    extern "system" {
        fn send(s: usize, buf: *const u8, len: i32, flags: i32) -> i32;
    }
    const MSG_OOB: i32 = 1;
    let mut combined = prefix.to_vec();
    combined.push(urgent);
    let socket = stream.as_raw_socket() as usize;
    let mut sent = 0usize;
    while sent < combined.len() {
        let rc = unsafe {
            send(
                socket,
                combined[sent..].as_ptr(),
                (combined.len() - sent) as i32,
                MSG_OOB,
            )
        };
        if rc < 0 {
            return Err(io::Error::last_os_error());
        }
        if rc == 0 {
            return Err(io::Error::new(io::ErrorKind::WriteZero, "oob write zero"));
        }
        sent += rc as usize;
    }
    Ok(())
}

#[cfg(unix)]
fn send_oob_urgent(stream: &TcpStream, prefix: &[u8], urgent: u8) -> io::Result<()> {
    use std::os::fd::AsRawFd;
    let mut combined = prefix.to_vec();
    combined.push(urgent);
    let rc = unsafe {
        libc::send(
            stream.as_raw_fd(),
            combined.as_ptr() as *const libc::c_void,
            combined.len(),
            libc::MSG_OOB,
        )
    };
    if rc < 0 {
        Err(io::Error::last_os_error())
    } else {
        Ok(())
    }
}

#[cfg(not(any(windows, unix)))]
fn send_oob_urgent(_stream: &TcpStream, _prefix: &[u8], _urgent: u8) -> io::Result<()> {
    Err(io::Error::new(
        io::ErrorKind::Unsupported,
        "OOB is not supported on this platform",
    ))
}
