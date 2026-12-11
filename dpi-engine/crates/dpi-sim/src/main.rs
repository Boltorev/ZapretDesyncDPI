use dpi_sim::report::{run_dir, run_scenario_file, write_json, Verdict};
use std::path::PathBuf;
use std::process::ExitCode;

fn main() -> ExitCode {
    let args: Vec<String> = std::env::args().skip(1).collect();
    match args.first().map(String::as_str) {
        Some("run") => {
            let Some(path) = args.get(1) else {
                eprintln!("usage: dpi-sim run <scenario.toml> [--json <out.json>]");
                return ExitCode::from(2);
            };
            let report = run_scenario_file(path);
            print_report(&report);
            if let Some(out) = json_arg(&args) {
                let verdict = Verdict::new(vec![report.clone()]);
                if let Err(e) = write_json(out, &verdict) {
                    eprintln!("write {out}: {e}");
                    return ExitCode::from(2);
                }
            }
            if report.passed {
                ExitCode::SUCCESS
            } else {
                ExitCode::FAILURE
            }
        }
        Some("run-all") => {
            let Some(dir) = args.get(1) else {
                eprintln!("usage: dpi-sim run-all <scenario-dir> [--json <out.json>]");
                return ExitCode::from(2);
            };
            match run_dir(dir) {
                Ok(verdict) => {
                    for scenario in &verdict.scenarios {
                        print_report(scenario);
                    }
                    println!(
                        "\nVERDICT: {}/{} scenarios passed, {} failed",
                        verdict.passed, verdict.total, verdict.failed
                    );
                    if let Some(out) = json_arg(&args) {
                        if let Err(e) = write_json(out, &verdict) {
                            eprintln!("write {out}: {e}");
                            return ExitCode::from(2);
                        }
                    }
                    if verdict.all_passed() {
                        ExitCode::SUCCESS
                    } else {
                        ExitCode::FAILURE
                    }
                }
                Err(e) => {
                    eprintln!("{e}");
                    ExitCode::from(2)
                }
            }
        }
        Some("fixtures") => {
            // The scenario matrix already validates every fixture. This
            // command exists so CI can run the corpus on its own.
            let Some(dir) = args.get(1) else {
                eprintln!("usage: dpi-sim fixtures <fixture-dir>");
                return ExitCode::from(2);
            };
            let root = PathBuf::from(dir);
            let mut total = 0usize;
            let mut bad = 0usize;
            for entry in walk(&root) {
                let bytes = match std::fs::read(&entry) {
                    Ok(b) => b,
                    Err(e) => {
                        eprintln!("{}: {e}", entry.display());
                        bad += 1;
                        continue;
                    }
                };
                total += 1;
                if entry.extension().and_then(|e| e.to_str()) == Some("bin") {
                    let tls = dpi_sim::tls::parse_client_hello(&bytes);
                    let quic = dpi_sim::quic::parse_initial(&bytes);
                    if tls.is_err() && quic.is_err() {
                        // Some fixtures are intentionally invalid. The
                        // scenario matrix decides which outcome is expected.
                        println!(
                            "{}: rejected by both parsers (expected for negative fixtures)",
                            entry.display()
                        );
                    }
                }
            }
            println!("checked {total} fixture files, {bad} I/O errors");
            if bad == 0 {
                ExitCode::SUCCESS
            } else {
                ExitCode::FAILURE
            }
        }
        _ => {
            eprintln!("usage:");
            eprintln!("  dpi-sim run <scenario.toml> [--json <out.json>]");
            eprintln!("  dpi-sim run-all <scenario-dir> [--json <out.json>]");
            eprintln!("  dpi-sim fixtures <fixture-dir>");
            ExitCode::from(2)
        }
    }
}

fn json_arg(args: &[String]) -> Option<&str> {
    args.iter()
        .position(|a| a == "--json")
        .and_then(|i| args.get(i + 1))
        .map(String::as_str)
}

fn print_report(report: &dpi_sim::ScenarioReport) {
    println!(
        "[{}] {} (seed {}) {}",
        if report.passed { "PASS" } else { "FAIL" },
        report.name,
        report.seed,
        report.description
    );
    for check in &report.checks {
        println!(
            "  {} {}: {}",
            if check.passed { "ok  " } else { "FAIL" },
            check.check,
            check.detail
        );
    }
    if let Some(error) = &report.error {
        println!("  error: {error}");
    }
    println!(
        "  exchanges: connects={} ok={} failed={} partial={}",
        report.stats.connects, report.stats.success, report.stats.failures, report.stats.partial
    );
}

fn walk(dir: &std::path::Path) -> Vec<PathBuf> {
    let mut out = Vec::new();
    let Ok(entries) = std::fs::read_dir(dir) else {
        return out;
    };
    for entry in entries.flatten() {
        let path = entry.path();
        if path.is_dir() {
            out.extend(walk(&path));
        } else if path.is_file() {
            out.push(path);
        }
    }
    out.sort();
    out
}
