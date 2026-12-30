//! Experimental Cloudflare WARP fallback transport (MASQUE, HTTP/3 CONNECT).
//!
//! WARP is reached over QUIC/HTTP/3 on UDP 443 and each proxied TCP
//! connection is an HTTP/3 CONNECT stream on a single QUIC connection.  This
//! transport is used only when the normal DPI bypass failed for a host.
//!
//! Registration and device-key enrollment are done by the application layer
//! (directly against Cloudflare); this module only consumes the enrolled
//! credentials and never calls the Cloudflare control API.

use base64::Engine as _;
use bytes::Bytes;
use std::io;
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant as StdInstant};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::sync::Mutex as AsyncMutex;

const CONNECT_TIMEOUT: Duration = Duration::from_secs(12);
const DEFAULT_SNI: &str = "consumer-masque-proxy.cloudflareclient.com";
const PREFERRED_TTL: Duration = Duration::from_secs(600);
const PREFERRED_MAX: usize = 512;

fn wlog(message: &str) {
    #[cfg(target_os = "android")]
    unsafe {
        use std::ffi::CString;
        extern "C" {
            fn __android_log_write(
                prio: i32,
                tag: *const std::os::raw::c_char,
                text: *const std::os::raw::c_char,
            ) -> i32;
        }
        let tag = CString::new("dpi-warp").unwrap();
        let text = CString::new(message.replace('\0', " ")).unwrap_or_default();
        __android_log_write(4, tag.as_ptr(), text.as_ptr());
    }
    #[cfg(not(target_os = "android"))]
    eprintln!("dpi-warp: {message}");
}

/// Enrolled WARP credentials and MASQUE endpoint parameters.
#[derive(Clone, Debug)]
pub struct WarpConfig {
    /// MASQUE endpoint IP (UDP; the port is selected from `ports`).
    pub endpoint_ip: Ipv4Addr,
    /// Candidate UDP ports for MASQUE/QUIC, tried in order.
    pub ports: Vec<u16>,
    /// TLS SNI for the MASQUE proxy.
    pub sni: String,
    /// Self-signed client certificate (DER), enrolled with Cloudflare.
    pub client_cert_der: Vec<u8>,
    /// PKCS#8 private key for the client certificate (DER).
    pub client_key_der: Vec<u8>,
    /// Pinned SPKI DER of the Cloudflare MASQUE endpoint key.
    pub peer_public_key_der: Vec<u8>,
}

impl WarpConfig {
    pub fn from_strings(
        endpoint: &str,
        ports: &str,
        sni: &str,
        client_cert_b64: &str,
        client_key_b64: &str,
        peer_public_key_b64: &str,
    ) -> Result<Self, String> {
        let endpoint: SocketAddr = endpoint
            .trim()
            .parse()
            .map_err(|e| format!("invalid endpoint: {e}"))?;
        if !endpoint.is_ipv4() {
            return Err("WARP endpoint must be IPv4".into());
        }
        let mut port_list: Vec<u16> = ports
            .split(|c: char| c == ',' || c.is_whitespace())
            .filter_map(|part| part.parse::<u16>().ok())
            .filter(|port| *port > 0)
            .collect();
        if port_list.is_empty() {
            port_list.push(endpoint.port());
        }
        port_list.dedup();
        let sni = if sni.trim().is_empty() {
            DEFAULT_SNI.to_string()
        } else {
            sni.trim().to_string()
        };
        let decode = |name: &str, text: &str| -> Result<Vec<u8>, String> {
            base64::engine::general_purpose::STANDARD
                .decode(text.trim())
                .map_err(|e| format!("invalid {name}: {e}"))
        };
        Ok(Self {
            endpoint_ip: match endpoint.ip() {
                IpAddr::V4(ip) => ip,
                IpAddr::V6(_) => return Err("WARP endpoint must be IPv4".into()),
            },
            ports: port_list,
            sni,
            client_cert_der: decode("client certificate", client_cert_b64)?,
            client_key_der: decode("client key", client_key_b64)?,
            peer_public_key_der: decode("peer public key", peer_public_key_b64)?,
        })
    }
}

/// Generated P-256 client identity for MASQUE enrollment.
#[derive(Clone, Debug)]
pub struct MasqueIdentity {
    /// SubjectPublicKeyInfo DER, base64 (sent to Cloudflare enrollment).
    pub public_key_b64: String,
    /// Self-signed certificate DER, base64.
    pub cert_der_b64: String,
    /// PKCS#8 private key DER, base64.
    pub key_der_b64: String,
}

/// Generates a fresh ECDSA P-256 key pair and self-signed client certificate.
pub fn generate_masque_identity() -> Result<MasqueIdentity, String> {
    let key_pair = rcgen::KeyPair::generate_for(&rcgen::PKCS_ECDSA_P256_SHA256)
        .map_err(|e| format!("keygen: {e}"))?;
    let params = rcgen::CertificateParams::new(Vec::<String>::new())
        .map_err(|e| format!("cert params: {e}"))?;
    let cert = params
        .self_signed(&key_pair)
        .map_err(|e| format!("self-signed cert: {e}"))?;
    let encode = |bytes: &[u8]| base64::engine::general_purpose::STANDARD.encode(bytes);
    let cert_der = cert.der().to_vec();
    let (_, parsed) =
        x509_parser::parse_x509_certificate(&cert_der).map_err(|e| format!("cert parse: {e}"))?;
    Ok(MasqueIdentity {
        public_key_b64: encode(parsed.subject_pki.raw),
        cert_der_b64: encode(&cert_der),
        key_der_b64: encode(&key_pair.serialize_der()),
    })
}

type ServiceSlot = Mutex<Option<(u64, Arc<MasqueService>)>>;

static CONFIG: OnceLock<Mutex<Option<WarpConfig>>> = OnceLock::new();
static EPOCH: AtomicU64 = AtomicU64::new(0);
static SERVICE: OnceLock<ServiceSlot> = OnceLock::new();
static PREFERRED: OnceLock<Mutex<HashMap<String, StdInstant>>> = OnceLock::new();
static LAST_STATUS: OnceLock<Mutex<String>> = OnceLock::new();
static COOLDOWN_UNTIL: OnceLock<Mutex<Option<StdInstant>>> = OnceLock::new();
static STATS: WarpStats = WarpStats::new();

use std::collections::HashMap;

fn config_slot() -> &'static Mutex<Option<WarpConfig>> {
    CONFIG.get_or_init(|| Mutex::new(None))
}

fn service_slot() -> &'static ServiceSlot {
    SERVICE.get_or_init(|| Mutex::new(None))
}

fn preferred_slot() -> &'static Mutex<HashMap<String, StdInstant>> {
    PREFERRED.get_or_init(|| Mutex::new(HashMap::new()))
}

struct WarpStats {
    attempts: AtomicU64,
    connected: AtomicU64,
    failed: AtomicU64,
}

impl WarpStats {
    const fn new() -> Self {
        Self {
            attempts: AtomicU64::new(0),
            connected: AtomicU64::new(0),
            failed: AtomicU64::new(0),
        }
    }
}

pub fn set_config(config: Option<WarpConfig>) {
    if let Ok(mut guard) = config_slot().lock() {
        *guard = config;
    }
    EPOCH.fetch_add(1, Ordering::AcqRel);
    if let Ok(mut guard) = service_slot().lock() {
        *guard = None;
    }
    if config_none() {
        if let Ok(mut pref) = preferred_slot().lock() {
            pref.clear();
        }
    }
    clear_cooldown();
}

fn clear_cooldown() {
    if let Ok(mut guard) = COOLDOWN_UNTIL.get_or_init(|| Mutex::new(None)).lock() {
        *guard = None;
    }
}

fn cooldown_remaining() -> Option<Duration> {
    let guard = COOLDOWN_UNTIL
        .get_or_init(|| Mutex::new(None))
        .lock()
        .ok()?;
    let until = (*guard)?;
    let now = StdInstant::now();
    if until > now {
        Some(until.duration_since(now))
    } else {
        None
    }
}

fn set_cooldown(seconds: u64) {
    if let Ok(mut guard) = COOLDOWN_UNTIL.get_or_init(|| Mutex::new(None)).lock() {
        *guard = Some(StdInstant::now() + Duration::from_secs(seconds));
    }
}

fn config_none() -> bool {
    config_slot().lock().map(|g| g.is_none()).unwrap_or(true)
}

pub fn is_enabled() -> bool {
    config_slot().lock().map(|g| g.is_some()).unwrap_or(false)
}

pub fn stats() -> String {
    let attempts = STATS.attempts.load(Ordering::Relaxed);
    let connected = STATS.connected.load(Ordering::Relaxed);
    let failed = STATS.failed.load(Ordering::Relaxed);
    let preferred = preferred_slot().lock().map(|g| g.len()).unwrap_or(0);
    let last = LAST_STATUS
        .get_or_init(|| Mutex::new(String::new()))
        .lock()
        .map(|s| s.clone())
        .unwrap_or_default();
    format!(
        "enabled={} attempts={attempts} connected={connected} failed={failed} preferred={preferred} last={last}",
        is_enabled()
    )
}

fn set_status(text: impl Into<String>) {
    if let Ok(mut guard) = LAST_STATUS.get_or_init(|| Mutex::new(String::new())).lock() {
        *guard = text.into();
    }
}

/// Remembers that the normal bypass failed for this host and WARP worked.
pub fn mark_preferred(host: &str) {
    let host = host.trim().trim_end_matches('.').to_ascii_lowercase();
    if host.is_empty() {
        return;
    }
    if let Ok(mut guard) = preferred_slot().lock() {
        let now = StdInstant::now();
        guard.retain(|_, seen| now.duration_since(*seen) < PREFERRED_TTL);
        if guard.len() >= PREFERRED_MAX {
            if let Some(oldest) = guard
                .iter()
                .min_by_key(|(_, seen)| **seen)
                .map(|(k, _)| k.clone())
            {
                guard.remove(&oldest);
            }
        }
        guard.insert(host, now);
    }
}

pub fn forget_preferred(host: &str) {
    let host = host.trim().trim_end_matches('.').to_ascii_lowercase();
    if let Ok(mut guard) = preferred_slot().lock() {
        guard.remove(&host);
    }
}

pub fn is_preferred(host: &str) -> bool {
    let host = host.trim().trim_end_matches('.').to_ascii_lowercase();
    let Ok(mut guard) = preferred_slot().lock() else {
        return false;
    };
    let now = StdInstant::now();
    match guard.get(&host) {
        Some(seen) if now.duration_since(*seen) < PREFERRED_TTL => true,
        Some(_) => {
            guard.remove(&host);
            false
        }
        None => false,
    }
}

// ---------------------------------------------------------------------------
// TLS pinning + HTTP/3 MASQUE client
// ---------------------------------------------------------------------------

fn provider() -> Arc<rustls::crypto::CryptoProvider> {
    #[allow(deprecated)]
    Arc::new(rustls::crypto::ring::default_provider())
}

#[derive(Debug)]
struct PinnedSpkiVerifier {
    expected_spki_der: Vec<u8>,
    provider: Arc<rustls::crypto::CryptoProvider>,
}

impl rustls::client::danger::ServerCertVerifier for PinnedSpkiVerifier {
    fn verify_server_cert(
        &self,
        end_entity: &rustls::pki_types::CertificateDer<'_>,
        _intermediates: &[rustls::pki_types::CertificateDer<'_>],
        _server_name: &rustls::pki_types::ServerName<'_>,
        _ocsp_response: &[u8],
        _now: rustls::pki_types::UnixTime,
    ) -> Result<rustls::client::danger::ServerCertVerified, rustls::Error> {
        let (_, cert) = x509_parser::parse_x509_certificate(end_entity.as_ref())
            .map_err(|e| rustls::Error::General(format!("WARP endpoint certificate parse: {e}")))?;
        if cert.subject_pki.raw == self.expected_spki_der.as_slice() {
            Ok(rustls::client::danger::ServerCertVerified::assertion())
        } else {
            Err(rustls::Error::General(
                "WARP endpoint public key does not match the enrolled pin".into(),
            ))
        }
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &rustls::pki_types::CertificateDer<'_>,
        dss: &rustls::DigitallySignedStruct,
    ) -> Result<rustls::client::danger::HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls12_signature(
            message,
            cert,
            dss,
            &self.provider.signature_verification_algorithms,
        )
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &rustls::pki_types::CertificateDer<'_>,
        dss: &rustls::DigitallySignedStruct,
    ) -> Result<rustls::client::danger::HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls13_signature(
            message,
            cert,
            dss,
            &self.provider.signature_verification_algorithms,
        )
    }

    fn supported_verify_schemes(&self) -> Vec<rustls::SignatureScheme> {
        self.provider
            .signature_verification_algorithms
            .supported_schemes()
    }
}

fn build_tls_config(cfg: &WarpConfig) -> Result<rustls::ClientConfig, String> {
    let verifier = Arc::new(PinnedSpkiVerifier {
        expected_spki_der: cfg.peer_public_key_der.clone(),
        provider: provider(),
    });
    let cert = rustls::pki_types::CertificateDer::from(cfg.client_cert_der.clone());
    let key = rustls::pki_types::PrivateKeyDer::Pkcs8(rustls::pki_types::PrivatePkcs8KeyDer::from(
        cfg.client_key_der.clone(),
    ));
    let mut tls = rustls::ClientConfig::builder_with_provider(provider())
        .with_safe_default_protocol_versions()
        .map_err(|e| format!("TLS versions: {e}"))?
        .dangerous()
        .with_custom_certificate_verifier(verifier)
        .with_client_auth_cert(vec![cert], key)
        .map_err(|e| format!("TLS client auth: {e}"))?;
    tls.alpn_protocols = vec![b"h3".to_vec()];
    Ok(tls)
}

type H3SendRequest = h3::client::SendRequest<h3_quinn::OpenStreams, Bytes>;

struct H3Client {
    send: H3SendRequest,
    connection: quinn::Connection,
    _endpoint: quinn::Endpoint,
}

struct MasqueService {
    cfg: WarpConfig,
    tls: Arc<rustls::ClientConfig>,
    client: AsyncMutex<Option<Arc<H3Client>>>,
    active_port: std::sync::Mutex<Option<u16>>,
}

impl MasqueService {
    fn new(cfg: WarpConfig, tls: rustls::ClientConfig) -> Self {
        Self {
            cfg,
            tls: Arc::new(tls),
            client: AsyncMutex::new(None),
            active_port: std::sync::Mutex::new(None),
        }
    }

    async fn connect_direct(
        &self,
        endpoint: SocketAddr,
        timeout: Duration,
    ) -> io::Result<(quinn::Endpoint, quinn::Connection)> {
        let quic_crypto = quinn::crypto::rustls::QuicClientConfig::try_from((*self.tls).clone())
            .map_err(|e| io::Error::new(io::ErrorKind::InvalidInput, format!("QUIC TLS: {e}")))?;
        let std_socket = std::net::UdpSocket::bind(("0.0.0.0", 0))?;
        protect_std_socket(&std_socket);
        std_socket.set_nonblocking(true)?;
        let endpoint_cfg = quinn::EndpointConfig::default();
        let ep = quinn::Endpoint::new(
            endpoint_cfg,
            None,
            std_socket,
            Arc::new(quinn::TokioRuntime),
        )?;
        let client_config = quinn::ClientConfig::new(Arc::new(quic_crypto));
        let connecting = ep
            .connect_with(client_config, endpoint, &self.cfg.sni)
            .map_err(|e| {
                io::Error::new(io::ErrorKind::InvalidInput, format!("QUIC connect: {e}"))
            })?;
        wlog(&format!("QUIC connect {endpoint} sni={}", self.cfg.sni));
        let connection = tokio::time::timeout(timeout, connecting)
            .await
            .map_err(|_| {
                wlog(&format!("QUIC connect timeout {endpoint}"));
                io::Error::new(io::ErrorKind::TimedOut, "WARP QUIC connect timed out")
            })?
            .map_err(|e| {
                wlog(&format!("QUIC connect error {endpoint}: {e}"));
                io::Error::new(io::ErrorKind::ConnectionRefused, format!("WARP QUIC: {e}"))
            })?;
        wlog(&format!("QUIC connected {endpoint}"));
        Ok((ep, connection))
    }

    async fn h3_client(&self) -> io::Result<Arc<H3Client>> {
        let mut guard = self.client.lock().await;
        if let Some(client) = guard.as_ref() {
            if client.connection.close_reason().is_none() {
                return Ok(client.clone());
            }
        }
        *guard = None;
        let active = self.active_port.lock().ok().and_then(|g| *g);
        let mut ports = self.cfg.ports.clone();
        if let Some(port) = active {
            ports.retain(|p| *p != port);
            ports.insert(0, port);
        }
        let mut last_error = None;
        let mut connected = None;
        let trials = if active.is_some() { 2 } else { ports.len() };
        for port in ports.into_iter().take(trials.max(1)) {
            let endpoint = SocketAddr::new(IpAddr::V4(self.cfg.endpoint_ip), port);
            let timeout = if port == active.unwrap_or(0) {
                CONNECT_TIMEOUT
            } else {
                Duration::from_millis(2000)
            };
            match self.connect_direct(endpoint, timeout).await {
                Ok(pair) => {
                    if let Ok(mut slot) = self.active_port.lock() {
                        *slot = Some(port);
                    }
                    connected = Some((pair.0, pair.1, endpoint));
                    break;
                }
                Err(error) => last_error = Some(error),
            }
        }
        let Some((endpoint, connection, endpoint_addr)) = connected else {
            return Err(last_error.unwrap_or_else(|| {
                io::Error::new(io::ErrorKind::ConnectionRefused, "WARP QUIC connect failed")
            }));
        };
        let _ = endpoint_addr;
        let h3_conn = h3_quinn::Connection::new(connection.clone());
        let mut builder = h3::client::builder();
        builder.enable_extended_connect(true);
        let (mut driver, send) = builder.build(h3_conn).await.map_err(|e| {
            wlog(&format!("HTTP/3 build error: {e}"));
            io::Error::new(io::ErrorKind::ConnectionRefused, format!("HTTP/3: {e}"))
        })?;
        wlog("HTTP/3 ready");
        tokio::spawn(async move {
            let error = futures::future::poll_fn(|cx| driver.poll_close(cx)).await;
            tracing::debug!(?error, "WARP HTTP/3 connection closed");
        });
        let client = Arc::new(H3Client {
            send,
            connection,
            _endpoint: endpoint,
        });
        *guard = Some(client.clone());
        Ok(client)
    }

    async fn open_stream_with(
        &self,
        client: &H3Client,
        target: SocketAddr,
    ) -> io::Result<tokio::io::DuplexStream> {
        let uri = format!("https://{target}");
        let request = http::Request::builder()
            .method(http::Method::CONNECT)
            .uri(&uri)
            .header(http::header::HOST, target.to_string())
            .body(())
            .map_err(|e| {
                io::Error::new(io::ErrorKind::InvalidInput, format!("CONNECT request: {e}"))
            })?;
        let mut send_request = client.send.clone();
        let mut stream = tokio::time::timeout(CONNECT_TIMEOUT, send_request.send_request(request))
            .await
            .map_err(|_| io::Error::new(io::ErrorKind::TimedOut, "WARP CONNECT timed out"))?
            .map_err(|e| {
                io::Error::new(
                    io::ErrorKind::ConnectionAborted,
                    format!("WARP CONNECT: {e}"),
                )
            })?;
        let response = tokio::time::timeout(CONNECT_TIMEOUT, stream.recv_response())
            .await
            .map_err(|_| {
                io::Error::new(io::ErrorKind::TimedOut, "WARP CONNECT response timed out")
            })?
            .map_err(|e| {
                io::Error::new(
                    io::ErrorKind::ConnectionAborted,
                    format!("WARP CONNECT response: {e}"),
                )
            })?;
        let status = response.status();
        wlog(&format!("CONNECT {target} -> {status}"));
        if !status.is_success() {
            return Err(io::Error::new(
                io::ErrorKind::ConnectionRefused,
                format!("WARP CONNECT rejected: {status}"),
            ));
        }
        let (mut send_half, mut recv_half) = stream.split();
        let (client_side, bridge_side) = tokio::io::duplex(64 * 1024);
        let (mut bridge_read, mut bridge_write) = tokio::io::split(bridge_side);
        tokio::spawn(async move {
            let mut buf = vec![0u8; 16 * 1024];
            loop {
                match bridge_read.read(&mut buf).await {
                    Ok(0) => break,
                    Ok(n) => {
                        if send_half
                            .send_data(Bytes::copy_from_slice(&buf[..n]))
                            .await
                            .is_err()
                        {
                            break;
                        }
                    }
                    Err(_) => break,
                }
            }
            let _ = send_half.finish().await;
        });
        tokio::spawn(async move {
            loop {
                match recv_half.recv_data().await {
                    Ok(Some(mut chunk)) => {
                        use bytes::Buf;
                        while chunk.has_remaining() {
                            let bytes = chunk.chunk();
                            if bytes.is_empty() {
                                break;
                            }
                            if bridge_write.write_all(bytes).await.is_err() {
                                return;
                            }
                            let len = bytes.len();
                            chunk.advance(len);
                        }
                    }
                    Ok(None) => break,
                    Err(_) => break,
                }
            }
            let _ = bridge_write.shutdown().await;
        });
        Ok(client_side)
    }
}

fn service_for_config(cfg: WarpConfig) -> io::Result<Arc<MasqueService>> {
    let epoch = EPOCH.load(Ordering::Acquire);
    if let Ok(guard) = service_slot().lock() {
        if let Some((stored_epoch, service)) = guard.as_ref() {
            if *stored_epoch == epoch {
                return Ok(service.clone());
            }
        }
    }
    let tls = build_tls_config(&cfg).map_err(|e| io::Error::new(io::ErrorKind::InvalidInput, e))?;
    let service = Arc::new(MasqueService::new(cfg, tls));
    if let Ok(mut guard) = service_slot().lock() {
        if let Some((stored_epoch, existing)) = guard.as_ref() {
            if *stored_epoch == epoch {
                return Ok(existing.clone());
            }
        }
        *guard = Some((epoch, service.clone()));
    }
    Ok(service)
}

async fn current_service() -> io::Result<Arc<MasqueService>> {
    let cfg = config_slot()
        .lock()
        .ok()
        .and_then(|g| g.clone())
        .ok_or_else(|| io::Error::new(io::ErrorKind::NotConnected, "WARP is not configured"))?;
    service_for_config(cfg)
}

fn protect_std_socket(socket: &std::net::UdpSocket) {
    #[cfg(unix)]
    {
        use std::os::fd::AsRawFd;
        let fd = socket.as_raw_fd();
        let ok = crate::server::protect_raw_fd(fd);
        if !ok {
            wlog(&format!("udp socket protect failed fd={fd}"));
        }
    }
    #[cfg(windows)]
    {
        use std::os::windows::io::AsRawSocket;
        let raw = socket.as_raw_socket() as usize;
        let ok = crate::server::protect_socket_raw(raw);
        if !ok {
            wlog(&format!("udp socket protect failed raw={raw}"));
        }
    }
}

// ---------------------------------------------------------------------------
// Public connection API
// ---------------------------------------------------------------------------

/// Resolves `host` (if needed) and opens a TCP stream to it through WARP.
pub async fn connect_host(host: &str, port: u16) -> io::Result<tokio::io::DuplexStream> {
    if !is_enabled() {
        return Err(io::Error::new(
            io::ErrorKind::NotConnected,
            "WARP is disabled",
        ));
    }
    if host.parse::<Ipv4Addr>().is_ok_and(|ip| !is_public_ipv4(ip)) {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "WARP target is not a public IPv4 address",
        ));
    }
    if let Some(remaining) = cooldown_remaining() {
        wlog(&format!(
            "WARP transport cooldown ({}ms), skipping {host}:{port}",
            remaining.as_millis()
        ));
        return Err(io::Error::new(
            io::ErrorKind::TimedOut,
            "WARP transport is cooling down after a failure",
        ));
    }
    STATS.attempts.fetch_add(1, Ordering::Relaxed);
    wlog(&format!("connect_host {host}:{port}"));
    let result = connect_host_inner(host, port).await;
    match &result {
        Ok(_) => {
            STATS.connected.fetch_add(1, Ordering::Relaxed);
            clear_cooldown();
            wlog(&format!("connected {host}:{port}"));
            set_status(format!("connected {host}:{port}"));
        }
        Err(error) => {
            STATS.failed.fetch_add(1, Ordering::Relaxed);
            if error.to_string().starts_with("WARP transport:") {
                set_cooldown(20);
                wlog("WARP transport unavailable, cooling down for 20s");
            }
            wlog(&format!("failed {host}:{port}: {error}"));
            set_status(format!("failed {host}:{port}: {error}"));
        }
    }
    result
}

async fn resolve_ipv4(host: &str, port: u16) -> io::Result<Vec<Ipv4Addr>> {
    if let Ok(ip) = host.parse::<Ipv4Addr>() {
        if !is_public_ipv4(ip) {
            return Ok(Vec::new());
        }
        return Ok(vec![ip]);
    }
    let lookup = tokio::time::timeout(
        Duration::from_secs(5),
        tokio::net::lookup_host((host, port)),
    )
    .await
    .map_err(|_| io::Error::new(io::ErrorKind::TimedOut, "WARP DNS lookup timed out"))??;
    Ok(lookup
        .filter_map(|addr| match addr.ip() {
            IpAddr::V4(ip) if is_public_ipv4(ip) => Some(ip),
            _ => None,
        })
        .collect())
}

/// Only public unicast IPv4 targets belong in WARP; local/private addresses
/// (for example the VPN's own DNS at 10.10.10.1:853) must never be tunnelled.
fn is_public_ipv4(ip: Ipv4Addr) -> bool {
    let octets = ip.octets();
    !(ip.is_private()
        || ip.is_loopback()
        || ip.is_link_local()
        || ip.is_broadcast()
        || ip.is_unspecified()
        || ip.is_documentation()
        || ip.is_multicast()
        || (octets[0] == 100 && (64..128).contains(&octets[1])))
}

async fn connect_host_inner(host: &str, port: u16) -> io::Result<tokio::io::DuplexStream> {
    let addrs = resolve_ipv4(host, port).await?;
    if addrs.is_empty() {
        return Err(io::Error::new(
            io::ErrorKind::AddrNotAvailable,
            "no IPv4 address for WARP target",
        ));
    }
    let service = current_service().await?;
    let mut client = match service.h3_client().await {
        Ok(client) => client,
        Err(error) => {
            return Err(io::Error::new(
                error.kind(),
                format!("WARP transport: {error}"),
            ));
        }
    };
    let mut last_error = None;
    for ip in addrs.into_iter().take(4) {
        let target = SocketAddr::new(IpAddr::V4(ip), port);
        match service.open_stream_with(&client, target).await {
            Ok(stream) => return Ok(stream),
            Err(error) => {
                tracing::debug!(%error, ?target, "WARP CONNECT attempt failed");
                let text = error.to_string();
                let stale = text.starts_with("WARP CONNECT:")
                    || text.starts_with("WARP CONNECT response:")
                    || text.starts_with("WARP CONNECT timed out")
                    || text.starts_with("WARP CONNECT response timed out");
                if stale {
                    // The cached QUIC connection may be stale: reconnect once
                    // and retry this target with the fresh connection.
                    {
                        let mut guard = service.client.lock().await;
                        *guard = None;
                    }
                    match service.h3_client().await {
                        Ok(fresh) => {
                            client = fresh;
                            match service.open_stream_with(&client, target).await {
                                Ok(stream) => return Ok(stream),
                                Err(retry_error) => last_error = Some(retry_error),
                            }
                        }
                        Err(transport_error) => {
                            return Err(io::Error::new(
                                transport_error.kind(),
                                format!("WARP transport: {transport_error}"),
                            ));
                        }
                    }
                } else {
                    last_error = Some(error);
                }
            }
        }
    }
    Err(last_error.unwrap_or_else(|| {
        io::Error::new(io::ErrorKind::AddrNotAvailable, "no WARP target address")
    }))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn identity_generates_der_blobs() {
        let identity = generate_masque_identity().unwrap();
        let decode = |s: &str| base64::engine::general_purpose::STANDARD.decode(s).unwrap();
        let spki = decode(&identity.public_key_b64);
        let cert = decode(&identity.cert_der_b64);
        let key = decode(&identity.key_der_b64);
        assert!(spki.len() > 60);
        assert!(cert.len() > 100);
        assert!(key.len() > 100);
        let (_, parsed) = x509_parser::parse_x509_certificate(&cert).unwrap();
        assert_eq!(parsed.subject_pki.raw, spki.as_slice());
    }

    #[test]
    fn config_parsing_rejects_bad_values() {
        assert!(WarpConfig::from_strings("bad", "443", "", "bad", "bad", "bad").is_err());
        let identity = generate_masque_identity().unwrap();
        let cfg = WarpConfig::from_strings(
            "162.159.198.2:443",
            "443,8443",
            "",
            &identity.cert_der_b64,
            &identity.key_der_b64,
            &identity.public_key_b64,
        )
        .unwrap();
        assert_eq!(cfg.endpoint_ip, Ipv4Addr::new(162, 159, 198, 2));
        assert_eq!(cfg.ports, vec![443, 8443]);
        assert_eq!(cfg.sni, DEFAULT_SNI);
    }

    #[test]
    fn preferred_host_table_roundtrip() {
        let host = "warp-test.invalid";
        assert!(!is_preferred(host));
        mark_preferred("Warp-Test.Invalid.");
        assert!(is_preferred(host));
        forget_preferred(host);
        assert!(!is_preferred(host));
    }
}
