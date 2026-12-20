use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::fs;
use std::path::{Path, PathBuf};

pub const DEFAULT_PRESET: &str = "PER_HOST_YT";
const WHITELIST_ASSET: &str = include_str!("../../app/src/main/assets/whitelist_default.txt");
const BLACKLIST_ASSET: &str = include_str!("../../app/src/main/assets/blacklist_default.txt");
const FAKE_HELLO_HEX: &str = include_str!("../assets/fake_clienthello.hex");

#[derive(Clone, Debug)]
struct PrimSpec {
    kind: &'static str,
    pos: Option<usize>,
    ttl: Option<u8>,
    payload_hex: Option<&'static str>,
    repeats: Option<u8>,
}

impl PrimSpec {
    fn to_toml(&self) -> String {
        let mut s = format!("{{ type = \"{}\"", self.kind);
        if let Some(pos) = self.pos {
            s.push_str(&format!(", pos = {pos}"));
        }
        if let Some(ttl) = self.ttl {
            s.push_str(&format!(", ttl = {ttl}"));
        }
        if let Some(hex) = self.payload_hex {
            s.push_str(&format!(", payload_hex = \"{hex}\""));
        }
        if let Some(repeats) = self.repeats {
            s.push_str(&format!(", repeats = {repeats}"));
        }
        s.push_str(" }");
        s
    }
}

fn oob3() -> PrimSpec {
    PrimSpec { kind: "oob", pos: Some(3), ttl: None, payload_hex: None, repeats: None }
}

fn oob6() -> PrimSpec {
    // Desktop ISP/DPI profile: relative OOB at SNI+6 passes Google/YouTube,
    // Cloudflare (Discord/X) and Meta hosts where SNI+3 is blocked.
    PrimSpec { kind: "oob", pos: Some(6), ttl: None, payload_hex: None, repeats: None }
}
fn oob_fixed3() -> PrimSpec {
    PrimSpec { kind: "oob_fixed", pos: Some(3), ttl: None, payload_hex: None, repeats: None }
}

fn oob_fixed4() -> PrimSpec {
    // Absolute OOB at byte 4 (right after the TLS record header): needed for
    // Google media edges (rr*.googlevideo.com) on desktop ISPs where relative
    // SNI OOB is filtered.
    PrimSpec { kind: "oob_fixed", pos: Some(4), ttl: None, payload_hex: None, repeats: None }
}
fn split1() -> PrimSpec {
    PrimSpec { kind: "split", pos: Some(1), ttl: None, payload_hex: None, repeats: None }
}
fn split2() -> PrimSpec {
    PrimSpec { kind: "split", pos: Some(2), ttl: None, payload_hex: None, repeats: None }
}
fn disorder1() -> PrimSpec {
    PrimSpec { kind: "disorder", pos: Some(1), ttl: None, payload_hex: None, repeats: None }
}
fn tlsrec3() -> PrimSpec {
    PrimSpec { kind: "tlsrec", pos: Some(3), ttl: None, payload_hex: None, repeats: None }
}
fn fake() -> PrimSpec {
    PrimSpec { kind: "fake", pos: None, ttl: Some(8), payload_hex: Some(FAKE_HELLO_HEX), repeats: Some(1) }
}

struct Preset {
    name: &'static str,
    default: Vec<PrimSpec>,
    specials: Vec<(&'static str, Vec<PrimSpec>)>,
}

fn x_specials() -> Vec<(&'static str, Vec<PrimSpec>)> {
    vec![
        ("api.x.com", vec![oob_fixed3()]),
        ("chat-ws.x.com", vec![oob_fixed3()]),
        ("twimg.com", vec![oob_fixed3()]),
    ]
}

fn presets() -> &'static Vec<Preset> {
    use std::sync::OnceLock;
    static PRESETS: OnceLock<Vec<Preset>> = OnceLock::new();
    PRESETS.get_or_init(|| {
        let mut per_host: Vec<(&'static str, Vec<PrimSpec>)> = Vec::new();
        per_host.extend(x_specials());
        per_host.push(("googlevideo.com", vec![oob_fixed4()]));
        per_host.push(("redirector.googlevideo.com", vec![oob_fixed4()]));
        vec![
            Preset {
                name: "PER_HOST_YT",
                default: vec![oob6()],
                specials: per_host.clone(),
            },
            Preset {
                name: "PER_HOST_YT_TLSREC",
                // Desktop profile: the mobile TLSREC trick is blocked on home
                // ISPs, so keep the working OOB rules while preserving the
                // preset name and phone UI list.
                default: vec![oob6()],
                specials: per_host,
            },
            Preset { name: "SPLIT1", default: vec![split1()], specials: Vec::new() },
            Preset { name: "TLSREC", default: vec![tlsrec3()], specials: Vec::new() },
            Preset { name: "FAKE", default: vec![fake()], specials: Vec::new() },
            Preset { name: "FAKE_MD5", default: vec![fake()], specials: Vec::new() },
            Preset {
                name: "MULTIDISORDER",
                default: vec![split1(), split2()],
                specials: Vec::new(),
            },
            Preset { name: "DISORDER1", default: vec![disorder1()], specials: Vec::new() },
            Preset { name: "OOB3", default: vec![oob3()], specials: Vec::new() },
        ]
    })
}

pub fn preset_names() -> Vec<&'static str> {
    presets().iter().map(|p| p.name).collect()
}

pub fn resolve_preset_name(raw: &str) -> String {
    let trimmed = raw.trim();
    if presets().iter().any(|p| p.name == trimmed) {
        trimmed.to_string()
    } else {
        DEFAULT_PRESET.to_string()
    }
}

pub fn normalize_domain(raw: &str) -> Option<String> {
    let mut d = raw.trim().to_lowercase();
    if d.is_empty() || d.starts_with('#') {
        return None;
    }
    if let Some(rest) = d.strip_prefix('^') {
        d = rest.to_string();
    }
    if let Some(rest) = d.strip_prefix("*.") {
        d = rest.to_string();
    }
    d = d.trim_matches('.').to_string();
    if d.is_empty() || d.len() > 253 {
        return None;
    }
    if d.chars().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '.' || c == '-' || c == '_') {
        Some(d)
    } else {
        None
    }
}

pub fn normalize_domains(text: &str) -> Vec<String> {
    let mut out = Vec::new();
    for line in text.lines() {
        if let Some(domain) = normalize_domain(line) {
            if !out.contains(&domain) {
                out.push(domain);
            }
        }
    }
    out
}

pub fn count_domains(text: &str) -> usize {
    text.lines()
        .map(str::trim)
        .filter(|line| !line.is_empty() && !line.starts_with('#'))
        .count()
}

fn normalize_ipv4(raw: &str) -> Option<String> {
    let parts: Vec<&str> = raw.trim().split('.').collect();
    if parts.len() != 4 {
        return None;
    }
    let mut octets = Vec::with_capacity(4);
    for part in parts {
        let value: u8 = part.parse().ok()?;
        octets.push(value.to_string());
    }
    Some(octets.join("."))
}

fn special_for(domain: &str, preset: &Preset) -> Option<Vec<PrimSpec>> {
    let mut best: Option<(&str, &Vec<PrimSpec>)> = None;
    for (base, prims) in &preset.specials {
        if domain == *base || domain.ends_with(&format!(".{base}")) {
            if best.map(|(b, _)| base.len() > b.len()).unwrap_or(true) {
                best = Some((base, prims));
            }
        }
    }
    best.map(|(_, prims)| prims.clone())
}

pub fn build_native_config(
    settings: &Settings,
    supercell_records: &BTreeMap<String, Vec<String>>,
) -> String {
    let preset_name = resolve_preset_name(&settings.preset);
    let preset = presets()
        .iter()
        .find(|p| p.name == preset_name)
        .unwrap_or_else(|| &presets()[0]);

    let blacklist = normalize_domains(&settings.blacklist);
    let whitelist = normalize_domains(&settings.whitelist);

    let mut rules: Vec<(String, Vec<PrimSpec>)> = Vec::new();
    let set_rule = |rules: &mut Vec<(String, Vec<PrimSpec>)>, domain: &str, prims: Vec<PrimSpec>| {
        if let Some((_, existing)) = rules.iter_mut().find(|(d, _)| d == domain) {
            *existing = prims;
        } else {
            rules.push((domain.to_string(), prims));
        }
    };
    for domain in &blacklist {
        set_rule(&mut rules, domain, Vec::new());
    }
    for domain in &whitelist {
        if rules.iter().any(|(d, _)| d == domain) {
            continue;
        }
        if blacklist.iter().any(|b| domain == b || domain.ends_with(&format!(".{b}"))) {
            continue;
        }
        let prims = special_for(domain, preset).unwrap_or_else(|| preset.default.clone());
        if !prims.is_empty() {
            set_rule(&mut rules, domain, prims);
        }
    }
    for (raw_base, prims) in &preset.specials {
        let Some(base) = normalize_domain(raw_base) else { continue };
        if prims.is_empty() || rules.iter().any(|(d, _)| d == &base) {
            continue;
        }
        if blacklist.iter().any(|b| &base == b || base.ends_with(&format!(".{b}"))) {
            continue;
        }
        if !whitelist.iter().any(|w| &base == w || base.ends_with(&format!(".{w}"))) {
            continue;
        }
        set_rule(&mut rules, &base, prims.clone());
    }

    let mut out = String::new();
    out.push_str("schema = 1\n");
    out.push_str(&format!("name = \"{}\"\n", preset.name));
    out.push_str("position_policy = \"auto\"\n");
    out.push_str(&format!("dns_block_dot = {}\n", settings.supercell_dns));
    out.push_str("default = []\n");
    for (domain, prims) in &rules {
        out.push('\n');
        out.push_str(&format!("[hosts.\"{domain}\"]\n"));
        let body = prims.iter().map(PrimSpec::to_toml).collect::<Vec<_>>().join(", ");
        out.push_str(&format!("primitives = [{body}]\n"));
    }
    out.push('\n');
    out.push_str("[hedging]\n");
    out.push_str(&format!("enabled = {}\n", settings.hedging));
    out.push_str(&format!("max_parallel = {}\n", settings.max_parallel.clamp(2, 3)));

    let mut records: Vec<(String, Vec<String>)> = Vec::new();
    for (raw_host, raw_ips) in supercell_records {
        let Some(host) = normalize_domain(raw_host) else { continue };
        let mut ips = Vec::new();
        for ip in raw_ips {
            if let Some(ip) = normalize_ipv4(ip) {
                if !ips.contains(&ip) {
                    ips.push(ip);
                }
            }
        }
        if !ips.is_empty() {
            records.push((host, ips));
        }
    }
    if !records.is_empty() {
        out.push('\n');
        out.push_str("[supercell_dns]\n");
        for (host, ips) in records {
            let list = ips
                .iter()
                .map(|ip| format!("\"{ip}\""))
                .collect::<Vec<_>>()
                .join(", ");
            out.push_str(&format!("\"{host}\" = [{list}]\n"));
        }
    }
    out.trim_end().to_string() + "\n"
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(default)]
pub struct Settings {
    pub preset: String,
    pub preset_manual: bool,
    pub port: u16,
    pub tun_enabled: bool,
    pub mtu: u16,
    pub supercell_dns: bool,
    pub proxy_bypass: bool,
    pub hedging: bool,
    pub max_parallel: u8,
    pub whitelist: String,
    pub blacklist: String,
    pub supercell_cache: BTreeMap<String, Vec<String>>,
    pub supercell_cache_at: u64,
    pub autostart_vpn: bool,
    pub autostart_proxy: bool,
    pub language: String,
    pub tg_port: u16,
    pub tg_secret: String,
    pub tg_cf_enabled: bool,
    pub tg_secure_443: bool,
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            preset: DEFAULT_PRESET.to_string(),
            preset_manual: false,
            port: 1080,
            tun_enabled: true,
            mtu: 1280,
            supercell_dns: true,
            proxy_bypass: false,
            hedging: false,
            max_parallel: 2,
            whitelist: WHITELIST_ASSET.to_string(),
            blacklist: BLACKLIST_ASSET.to_string(),
            supercell_cache: BTreeMap::new(),
            supercell_cache_at: 0,
            autostart_vpn: false,
            autostart_proxy: false,
            language: "system".to_string(),
            tg_port: 1443,
            tg_secret: String::new(),
            tg_cf_enabled: true,
            tg_secure_443: true,
        }
    }
}

pub fn data_dir() -> PathBuf {
    #[cfg(target_os = "windows")]
    {
        if let Some(appdata) = std::env::var_os("APPDATA") {
            return PathBuf::from(appdata).join("ZapretDesyncDPI");
        }
        if let Some(profile) = std::env::var_os("USERPROFILE") {
            return PathBuf::from(profile)
                .join("AppData")
                .join("Roaming")
                .join("ZapretDesyncDPI");
        }
    }
    #[cfg(target_os = "macos")]
    {
        if let Some(home) = std::env::var_os("HOME") {
            return PathBuf::from(home)
                .join("Library")
                .join("Application Support")
                .join("ZapretDesyncDPI");
        }
    }
    if let Some(home) = std::env::var_os("HOME") {
        return PathBuf::from(home).join(".config").join("ZapretDesyncDPI");
    }
    PathBuf::from(".zapret-desync-dpi")
}

pub fn settings_file(dir: &Path) -> PathBuf {
    dir.join("settings.json")
}

pub fn load_settings(dir: &Path) -> Settings {
    let _ = fs::create_dir_all(dir);
    let path = settings_file(dir);
    match fs::read_to_string(&path) {
        Ok(text) => serde_json::from_str::<Settings>(&text).unwrap_or_default(),
        Err(_) => {
            let settings = Settings::default();
            let _ = save_settings(dir, &settings);
            settings
        }
    }
}

pub fn save_settings(dir: &Path, settings: &Settings) -> Result<(), String> {
    fs::create_dir_all(dir).map_err(|e| format!("не удалось создать каталог {}: {e}", dir.display()))?;
    let text = serde_json::to_string_pretty(settings)
        .map_err(|e| format!("не удалось сериализовать настройки: {e}"))?;
    fs::write(settings_file(dir), text)
        .map_err(|e| format!("не удалось сохранить настройки: {e}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn defaults_are_built() {
        let settings = Settings::default();
        assert_eq!(resolve_preset_name("missing"), DEFAULT_PRESET);
        assert_eq!(normalize_domain(" *.Example.COM "), Some("example.com".into()));
        assert!(normalize_domains("a.com\n#x\na.com\n^b.com").len() == 2);
        let cfg = build_native_config(&settings, &BTreeMap::new());
        assert!(cfg.contains("schema = 1"));
        assert!(cfg.contains("name = \"PER_HOST_YT\""));
        assert!(cfg.contains("[hedging]"));
        assert!(cfg.contains("type = \"oob_fixed\", pos = 4"));
    }

    #[test]
    fn every_preset_builds_valid_strategy_toml() {
        let mut supercell = BTreeMap::new();
        supercell.insert(
            "game.clashofclans.com".to_string(),
            vec!["81.17.20.86".to_string()],
        );
        for preset in preset_names() {
            let mut settings = Settings::default();
            settings.preset = preset.to_string();
            let cfg = build_native_config(&settings, &supercell);
            let parsed: dpi_core::strategy::Strategy = toml::from_str(&cfg)
                .unwrap_or_else(|e| panic!("preset {preset} failed to parse: {e}\n{cfg}"));
            assert!(!cfg.is_empty());
            let _ = parsed;
        }
    }
}
