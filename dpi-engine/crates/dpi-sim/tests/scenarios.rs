use dpi_sim::report::{run_dir, run_scenario_file, write_json};
use std::path::Path;

fn scenario_dir() -> std::path::PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("scenarios")
}

#[test]
fn full_scenario_matrix_is_green() {
    let verdict = run_dir(scenario_dir()).expect("scenario dir must be readable");
    for scenario in &verdict.scenarios {
        println!(
            "[{}] {}: {}",
            if scenario.passed { "PASS" } else { "FAIL" },
            scenario.name,
            scenario.description
        );
        for check in &scenario.checks {
            println!(
                "  {} {}: {}",
                if check.passed { "ok" } else { "FAIL" },
                check.check,
                check.detail
            );
        }
    }
    let out = Path::new(env!("CARGO_MANIFEST_DIR"))
        .join("../../target/verdict.json")
        .canonicalize()
        .unwrap_or_else(|_| {
            Path::new(env!("CARGO_MANIFEST_DIR")).join("../../target/verdict.json")
        });
    let _ = write_json(out, &verdict);
    assert!(
        verdict.total >= 14,
        "expected at least 14 scenarios, got {}",
        verdict.total
    );
    assert!(
        verdict.all_passed(),
        "{} of {} scenarios failed",
        verdict.failed,
        verdict.total
    );
}

#[test]
fn every_scenario_is_replayable_bit_for_bit() {
    let dir = scenario_dir();
    for entry in std::fs::read_dir(&dir).unwrap() {
        let path = entry.unwrap().path();
        if path.extension().and_then(|e| e.to_str()) != Some("toml") {
            continue;
        }
        let a = run_scenario_file(&path);
        let b = run_scenario_file(&path);
        let ja = serde_json::to_value(&a).unwrap();
        let jb = serde_json::to_value(&b).unwrap();
        assert_eq!(ja, jb, "scenario is not deterministic: {}", path.display());
    }
}

#[test]
fn every_scenario_has_a_check() {
    let dir = scenario_dir();
    let mut count = 0usize;
    for entry in std::fs::read_dir(&dir).unwrap() {
        let path = entry.unwrap().path();
        if path.extension().and_then(|e| e.to_str()) != Some("toml") {
            continue;
        }
        count += 1;
        let report = run_scenario_file(&path);
        assert!(
            !report.checks.is_empty(),
            "{} has no checks",
            path.display()
        );
    }
    assert_eq!(count, 14);
}
