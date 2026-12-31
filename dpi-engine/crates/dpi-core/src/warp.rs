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
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant as StdInstant};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::sync::Mutex as AsyncMutex;

const CONNECT_TIMEOUT: Duration = Duration::from_secs(12);
// The MASQUE ingress returns the same pinned certificate for any SNI, so a
// common Cloudflare hostname avoids filters that block WARP's own SNI.
const DEFAULT_SNI: &str = "cloudflare.com";
const PREFERRED_TTL: Duration = Duration::from_secs(600);
const PREFERRED_MAX: usize = 512;

/// Alternative Cloudflare WARP edge IPs tried in parallel when the primary
/// registration endpoint does not answer on the current network.
const ALT_ENDPOINT_IPS: [Ipv4Addr; 8] = [
    Ipv4Addr::new(162, 159, 192, 1),
    Ipv4Addr::new(162, 159, 195, 1),
    Ipv4Addr::new(188, 114, 96, 1),
    Ipv4Addr::new(188, 114, 97, 1),
    Ipv4Addr::new(162, 159, 204, 1),
    Ipv4Addr::new(162, 159, 198, 3),
    Ipv4Addr::new(162, 159, 198, 4),
    Ipv4Addr::new(162, 159, 198, 5),
];

pub(crate) fn wlog(message: &str) {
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
    /// Client tunnel IPv4 assigned during WARP registration (CONNECT-IP).
    pub client_ip: Ipv4Addr,
    /// Hosts that must always go through WARP (manual testing list).
    pub force_hosts: Vec<String>,
    /// Route every TCP connection through WARP (per-app test mode).
    pub force_all: bool,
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
            client_ip: Ipv4Addr::new(172, 16, 0, 2),
            force_hosts: Vec::new(),
            force_all: false,
        })
    }
}

fn normalize_host_rule(raw: &str) -> Option<String> {
    let mut value = raw.trim().to_ascii_lowercase();
    if value.is_empty() || value.starts_with('#') {
        return None;
    }
    if let Some((_, rest)) = value.split_once("://") {
        value = rest.to_string();
    }
    if let Some(rest) = value.strip_prefix("//") {
        value = rest.to_string();
    }
    if let Some(pos) = value.find(|c| c == '/' || c == '?' || c == '#') {
        value.truncate(pos);
    }
    if let Some((_, host)) = value.rsplit_once('@') {
        value = host.to_string();
    }
    if let Some((host, port)) = value.rsplit_once(':') {
        if !host.contains(':') && !port.is_empty() && port.chars().all(|c| c.is_ascii_digit()) {
            value = host.to_string();
        }
    }
    if let Some(rest) = value.strip_prefix('^') {
        value = rest.to_string();
    }
    if let Some(rest) = value.strip_prefix("*.") {
        value = rest.to_string();
    }
    let value = value.trim_matches('.').to_string();
    if value.is_empty() || value.len() > 253 {
        return None;
    }
    let valid = value
        .chars()
        .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '.' || c == '-' || c == '_');
    valid.then_some(value)
}

fn host_matches_rule(host: &str, rule: &str) -> bool {
    host == rule || host.ends_with(&format!(".{rule}"))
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
type DohCache = Mutex<HashMap<String, (Vec<Ipv4Addr>, StdInstant)>>;
static DOH_CACHE: OnceLock<DohCache> = OnceLock::new();
const DOH_TTL: Duration = Duration::from_secs(600);
type ForceDomainIpCache = Mutex<HashMap<String, (Vec<Ipv4Addr>, StdInstant)>>;
type ForceIpIndex = Mutex<HashMap<Ipv4Addr, (String, StdInstant)>>;
static FORCE_DOMAIN_IPS: OnceLock<ForceDomainIpCache> = OnceLock::new();
static FORCE_IP_INDEX: OnceLock<ForceIpIndex> = OnceLock::new();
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

pub fn set_config(mut config: Option<WarpConfig>) {
    if let Some(cfg) = config.as_mut() {
        let mut rules: Vec<String> = cfg
            .force_hosts
            .iter()
            .filter_map(|rule| normalize_host_rule(rule))
            .collect();
        rules.sort();
        rules.dedup();
        cfg.force_hosts = rules;
    }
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
    if let Some(cache) = FORCE_DOMAIN_IPS.get() {
        if let Ok(mut guard) = cache.lock() {
            guard.clear();
        }
    }
    if let Some(index) = FORCE_IP_INDEX.get() {
        if let Ok(mut guard) = index.lock() {
            guard.clear();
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

/// Drops the QUIC connection, cached port and failure cooldown (used when the
/// phone switches between Wi-Fi and mobile data).
pub fn reset_transport_state() {
    EPOCH.fetch_add(1, Ordering::AcqRel);
    if let Ok(mut guard) = service_slot().lock() {
        *guard = None;
    }
    clear_cooldown();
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
    let (force_hosts, force_all) = config_slot()
        .lock()
        .ok()
        .and_then(|guard| {
            guard
                .as_ref()
                .map(|cfg| (cfg.force_hosts.len(), cfg.force_all))
        })
        .unwrap_or((0, false));
    let last = LAST_STATUS
        .get_or_init(|| Mutex::new(String::new()))
        .lock()
        .map(|s| s.clone())
        .unwrap_or_default();
    let transport_error = LAST_TRANSPORT_ERROR
        .get_or_init(|| Mutex::new(String::new()))
        .lock()
        .map(|s| s.clone())
        .unwrap_or_default();
    format!(
        "enabled={} attempts={attempts} connected={connected} failed={failed} preferred={preferred} force_hosts={force_hosts} force_all={force_all} transport_error={transport_error} last={last}",
        is_enabled()
    )
}

static LAST_TRANSPORT_ERROR: OnceLock<Mutex<String>> = OnceLock::new();

fn set_transport_error(text: impl Into<String>) {
    if let Ok(mut guard) = LAST_TRANSPORT_ERROR
        .get_or_init(|| Mutex::new(String::new()))
        .lock()
    {
        *guard = text.into();
    }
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

/// X/Twitter hosts need a trusted DoH-resolved edge before the normal bypass
/// because some carriers poison local DNS for api.x.com.
pub fn is_x_twitter_host(host: &str) -> bool {
    let host = host.trim().trim_end_matches('.').to_ascii_lowercase();
    const SUFFIXES: [&str; 5] = ["x.com", "twitter.com", "twimg.com", "t.co", "twttr.com"];
    SUFFIXES
        .iter()
        .any(|suffix| host == *suffix || host.ends_with(&format!(".{suffix}")))
}

/// Host is in the manual WARP domain list (strictly through WARP).
pub fn is_manual_forced_host(host: &str) -> bool {
    let host = host.trim().trim_end_matches('.').to_ascii_lowercase();
    if host.is_empty() {
        return false;
    }
    let Ok(guard) = config_slot().lock() else {
        return false;
    };
    let Some(cfg) = guard.as_ref() else {
        return false;
    };
    cfg.force_hosts
        .iter()
        .any(|rule| host_matches_rule(&host, rule))
}

/// Every TCP connection goes through WARP (per-app test mode).
pub fn is_force_all() -> bool {
    config_slot()
        .lock()
        .ok()
        .and_then(|guard| guard.as_ref().map(|cfg| cfg.force_all))
        .unwrap_or(false)
}

/// WARP must be attempted first and must not silently fall back to bypass.
pub fn is_strict_forced_host(host: &str) -> bool {
    is_force_all() || is_manual_forced_host(host)
}

async fn resolve_force_domain_ips(domain: &str) -> Vec<Ipv4Addr> {
    let now = StdInstant::now();
    if let Some(cache) = FORCE_DOMAIN_IPS.get() {
        if let Ok(guard) = cache.lock() {
            if let Some((ips, seen)) = guard.get(domain) {
                if now.duration_since(*seen) < DOH_TTL {
                    return ips.clone();
                }
            }
        }
    }
    let mut ips = resolve_public_ipv4(domain).await.unwrap_or_default();
    if let Ok(local) = resolve_ipv4(domain, 443).await {
        for ip in local {
            if !ips.contains(&ip) {
                ips.push(ip);
            }
        }
    }
    let cache = FORCE_DOMAIN_IPS.get_or_init(|| Mutex::new(HashMap::new()));
    if let Ok(mut guard) = cache.lock() {
        guard.insert(domain.to_string(), (ips.clone(), now));
    }
    let index = FORCE_IP_INDEX.get_or_init(|| Mutex::new(HashMap::new()));
    if let Ok(mut guard) = index.lock() {
        guard.retain(|_, (_, seen)| now.duration_since(*seen) < DOH_TTL);
        for &ip in &ips {
            guard.insert(ip, (domain.to_string(), now));
        }
    }
    ips
}

/// Resolves a plain-IP TUN target back to a domain from the manual WARP
/// list. Without this HTTP (port 80, no SNI) requests to a forced domain
/// would silently fall back to the ordinary bypass.
pub async fn force_domain_for_ip(ip: Ipv4Addr) -> Option<String> {
    let domains = {
        let guard = config_slot().lock().ok()?;
        let cfg = guard.as_ref()?;
        cfg.force_hosts.clone()
    };
    if domains.is_empty() {
        return None;
    }
    let now = StdInstant::now();
    if let Some(index) = FORCE_IP_INDEX.get() {
        if let Ok(guard) = index.lock() {
            if let Some((domain, seen)) = guard.get(&ip) {
                if now.duration_since(*seen) < DOH_TTL {
                    return Some(domain.clone());
                }
            }
        }
    }
    for domain in domains {
        let ips = resolve_force_domain_ips(&domain).await;
        if ips.contains(&ip) {
            return Some(domain);
        }
    }
    None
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

pub(crate) fn build_tls_config_with_alpn(
    cfg: &WarpConfig,
    alpn: &[u8],
) -> Result<rustls::ClientConfig, String> {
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
    tls.alpn_protocols = vec![alpn.to_vec()];
    Ok(tls)
}

fn build_tls_config(cfg: &WarpConfig) -> Result<rustls::ClientConfig, String> {
    build_tls_config_with_alpn(cfg, b"h3")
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
    h2: AsyncMutex<Option<Arc<crate::warp_h2::WarpH2Tunnel>>>,
    prefer_h2: AtomicBool,
    active_port: std::sync::Mutex<Option<u16>>,
}

impl MasqueService {
    fn new(cfg: WarpConfig, tls: rustls::ClientConfig) -> Self {
        Self {
            cfg,
            tls: Arc::new(tls),
            client: AsyncMutex::new(None),
            h2: AsyncMutex::new(None),
            prefer_h2: AtomicBool::new(false),
            active_port: std::sync::Mutex::new(None),
        }
    }

    async fn h2_tunnel(&self) -> io::Result<Arc<crate::warp_h2::WarpH2Tunnel>> {
        let mut guard = self.h2.lock().await;
        if let Some(tunnel) = guard.as_ref() {
            if tunnel.is_alive() {
                return Ok(tunnel.clone());
            }
        }
        let tunnel = crate::warp_h2::WarpH2Tunnel::connect(&self.cfg).await?;
        *guard = Some(tunnel.clone());
        Ok(tunnel)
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
        // Cloudflare closes an idle MASQUE QUIC connection after ~30 seconds,
        // which kills long-lived proxied TCP streams (for example a Twitter
        // connection that goes quiet between refreshes). Send QUIC PINGs so
        // the shared WARP tunnel stays alive while streams are open.
        let mut transport = quinn::TransportConfig::default();
        transport.keep_alive_interval(Some(Duration::from_secs(10)));
        if let Ok(idle) = quinn::IdleTimeout::try_from(Duration::from_secs(90)) {
            transport.max_idle_timeout(Some(idle));
        }
        let mut client_config = quinn::ClientConfig::new(Arc::new(quic_crypto));
        client_config.transport_config(Arc::new(transport));
        let connecting = ep
            .connect_with(client_config, endpoint, &self.cfg.sni)
            .map_err(|e| {
                io::Error::new(io::ErrorKind::InvalidInput, format!("QUIC connect: {e}"))
            })?;
        let connection = tokio::time::timeout(timeout, connecting)
            .await
            .map_err(|_| io::Error::new(io::ErrorKind::TimedOut, "WARP QUIC connect timed out"))?
            .map_err(|e| {
                io::Error::new(io::ErrorKind::ConnectionRefused, format!("WARP QUIC: {e}"))
            })?;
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
        if let Some(remaining) = cooldown_remaining() {
            return Err(io::Error::new(
                io::ErrorKind::TimedOut,
                format!("WARP cooldown ({}ms)", remaining.as_millis()),
            ));
        }
        let active = self.active_port.lock().ok().and_then(|g| *g);
        let mut candidates: Vec<(Ipv4Addr, u16)> = Vec::new();
        let mut push = |ip: Ipv4Addr, port: u16| {
            if !candidates.contains(&(ip, port)) {
                candidates.push((ip, port));
            }
        };
        if let Some(port) = active {
            push(self.cfg.endpoint_ip, port);
        }
        for &port in &self.cfg.ports {
            push(self.cfg.endpoint_ip, port);
        }
        for &ip in &ALT_ENDPOINT_IPS {
            for &port in self.cfg.ports.iter().take(4) {
                push(ip, port);
            }
        }
        type RaceFuture<'a> = std::pin::Pin<
            Box<
                dyn std::future::Future<
                        Output = io::Result<(quinn::Endpoint, quinn::Connection, SocketAddr)>,
                    > + Send
                    + 'a,
            >,
        >;
        let mut futures: Vec<RaceFuture<'_>> = Vec::with_capacity(candidates.len());
        #[cfg(target_os = "android")]
        let race_timeout = Duration::from_millis(1800);
        #[cfg(not(target_os = "android"))]
        let race_timeout = Duration::from_millis(3000);
        for (ip, port) in candidates {
            let endpoint = SocketAddr::new(IpAddr::V4(ip), port);
            futures.push(Box::pin(async move {
                let (ep, conn) = self.connect_direct(endpoint, race_timeout).await?;
                Ok((ep, conn, endpoint))
            }));
        }
        let total = futures.len();
        let (endpoint, connection, endpoint_addr) = match futures::future::select_ok(futures).await
        {
            Ok((first, _rest)) => first,
            Err(error) => {
                wlog(&format!(
                    "QUIC connect failed on all {total} endpoints: {error}"
                ));
                return Err(error);
            }
        };
        if let Ok(mut slot) = self.active_port.lock() {
            *slot = Some(endpoint_addr.port());
        }
        wlog(&format!("QUIC connected {endpoint_addr}"));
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
            wlog(&format!("WARP HTTP/3 connection closed: {error:?}"));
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
        target: &str,
    ) -> io::Result<tokio::io::DuplexStream> {
        let uri = format!("https://{target}");
        let request = http::Request::builder()
            .method(http::Method::CONNECT)
            .uri(&uri)
            .header(http::header::HOST, target)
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
        // Do NOT apply IP_UNICAST_IF to Quinn's unconnected UDP socket here:
        // on Windows that makes the QUIC handshake packets time out whenever
        // the desktop TUN is active. Leaving the socket on the normal system
        // path lets the TUN's UDP relay forward it (its own egress socket is
        // protected separately), which is verified to work with WARP.
        let _ = socket;
    }
}

// ---------------------------------------------------------------------------
// Public connection API
// ---------------------------------------------------------------------------

/// Resolves `host` (if needed) and opens a TCP stream to it through WARP.
pub async fn connect_host(host: &str, port: u16) -> io::Result<tokio::io::DuplexStream> {
    connect_host_with_target(host, None, port).await
}

/// Same as [`connect_host`], but when the caller already knows the destination
/// IPv4 (for example from a TUN TCP connection), WARP uses it directly instead
/// of resolving the SNI host again over DoH/system DNS.
pub(crate) async fn connect_host_with_target(
    host: &str,
    target_ip: Option<Ipv4Addr>,
    port: u16,
) -> io::Result<tokio::io::DuplexStream> {
    if !is_enabled() {
        return Err(io::Error::new(
            io::ErrorKind::NotConnected,
            "WARP is disabled",
        ));
    }
    if let Some(ip) = target_ip {
        if !is_public_ipv4(ip) {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "WARP target is not a public IPv4 address",
            ));
        }
    } else if host.parse::<Ipv4Addr>().is_ok_and(|ip| !is_public_ipv4(ip)) {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "WARP target is not a public IPv4 address",
        ));
    }
    STATS.attempts.fetch_add(1, Ordering::Relaxed);
    let result = connect_host_inner(host, target_ip, port).await;
    match &result {
        Ok(_) => {
            STATS.connected.fetch_add(1, Ordering::Relaxed);
            clear_cooldown();
            set_status(format!("connected {host}:{port}"));
        }
        Err(error) => {
            STATS.failed.fetch_add(1, Ordering::Relaxed);
            wlog(&format!("failed {host}:{port}: {error}"));
            set_status(format!("failed {host}:{port}: {error}"));
        }
    }
    result
}

pub(crate) fn protect_tcp_socket(socket: &tokio::net::TcpSocket) {
    #[cfg(unix)]
    {
        use std::os::fd::AsRawFd;
        let _ = crate::server::protect_raw_fd(socket.as_raw_fd());
    }
    #[cfg(windows)]
    {
        use std::os::windows::io::AsRawSocket;
        let _ = crate::server::protect_socket_raw(socket.as_raw_socket() as usize);
    }
}

/// Resolves A records over DNS-over-HTTPS (Cloudflare 1.1.1.1) to avoid
/// poisoned or hijacked local DNS answers (for example api.x.com on some
/// carriers points at a Cloudflare edge that replies with error 1034).
async fn resolve_doh_ipv4(host: &str) -> io::Result<Vec<Ipv4Addr>> {
    use std::sync::Arc;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    let socket = tokio::net::TcpSocket::new_v4()?;
    protect_tcp_socket(&socket);
    let connect = socket.connect(SocketAddr::new(IpAddr::V4(Ipv4Addr::new(1, 1, 1, 1)), 443));
    let tcp = tokio::time::timeout(Duration::from_secs(5), connect)
        .await
        .map_err(|_| io::Error::new(io::ErrorKind::TimedOut, "DoH TCP connect timed out"))??;

    let mut roots = rustls::RootCertStore::empty();
    roots.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
    let cfg = rustls::ClientConfig::builder_with_provider(provider())
        .with_safe_default_protocol_versions()
        .map_err(|e| io::Error::new(io::ErrorKind::InvalidInput, format!("DoH TLS: {e}")))?
        .with_root_certificates(roots)
        .with_no_client_auth();
    let connector = tokio_rustls::TlsConnector::from(Arc::new(cfg));
    let server_name = rustls::pki_types::ServerName::try_from("cloudflare-dns.com")
        .map_err(|e| io::Error::new(io::ErrorKind::InvalidInput, format!("DoH SNI: {e}")))?;
    let mut stream =
        tokio::time::timeout(Duration::from_secs(6), connector.connect(server_name, tcp))
            .await
            .map_err(|_| io::Error::new(io::ErrorKind::TimedOut, "DoH TLS handshake timed out"))?
            .map_err(|e| {
                io::Error::new(io::ErrorKind::ConnectionAborted, format!("DoH TLS: {e}"))
            })?;

    let request = format!(
        "GET /dns-query?name={host}&type=A HTTP/1.1\r\nHost: cloudflare-dns.com\r\naccept: application/dns-json\r\nconnection: close\r\n\r\n"
    );
    stream
        .write_all(request.as_bytes())
        .await
        .map_err(|e| io::Error::new(e.kind(), format!("DoH write: {e}")))?;
    stream
        .flush()
        .await
        .map_err(|e| io::Error::new(e.kind(), format!("DoH flush: {e}")))?;
    let mut response = Vec::new();
    tokio::time::timeout(Duration::from_secs(6), stream.read_to_end(&mut response))
        .await
        .map_err(|_| io::Error::new(io::ErrorKind::TimedOut, "DoH read timed out"))?
        .map_err(|e| io::Error::new(e.kind(), format!("DoH read: {e}")))?;
    let split = response
        .windows(4)
        .position(|w| w == b"\r\n\r\n")
        .ok_or_else(|| io::Error::new(io::ErrorKind::InvalidData, "DoH response has no body"))?;
    let body = &response[split + 4..];
    let json: serde_json::Value = serde_json::from_slice(body)
        .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, format!("DoH JSON: {e}")))?;
    let mut ips = Vec::new();
    if let Some(answers) = json.get("Answer").and_then(|v| v.as_array()) {
        for answer in answers {
            if answer.get("type").and_then(|v| v.as_u64()) == Some(1) {
                if let Some(ip) = answer
                    .get("data")
                    .and_then(|v| v.as_str())
                    .and_then(|s| s.parse::<Ipv4Addr>().ok())
                {
                    if is_public_ipv4(ip) && !ips.contains(&ip) {
                        ips.push(ip);
                    }
                }
            }
        }
    }
    if ips.is_empty() {
        return Err(io::Error::new(
            io::ErrorKind::AddrNotAvailable,
            "DoH returned no A records",
        ));
    }
    Ok(ips)
}

/// Trusted DoH resolution with a short-lived in-memory cache.
pub async fn resolve_doh_cached(host: &str) -> io::Result<Vec<Ipv4Addr>> {
    let key = host.trim().trim_end_matches('.').to_ascii_lowercase();
    if let Ok(guard) = DOH_CACHE.get_or_init(|| Mutex::new(HashMap::new())).lock() {
        if let Some((ips, seen)) = guard.get(&key) {
            if seen.elapsed() < DOH_TTL {
                return Ok(ips.clone());
            }
        }
    }
    let ips = resolve_doh_ipv4(&key).await?;
    if let Ok(mut guard) = DOH_CACHE.get_or_init(|| Mutex::new(HashMap::new())).lock() {
        if guard.len() > 128 {
            guard.retain(|_, (_, seen)| seen.elapsed() < DOH_TTL);
        }
        guard.insert(key, (ips.clone(), StdInstant::now()));
    }
    Ok(ips)
}

/// Public helper: trusted DoH resolution for hosts that need the WARP
/// fallback or a corrected address for the normal bypass.
pub async fn resolve_public_ipv4(host: &str) -> Option<Vec<Ipv4Addr>> {
    resolve_doh_cached(host).await.ok()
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

async fn attempt_warp_connect(
    service: &MasqueService,
    client: &mut Arc<H3Client>,
    target: &str,
) -> io::Result<tokio::io::DuplexStream> {
    match service.open_stream_with(client, target).await {
        Ok(stream) => Ok(stream),
        Err(error) => {
            let text = error.to_string();
            let stale = text.starts_with("WARP CONNECT:")
                || text.starts_with("WARP CONNECT response:")
                || text.starts_with("WARP CONNECT timed out")
                || text.starts_with("WARP CONNECT response timed out");
            if !stale {
                return Err(error);
            }
            // The cached QUIC connection may be stale: reconnect once and
            // retry the same target with the fresh connection.
            {
                let mut guard = service.client.lock().await;
                *guard = None;
            }
            let fresh = service
                .h3_client()
                .await
                .map_err(|e| io::Error::new(e.kind(), format!("WARP transport: {e}")))?;
            *client = fresh;
            service.open_stream_with(client, target).await
        }
    }
}

fn is_transport_error(error: &io::Error) -> bool {
    error.to_string().starts_with("WARP transport:")
}

async fn connect_host_inner(
    host: &str,
    target_ip: Option<Ipv4Addr>,
    port: u16,
) -> io::Result<tokio::io::DuplexStream> {
    let service = current_service().await?;
    let addrs: Vec<Ipv4Addr> = if let Some(ip) = target_ip {
        vec![ip]
    } else if let Ok(ip) = host.parse::<Ipv4Addr>() {
        if !is_public_ipv4(ip) {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "WARP target is not a public IPv4 address",
            ));
        }
        vec![ip]
    } else {
        let host = host.trim().trim_matches(|c| c == '[' || c == ']');
        // Prefer trusted DoH answers over the local resolver: some carriers
        // hijack DNS for specific hosts (for example api.x.com).
        let mut addrs = match resolve_doh_cached(host).await {
            Ok(ips) => ips,
            Err(error) => {
                wlog(&format!("DoH resolve {host} failed: {error}"));
                Vec::new()
            }
        };
        match resolve_ipv4(host, port).await {
            Ok(local) => {
                for ip in local {
                    if !addrs.contains(&ip) {
                        addrs.push(ip);
                    }
                }
            }
            Err(error) => {
                if addrs.is_empty() {
                    return Err(error);
                }
            }
        }
        if addrs.is_empty() {
            return Err(io::Error::new(
                io::ErrorKind::AddrNotAvailable,
                "no IPv4 address for WARP target",
            ));
        }
        addrs.into_iter().take(4).collect()
    };

    let force_h2_env = std::env::var("ZAPRET_WARP_TRANSPORT")
        .ok()
        .is_some_and(|v| v.eq_ignore_ascii_case("h2"));
    let prefer_h2 = force_h2_env || service.prefer_h2.load(Ordering::Acquire);
    let mut last_error: Option<io::Error> = None;

    if !prefer_h2 {
        match service.h3_client().await {
            Ok(mut client) => {
                for &ip in &addrs {
                    let target = format!("{ip}:{port}");
                    match attempt_warp_connect(&service, &mut client, &target).await {
                        Ok(stream) => return Ok(stream),
                        Err(error) => {
                            if is_transport_error(&error) {
                                wlog(&format!("WARP HTTP/3 transport failed: {error}"));
                                set_transport_error(error.to_string());
                                set_cooldown(20);
                                service.prefer_h2.store(true, Ordering::Release);
                                last_error = Some(error);
                                break;
                            }
                            last_error = Some(error);
                        }
                    }
                }
            }
            Err(error) => {
                let wrapped = io::Error::new(
                    error.kind(),
                    format!("WARP transport: {error}"),
                );
                if !error.to_string().contains("cooldown") {
                    wlog(&format!("WARP HTTP/3 unavailable, trying HTTP/2: {error}"));
                    set_transport_error(wrapped.to_string());
                    set_cooldown(20);
                    service.prefer_h2.store(true, Ordering::Release);
                }
                last_error = Some(wrapped);
            }
        }
    }

    if prefer_h2 || last_error.is_some() || force_h2_env {
        match service.h2_tunnel().await {
            Ok(tunnel) => {
                let mut h2_error = None;
                for &ip in &addrs {
                    match tunnel.connect_tcp(ip, port).await {
                        Ok(stream) => return Ok(stream),
                        Err(error) => {
                            wlog(&format!("WARP HTTP/2 target {ip}:{port} failed: {error}"));
                            h2_error = Some(io::Error::new(
                                error.kind(),
                                format!("WARP H2 target: {error}"),
                            ));
                            if !tunnel.is_alive() {
                                break;
                            }
                        }
                    }
                }
                if let Some(error) = h2_error {
                    last_error = Some(error);
                }
            }
            Err(error) => {
                let wrapped = io::Error::new(
                    error.kind(),
                    format!("WARP transport: HTTP/2: {error}"),
                );
                set_transport_error(wrapped.to_string());
                wlog(&format!("WARP HTTP/2 unavailable: {error}"));
                last_error = Some(wrapped);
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
    fn manual_force_hosts_match_subdomains_and_force_all() {
        assert_eq!(normalize_host_rule(" ^*.Example.COM. "), Some("example.com".into()));
        assert_eq!(
            normalize_host_rule("https://Example.com:443/video?x=1"),
            Some("example.com".into())
        );
        assert!(host_matches_rule("www.example.com", "example.com"));
        assert!(!host_matches_rule("notexample.com", "example.com"));
        let identity = generate_masque_identity().unwrap();
        let mut cfg = WarpConfig::from_strings(
            "162.159.198.2:443",
            "443",
            "",
            &identity.cert_der_b64,
            &identity.key_der_b64,
            &identity.public_key_b64,
        )
        .unwrap();
        cfg.force_hosts = vec!["*.Example.com".into(), "site.org".into()];
        cfg.force_all = true;
        set_config(Some(cfg));
        assert!(is_enabled());
        assert!(is_force_all());
        assert!(is_manual_forced_host("api.example.com"));
        assert!(is_strict_forced_host("site.org"));
        assert!(!is_manual_forced_host("other.net"));
        set_config(None);
        assert!(!is_force_all());
        assert!(!is_manual_forced_host("api.example.com"));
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
