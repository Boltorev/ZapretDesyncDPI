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
    byte: Option<u8>,
    positions: Option<&'static [usize]>,
    sni: Option<&'static str>,
    randomize: Option<bool>,
}

impl PrimSpec {
    fn base(kind: &'static str) -> Self {
        Self {
            kind,
            pos: None,
            ttl: None,
            payload_hex: None,
            repeats: None,
            byte: None,
            positions: None,
            sni: None,
            randomize: None,
        }
    }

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
        if let Some(byte) = self.byte {
            if byte != 0xff {
                s.push_str(&format!(", byte = {byte}"));
            }
        }
        if let Some(positions) = self.positions {
            let list = positions
                .iter()
                .map(|p| p.to_string())
                .collect::<Vec<_>>()
                .join(", ");
            s.push_str(&format!(", positions = [{list}]"));
        }
        if let Some(sni) = self.sni {
            s.push_str(&format!(", sni = \"{sni}\""));
        }
        if self.randomize == Some(true) {
            s.push_str(", randomize = true");
        }
        s.push_str(" }");
        s
    }
}

fn oob(pos: usize) -> PrimSpec {
    PrimSpec {
        pos: Some(pos),
        ..PrimSpec::base("oob")
    }
}

fn oob_fixed(pos: usize) -> PrimSpec {
    PrimSpec {
        pos: Some(pos),
        ..PrimSpec::base("oob_fixed")
    }
}

fn oob_fixed3() -> PrimSpec {
    oob_fixed(3)
}

fn oob_fixed4() -> PrimSpec {
    // Absolute OOB at byte 4 (right after the TLS record header): needed for
    // Google media edges (rr*.googlevideo.com) on desktop ISPs where relative
    // SNI OOB is filtered for media hosts.
    oob_fixed(4)
}

fn disoob(pos: usize) -> PrimSpec {
    PrimSpec {
        pos: Some(pos),
        ..PrimSpec::base("disoob")
    }
}

fn split(pos: usize) -> PrimSpec {
    PrimSpec {
        pos: Some(pos),
        ..PrimSpec::base("split")
    }
}

fn split1() -> PrimSpec {
    split(1)
}

fn disorder(pos: usize) -> PrimSpec {
    PrimSpec {
        pos: Some(pos),
        ..PrimSpec::base("disorder")
    }
}

fn disorder1() -> PrimSpec {
    disorder(1)
}

fn disorder_n_13() -> PrimSpec {
    PrimSpec {
        positions: Some(&[1, 3]),
        ..PrimSpec::base("disorder_n")
    }
}

fn tlsrec(pos: usize) -> PrimSpec {
    PrimSpec {
        pos: Some(pos),
        ..PrimSpec::base("tlsrec")
    }
}

fn tlsrec3() -> PrimSpec {
    tlsrec(3)
}

fn tlsrec_n_13() -> PrimSpec {
    PrimSpec {
        positions: Some(&[1, 3]),
        ..PrimSpec::base("tlsrec_n")
    }
}

fn fake() -> PrimSpec {
    PrimSpec {
        ttl: Some(8),
        payload_hex: Some(FAKE_HELLO_HEX),
        repeats: Some(1),
        ..PrimSpec::base("fake")
    }
}

fn fake_hello(ttl: u8, sni: &'static str) -> PrimSpec {
    PrimSpec {
        ttl: Some(ttl),
        repeats: Some(1),
        sni: Some(sni),
        randomize: Some(true),
        ..PrimSpec::base("fake_hello")
    }
}

fn desktop_fallbacks() -> Vec<Vec<PrimSpec>> {
    // Варианты для адаптивного fallback движка: если основной OOB не
    // получил ответа сервера, RustRoute сам пробует следующие позиции,
    // абсолютный OOB, split/tlsrec/disorder/disoob и динамический fake.
    vec![
        vec![oob(5)],
        vec![oob_fixed(4)],
        vec![oob(3)],
        vec![split1()],
        vec![tlsrec3()],
        vec![disorder_n_13()],
        vec![disoob(5)],
        vec![fake_hello(8, "www.google.com")],
    ]
}

struct Preset {
    name: &'static str,
    default: Vec<PrimSpec>,
    specials: Vec<(&'static str, Vec<PrimSpec>)>,
    fallbacks: Vec<Vec<PrimSpec>>,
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
        let fallbacks = desktop_fallbacks();
        vec![
            Preset {
                name: "PER_HOST_YT",
                default: default_prims.clone(),
                specials: per_host.clone(),
                fallbacks: fallbacks.clone(),
            },
            Preset {
                name: "PER_HOST_YT_TLSREC",
                // Desktop profile: the mobile TLSREC trick is blocked on home
                // ISPs, so keep the working OOB rules while preserving the
                // preset name and phone UI list.
                default: default_prims,
                specials: per_host,
                fallbacks,
            },
            Preset {
                name: "SPLIT1",
                default: vec![split1()],
                specials: Vec::new(),
                fallbacks: Vec::new(),
            },
            Preset {
                name: "TLSREC",
                default: vec![tlsrec3()],
                specials: Vec::new(),
                fallbacks: Vec::new(),
            },
            Preset {
                name: "TLSREC_MULTI",
                default: vec![tlsrec_n_13()],
                specials: Vec::new(),
                fallbacks: Vec::new(),
            },
            Preset {
                name: "DISOOB3",
                default: vec![disoob(3)],
                specials: Vec::new(),
                fallbacks: Vec::new(),
            },
            Preset {
                name: "FAKE",
                default: vec![fake()],
                specials: Vec::new(),
                fallbacks: Vec::new(),
            },
            Preset {
                name: "FAKE_DYNAMIC",
                default: vec![
                    fake_hello(8, "www.google.com"),
                    fake_hello(3, "www.microsoft.com"),
                ],
                specials: Vec::new(),
                fallbacks: Vec::new(),
            },
            Preset {
                name: "FAKE_MD5",
                default: vec![fake()],
                specials: Vec::new(),
                fallbacks: Vec::new(),
            },
            Preset {
                name: "MULTIDISORDER",
                default: vec![disorder_n_13()],
                specials: Vec::new(),
                fallbacks: Vec::new(),
            },
            Preset {
                name: "DISORDER1",
                default: vec![disorder1()],
                specials: Vec::new(),
                fallbacks: Vec::new(),
            },
            Preset {
                name: "DISORDER_N",
                default: vec![disorder_n_13()],
                specials: Vec::new(),
                fallbacks: Vec::new(),
            },
            Preset {
                name: "OOB3",
                default: vec![oob(3)],
                specials: Vec::new(),
                fallbacks: Vec::new(),
            },
            Preset {
                name: "OOB_FIXED4",
                default: vec![oob_fixed4()],
                specials: Vec::new(),
                fallbacks: Vec::new(),
            },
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
    // Accept a copied URL as well as a bare domain: strip scheme, path,
    // query/fragment, credentials and port.
    if let Some((_, rest)) = d.split_once("://") {
        d = rest.to_string();
    }
    if let Some(rest) = d.strip_prefix("//") {
        d = rest.to_string();
    }
    if let Some(pos) = d.find(|c| c == '/' || c == '?' || c == '#') {
        d.truncate(pos);
    }
    if let Some((_, host)) = d.rsplit_once('@') {
        d = host.to_string();
    }
    if let Some((host, port)) = d.rsplit_once(':') {
        if !host.contains(':') && !port.is_empty() && port.chars().all(|c| c.is_ascii_digit()) {
            d = host.to_string();
        }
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
        if !prims.is_empty() && !preset.fallbacks.is_empty() {
            let fallback_toml = preset
                .fallbacks
                .iter()
                .map(|variant| {
                    let body = variant
                        .iter()
                        .map(PrimSpec::to_toml)
                        .collect::<Vec<_>>()
                        .join(", ");
                    format!("[{body}]")
                })
                .collect::<Vec<_>>()
                .join(", ");
            out.push_str(&format!("fallbacks = [{fallback_toml}]\n"));
        }
    }
    let mut out = out.trim_end().to_string() + "\n";
    let warp = crate::warp::toml_section(settings);
    if !warp.is_empty() {
        out.push_str(&warp);
    }
    out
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
    pub theme: String,
    pub theme_schedule: bool,
    pub theme_day: String,
    pub theme_night: String,
    pub onboarding_done: bool,
    pub log_limit: usize,
    #[serde(default)]
    pub warp_enabled: bool,
    #[serde(default)]
    pub warp_endpoint: String,
    #[serde(default)]
    pub warp_ports: String,
    #[serde(default)]
    pub warp_sni: String,
    #[serde(default)]
    pub warp_client_cert: String,
    #[serde(default)]
    pub warp_client_key: String,
    #[serde(default)]
    pub warp_peer_public_key: String,
    #[serde(default)]
    pub warp_device_id: String,
    #[serde(default)]
    pub warp_addr_v4: String,
    #[serde(default)]
    pub warp_registered_at: u64,
    #[serde(default)]
    pub warp_force_domains: String,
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
            theme: "default".to_string(),
            theme_schedule: false,
            theme_day: "default".to_string(),
            theme_night: "midnight".to_string(),
            onboarding_done: false,
            log_limit: 500,
            warp_enabled: false,
            warp_endpoint: String::new(),
            warp_ports: crate::warp::DEFAULT_PORTS.to_string(),
            warp_sni: crate::warp::DEFAULT_SNI.to_string(),
            warp_client_cert: String::new(),
            warp_client_key: String::new(),
            warp_peer_public_key: String::new(),
            warp_device_id: String::new(),
            warp_addr_v4: String::new(),
            warp_registered_at: 0,
            warp_force_domains: String::new(),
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
    let path = settings_file(dir);
    match fs::write(&path, &text) {
        Ok(()) => Ok(()),
        Err(first) => {
            // A root-owned settings.json left by older elevated macOS runs
            // cannot be truncated by the regular user; replace the file since
            // the data directory itself is user-owned.
            if fs::remove_file(&path).is_ok() {
                fs::write(&path, &text)
                    .map_err(|e| format!("не удалось сохранить настройки: {e}"))
            } else {
                Err(format!("не удалось сохранить настройки: {first}"))
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn defaults_are_built() {
        let settings = Settings::default();
        assert_eq!(resolve_preset_name("missing"), DEFAULT_PRESET);
        assert_eq!(normalize_domain(" *.Example.COM "), Some("example.com".into()));
        assert_eq!(
            normalize_domain(" https://Example.COM:443/some/path?q=1#frag "),
            Some("example.com".into())
        );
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

    #[test]
    fn warp_section_is_emitted_only_when_enabled_and_registered() {
        let mut settings = Settings::default();
        assert!(!build_native_config(&settings).contains("[warp]"));
        settings.warp_enabled = true;
        assert!(!build_native_config(&settings).contains("[warp]"));
        settings.warp_endpoint = "162.159.198.2:443".into();
        settings.warp_client_cert = "Y2VydA==".into();
        settings.warp_client_key = "a2V5".into();
        settings.warp_peer_public_key = "cGVlcg==".into();
        settings.warp_force_domains = "example.com\n*.example.org\n".into();
        let cfg = build_native_config(&settings);
        assert!(cfg.contains("[warp]"));
        assert!(cfg.contains("force_hosts = [\"example.com\", \"example.org\"]"));
        let parsed: toml::Value = toml::from_str(&cfg).unwrap();
        let warp = parsed.get("warp").and_then(|v| v.as_table()).unwrap();
        assert_eq!(warp.get("enabled").and_then(|v| v.as_bool()), Some(true));
        assert_eq!(
            warp.get("endpoint").and_then(|v| v.as_str()),
            Some("162.159.198.2:443")
        );
        assert_eq!(
            warp.get("sni").and_then(|v| v.as_str()),
            Some(crate::warp::DEFAULT_SNI)
        );
        settings.warp_enabled = false;
        assert!(!build_native_config(&settings).contains("[warp]"));
    }

    #[test]
    fn new_engine_presets_and_fallbacks_are_emitted() {
        let settings = Settings::default();
        let cfg = build_native_config(&settings);
        assert!(cfg.contains("fallbacks = [[{ type = \"oob\", pos = 5 }]"));
        assert!(cfg.contains("{ type = \"fake_hello\", ttl = 8, repeats = 1, sni = \"www.google.com\", randomize = true }"));
        for preset in ["TLSREC_MULTI", "DISOOB3", "DISORDER_N", "OOB_FIXED4", "FAKE_DYNAMIC"] {
            assert!(preset_names().contains(&preset), "missing preset {preset}");
        }
        let mut settings = Settings::default();
        settings.preset = "FAKE_DYNAMIC".into();
        let cfg = build_native_config(&settings);
        let parsed: dpi_core::strategy::Strategy = toml::from_str(&cfg).unwrap();
        parsed.validate().unwrap();
    }
}
