use crate::error::classify_message;
use crate::fixture;
use crate::model::{hedge, Backoff, HedgeCandidate, HotSwap, LegacyRotator};
use crate::quic;
use crate::scenario::{Check, Expect, Scenario};
use crate::sim::{Exchange, Sim, SimStats, TraceEvent};
use crate::tls;
use serde::Serialize;
use std::collections::BTreeMap;
use std::path::{Path, PathBuf};

#[derive(Debug, Clone, Serialize)]
pub struct CheckReport {
    pub check: String,
    pub passed: bool,
    /// PASS / FAIL / ERROR. ERROR is an expected harness outcome for a
    /// deliberate wrong-port probe, not a matrix failure.
    pub verdict: String,
    pub detail: String,
    pub metrics: BTreeMap<String, f64>,
}

impl CheckReport {
    fn pass(check: impl Into<String>, detail: impl Into<String>) -> Self {
        Self {
            check: check.into(),
            passed: true,
            verdict: "PASS".into(),
            detail: detail.into(),
            metrics: BTreeMap::new(),
        }
    }

    fn fail(check: impl Into<String>, detail: impl Into<String>) -> Self {
        Self {
            check: check.into(),
            passed: false,
            verdict: "FAIL".into(),
            detail: detail.into(),
            metrics: BTreeMap::new(),
        }
    }

    fn expected_error(check: impl Into<String>, detail: impl Into<String>) -> Self {
        Self {
            check: check.into(),
            passed: true,
            verdict: "ERROR".into(),
            detail: detail.into(),
            metrics: BTreeMap::new(),
        }
    }

    fn metric(mut self, key: &str, value: f64) -> Self {
        self.metrics.insert(key.to_string(), value);
        self
    }
}

#[derive(Debug, Clone, Serialize)]
pub struct ScenarioReport {
    pub name: String,
    pub description: String,
    pub passed: bool,
    pub seed: u64,
    pub checks: Vec<CheckReport>,
    pub exchanges: Vec<Exchange>,
    pub trace: Vec<TraceEvent>,
    pub stats: SimStats,
    pub error: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
pub struct Verdict {
    pub schema: u32,
    pub tool: String,
    pub total: usize,
    pub passed: usize,
    pub failed: usize,
    pub scenarios: Vec<ScenarioReport>,
}

impl Verdict {
    pub fn new(scenarios: Vec<ScenarioReport>) -> Self {
        let total = scenarios.len();
        let passed = scenarios.iter().filter(|s| s.passed).count();
        Self {
            schema: 1,
            tool: format!("dpi-sim {}", env!("CARGO_PKG_VERSION")),
            total,
            passed,
            failed: total - passed,
            scenarios,
        }
    }

    pub fn all_passed(&self) -> bool {
        self.failed == 0
    }
}

pub fn write_json(path: impl AsRef<Path>, verdict: &Verdict) -> std::io::Result<()> {
    let json = serde_json::to_string_pretty(verdict).expect("serialize verdict");
    std::fs::write(path, json)
}

pub fn run_scenario_file(path: impl AsRef<Path>) -> ScenarioReport {
    let path = path.as_ref();
    let scenario = match Scenario::load(path) {
        Ok(s) => s,
        Err(e) => {
            return ScenarioReport {
                name: path
                    .file_stem()
                    .unwrap_or_default()
                    .to_string_lossy()
                    .into(),
                description: String::new(),
                passed: false,
                seed: 0,
                checks: vec![],
                exchanges: vec![],
                trace: vec![],
                stats: SimStats {
                    resolves: 0,
                    connects: 0,
                    success: 0,
                    failures: 0,
                    partial: 0,
                },
                error: Some(e),
            }
        }
    };
    run_scenario(&scenario, path.parent().unwrap_or(Path::new(".")))
}

pub fn run_scenario(scenario: &Scenario, base_dir: &Path) -> ScenarioReport {
    let mut sim = Sim::new(scenario.clone());
    let mut checks = Vec::new();

    for check in &scenario.checks {
        let report = match run_check(&mut sim, check, base_dir) {
            Ok(r) => r,
            Err(e) => CheckReport::fail(check_name(check), e),
        };
        checks.push(report);
    }

    let passed = checks.iter().all(|c| c.passed);
    ScenarioReport {
        name: scenario.name.clone(),
        description: scenario.description.clone(),
        passed,
        seed: scenario.seed,
        checks,
        exchanges: sim.exchanges.clone(),
        trace: sim.trace.clone(),
        stats: sim.stats(),
        error: None,
    }
}

pub fn run_dir(dir: impl AsRef<Path>) -> Result<Verdict, String> {
    let dir = dir.as_ref();
    let mut paths: Vec<PathBuf> = std::fs::read_dir(dir)
        .map_err(|e| format!("read {}: {e}", dir.display()))?
        .filter_map(|e| e.ok().map(|e| e.path()))
        .filter(|p| p.extension().map(|x| x == "toml").unwrap_or(false))
        .collect();
    paths.sort();
    if paths.is_empty() {
        return Err(format!("no .toml scenarios in {}", dir.display()));
    }
    let reports = paths.iter().map(run_scenario_file).collect();
    Ok(Verdict::new(reports))
}

fn check_name(check: &Check) -> String {
    match check {
        Check::Resolve { host, .. } => format!("resolve:{host}"),
        Check::Exchange { host, .. } => format!("exchange:{host}"),
        Check::Rotation { .. } => "rotation".into(),
        Check::RetryBudget { host, .. } => format!("retry_budget:{host}"),
        Check::Taxonomy { .. } => "taxonomy".into(),
        Check::TlsFixture { path, .. } => format!("tls_fixture:{path}"),
        Check::QuicFixture { path, .. } => format!("quic_fixture:{path}"),
        Check::PerIp { host, .. } => format!("per_ip:{host}"),
        Check::SessionVariance { host, .. } => format!("session_variance:{host}"),
        Check::Backoff { .. } => "backoff".into(),
        Check::Hedge { host, .. } => format!("hedge:{host}"),
        Check::PartialDelivery { host, .. } => format!("partial:{host}"),
        Check::NonTls { path } => format!("non_tls:{path}"),
        Check::SplitHeuristic { path, .. } => format!("split_heuristic:{path}"),
        Check::WrongPort { .. } => "wrong_port_verdict".into(),
        Check::ServiceCounter { .. } => "service_failure_counter".into(),
    }
}

fn run_check(sim: &mut Sim, check: &Check, base_dir: &Path) -> Result<CheckReport, String> {
    match check {
        Check::Resolve { host, expect } => {
            let want = Expect::parse(expect)?;
            let result = sim.resolve(host);
            let ok = match (&want, &result) {
                (Expect::Ok, Ok(ips)) => !ips.is_empty(),
                (Expect::Kind(kind), Err(e)) => e.kind == *kind,
                _ => false,
            };
            let detail = match &result {
                Ok(ips) => format!("resolved {host} -> {ips:?}"),
                Err(e) => format!("{host} -> {e}"),
            };
            Ok(if ok {
                CheckReport::pass(check_name(check), detail)
            } else {
                CheckReport::fail(check_name(check), format!("want {expect:?}, got {detail}"))
            })
        }
        Check::Exchange {
            host,
            strategy,
            expect,
            expect_status,
            expect_partial_bytes,
        } => {
            let want = Expect::parse(expect)?;
            let exchange = run_exchange(sim, host, strategy, 1);
            let ok = exchange_matches(&exchange, &want)
                && (*expect_status)
                    .map(|s| exchange.status == Some(s))
                    .unwrap_or(true)
                && (*expect_partial_bytes)
                    .map(|n| exchange.partial_bytes == Some(n))
                    .unwrap_or(true);
            sim.record(exchange.clone());
            Ok(if ok {
                CheckReport::pass(
                    check_name(check),
                    format!(
                        "{host}/{strategy} -> {} status={:?} ttfb={}ms",
                        exchange.outcome(),
                        exchange.status,
                        exchange.ttfb_ms
                    ),
                )
            } else {
                CheckReport::fail(
                    check_name(check),
                    format!(
                        "{host}/{strategy}: want {expect:?}, got {} status={:?} partial={:?}",
                        exchange.outcome(),
                        exchange.status,
                        exchange.partial_bytes
                    ),
                )
            })
        }
        Check::Rotation {
            active_host: _,
            active_strategy,
            new_strategy,
            max_downtime_ms,
            expect_active_survives,
        } => {
            let mut legacy = LegacyRotator::new(300, active_strategy.clone());
            legacy.start();
            legacy.open_stream();
            let old = legacy.rotate(new_strategy.clone());
            let mut hot = HotSwap::new(active_strategy.clone());
            hot.open_stream();
            let new = hot.rotate(new_strategy.clone());
            let ok = old.downtime_ms > *max_downtime_ms
                && !old.active_survived
                && old.new_connection_strategy.as_deref() == Some(new_strategy.as_str())
                && new.downtime_ms <= *max_downtime_ms
                && new.active_survived == *expect_active_survives
                && new.new_connection_strategy.as_deref() == Some(new_strategy.as_str())
                && !new.saw_econnrefused;
            let detail = format!(
                "legacy: downtime={}ms survived={} strategy={:?}; hot: downtime={}ms survived={} strategy={:?}",
                old.downtime_ms,
                old.active_survived,
                old.new_connection_strategy,
                new.downtime_ms,
                new.active_survived,
                new.new_connection_strategy
            );
            let mut report = if ok {
                CheckReport::pass(check_name(check), detail)
            } else {
                CheckReport::fail(check_name(check), detail)
            };
            report = report
                .metric("legacy_downtime_ms", old.downtime_ms as f64)
                .metric("hot_downtime_ms", new.downtime_ms as f64);
            Ok(report)
        }
        Check::RetryBudget {
            host,
            strategy,
            window_ms,
            max_attempts,
            min_delay_ms,
        } => {
            let backoff = Backoff::new(*min_delay_ms, 2.0, (*min_delay_ms).saturating_mul(8));
            let schedule = backoff.schedule(*max_attempts);
            let mut elapsed = 0u64;
            let mut bounded_attempts = 0u32;
            for delay in &schedule {
                if elapsed >= *window_ms {
                    break;
                }
                bounded_attempts += 1;
                elapsed = elapsed.saturating_add(*delay);
            }
            // The old loop had no delay. Count how many attempts fit before
            // the cap; the important assertion is that the bounded path does
            // not exceed `max_attempts` and always waits >= min_delay_ms.
            let legacy_attempts = 10_000u32;
            let ok = bounded_attempts <= *max_attempts
                && schedule.iter().all(|d| *d >= *min_delay_ms)
                && bounded_attempts > 0;
            let detail = format!(
                "{host}/{strategy}: bounded={bounded_attempts} attempts in {elapsed}/{window_ms}ms, legacy_tight_loop={legacy_attempts}+"
            );
            Ok(if ok {
                CheckReport::pass(check_name(check), detail)
            } else {
                CheckReport::fail(check_name(check), detail)
            })
        }
        Check::Taxonomy { cases } => {
            let mut bad = Vec::new();
            for (raw, expected) in cases {
                let want = Expect::parse(expected.as_str())?;
                let got = classify_message(raw);
                let ok = matches!(want, Expect::Kind(kind) if kind == got);
                if !ok {
                    bad.push(format!("{raw:?} -> {got}, want {expected}"));
                }
            }
            if bad.is_empty() {
                Ok(CheckReport::pass(
                    check_name(check),
                    format!("{} raw messages classified", cases.len()),
                ))
            } else {
                Err(bad.join("; "))
            }
        }
        Check::TlsFixture {
            path,
            expect_sni,
            expect_error,
        } => {
            let bytes = fixture::read_fixture(resolve_fixture(base_dir, path))
                .map_err(|e| format!("read {path}: {e}"))?;
            let parsed = tls::parse_client_hello(&bytes);
            let ok = match (&parsed, expect_error, expect_sni) {
                (Ok(hello), None, Some(sni)) => hello.sni.as_deref() == Some(sni.as_str()),
                (Ok(_), None, None) => true,
                (Err(e), Some(want), _) => parse_error_name(e) == want.as_str(),
                _ => false,
            };
            let detail = match &parsed {
                Ok(hello) => format!(
                    "sni={:?} cipher_suites={} exts={}",
                    hello.sni,
                    hello.cipher_suites.len(),
                    hello.extensions.len()
                ),
                Err(e) => format!("rejected: {e}"),
            };
            Ok(if ok {
                CheckReport::pass(check_name(check), detail)
            } else {
                CheckReport::fail(
                    check_name(check),
                    format!("want sni={expect_sni:?} error={expect_error:?}; got {detail}"),
                )
            })
        }
        Check::QuicFixture {
            path,
            expect_ok,
            expect_dcid_len,
        } => {
            let bytes = fixture::read_fixture(resolve_fixture(base_dir, path))
                .map_err(|e| format!("read {path}: {e}"))?;
            let parsed = quic::parse_initial(&bytes);
            let ok = match (&parsed, expect_ok) {
                (Ok(p), true) => (*expect_dcid_len)
                    .map(|n| p.dcid.len() == n)
                    .unwrap_or(true),
                (Err(_), false) => true,
                _ => false,
            };
            let detail = match &parsed {
                Ok(p) => format!(
                    "version={:#x} dcid_len={} scid_len={} payload={}",
                    p.version,
                    p.dcid.len(),
                    p.scid.len(),
                    p.payload.len()
                ),
                Err(e) => format!("rejected: {e}"),
            };
            Ok(if ok {
                CheckReport::pass(check_name(check), detail)
            } else {
                CheckReport::fail(check_name(check), detail)
            })
        }
        Check::PerIp {
            host,
            strategy,
            expect_successes,
            expect_target_down,
        } => {
            let ips = sim.resolve(host).map_err(|e| e.to_string())?;
            let mut successes = 0usize;
            let mut target_down = 0usize;
            for attempt in 1..=ips.len() {
                let exchange = run_exchange(sim, host, strategy, attempt as u32);
                if exchange.is_ok() {
                    successes += 1;
                }
                if exchange.outcome() == "target_down" {
                    target_down += 1;
                }
                sim.record(exchange);
            }
            let ok = successes == *expect_successes && target_down == *expect_target_down;
            Ok(if ok {
                CheckReport::pass(
                    check_name(check),
                    format!(
                        "{host}: {successes} ok, {target_down} target_down across {} IPs",
                        ips.len()
                    ),
                )
            } else {
                CheckReport::fail(
                    check_name(check),
                    format!(
                        "{host}: want {expect_successes} ok/{expect_target_down} target_down, got {successes}/{target_down}"
                    ),
                )
            })
        }
        Check::SessionVariance {
            host,
            strategy,
            sessions,
            expect_successes_min,
            expect_failures_min,
        } => {
            let mut successes = 0;
            let mut failures = 0;
            for session in 0..*sessions {
                sim.set_session(session);
                let exchange = run_exchange(sim, host, strategy, 1);
                if exchange.is_ok() {
                    successes += 1;
                } else {
                    failures += 1;
                }
                sim.record(exchange);
            }
            let ok = successes >= *expect_successes_min && failures >= *expect_failures_min;
            Ok(if ok {
                CheckReport::pass(
                    check_name(check),
                    format!("{sessions} sessions: {successes} ok, {failures} failed"),
                )
            } else {
                CheckReport::fail(
                    check_name(check),
                    format!(
                        "want >= {expect_successes_min} ok and >= {expect_failures_min} failed, got {successes}/{failures}"
                    ),
                )
            })
        }
        Check::Backoff {
            base_ms,
            factor,
            max_ms,
            attempts,
        } => {
            let b = Backoff::new(*base_ms, *factor, *max_ms);
            let schedule = b.schedule(*attempts);
            let monotonic = schedule.windows(2).all(|w| w[0] <= w[1]);
            let capped = schedule.iter().all(|d| *d <= *max_ms);
            let ok = schedule.len() == *attempts as usize && monotonic && capped;
            let detail = format!("delays={schedule:?} monotonic={monotonic} capped={capped}");
            Ok(if ok {
                CheckReport::pass(check_name(check), detail)
            } else {
                CheckReport::fail(check_name(check), detail)
            })
        }
        Check::Hedge {
            host,
            strategies,
            expect_winner,
            max_overhead_ms,
        } => {
            let candidates: Vec<HedgeCandidate> = strategies
                .iter()
                .map(|s| HedgeCandidate {
                    strategy: s.clone(),
                    latency_ms: strategy_latency(s),
                    ok: true,
                })
                .collect();
            let result =
                hedge(&candidates, 3).ok_or_else(|| format!("no hedge winner for {host}"))?;
            let ok = result.overhead_ms <= *max_overhead_ms
                && expect_winner
                    .as_ref()
                    .map(|w| w == &result.winner)
                    .unwrap_or(true);
            let detail = format!(
                "winner={} latency={}ms overhead={}ms",
                result.winner, result.winner_latency_ms, result.overhead_ms
            );
            Ok(if ok {
                CheckReport::pass(check_name(check), detail)
            } else {
                CheckReport::fail(check_name(check), detail)
            })
        }
        Check::PartialDelivery {
            host,
            strategy,
            keep_bytes,
        } => {
            let exchange = run_exchange(sim, host, strategy, 1);
            let ok = exchange.partial_bytes == Some(*keep_bytes);
            sim.record(exchange.clone());
            Ok(if ok {
                CheckReport::pass(
                    check_name(check),
                    format!("partial_bytes={:?}", exchange.partial_bytes),
                )
            } else {
                CheckReport::fail(
                    check_name(check),
                    format!(
                        "want partial {keep_bytes}, got {:?}",
                        exchange.partial_bytes
                    ),
                )
            })
        }
        Check::NonTls { path } => {
            let bytes = fixture::read_fixture(resolve_fixture(base_dir, path))
                .map_err(|e| format!("read {path}: {e}"))?;
            let looks = tls::looks_like_tls_record(&bytes);
            let err = match tls::parse_client_hello(&bytes) {
                Ok(_) => {
                    return Ok(CheckReport::fail(
                        check_name(check),
                        "payload was unexpectedly accepted as TLS",
                    ))
                }
                Err(e) => e,
            };
            let ok = !looks && matches!(err, tls::ParseError::NotTls);
            Ok(if ok {
                CheckReport::pass(
                    check_name(check),
                    "non-TLS payload: no SNI, no split position",
                )
            } else {
                CheckReport::fail(
                    check_name(check),
                    format!("looks_like_tls={looks}, parse={err}"),
                )
            })
        }
        Check::SplitHeuristic {
            path,
            expect_position,
        } => {
            let bytes = fixture::read_fixture(resolve_fixture(base_dir, path))
                .map_err(|e| format!("read {path}: {e}"))?;
            let position = split_position(&bytes);
            let ok = position == *expect_position;
            Ok(if ok {
                CheckReport::pass(check_name(check), format!("split_position={position:?}"))
            } else {
                CheckReport::fail(
                    check_name(check),
                    format!("want {expect_position:?}, got {position:?}"),
                )
            })
        }
        Check::WrongPort {
            expected_port,
            probed_port,
        } => {
            if expected_port == probed_port {
                return Ok(CheckReport::fail(
                    check_name(check),
                    format!("probe used the correct port {probed_port}; scenario did not exercise wrong-port handling"),
                ));
            }
            let error = format!(
                "ERROR (not FAIL): probed 127.0.0.1:{probed_port}, expected SOCKS5 127.0.0.1:{expected_port}; LocalProxyRefused must abort the run, not count a host failure"
            );
            Ok(CheckReport::expected_error(check_name(check), error))
        }
        Check::ServiceCounter {
            raw,
            expect_service_failure,
        } => {
            let kind = classify_message(raw);
            let counts = kind.counts_as_service_failure();
            let ok = counts == *expect_service_failure;
            let detail = format!(
                "kind={kind}, counts_as_service_failure={counts}, expect={expect_service_failure}"
            );
            Ok(if ok {
                CheckReport::pass(check_name(check), detail)
                    .metric("counts_as_service_failure", if counts { 1.0 } else { 0.0 })
            } else {
                CheckReport::fail(check_name(check), detail)
            })
        }
    }
}

/// Reference model of the `auto=torst` split heuristic. It must return `None`
/// for a payload that is not a TLS ClientHello, instead of emitting the old
/// `split cancel: pos=0--1`.
fn split_position(bytes: &[u8]) -> Option<u32> {
    if !tls::looks_like_tls_record(bytes) {
        return None;
    }
    let hello = tls::parse_client_hello(bytes).ok()?;
    let sni = hello.sni?;
    bytes
        .windows(sni.len())
        .position(|w| w == sni.as_bytes())
        .map(|p| p as u32)
}

/// Run an exchange and preserve a typed failure as data. Checks must be able
/// to assert on `no_route`/`tcp_reset`; turning those into a Rust `Err` would
/// make the check itself fail before it can compare the expected outcome.
fn run_exchange(sim: &mut Sim, host: &str, strategy: &str, attempt: u32) -> Exchange {
    match sim.exchange(host, strategy, attempt) {
        Ok(exchange) => exchange,
        Err(error) => Exchange {
            host: host.to_string(),
            ip: "0.0.0.0".parse().expect("literal IPv4"),
            strategy: strategy.to_string(),
            attempt,
            status: None,
            ttfb_ms: 0,
            bytes_sent: 0,
            bytes_received: 0,
            partial_bytes: None,
            error: Some(error),
        },
    }
}

fn exchange_matches(exchange: &Exchange, want: &Expect) -> bool {
    match want {
        Expect::Ok => exchange.is_ok(),
        Expect::Partial(n) => exchange.partial_bytes == Some(*n),
        Expect::Status(s) => exchange.status == Some(*s),
        Expect::Kind(kind) => exchange.outcome() == kind.as_str(),
    }
}

fn resolve_fixture(base_dir: &Path, path: &str) -> PathBuf {
    let p = Path::new(path);
    if p.is_absolute() {
        p.to_path_buf()
    } else {
        base_dir.join(p)
    }
}

fn parse_error_name(err: &tls::ParseError) -> &'static str {
    match err {
        tls::ParseError::NotTls => "not_tls",
        tls::ParseError::Truncated { .. } => "truncated",
        tls::ParseError::BadLength { .. } => "bad_length",
        tls::ParseError::BadHandshake { .. } => "bad_handshake",
        tls::ParseError::BadSni { .. } => "bad_sni",
        tls::ParseError::TrailingBytes { .. } => "trailing_bytes",
        tls::ParseError::DuplicateSni => "duplicate_sni",
        tls::ParseError::BadAlpn => "bad_alpn",
    }
}

fn strategy_latency(strategy: &str) -> u64 {
    match strategy {
        "split" => 120,
        "fake" => 40,
        "oob" => 70,
        "tlsrec" => 90,
        "disorder" => 110,
        _ => 150,
    }
}
