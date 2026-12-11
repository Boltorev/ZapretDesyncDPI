//! Stage-0 behavioural oracle.
//!
//! These models are **not** the production engine. They encode the old
//! behaviour (process restart, tight retry loop) and the required replacement
//! behaviour (hot swap, bounded retry, typed decisions) so the simulator can
//! prove that a scenario distinguishes them. Stage 1 replaces the oracle with
//! the real engine and keeps the scenarios.

use crate::error::{ErrorKind, ProbeError};
use std::collections::HashMap;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Decision {
    RetryDns,
    NetworkBackoff,
    ProxyBackoff,
    WaitForEngine,
    RotateStrategy,
    RetrySame,
    GiveUp,
}

pub fn classify_error(error: &ProbeError) -> Decision {
    match error.kind {
        ErrorKind::DnsFailure => Decision::RetryDns,
        ErrorKind::NoNetwork | ErrorKind::NoRoute => Decision::NetworkBackoff,
        ErrorKind::ProxyFailure | ErrorKind::LocalProxyRefused => Decision::ProxyBackoff,
        ErrorKind::EngineRestarting => Decision::WaitForEngine,
        ErrorKind::TcpReset | ErrorKind::TlsFailure | ErrorKind::QuicFailure => {
            Decision::RotateStrategy
        }
        ErrorKind::UpstreamTimeout => Decision::RetrySame,
        ErrorKind::TargetRefused | ErrorKind::TargetDown => Decision::GiveUp,
        ErrorKind::Unknown => Decision::RetrySame,
    }
}

pub use dpi_core::backoff::Backoff;

/// Per-host circuit breaker: after `threshold` consecutive failures the host is
/// not retried until `open_ms` has elapsed.
#[derive(Debug, Clone)]
pub struct CircuitBreaker {
    threshold: u32,
    open_ms: u64,
    failures: u32,
    opened_at: Option<u64>,
}

impl CircuitBreaker {
    pub fn new(threshold: u32, open_ms: u64) -> Self {
        Self {
            threshold: threshold.max(1),
            open_ms,
            failures: 0,
            opened_at: None,
        }
    }

    pub fn allow(&self, now_ms: u64) -> bool {
        match self.opened_at {
            None => true,
            Some(at) => now_ms.saturating_sub(at) >= self.open_ms,
        }
    }

    pub fn record_failure(&mut self, now_ms: u64) -> bool {
        self.failures = self.failures.saturating_add(1);
        if self.failures >= self.threshold {
            self.opened_at = Some(now_ms);
            true
        } else {
            false
        }
    }

    pub fn record_success(&mut self) {
        self.failures = 0;
        self.opened_at = None;
    }

    pub fn failures(&self) -> u32 {
        self.failures
    }
}

#[derive(Debug, Clone)]
struct MemoryEntry {
    successes: u32,
    failures: u32,
    last_seen_ms: u64,
    strategy: String,
}

/// Per-host/per-IP success memory with TTL. The score is deliberately simple:
/// Laplace-smoothed success ratio; ties are broken by recency.
#[derive(Debug, Clone)]
pub struct HostMemory {
    ttl_ms: u64,
    entries: HashMap<String, MemoryEntry>,
}

impl HostMemory {
    pub fn new(ttl_ms: u64) -> Self {
        Self {
            ttl_ms,
            entries: HashMap::new(),
        }
    }

    fn key(host: &str, ip: &str, strategy: &str) -> String {
        format!("{host}|{ip}|{strategy}")
    }

    pub fn record(&mut self, host: &str, ip: &str, strategy: &str, ok: bool, now_ms: u64) {
        let e = self
            .entries
            .entry(Self::key(host, ip, strategy))
            .or_insert_with(|| MemoryEntry {
                successes: 0,
                failures: 0,
                last_seen_ms: now_ms,
                strategy: strategy.to_string(),
            });
        if ok {
            e.successes = e.successes.saturating_add(1);
        } else {
            e.failures = e.failures.saturating_add(1);
        }
        e.last_seen_ms = now_ms;
    }

    pub fn best_strategy(&mut self, host: &str, ip: &str, now_ms: u64) -> Option<String> {
        self.entries
            .retain(|_, e| now_ms.saturating_sub(e.last_seen_ms) <= self.ttl_ms);
        self.entries
            .iter()
            .filter(|(k, _)| k.starts_with(&format!("{host}|{ip}|")))
            .max_by(|(_, a), (_, b)| {
                let sa = (a.successes + 1) as f64 / (a.successes + a.failures + 2) as f64;
                let sb = (b.successes + 1) as f64 / (b.successes + b.failures + 2) as f64;
                sa.partial_cmp(&sb)
                    .unwrap_or(std::cmp::Ordering::Equal)
                    .then_with(|| a.last_seen_ms.cmp(&b.last_seen_ms))
            })
            .map(|(_, e)| e.strategy.clone())
    }
}

#[derive(Debug, Clone)]
pub struct RotateResult {
    pub downtime_ms: u64,
    pub active_streams_before: usize,
    pub active_streams_after: usize,
    pub active_survived: bool,
    pub new_strategy: String,
    pub saw_econnrefused: bool,
    pub new_connection_strategy: Option<String>,
}

/// Old ciadpi behaviour: stopping the process closes the listener and every
/// established stream. A connection during the restart gets ECONNREFUSED.
#[derive(Debug, Clone)]
pub struct LegacyRotator {
    pub restart_ms: u64,
    listener_up: bool,
    active_streams: usize,
    strategy: String,
}

impl LegacyRotator {
    pub fn new(restart_ms: u64, strategy: impl Into<String>) -> Self {
        Self {
            restart_ms,
            listener_up: false,
            active_streams: 0,
            strategy: strategy.into(),
        }
    }

    pub fn start(&mut self) {
        self.listener_up = true;
    }

    pub fn open_stream(&mut self) {
        if self.listener_up {
            self.active_streams += 1;
        }
    }

    pub fn rotate(&mut self, new_strategy: impl Into<String>) -> RotateResult {
        let before = self.active_streams;
        let saw_econnrefused = !self.listener_up;
        self.listener_up = false;
        self.active_streams = 0;
        self.strategy = new_strategy.into();
        self.listener_up = true;
        RotateResult {
            downtime_ms: self.restart_ms,
            active_streams_before: before,
            active_streams_after: self.active_streams,
            active_survived: false,
            new_strategy: self.strategy.clone(),
            saw_econnrefused,
            new_connection_strategy: Some(self.strategy.clone()),
        }
    }

    pub fn connect_during_restart(&self) -> Result<(), ProbeError> {
        Err(ProbeError::local_proxy_refused("ECONNREFUSED (port 1080)"))
    }
}

/// Required behaviour: the listener stays open, established streams finish,
/// only new connections see the new strategy. Downtime is zero.
#[derive(Debug, Clone)]
pub struct HotSwap {
    listener_up: bool,
    active_streams: usize,
    strategy: String,
}

impl HotSwap {
    pub fn new(strategy: impl Into<String>) -> Self {
        Self {
            listener_up: true,
            active_streams: 0,
            strategy: strategy.into(),
        }
    }

    pub fn open_stream(&mut self) {
        if self.listener_up {
            self.active_streams += 1;
        }
    }

    pub fn rotate(&mut self, new_strategy: impl Into<String>) -> RotateResult {
        let before = self.active_streams;
        self.strategy = new_strategy.into();
        RotateResult {
            downtime_ms: 0,
            active_streams_before: before,
            active_streams_after: self.active_streams,
            active_survived: self.active_streams == before,
            new_strategy: self.strategy.clone(),
            saw_econnrefused: false,
            new_connection_strategy: Some(self.strategy.clone()),
        }
    }
}

/// Deterministic hedging oracle: race `strategies` and keep the successful one
/// with the lowest completion time. Losers are cancelled; their completion
/// costs are reported as overhead.
#[derive(Debug, Clone)]
pub struct HedgeCandidate {
    pub strategy: String,
    pub latency_ms: u64,
    pub ok: bool,
}

#[derive(Debug, Clone)]
pub struct HedgeResult {
    pub winner: String,
    pub winner_latency_ms: u64,
    pub overhead_ms: u64,
    pub cancelled: Vec<String>,
}

pub fn hedge(candidates: &[HedgeCandidate], _max_parallel: usize) -> Option<HedgeResult> {
    let mut successful: Vec<&HedgeCandidate> = candidates.iter().filter(|c| c.ok).collect();
    successful.sort_by_key(|c| c.latency_ms);
    let winner = *successful.first()?;
    let cancelled: Vec<String> = candidates
        .iter()
        .filter(|c| c.strategy != winner.strategy)
        .map(|c| c.strategy.clone())
        .collect();
    // Overhead is the observed completion cost of the losers. The caller
    // compares it with its own budget; the model does not silently hide work.
    let overhead_ms = cancelled
        .iter()
        .filter_map(|s| candidates.iter().find(|c| &c.strategy == s))
        .map(|c| c.latency_ms)
        .sum::<u64>();
    Some(HedgeResult {
        winner: winner.strategy.clone(),
        winner_latency_ms: winner.latency_ms,
        overhead_ms,
        cancelled,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dns_failure_does_not_rotate_strategy() {
        let e = ProbeError::dns("not resolved: api.x.com");
        assert_eq!(classify_error(&e), Decision::RetryDns);
    }

    #[test]
    fn engine_restart_waits_instead_of_rotating() {
        let e = ProbeError::engine_restarting("ciadpi РѕСЃС‚Р°РЅРѕРІР»РµРЅ");
        assert_eq!(classify_error(&e), Decision::WaitForEngine);
        assert!(!e.kind.counts_as_service_failure());
    }

    #[test]
    fn local_proxy_refusal_does_not_rotate() {
        let e = ProbeError::local_proxy_refused("ECONNREFUSED (port 1080)");
        assert_eq!(classify_error(&e), Decision::ProxyBackoff);
        assert!(!e.kind.counts_as_service_failure());
    }

    #[test]
    fn rst_rotates_strategy() {
        let e = ProbeError::reset(crate::error::Phase::Handshake, "RST after ClientHello");
        assert_eq!(classify_error(&e), Decision::RotateStrategy);
    }

    #[test]
    fn backoff_is_monotonic_and_capped() {
        let b = Backoff::new(100, 2.0, 1000);
        assert_eq!(b.schedule(5), vec![100, 200, 400, 800, 1000]);
    }

    #[test]
    fn circuit_breaker_opens_and_recovers() {
        let mut cb = CircuitBreaker::new(2, 1000);
        assert!(cb.allow(0));
        assert!(!cb.record_failure(0));
        assert!(cb.record_failure(0));
        assert!(!cb.allow(500));
        assert!(cb.allow(1000));
        cb.record_success();
        assert!(cb.allow(1000));
    }

    #[test]
    fn legacy_restart_drops_streams_and_refuses_port() {
        let mut old = LegacyRotator::new(300, "split");
        old.start();
        old.open_stream();
        let result = old.rotate("fake");
        assert_eq!(result.downtime_ms, 300);
        assert!(!result.active_survived);
        assert_eq!(result.active_streams_after, 0);
        assert!(old.connect_during_restart().is_err());
    }

    #[test]
    fn hot_swap_preserves_streams_and_downtime() {
        let mut hot = HotSwap::new("split");
        hot.open_stream();
        let result = hot.rotate("fake");
        assert_eq!(result.downtime_ms, 0);
        assert!(result.active_survived);
        assert_eq!(result.active_streams_after, 1);
        assert_eq!(result.new_connection_strategy.as_deref(), Some("fake"));
        assert!(!result.saw_econnrefused);
    }

    #[test]
    fn host_memory_prefers_working_strategy_and_expires() {
        let mut memory = HostMemory::new(1000);
        memory.record("api.x.com", "1.1.1.1", "split", false, 0);
        memory.record("api.x.com", "1.1.1.1", "fake", true, 10);
        assert_eq!(
            memory.best_strategy("api.x.com", "1.1.1.1", 20).as_deref(),
            Some("fake")
        );
        assert_eq!(memory.best_strategy("api.x.com", "1.1.1.1", 2000), None);
    }

    #[test]
    fn hedge_picks_fastest_success() {
        let candidates = vec![
            HedgeCandidate {
                strategy: "split".into(),
                latency_ms: 120,
                ok: false,
            },
            HedgeCandidate {
                strategy: "fake".into(),
                latency_ms: 40,
                ok: true,
            },
            HedgeCandidate {
                strategy: "oob".into(),
                latency_ms: 70,
                ok: true,
            },
        ];
        let r = hedge(&candidates, 3).unwrap();
        assert_eq!(r.winner, "fake");
        assert_eq!(r.overhead_ms, 190);
    }
}
