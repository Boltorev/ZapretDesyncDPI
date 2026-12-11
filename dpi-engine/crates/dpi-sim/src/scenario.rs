use crate::error::ErrorKind;
use crate::fault::FaultRule;
use serde::Deserialize;
use std::collections::BTreeMap;
use std::net::IpAddr;
use std::path::Path;

pub const SCHEMA_VERSION: u32 = 1;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum DnsMode {
    #[default]
    Ok,
    Nxdomain,
    Timeout,
    Servfail,
    Empty,
}

#[derive(Debug, Clone, Deserialize)]
pub struct HostConfig {
    #[serde(default)]
    pub ips: Vec<IpAddr>,
    #[serde(default)]
    pub dns: DnsMode,
    #[serde(default = "default_http_status")]
    pub http_status: u16,
    #[serde(default)]
    pub tls_sni: Option<String>,
}

fn default_http_status() -> u16 {
    200
}

impl HostConfig {
    pub fn sni(&self, host: &str) -> String {
        self.tls_sni.clone().unwrap_or_else(|| host.to_string())
    }
}

#[derive(Debug, Clone, Deserialize)]
pub struct NetworkConfig {
    #[serde(default = "default_mtu")]
    pub mtu: u16,
    #[serde(default = "default_latency")]
    pub base_latency_ms: u64,
    #[serde(default = "default_jitter")]
    pub jitter_ms: u64,
    #[serde(default)]
    pub hev_enabled: bool,
}

fn default_mtu() -> u16 {
    1280
}
fn default_latency() -> u64 {
    8
}
fn default_jitter() -> u64 {
    12
}

impl Default for NetworkConfig {
    fn default() -> Self {
        Self {
            mtu: default_mtu(),
            base_latency_ms: default_latency(),
            jitter_ms: default_jitter(),
            hev_enabled: false,
        }
    }
}

#[derive(Debug, Clone, Deserialize)]
#[serde(tag = "check", rename_all = "snake_case")]
pub enum Check {
    Resolve {
        host: String,
        expect: String,
    },
    Exchange {
        host: String,
        strategy: String,
        expect: String,
        #[serde(default)]
        expect_status: Option<u16>,
        #[serde(default)]
        expect_partial_bytes: Option<u64>,
    },
    Rotation {
        active_host: String,
        active_strategy: String,
        new_strategy: String,
        #[serde(default)]
        max_downtime_ms: u64,
        #[serde(default)]
        expect_active_survives: bool,
    },
    RetryBudget {
        host: String,
        strategy: String,
        window_ms: u64,
        max_attempts: u32,
        min_delay_ms: u64,
    },
    Taxonomy {
        cases: BTreeMap<String, String>,
    },
    TlsFixture {
        path: String,
        #[serde(default)]
        expect_sni: Option<String>,
        #[serde(default)]
        expect_error: Option<String>,
    },
    QuicFixture {
        path: String,
        #[serde(default)]
        expect_ok: bool,
        #[serde(default)]
        expect_dcid_len: Option<usize>,
    },
    PerIp {
        host: String,
        strategy: String,
        expect_successes: usize,
        expect_target_down: usize,
    },
    SessionVariance {
        host: String,
        strategy: String,
        sessions: u32,
        expect_successes_min: usize,
        expect_failures_min: usize,
    },
    Backoff {
        base_ms: u64,
        factor: f64,
        max_ms: u64,
        attempts: u32,
    },
    Hedge {
        host: String,
        strategies: Vec<String>,
        expect_winner: Option<String>,
        max_overhead_ms: u64,
    },
    PartialDelivery {
        host: String,
        strategy: String,
        keep_bytes: u64,
    },
    NonTls {
        path: String,
    },
    SplitHeuristic {
        path: String,
        #[serde(default)]
        expect_position: Option<u32>,
    },
    WrongPort {
        expected_port: u16,
        probed_port: u16,
    },
    ServiceCounter {
        raw: String,
        expect_service_failure: bool,
    },
}

#[derive(Debug, Clone, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Scenario {
    pub schema: u32,
    pub name: String,
    #[serde(default)]
    pub description: String,
    /// B (rotation) proves the oracle contract only; Stage 2 replaces it with
    /// the real hot-swap implementation.
    #[serde(default)]
    pub oracle_only: bool,
    pub seed: u64,
    #[serde(default)]
    pub network: NetworkConfig,
    #[serde(default)]
    pub hosts: BTreeMap<String, HostConfig>,
    #[serde(default)]
    pub rules: Vec<FaultRule>,
    pub checks: Vec<Check>,
}

impl Scenario {
    pub fn load(path: impl AsRef<Path>) -> Result<Self, String> {
        let text = std::fs::read_to_string(path.as_ref())
            .map_err(|e| format!("read {}: {e}", path.as_ref().display()))?;
        let scenario: Scenario =
            toml::from_str(&text).map_err(|e| format!("parse {}: {e}", path.as_ref().display()))?;
        scenario.validate()?;
        Ok(scenario)
    }

    pub fn validate(&self) -> Result<(), String> {
        if self.schema != SCHEMA_VERSION {
            return Err(format!(
                "unsupported schema {} (expected {SCHEMA_VERSION})",
                self.schema
            ));
        }
        if self.name.trim().is_empty() {
            return Err("scenario name is empty".into());
        }
        if self.checks.is_empty() {
            return Err(format!("scenario {} has no checks", self.name));
        }
        for host in self.hosts.keys() {
            crate::tls::validate_hostname(host)
                .map_err(|e| format!("invalid scenario host {host:?}: {e}"))?;
        }
        for rule in &self.rules {
            if rule.host.is_none() && rule.ip.is_none() {
                return Err(format!(
                    "scenario {} has a rule without host or ip; broad rules are forbidden",
                    self.name
                ));
            }
        }
        Ok(())
    }

    pub fn host_config(&self, host: &str) -> Result<&HostConfig, String> {
        self.hosts
            .get(host)
            .ok_or_else(|| format!("scenario {} has no host {host:?}", self.name))
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Expect {
    Ok,
    Partial(u64),
    Kind(ErrorKind),
    Status(u16),
}

impl Expect {
    pub fn parse(raw: &str) -> Result<Self, String> {
        let raw = raw.trim();
        if raw == "ok" {
            return Ok(Expect::Ok);
        }
        if raw == "partial" {
            return Ok(Expect::Partial(0));
        }
        if let Some(value) = raw.strip_prefix("partial:") {
            return value
                .parse::<u64>()
                .map(Expect::Partial)
                .map_err(|_| format!("bad partial expectation {raw:?}"));
        }
        if let Some(value) = raw.strip_prefix("status:") {
            return value
                .parse::<u16>()
                .map(Expect::Status)
                .map_err(|_| format!("bad status expectation {raw:?}"));
        }
        ErrorKind::ALL
            .iter()
            .find(|k| k.as_str() == raw)
            .copied()
            .map(Expect::Kind)
            .ok_or_else(|| format!("unknown expectation {raw:?}"))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn expectation_parses_known_kinds() {
        assert_eq!(Expect::parse("ok").unwrap(), Expect::Ok);
        assert_eq!(
            Expect::parse("dns_failure").unwrap(),
            Expect::Kind(ErrorKind::DnsFailure)
        );
        assert_eq!(Expect::parse("partial:17").unwrap(), Expect::Partial(17));
        assert!(Expect::parse("definitely_not_a_kind").is_err());
    }
}
