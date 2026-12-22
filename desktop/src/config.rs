use serde::{Deserialize, Serialize};
use std::fs;
use std::path::{Path, PathBuf};

pub const DEFAULT_PRESET: &str = "PER_HOST_YT";
const WHITELIST_ASSET: &str = include_str!("../../app/src/main/assets/whitelist_default.txt");
const BLACKLIST_ASSET: &str = include_str!("../../app/src/main/assets/blacklist_default.txt");
const FAKE_HELLO_HEX: &str = include_str!("../assets/fake_clienthello.hex");
const LISTS_VERSION: u32 = 2;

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

fn oob(pos: usize) -> PrimSpec {
    PrimSpec { kind: "oob", pos: Some(pos), ttl: None, payload_hex: None, repeats: None }
}

fn oob_fixed3() -> PrimSpec {
    PrimSpec { kind: "oob_fixed", pos: Some(3), ttl: None, payload_hex: None, repeats: None }
}

fn oob_fixed4() -> PrimSpec {
    // Absolute OOB at byte 4 (right after the TLS record header): needed for
    // Google media edges (rr*.googlevideo.com) on desktop ISPs where relative
    // SNI OOB is filtered for media hosts.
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

fn per_host_specials() -> Vec<(&'static str, Vec<PrimSpec>)> {
    let mut specials = x_specials();
    // Media hosts rr*.googlevideo.com need absolute OOB right after the TLS
    // record header; redirector.googlevideo.com accepts relative SNI OOB.
    specials.push(("redirector.googlevideo.com", vec![oob(13)]));
    specials.push(("googlevideo.com", vec![oob_fixed4()]));
    // Login/creator subdomains reject the default relative SNI OOB on many
    // home ISPs and only accept the absolute split right after the record
    // header; with oob(5) every page load stalls on them for seconds.
    specials.push(("accounts.youtube.com", vec![oob_fixed4()]));
    specials.push(("studio.youtube.com", vec![oob_fixed4()]));
    specials
}

fn presets() -> &'static Vec<Preset> {
    use std::sync::OnceLock;
    static PRESETS: OnceLock<Vec<Preset>> = OnceLock::new();
    PRESETS.get_or_init(|| {
        // Desktop profile: relative OOB at SNI+5 is the most reliable position
        // for YouTube/Google, Discord, Cloudflare, Meta and X hosts. SNI+3 is
        // filtered on many home ISPs and SNI+6 is less stable for YouTube.
        let default_prims = vec![oob(5)];
        let per_host = per_host_specials();
        vec![
            Preset {
                name: "PER_HOST_YT",
                default: default_prims.clone(),
                specials: per_host.clone(),
            },
            Preset {
                name: "PER_HOST_YT_TLSREC",
                // Desktop profile: the mobile TLSREC trick is blocked on home
                // ISPs, so keep the working OOB rules while preserving the
                // preset name and phone UI list.
                default: default_prims,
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
            Preset { name: "OOB3", default: vec![oob(3)], specials: Vec::new() },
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

/// Builds the native strategy TOML. Only domains from the whitelist (and not
/// excluded by the blacklist) receive desync primitives; every other host
/// falls through to the empty `default` and is relayed untouched.
pub fn build_native_config(settings: &Settings) -> String {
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
    out.push_str("default = []\n");
    for (domain, prims) in &rules {
        out.push('\n');
        out.push_str(&format!("[hosts.\"{domain}\"]\n"));
        let body = prims.iter().map(PrimSpec::to_toml).collect::<Vec<_>>().join(", ");
        out.push_str(&format!("primitives = [{body}]\n"));
    }
    out.trim_end().to_string() + "\n"
}

fn is_covered(domain: &str, existing: &[String]) -> bool {
    existing
        .iter()
        .any(|e| domain == e || domain.ends_with(&format!(".{e}")))
}

fn merge_default_whitelist(settings: &mut Settings) {
    let mut existing = normalize_domains(&settings.whitelist);
    for domain in normalize_domains(WHITELIST_ASSET) {
        if !is_covered(&domain, &existing) {
            existing.push(domain);
        }
    }
    settings.whitelist = if existing.is_empty() {
        String::new()
    } else {
        existing.join("\n") + "\n"
    };
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(default)]
pub struct Settings {
    pub preset: String,
    pub preset_manual: bool,
    pub port: u16,
    pub tun_enabled: bool,
    pub mtu: u16,
    pub whitelist: String,
    pub blacklist: String,
    #[serde(default)]
    pub lists_version: u32,
    pub autostart_vpn: bool,
    pub autostart_proxy: bool,
    pub language: String,
    pub tg_port: u16,
    pub tg_secret: String,
    pub tg_cf_enabled: bool,
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            preset: DEFAULT_PRESET.to_string(),
            preset_manual: false,
            port: 1080,
            tun_enabled: true,
            mtu: 1280,
            whitelist: WHITELIST_ASSET.to_string(),
            blacklist: BLACKLIST_ASSET.to_string(),
            lists_version: LISTS_VERSION,
            autostart_vpn: false,
            autostart_proxy: false,
            language: "system".to_string(),
            tg_port: 1443,
            tg_secret: String::new(),
            tg_cf_enabled: true,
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
        Ok(text) => match serde_json::from_str::<Settings>(&text) {
            Ok(mut settings) => {
                let mut changed = false;
                if settings.lists_version < LISTS_VERSION {
                    merge_default_whitelist(&mut settings);
                    settings.lists_version = LISTS_VERSION;
                    changed = true;
                }
                settings.preset = resolve_preset_name(&settings.preset);
                if changed {
                    let _ = save_settings(dir, &settings);
                }
                settings
            }
            Err(_) => {
                let settings = Settings::default();
                let _ = save_settings(dir, &settings);
                settings
            }
        },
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
        let cfg = build_native_config(&settings);
        assert!(cfg.contains("schema = 1"));
        assert!(cfg.contains("name = \"PER_HOST_YT\""));
        assert!(cfg.contains("default = []"));
        assert!(cfg.contains("type = \"oob\", pos = 5"));
        assert!(cfg.contains("type = \"oob\", pos = 13"));
        assert!(cfg.contains("type = \"oob_fixed\", pos = 4"));
        assert!(!cfg.contains("dns_block_dot"));
        assert!(!cfg.contains("supercell_dns"));
    }

    #[test]
    fn every_preset_builds_valid_strategy_toml() {
        for preset in preset_names() {
            let mut settings = Settings::default();
            settings.preset = preset.to_string();
            let cfg = build_native_config(&settings);
            let parsed: dpi_core::strategy::Strategy = toml::from_str(&cfg)
                .unwrap_or_else(|e| panic!("preset {preset} failed to parse: {e}\n{cfg}"));
            assert!(!cfg.is_empty());
            let _ = parsed;
        }
    }

    #[test]
    fn only_whitelisted_domains_get_rules() {
        let mut settings = Settings::default();
        settings.whitelist = "youtube.com\ngooglevideo.com\n".to_string();
        settings.blacklist = "example.org\n".to_string();
        let cfg = build_native_config(&settings);
        assert!(cfg.contains("[hosts.\"youtube.com\"]"));
        assert!(cfg.contains("[hosts.\"googlevideo.com\"]"));
        assert!(!cfg.contains("example.com"));
        assert!(!cfg.contains("[hosts.\"example.org\"]\nprimitives = [{"));
        assert!(cfg.contains("default = []"));
    }

    #[test]
    fn blacklist_wins_over_whitelist() {
        let mut settings = Settings::default();
        settings.whitelist = "example.com\nyoutube.com\n".to_string();
        settings.blacklist = "example.com\n".to_string();
        let cfg = build_native_config(&settings);
        assert!(cfg.contains("[hosts.\"example.com\"]\nprimitives = []"));
        assert!(cfg.contains("[hosts.\"youtube.com\"]\nprimitives = [{ type = \"oob\", pos = 5 }]"));
    }

    #[test]
    fn old_settings_get_new_default_domains() {
        let mut settings = Settings::default();
        settings.whitelist = "youtube.com\n".to_string();
        settings.lists_version = 0;
        merge_default_whitelist(&mut settings);
        let domains = normalize_domains(&settings.whitelist);
        assert!(domains.contains(&"youtube.com".to_string()));
        assert!(domains.contains(&"jnn-pa.googleapis.com".to_string()));
        assert!(domains.contains(&"youtube-nocookie.com".to_string()));
    }
}
