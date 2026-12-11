use crate::error::ErrorKind;
use crate::prng::{stable_hash, DeterministicRng};
use serde::{Deserialize, Serialize};
use std::net::IpAddr;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum DnsFault {
    Nxdomain,
    Timeout,
    Servfail,
    Empty,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SessionSelector {
    pub modulo: u32,
    pub remainder: u32,
}

impl SessionSelector {
    pub fn matches(&self, session: u32) -> bool {
        self.modulo != 0 && session % self.modulo == self.remainder % self.modulo
    }
}

/// One deterministic DPI fault rule. Rules are data, not code.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct FaultRule {
    #[serde(default)]
    pub id: Option<String>,
    #[serde(default)]
    pub host: Option<String>,
    #[serde(default)]
    pub ip: Option<IpAddr>,
    #[serde(default)]
    pub strategy: Option<String>,
    #[serde(default)]
    pub session: Option<SessionSelector>,
    #[serde(default = "default_probability")]
    pub probability: u8,
    #[serde(flatten)]
    pub fault: Fault,
}

fn default_probability() -> u8 {
    100
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum Fault {
    Dns {
        mode: DnsFault,
    },
    NoRoute,
    TcpReset {
        #[serde(default)]
        after_bytes: Option<u64>,
    },
    Timeout {
        after_ms: u64,
    },
    SniDrop {
        contains: String,
    },
    FingerprintDrop {
        #[serde(default)]
        reason: String,
        #[serde(default)]
        requires_sni: Option<bool>,
    },
    QuicBreak,
    Partial {
        keep_bytes: u64,
    },
    HttpStatus {
        code: u16,
    },
    TlsAlert {
        alert: u8,
    },
}

impl Fault {
    pub fn kind(&self) -> ErrorKind {
        match self {
            Fault::Dns { .. } => ErrorKind::DnsFailure,
            Fault::NoRoute => ErrorKind::NoRoute,
            Fault::TcpReset { .. } => ErrorKind::TcpReset,
            Fault::Timeout { .. } => ErrorKind::UpstreamTimeout,
            Fault::SniDrop { .. } => ErrorKind::TcpReset,
            Fault::FingerprintDrop { .. } => ErrorKind::TcpReset,
            Fault::QuicBreak => ErrorKind::QuicFailure,
            Fault::Partial { .. } => ErrorKind::UpstreamTimeout,
            Fault::HttpStatus { code } => {
                if *code >= 500 {
                    ErrorKind::TargetDown
                } else {
                    ErrorKind::Unknown
                }
            }
            Fault::TlsAlert { .. } => ErrorKind::TlsFailure,
        }
    }

    pub fn label(&self) -> &'static str {
        match self {
            Fault::Dns { .. } => "dns",
            Fault::NoRoute => "no_route",
            Fault::TcpReset { .. } => "tcp_reset",
            Fault::Timeout { .. } => "timeout",
            Fault::SniDrop { .. } => "sni_drop",
            Fault::FingerprintDrop { .. } => "fingerprint_drop",
            Fault::QuicBreak => "quic_break",
            Fault::Partial { .. } => "partial",
            Fault::HttpStatus { .. } => "http_status",
            Fault::TlsAlert { .. } => "tls_alert",
        }
    }
}

impl FaultRule {
    pub fn rule_id(&self) -> String {
        self.id.clone().unwrap_or_else(|| {
            format!(
                "{}:{}:{:?}:{:?}",
                self.host.as_deref().unwrap_or("*"),
                self.ip.map(|i| i.to_string()).unwrap_or_else(|| "*".into()),
                self.strategy.as_deref().unwrap_or("*"),
                self.fault.label()
            )
        })
    }

    fn host_matches(&self, host: &str) -> bool {
        match &self.host {
            None => true,
            Some(pattern) if pattern.starts_with('.') => host.ends_with(pattern),
            Some(pattern) if pattern.contains('*') => {
                let parts: Vec<&str> = pattern.split('*').collect();
                let mut rest = host;
                for (i, part) in parts.iter().enumerate() {
                    if part.is_empty() {
                        continue;
                    }
                    if i == 0 {
                        if !rest.starts_with(part) {
                            return false;
                        }
                        rest = &rest[part.len()..];
                    } else if i == parts.len() - 1 {
                        return rest.ends_with(part);
                    } else if let Some(pos) = rest.find(part) {
                        rest = &rest[pos + part.len()..];
                    } else {
                        return false;
                    }
                }
                true
            }
            Some(pattern) => host.eq_ignore_ascii_case(pattern),
        }
    }

    pub fn matches_target(&self, host: &str, ip: IpAddr, strategy: &str, session: u32) -> bool {
        if !self.host_matches(host) {
            return false;
        }
        if let Some(rule_ip) = self.ip {
            if rule_ip != ip {
                return false;
            }
        }
        if let Some(rule_strategy) = &self.strategy {
            if rule_strategy != strategy {
                return false;
            }
        }
        if let Some(session_selector) = &self.session {
            if !session_selector.matches(session) {
                return false;
            }
        }
        true
    }

    /// Deterministic probability draw. The draw is derived from the rule id and
    /// the session, so replaying the same scenario yields the same faults.
    pub fn applies(
        &self,
        host: &str,
        ip: IpAddr,
        strategy: &str,
        session: u32,
        rng: &mut DeterministicRng,
    ) -> bool {
        if !self.matches_target(host, ip, strategy, session) {
            return false;
        }
        if self.probability >= 100 {
            return true;
        }
        if self.probability == 0 {
            return false;
        }
        let mut local = DeterministicRng::new(
            stable_hash(&self.rule_id())
                ^ (session as u64).wrapping_mul(0x9E37_79B9_7F4A_7C15)
                ^ rng.next_u64(),
        );
        local.chance(self.probability)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn rule() -> FaultRule {
        FaultRule {
            id: None,
            host: Some("api.x.com".into()),
            ip: None,
            strategy: None,
            session: None,
            probability: 100,
            fault: Fault::Dns {
                mode: DnsFault::Nxdomain,
            },
        }
    }

    #[test]
    fn host_matching_is_exact_and_suffix_aware() {
        let r = rule();
        assert!(r.matches_target("api.x.com", "1.1.1.1".parse().unwrap(), "s", 0));
        assert!(!r.matches_target("x.com", "1.1.1.1".parse().unwrap(), "s", 0));

        let suffix = FaultRule {
            host: Some(".discord.com".into()),
            ..r
        };
        assert!(suffix.matches_target("cdn.discord.com", "1.1.1.1".parse().unwrap(), "s", 0));
    }

    #[test]
    fn session_selector_is_deterministic() {
        let r = FaultRule {
            session: Some(SessionSelector {
                modulo: 2,
                remainder: 1,
            }),
            ..rule()
        };
        let ip = "1.1.1.1".parse().unwrap();
        assert!(!r.matches_target("api.x.com", ip, "s", 0));
        assert!(r.matches_target("api.x.com", ip, "s", 1));
        assert!(!r.matches_target("api.x.com", ip, "s", 2));
    }

    #[test]
    fn zero_probability_never_fires() {
        let r = FaultRule {
            probability: 0,
            ..rule()
        };
        let mut rng = DeterministicRng::new(1);
        assert!(!r.applies("api.x.com", "1.1.1.1".parse().unwrap(), "s", 0, &mut rng));
    }
}
