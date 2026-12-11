use serde::{Deserialize, Serialize};
use std::fmt;

/// Typed failure taxonomy required by the project specification.
///
/// Strings are only accepted at the ingestion boundary (legacy logs, OS
/// errors). All decisions in the engine must use this enum.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ErrorKind {
    NoNetwork,
    NoRoute,
    DnsFailure,
    TcpReset,
    TlsFailure,
    QuicFailure,
    UpstreamTimeout,
    ProxyFailure,
    /// The local SOCKS5 listener refused a connection. This can be a stale
    /// process, a port collision, or a listener that is not up yet.
    LocalProxyRefused,
    /// The engine is between stop and start. The service is not failing; the
    /// controller is deliberately replacing the process.
    EngineRestarting,
    /// The target's TCP port refused the connection. This is not a local
    /// proxy failure and must not trigger a proxy restart.
    TargetRefused,
    TargetDown,
    Unknown,
}

impl ErrorKind {
    pub const ALL: [ErrorKind; 13] = [
        ErrorKind::NoNetwork,
        ErrorKind::NoRoute,
        ErrorKind::DnsFailure,
        ErrorKind::TcpReset,
        ErrorKind::TlsFailure,
        ErrorKind::QuicFailure,
        ErrorKind::UpstreamTimeout,
        ErrorKind::ProxyFailure,
        ErrorKind::LocalProxyRefused,
        ErrorKind::EngineRestarting,
        ErrorKind::TargetRefused,
        ErrorKind::TargetDown,
        ErrorKind::Unknown,
    ];

    pub fn as_str(self) -> &'static str {
        match self {
            ErrorKind::NoNetwork => "no_network",
            ErrorKind::NoRoute => "no_route",
            ErrorKind::DnsFailure => "dns_failure",
            ErrorKind::TcpReset => "tcp_reset",
            ErrorKind::TlsFailure => "tls_failure",
            ErrorKind::QuicFailure => "quic_failure",
            ErrorKind::UpstreamTimeout => "upstream_timeout",
            ErrorKind::ProxyFailure => "proxy_failure",
            ErrorKind::LocalProxyRefused => "local_proxy_refused",
            ErrorKind::EngineRestarting => "engine_restarting",
            ErrorKind::TargetRefused => "target_refused",
            ErrorKind::TargetDown => "target_down",
            ErrorKind::Unknown => "unknown",
        }
    }

    /// Failures that say something about the *strategy*, not about the network.
    pub fn is_strategy_failure(self) -> bool {
        matches!(
            self,
            ErrorKind::TcpReset | ErrorKind::TlsFailure | ErrorKind::QuicFailure
        )
    }

    /// Failures that must never be counted as a strategy failure.
    pub fn is_transport_failure(self) -> bool {
        matches!(
            self,
            ErrorKind::NoNetwork
                | ErrorKind::NoRoute
                | ErrorKind::DnsFailure
                | ErrorKind::ProxyFailure
                | ErrorKind::LocalProxyRefused
                | ErrorKind::EngineRestarting
                | ErrorKind::TargetRefused
        )
    }

    /// Service-level failure counter used by the controller.
    ///
    /// A refused local proxy or an engine restart is an orchestration event,
    /// not evidence that the bypass service failed. Counting them caused the
    /// 13:34:27 cascade rotation described in the review.
    pub fn counts_as_service_failure(self) -> bool {
        !matches!(
            self,
            ErrorKind::LocalProxyRefused | ErrorKind::EngineRestarting
        )
    }
}

impl fmt::Display for ErrorKind {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

/// Where in the connection lifetime a failure happened.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Phase {
    Resolve,
    Connect,
    Handshake,
    Data,
    Proxy,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ProbeError {
    pub kind: ErrorKind,
    pub phase: Phase,
    pub detail: String,
    /// Whether retrying the same strategy can possibly help.
    pub retryable: bool,
}

impl ProbeError {
    pub fn new(kind: ErrorKind, phase: Phase, detail: impl Into<String>) -> Self {
        Self {
            kind,
            phase,
            detail: detail.into(),
            retryable: matches!(
                kind,
                ErrorKind::UpstreamTimeout
                    | ErrorKind::TcpReset
                    | ErrorKind::ProxyFailure
                    | ErrorKind::LocalProxyRefused
                    | ErrorKind::EngineRestarting
                    | ErrorKind::TargetRefused
                    | ErrorKind::Unknown
            ),
        }
    }

    pub fn dns(detail: impl Into<String>) -> Self {
        Self::new(ErrorKind::DnsFailure, Phase::Resolve, detail)
    }

    pub fn no_route(detail: impl Into<String>) -> Self {
        Self::new(ErrorKind::NoRoute, Phase::Connect, detail)
    }

    pub fn reset(phase: Phase, detail: impl Into<String>) -> Self {
        Self::new(ErrorKind::TcpReset, phase, detail)
    }

    pub fn timeout(phase: Phase, detail: impl Into<String>) -> Self {
        Self::new(ErrorKind::UpstreamTimeout, phase, detail)
    }

    pub fn proxy(detail: impl Into<String>) -> Self {
        Self::new(ErrorKind::ProxyFailure, Phase::Proxy, detail)
    }

    pub fn local_proxy_refused(detail: impl Into<String>) -> Self {
        Self::new(ErrorKind::LocalProxyRefused, Phase::Proxy, detail)
    }

    pub fn engine_restarting(detail: impl Into<String>) -> Self {
        Self::new(ErrorKind::EngineRestarting, Phase::Proxy, detail)
    }

    pub fn target_refused(detail: impl Into<String>) -> Self {
        Self::new(ErrorKind::TargetRefused, Phase::Connect, detail)
    }

    pub fn target_down(detail: impl Into<String>) -> Self {
        Self::new(ErrorKind::TargetDown, Phase::Data, detail)
    }
}

impl fmt::Display for ProbeError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{} at {:?}: {}", self.kind, self.phase, self.detail)
    }
}

impl std::error::Error for ProbeError {}

/// Structured context for an ECONNREFUSED. The engine must classify by the
/// destination tuple and phase first; string matching is only a fallback for
/// logs that do not carry a socket address.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RefusalContext {
    pub dst_addr: std::net::IpAddr,
    pub dst_port: u16,
    pub socks_port: u16,
    pub phase: Phase,
    pub during_restart: bool,
}

pub fn classify_refusal(ctx: RefusalContext) -> ErrorKind {
    if ctx.dst_addr.is_loopback() && ctx.dst_port == ctx.socks_port {
        if ctx.during_restart || ctx.phase == Phase::Proxy {
            if ctx.during_restart {
                ErrorKind::EngineRestarting
            } else {
                ErrorKind::LocalProxyRefused
            }
        } else {
            ErrorKind::LocalProxyRefused
        }
    } else {
        ErrorKind::TargetRefused
    }
}

/// Classify a raw OS/app message at the boundary.
///
/// This is deliberately conservative and testable. It is the only place where
/// legacy string matching is allowed.
pub fn classify_message(raw: &str) -> ErrorKind {
    let s = raw.to_ascii_lowercase();

    if s.contains("engine restarting")
        || s.contains("engine_restarting")
        || s.contains("engine restart")
        || s.contains("ciadpi остановлен")
        || s.contains("restarting")
    {
        return ErrorKind::EngineRestarting;
    }
    if s.contains("local proxy refused")
        || s.contains("local_proxy_refused")
        || s.contains("local proxy")
        || s.contains("econnrefused (port 1080)")
        || s.contains("socks port")
        || s.contains("proxy port 1080")
        // The raw AppLog line from the 16:02:57 cascade has no "local proxy"
        // label, but it names 127.0.0.1 and the dynamic SOCKS port.
        || (s.contains("econnrefused") && s.contains("127.0.0.1") && s.contains("port"))
    {
        return ErrorKind::LocalProxyRefused;
    }
    if s.contains("target refused")
        || s.contains("target_refused")
        || s.contains("econnrefused")
        || s.contains("connection refused")
    {
        return ErrorKind::TargetRefused;
    }
    if s.contains("not resolved")
        || s.contains("nxdomain")
        || s.contains("no such host")
        || s.contains("name or service not known")
        || s.contains("dns failure")
        || s.contains("dns_failure")
    {
        return ErrorKind::DnsFailure;
    }
    if s.contains("network is unreachable")
        || s.contains("no route to host")
        || s.contains("unreach ip")
        || s.contains("no_route")
    {
        return ErrorKind::NoRoute;
    }
    if s.contains("proxy_failure")
        || s.contains("socks5 tunnel write")
        || s.contains("socks connect")
    {
        return ErrorKind::ProxyFailure;
    }
    if s.contains("connection reset")
        || s.contains("econnreset")
        || s.contains("reset by peer")
        || s.contains("tcp_reset")
        || s.split_whitespace().any(|w| w == "reset" || w == "rst")
    {
        return ErrorKind::TcpReset;
    }
    if s.contains("quic") {
        return ErrorKind::QuicFailure;
    }
    if s.contains("timed out")
        || s.contains("timeout")
        || s.contains("upstream_timeout")
        || s.contains("io timeout")
    {
        return ErrorKind::UpstreamTimeout;
    }
    if s.contains("tls")
        || s.contains("ssl")
        || s.contains("handshake")
        || s.contains("certificate")
    {
        return ErrorKind::TlsFailure;
    }
    // HTTP 4xx is a reachable target: the TLS handshake completed and the
    // target answered. Only 5xx / explicit target_down count as target failure.
    if s.contains("target_down") || s.contains("http 5") || s.contains("http_5") {
        return ErrorKind::TargetDown;
    }
    if s.contains("no network") || s.contains("offline") || s.contains("no_network") {
        return ErrorKind::NoNetwork;
    }
    ErrorKind::Unknown
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn taxonomy_is_total_and_stable() {
        for k in ErrorKind::ALL {
            assert_eq!(classify_message(k.as_str()), k, "round-trip {k}");
        }
    }

    #[test]
    fn strategy_failures_are_classified() {
        assert_eq!(
            classify_message("recv: Connection reset by peer"),
            ErrorKind::TcpReset
        );
        assert_eq!(
            classify_message("TLS handshake failed"),
            ErrorKind::TlsFailure
        );
        assert_eq!(
            classify_message("QUIC initial dropped"),
            ErrorKind::QuicFailure
        );
        assert!(ErrorKind::TcpReset.is_strategy_failure());
        assert!(!ErrorKind::DnsFailure.is_strategy_failure());
    }

    #[test]
    fn transport_failures_are_not_strategy_failures() {
        assert_eq!(
            classify_message("socks5: not resolved: api.x.com"),
            ErrorKind::DnsFailure
        );
        assert_eq!(
            classify_message("sendto: Network is unreachable"),
            ErrorKind::NoRoute
        );
        assert_eq!(
            classify_message("ECONNREFUSED (port 1080)"),
            ErrorKind::LocalProxyRefused
        );
        assert_eq!(
            classify_message("target refused on 443"),
            ErrorKind::TargetRefused
        );
        assert_eq!(
            classify_message("engine restarting after strategy swap"),
            ErrorKind::EngineRestarting
        );
        assert!(!ErrorKind::DnsFailure.is_strategy_failure());
        assert!(!ErrorKind::NoRoute.is_strategy_failure());
        assert!(!ErrorKind::LocalProxyRefused.is_strategy_failure());
    }

    #[test]
    fn restart_and_local_refusal_do_not_count_as_service_failure() {
        assert!(!ErrorKind::EngineRestarting.counts_as_service_failure());
        assert!(!ErrorKind::LocalProxyRefused.counts_as_service_failure());
        assert!(ErrorKind::TcpReset.counts_as_service_failure());
        assert!(ErrorKind::TargetRefused.counts_as_service_failure());
    }

    #[test]
    fn refusal_is_classified_by_destination_tuple() {
        let local = RefusalContext {
            dst_addr: "127.0.0.1".parse().unwrap(),
            dst_port: 44283,
            socks_port: 44283,
            phase: Phase::Proxy,
            during_restart: false,
        };
        assert_eq!(classify_refusal(local), ErrorKind::LocalProxyRefused);

        let restarting = RefusalContext {
            during_restart: true,
            ..local
        };
        assert_eq!(classify_refusal(restarting), ErrorKind::EngineRestarting);

        let target = RefusalContext {
            dst_addr: "1.1.1.1".parse().unwrap(),
            dst_port: 443,
            socks_port: 1080,
            phase: Phase::Connect,
            during_restart: false,
        };
        assert_eq!(classify_refusal(target), ErrorKind::TargetRefused);
    }

    #[test]
    fn http_4xx_is_not_a_target_failure() {
        assert_eq!(classify_message("HTTP 404"), ErrorKind::Unknown);
        assert_eq!(classify_message("HTTP 400"), ErrorKind::Unknown);
        assert_eq!(classify_message("HTTP 503"), ErrorKind::TargetDown);
    }
}
