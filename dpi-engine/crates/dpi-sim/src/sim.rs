use crate::clock::VirtualClock;
use crate::error::{ErrorKind, Phase, ProbeError};
use crate::fault::{DnsFault, Fault};
use crate::fixture;
use crate::prng::DeterministicRng;
use crate::scenario::{DnsMode, HostConfig, Scenario};
use serde::Serialize;
use std::net::IpAddr;

#[derive(Debug, Clone, Serialize)]
pub struct Exchange {
    pub host: String,
    pub ip: IpAddr,
    pub strategy: String,
    pub attempt: u32,
    pub status: Option<u16>,
    pub ttfb_ms: u64,
    pub bytes_sent: u64,
    pub bytes_received: u64,
    pub partial_bytes: Option<u64>,
    pub error: Option<ProbeError>,
}

impl Exchange {
    pub fn outcome(&self) -> &'static str {
        if self.partial_bytes.is_some() {
            "partial"
        } else if let Some(error) = &self.error {
            error.kind.as_str()
        } else if self.status.map(|s| s >= 500).unwrap_or(false) {
            "target_down"
        } else {
            "ok"
        }
    }

    pub fn is_ok(&self) -> bool {
        self.outcome() == "ok"
    }
}

#[derive(Debug, Clone, Serialize)]
#[serde(tag = "event", rename_all = "snake_case")]
pub enum TraceEvent {
    Resolve {
        host: String,
        ips: Vec<String>,
        elapsed_ms: u64,
    },
    Connect {
        host: String,
        ip: String,
        strategy: String,
        attempt: u32,
    },
    Write {
        host: String,
        fd: u32,
        bytes: u64,
    },
    Read {
        host: String,
        fd: u32,
        bytes: u64,
    },
    Fault {
        host: String,
        ip: String,
        strategy: String,
        rule: String,
        kind: String,
    },
    Close {
        host: String,
        fd: u32,
        recv: u64,
    },
}

#[derive(Debug, Clone, Serialize)]
pub struct SimStats {
    pub resolves: u64,
    pub connects: u64,
    pub success: u64,
    pub failures: u64,
    pub partial: u64,
}

/// A deterministic virtual network. All latencies are virtual milliseconds.
pub struct Sim {
    pub scenario: Scenario,
    pub clock: VirtualClock,
    pub trace: Vec<TraceEvent>,
    pub exchanges: Vec<Exchange>,
    rng: DeterministicRng,
    session: u32,
    fd_seq: u32,
    resolve_count: u64,
}

impl Sim {
    pub fn new(scenario: Scenario) -> Self {
        let seed = scenario.seed;
        Self {
            scenario,
            clock: VirtualClock::new(),
            trace: Vec::new(),
            exchanges: Vec::new(),
            rng: DeterministicRng::new(seed),
            session: 0,
            fd_seq: 1,
            resolve_count: 0,
        }
    }

    pub fn set_session(&mut self, session: u32) {
        self.session = session;
        self.rng = DeterministicRng::new(
            self.scenario.seed ^ (session as u64).wrapping_mul(0x9E37_79B9_7F4A_7C15),
        );
    }

    pub fn session(&self) -> u32 {
        self.session
    }

    pub fn stats(&self) -> SimStats {
        let mut s = SimStats {
            resolves: self.resolve_count,
            connects: 0,
            success: 0,
            failures: 0,
            partial: 0,
        };
        for e in &self.exchanges {
            s.connects += 1;
            match e.outcome() {
                "ok" => s.success += 1,
                "partial" => s.partial += 1,
                _ => s.failures += 1,
            }
        }
        s
    }

    fn latency(&mut self) -> u64 {
        let base = self.scenario.network.base_latency_ms;
        let jitter = self.scenario.network.jitter_ms;
        self.rng.jitter(base, jitter)
    }

    fn advance_latency(&mut self) -> u64 {
        let latency = self.latency();
        self.clock.advance(latency);
        latency
    }

    fn dns_fault(&self, config: &HostConfig) -> Option<DnsFault> {
        match config.dns {
            DnsMode::Ok => None,
            DnsMode::Nxdomain => Some(DnsFault::Nxdomain),
            DnsMode::Timeout => Some(DnsFault::Timeout),
            DnsMode::Servfail => Some(DnsFault::Servfail),
            DnsMode::Empty => Some(DnsFault::Empty),
        }
    }

    pub fn resolve(&mut self, host: &str) -> Result<Vec<IpAddr>, ProbeError> {
        self.resolve_count = self.resolve_count.saturating_add(1);
        let config = self
            .scenario
            .host_config(host)
            .map_err(ProbeError::dns)?
            .clone();

        if let Some(mode) = self.dns_fault(&config) {
            let elapsed = match mode {
                DnsFault::Timeout => 500,
                _ => self.latency(),
            };
            self.clock.advance(elapsed);
            self.trace.push(TraceEvent::Resolve {
                host: host.to_string(),
                ips: vec![],
                elapsed_ms: elapsed,
            });
            return Err(ProbeError::dns(format!(
                "dns {mode:?} for {host} after {elapsed} ms"
            )));
        }

        // Data-driven DNS faults. The IP is a dummy because the answer does not
        // exist yet; rules targeting a concrete IP cannot apply at this phase.
        let rules = self.scenario.rules.clone();
        for rule in &rules {
            if matches!(rule.fault, Fault::Dns { .. })
                && rule.applies(
                    host,
                    "0.0.0.0".parse().unwrap(),
                    "*",
                    self.session,
                    &mut self.rng,
                )
            {
                let mode = match &rule.fault {
                    Fault::Dns { mode } => *mode,
                    _ => unreachable!(),
                };
                let elapsed = match mode {
                    DnsFault::Timeout => 500,
                    _ => self.latency(),
                };
                self.clock.advance(elapsed);
                self.trace.push(TraceEvent::Fault {
                    host: host.to_string(),
                    ip: "*".into(),
                    strategy: "*".into(),
                    rule: rule.rule_id(),
                    kind: format!("dns:{mode:?}"),
                });
                return Err(ProbeError::dns(format!(
                    "dns {mode:?} for {host} after {elapsed} ms"
                )));
            }
        }

        if config.ips.is_empty() {
            self.advance_latency();
            return Err(ProbeError::dns(format!("empty DNS answer for {host}")));
        }

        let elapsed = self.latency();
        self.clock.advance(elapsed);
        self.trace.push(TraceEvent::Resolve {
            host: host.to_string(),
            ips: config.ips.iter().map(ToString::to_string).collect(),
            elapsed_ms: elapsed,
        });
        Ok(config.ips)
    }

    pub fn exchange(
        &mut self,
        host: &str,
        strategy: &str,
        attempt: u32,
    ) -> Result<Exchange, ProbeError> {
        let ips = self.resolve(host)?;
        let ip = if attempt == 0 {
            ips[self.rng.range_u64(0, ips.len() as u64 - 1) as usize]
        } else {
            ips[(attempt as usize - 1) % ips.len()]
        };
        self.exchange_ip(host, ip, strategy, attempt)
    }

    pub fn exchange_ip(
        &mut self,
        host: &str,
        ip: IpAddr,
        strategy: &str,
        attempt: u32,
    ) -> Result<Exchange, ProbeError> {
        let config = self
            .scenario
            .host_config(host)
            .map_err(ProbeError::dns)?
            .clone();
        let sni = config.sni(host);
        let hello = fixture::build_client_hello(&sni);
        let fd = self.fd_seq;
        self.fd_seq += 1;
        let started_ms = self.clock.now_ms();
        self.trace.push(TraceEvent::Connect {
            host: host.to_string(),
            ip: ip.to_string(),
            strategy: strategy.to_string(),
            attempt,
        });
        self.trace.push(TraceEvent::Write {
            host: host.to_string(),
            fd,
            bytes: hello.len() as u64,
        });

        let rules = self.scenario.rules.clone();
        for rule in &rules {
            if matches!(rule.fault, Fault::Dns { .. }) {
                continue;
            }
            if !rule.applies(host, ip, strategy, self.session, &mut self.rng) {
                continue;
            }
            self.trace.push(TraceEvent::Fault {
                host: host.to_string(),
                ip: ip.to_string(),
                strategy: strategy.to_string(),
                rule: rule.rule_id(),
                kind: rule.fault.label().into(),
            });
            match &rule.fault {
                Fault::NoRoute => {
                    self.clock.advance(1);
                    return Err(ProbeError::no_route("sendto: Network is unreachable"));
                }
                Fault::TcpReset { after_bytes } => {
                    self.advance_latency();
                    let partial = (*after_bytes).map(|n| n.min(hello.len() as u64));
                    return Ok(Exchange {
                        host: host.to_string(),
                        ip,
                        strategy: strategy.to_string(),
                        attempt,
                        status: None,
                        ttfb_ms: self.clock.now_ms().saturating_sub(started_ms),
                        bytes_sent: hello.len() as u64,
                        bytes_received: partial.unwrap_or(0),
                        partial_bytes: partial,
                        error: Some(ProbeError::reset(
                            Phase::Handshake,
                            "recv: Connection reset by peer",
                        )),
                    });
                }
                Fault::Timeout { after_ms } => {
                    self.clock.advance(*after_ms);
                    return Err(ProbeError::timeout(Phase::Handshake, "io timeout"));
                }
                Fault::SniDrop { contains } => {
                    if sni.contains(contains.as_str()) {
                        self.advance_latency();
                        return Err(ProbeError::reset(
                            Phase::Handshake,
                            format!("SNI drop for {sni}"),
                        ));
                    }
                }
                Fault::FingerprintDrop { requires_sni, .. } => {
                    let has_sni = !sni.is_empty();
                    let should_drop = (*requires_sni).unwrap_or(true) == has_sni;
                    if should_drop {
                        self.advance_latency();
                        return Err(ProbeError::reset(Phase::Handshake, "fingerprint drop"));
                    }
                }
                Fault::QuicBreak => {
                    return Err(ProbeError::new(
                        ErrorKind::QuicFailure,
                        Phase::Handshake,
                        "QUIC Initial dropped",
                    ));
                }
                Fault::Partial { keep_bytes } => {
                    self.advance_latency();
                    let keep = (*keep_bytes).min(hello.len() as u64);
                    self.trace.push(TraceEvent::Read {
                        host: host.to_string(),
                        fd,
                        bytes: keep,
                    });
                    return Ok(Exchange {
                        host: host.to_string(),
                        ip,
                        strategy: strategy.to_string(),
                        attempt,
                        status: None,
                        ttfb_ms: self.clock.now_ms().saturating_sub(started_ms),
                        bytes_sent: hello.len() as u64,
                        bytes_received: keep,
                        partial_bytes: Some(keep),
                        error: None,
                    });
                }
                Fault::HttpStatus { code } => {
                    self.advance_latency();
                    return Ok(Exchange {
                        host: host.to_string(),
                        ip,
                        strategy: strategy.to_string(),
                        attempt,
                        status: Some(*code),
                        ttfb_ms: self.clock.now_ms().saturating_sub(started_ms),
                        bytes_sent: hello.len() as u64,
                        bytes_received: 512,
                        partial_bytes: None,
                        error: None,
                    });
                }
                Fault::TlsAlert { alert } => {
                    self.advance_latency();
                    return Err(ProbeError::new(
                        ErrorKind::TlsFailure,
                        Phase::Handshake,
                        format!("TLS alert {alert}"),
                    ));
                }
                Fault::Dns { .. } => {}
            }
        }

        self.advance_latency();
        self.trace.push(TraceEvent::Read {
            host: host.to_string(),
            fd,
            bytes: 2048,
        });
        Ok(Exchange {
            host: host.to_string(),
            ip,
            strategy: strategy.to_string(),
            attempt,
            status: Some(config.http_status),
            ttfb_ms: self.clock.now_ms(),
            bytes_sent: hello.len() as u64,
            bytes_received: 2048,
            partial_bytes: None,
            error: None,
        })
    }

    pub fn record(&mut self, exchange: Exchange) {
        self.exchanges.push(exchange);
    }
}
