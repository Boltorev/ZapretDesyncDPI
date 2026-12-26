use dpi_core::primitives::plan_with_resolved_sni;
use dpi_core::strategy::{PositionPolicy, Primitive};
use dpi_core::tls::{build_test_client_hello, parse_client_hello};
use std::path::Path;

#[test]
fn ciadpi_oracle_deltas_match_plan() {
    let path = Path::new(env!("CARGO_MANIFEST_DIR")).join("../../baseline/oracle-table.json");
    let table: serde_json::Value =
        serde_json::from_str(&std::fs::read_to_string(path).unwrap()).unwrap();
    let rows = table["rows"].as_array().unwrap();
    assert_eq!(rows.len(), 883, "oracle row count");
    assert!(
        rows.iter()
            .any(|r| r["sni_offset"].as_u64().unwrap_or(0) >= 1700),
        "large SNI offset coverage"
    );
    assert!(
        rows.iter()
            .any(|r| r["primitive"] == "split" && r["pos"] == 1),
        "absolute -s 1 coverage"
    );
    let mut checked = 0;
    for row in table["rows"].as_array().unwrap() {
        let primitive = match row["primitive"].as_str().unwrap() {
            "split" => "split",
            "oob" => "oob",
            "disorder" => "disorder",
            "fake" => continue,
            _ => continue,
        };
        let host = row["host"].as_str().unwrap();
        let delta = match row["delta"].as_i64() {
            Some(d) if d >= 0 => d as usize,
            _ => continue,
        };
        let hello = build_test_client_hello(host);
        let parsed = match parse_client_hello(&hello) {
            Ok(p) => p,
            // A few real hosts exceed the test builder's 253-byte SNI limit.
            Err(_) => continue,
        };
        let offset = match parsed.sni_offset {
            Some(o) => o,
            None => continue,
        };
        let p = match primitive {
            "split" => Primitive::Split { pos: delta },
            "oob" => Primitive::Oob { pos: delta, byte: 0xff },
            "disorder" => Primitive::Disorder { pos: delta },
            _ => unreachable!(),
        };
        match plan_with_resolved_sni(&hello, &[p], PositionPolicy::Auto, Some(offset)) {
            Ok(plan) => {
                if delta > 0 {
                    assert_eq!(
                        plan[0].data.len(),
                        offset + delta,
                        "host={host} delta={delta} offset={offset}"
                    );
                }
            }
            Err(e) => panic!("host={host} delta={delta}: {e}"),
        }
        checked += 1;
    }
    assert!(checked >= 500, "oracle rows checked: {checked}");
}

#[test]
fn ciadpi_multi_primitive_zero_segment_rows() {
    for host in [
        "redirector.googlevideo.com",
        "z-m-gateway.facebook.com",
        "tracking.rus.miui.com",
        "www.google.com",
        "api.ad.intl.xiaomi.com",
        "api.brs.intl.miui.com",
        "mcc.russia.inf.miui.com",
        "jupiter.rus.sys.miui.com",
        "ru.resolver.msg.global.xiaomi.net",
        "play.googleapis.com",
        "xgapromomanager-pa.googleapis.com",
        "zond.api.2gis.ru",
    ] {
        let hello = build_test_client_hello(host);
        let parsed = parse_client_hello(&hello).unwrap();
        let offset = parsed.sni_offset.unwrap();
        let plan = plan_with_resolved_sni(
            &hello,
            &[Primitive::Split { pos: 1 }, Primitive::Disorder { pos: 1 }],
            PositionPolicy::Auto,
            Some(offset),
        )
        .unwrap();
        assert_eq!(plan.len(), 3, "host={host}");
        assert_eq!(plan[0].data.len(), offset + 1, "host={host}");
        assert_eq!(plan[1].data.len(), 0, "host={host} zero segment");
        assert_eq!(
            plan[2].data.len(),
            hello.len() - offset - 1,
            "host={host} tail"
        );

        let rebuilt: Vec<u8> = plan.iter().flat_map(|s| s.data.clone()).collect();
        assert_eq!(rebuilt, hello, "host={host} byte preservation");
    }
}

#[test]
fn all_extracted_ciadpi_chain_rows_preserve_bytes() {
    let path =
        Path::new(env!("CARGO_MANIFEST_DIR")).join("../../baseline/ciadpi-chain-rows-desktop.json");
    let table: serde_json::Value =
        serde_json::from_str(&std::fs::read_to_string(path).unwrap()).unwrap();
    let rows = table["rows"].as_array().unwrap();
    let mut checked = 0;
    let mut skip_parse = 0;
    let mut skip_offset = 0;
    let mut skip_plan = 0;
    for row in rows {
        let host = row["host"].as_str().unwrap();
        let hello = build_test_client_hello(host);
        let parsed = match parse_client_hello(&hello) {
            Ok(p) => p,
            Err(_) => {
                skip_parse += 1;
                continue;
            }
        };
        let offset = match parsed.sni_offset {
            Some(o) => o,
            None => {
                skip_offset += 1;
                continue;
            }
        };
        let plan = match plan_with_resolved_sni(
            &hello,
            &[Primitive::Split { pos: 1 }, Primitive::Disorder { pos: 1 }],
            PositionPolicy::Auto,
            Some(offset),
        ) {
            Ok(p) => p,
            Err(_) => {
                skip_plan += 1;
                continue;
            }
        };
        assert_eq!(plan.len(), 3, "host={host}");
        assert_eq!(plan[1].data.len(), 0, "host={host}");
        let rebuilt: Vec<u8> = plan.iter().flat_map(|s| s.data.clone()).collect();
        assert_eq!(rebuilt, hello, "host={host}");
        checked += 1;
    }
    println!(
        "chain rows: total={} checked={} skip_parse={} skip_offset={} skip_plan={}",
        rows.len(),
        checked,
        skip_parse,
        skip_offset,
        skip_plan
    );
    assert_eq!(checked + skip_parse + skip_offset + skip_plan, rows.len());
    assert_eq!(checked, 673, "checked chain rows");
}

#[test]
fn synthetic_chained_order_matches_live_offset() {
    let hello = build_test_client_hello("api.x.com");
    let parsed = parse_client_hello(&hello).unwrap();
    let offset = parsed.sni_offset.unwrap();
    let split = offset + 5;
    let disorder = offset + 9;
    let plan = plan_with_resolved_sni(
        &hello,
        &[Primitive::Split { pos: 5 }, Primitive::Disorder { pos: 9 }],
        PositionPolicy::Auto,
        Some(offset),
    )
    .unwrap();
    assert_eq!(plan.len(), 3);
    assert_eq!(plan[0].data, hello[..split]);
    assert_eq!(plan[1].data, hello[split..disorder]);
    assert_eq!(plan[2].data, hello[disorder..]);
    let rebuilt: Vec<u8> = plan.iter().flat_map(|s| s.data.clone()).collect();
    assert_eq!(rebuilt, hello, "synthetic chained order");
}
