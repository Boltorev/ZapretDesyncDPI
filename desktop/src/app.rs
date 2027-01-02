use crate::config::{self, Settings};
use crate::diagnostics;
use crate::engine::{self, EngineHandle};
use crate::platform;
use crate::theme;
use crate::tgws;
use crate::tray::{TrayCommand, TrayHandle};
use crate::tunnel::{self, TunnelHandle};
use crate::warp;
use crate::widgets;
use chrono::{Local, Timelike};
use eframe::egui;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::mpsc::{self, Receiver, Sender};
use std::sync::{Arc, Mutex, OnceLock};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

pub const APP_VERSION: &str = "2.5.2";

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum LogLevel {
    Debug,
    Info,
    Warn,
    Error,
}

impl LogLevel {
    pub fn short(self) -> &'static str {
        match self {
            LogLevel::Debug => "DBG",
            LogLevel::Info => "INF",
            LogLevel::Warn => "WRN",
            LogLevel::Error => "ERR",
        }
    }

    pub fn filter_label(self) -> &'static str {
        match self {
            LogLevel::Debug => "DEBUG",
            LogLevel::Info => "INFO",
            LogLevel::Warn => "WARN",
            LogLevel::Error => "ERROR",
        }
    }
}

#[derive(Clone, Debug)]
pub struct LogEntry {
    pub time: String,
    pub level: LogLevel,
    pub tag: String,
    pub message: String,
}

impl LogEntry {
    pub fn new(level: LogLevel, tag: impl Into<String>, message: impl Into<String>) -> Self {
        Self {
            time: Local::now().format("%H:%M:%S").to_string(),
            level,
            tag: tag.into(),
            message: message.into(),
        }
    }

    pub fn to_display_line(&self) -> String {
        format!(
            "{} {} {}: {}",
            self.time,
            self.level.short(),
            self.tag,
            self.message
        )
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Phase {
    Stopped,
    Starting,
    Running,
    Stopping,
    Error,
}

#[derive(Clone, Debug)]
pub struct Status {
    pub phase: Phase,
    pub message: String,
    pub preset: String,
    pub port: u16,
    pub mode_tun: bool,
    pub tun_name: String,
    pub engine_label: String,
    pub started_at: Option<Instant>,
    pub logs: Vec<LogEntry>,
    pub log_serial: u64,
}

impl Status {
    fn new() -> Self {
        Self {
            phase: Phase::Stopped,
            message: String::new(),
            preset: config::DEFAULT_PRESET.to_string(),
            port: 1080,
            mode_tun: true,
            tun_name: String::new(),
            engine_label: String::new(),
            started_at: None,
            logs: Vec::new(),
            log_serial: 0,
        }
    }
}

static APP_LOG_FILE: OnceLock<Mutex<Option<std::fs::File>>> = OnceLock::new();
static LOG_LIMIT: AtomicUsize = AtomicUsize::new(500);

pub fn set_log_limit(limit: usize) {
    LOG_LIMIT.store(limit.clamp(100, 5000), Ordering::Relaxed);
}

pub fn log_limit() -> usize {
    LOG_LIMIT.load(Ordering::Relaxed)
}

pub fn init_app_log(data_dir: &Path) {
    let path = data_dir.join("app.log");
    if let Ok(meta) = std::fs::metadata(&path) {
        if meta.len() > 2 * 1024 * 1024 {
            let old = data_dir.join("app.log.old");
            let _ = std::fs::remove_file(&old);
            let _ = std::fs::rename(&path, &old);
        }
    }
    let file = std::fs::OpenOptions::new()
        .create(true)
        .append(true)
        .open(&path)
        .ok();
    let file = match file {
        Some(file) => Some(file),
        None => {
            // A root-owned app.log left by older elevated macOS launches
            // cannot be opened for append by the regular user. Replace it.
            let _ = std::fs::remove_file(&path);
            std::fs::OpenOptions::new()
                .create(true)
                .append(true)
                .open(&path)
                .ok()
        }
    };
    let slot = APP_LOG_FILE.get_or_init(|| Mutex::new(None));
    if let Ok(mut guard) = slot.lock() {
        *guard = file;
    }
}

fn append_app_log(entry: &LogEntry) {
    if let Some(slot) = APP_LOG_FILE.get() {
        if let Ok(mut guard) = slot.lock() {
            if let Some(file) = guard.as_mut() {
                use std::io::Write;
                let date = Local::now().format("%Y-%m-%d");
                let _ = writeln!(file, "{} {}", date, entry.to_display_line());
                let _ = file.flush();
            }
        }
    }
}

pub fn push_log(
    status: &Arc<Mutex<Status>>,
    level: LogLevel,
    tag: impl Into<String>,
    message: impl Into<String>,
) {
    let entry = LogEntry::new(level, tag, message);
    append_app_log(&entry);
    if let Ok(mut st) = status.lock() {
        st.logs.push(entry);
        let limit = log_limit();
        if st.logs.len() > limit {
            let drop = st.logs.len() - limit;
            st.logs.drain(0..drop);
        }
        st.log_serial = st.log_serial.wrapping_add(1);
    }
}

enum Cmd {
    Start {
        settings: Settings,
        config_toml: String,
    },
    Stop,
    Log {
        level: LogLevel,
        tag: String,
        message: String,
    },
    Shutdown,
}

pub struct Worker {
    tx: Sender<Cmd>,
    pub status: Arc<Mutex<Status>>,
    join: Option<JoinHandle<()>>,
    data_dir: PathBuf,
}

impl Worker {
    fn new(data_dir: PathBuf) -> Self {
        let status = Arc::new(Mutex::new(Status::new()));
        let (tx, rx) = mpsc::channel::<Cmd>();
        let worker_status = status.clone();
        let worker_dir = data_dir.clone();
        let join = std::thread::Builder::new()
            .name("dpi-worker".to_string())
            .spawn(move || worker_loop(rx, worker_status, worker_dir))
            .ok();
        Self {
            tx,
            status,
            join,
            data_dir,
        }
    }

    pub fn status(&self) -> Status {
        self.status
            .lock()
            .map(|st| st.clone())
            .unwrap_or_else(|e| e.into_inner().clone())
    }

    fn start(&self, settings: Settings, config_toml: String) {
        let _ = self.data_dir;
        let _ = self.tx.send(Cmd::Start {
            settings,
            config_toml,
        });
    }

    fn stop(&self) {
        let _ = self.tx.send(Cmd::Stop);
    }

    fn log(&self, level: LogLevel, tag: impl Into<String>, message: impl Into<String>) {
        let _ = self.tx.send(Cmd::Log {
            level,
            tag: tag.into(),
            message: message.into(),
        });
    }

    pub fn set_log_limit(&self, limit: usize) {
        set_log_limit(limit);
        if let Ok(mut st) = self.status.lock() {
            if st.logs.len() > limit {
                let drop = st.logs.len() - limit;
                st.logs.drain(0..drop);
            }
        }
    }
}

impl Drop for Worker {
    fn drop(&mut self) {
        let _ = self.tx.send(Cmd::Shutdown);
        if let Some(join) = self.join.take() {
            let _ = join.join();
        }
    }
}

pub fn stop_all(engine: &mut Option<EngineHandle>, tun: &mut Option<TunnelHandle>) {
    if let Some(mut handle) = tun.take() {
        handle.stop();
    }
    if let Some(mut handle) = engine.take() {
        handle.stop();
    }
    platform::set_bind_interface(0);
}

fn worker_loop(rx: Receiver<Cmd>, status: Arc<Mutex<Status>>, data_dir: PathBuf) {
    let mut engine: Option<EngineHandle> = None;
    let mut tun: Option<TunnelHandle> = None;
    loop {
        match rx.recv_timeout(Duration::from_millis(400)) {
            Ok(Cmd::Start {
                settings,
                config_toml,
            }) => {
                let preset = config::resolve_preset_name(&settings.preset);
                if let Ok(mut st) = status.lock() {
                    st.phase = Phase::Starting;
                    st.message = crate::i18n::t("Запуск…").to_string();
                    st.preset = preset.clone();
                    st.port = settings.port;
                    st.mode_tun = settings.tun_enabled;
                    st.tun_name.clear();
                    st.engine_label.clear();
                    st.started_at = None;
                }
                stop_all(&mut engine, &mut tun);

                push_log(
                    &status,
                    LogLevel::Info,
                    "VpnService",
                    crate::trf!("Запуск RustRoute (порт {}, пресет {}, режим {})", "Starting RustRoute (port {}, preset {}, mode {})", "正在启动 RustRoute（端口 {}，预设 {}，模式 {}）",
                        settings.port,
                        preset,
                        if settings.tun_enabled {
                            "VPN (TUN)"
                        } else {
                            crate::i18n::t("SOCKS5-прокси")
                        }
                    ),
                );

                let mut physical_iface: Option<platform::DefaultInterface> = None;
                if settings.tun_enabled {
                    match platform::default_interface() {
                        Some(iface) => {
                            platform::set_bind_interface(iface.if_index);
                            push_log(
                                &status,
                                LogLevel::Info,
                                "VpnService",
                                crate::trf!("Физический интерфейс: {} (ifIndex {})", "Physical interface: {} (ifIndex {})", "物理接口：{}（ifIndex {}）",
                                    iface.name, iface.if_index
                                ),
                            );
                            physical_iface = Some(iface);
                        }
                        None => {
                            let message =
                                crate::i18n::t("Не найден физический интерфейс по умолчанию").to_string();
                            push_log(&status, LogLevel::Error, "VpnService", &message);
                            if let Ok(mut st) = status.lock() {
                                st.phase = Phase::Error;
                                st.message = message;
                            }
                            continue;
                        }
                    }
                } else {
                    platform::set_bind_interface(0);
                }

                match engine::start(&config_toml, settings.port, &data_dir) {
                    Ok(handle) => {
                        engine = Some(handle);
                        push_log(
                            &status,
                            LogLevel::Info,
                            "RustRoute",
                            crate::trf!("SOCKS5 слушает 127.0.0.1:{}", "SOCKS5 listening on 127.0.0.1:{}", "SOCKS5 正在监听 127.0.0.1：{}", settings.port),
                        );
                    }
                    Err(e) => {
                        platform::set_bind_interface(0);
                        push_log(&status, LogLevel::Error, "RustRoute", &e);
                        if let Ok(mut st) = status.lock() {
                            st.phase = Phase::Error;
                            st.message = e;
                        }
                        continue;
                    }
                }

                if settings.tun_enabled {
                    push_log(&status, LogLevel::Info, "Tun", crate::i18n::t("Запуск hev-socks5-tunnel…"));
                    match tunnel::start_tun(&data_dir, settings.port, settings.mtu, physical_iface.as_ref()) {
                        Ok(handle) => {
                            if let Ok(mut st) = status.lock() {
                                st.tun_name = handle.tun_name.clone();
                            }
                            if let Some(note) = &handle.note {
                                push_log(&status, LogLevel::Warn, "Tun", note);
                            }
                            push_log(
                                &status,
                                LogLevel::Info,
                                "Tun",
                                crate::trf!("TUN-интерфейс {} поднят", "TUN interface {} is up", "TUN 接口 {} 已启动", handle.tun_name),
                            );
                            tun = Some(handle);
                        }
                        Err(e) => {
                            push_log(&status, LogLevel::Error, "Tun", &e);
                            if let Some(mut handle) = engine.take() {
                                handle.stop();
                            }
                            platform::set_bind_interface(0);
                            if let Ok(mut st) = status.lock() {
                                st.phase = Phase::Error;
                                st.message = e;
                            }
                            continue;
                        }
                    }
                }

                push_log(&status, LogLevel::Info, "VpnService", crate::i18n::t("VPN запущен"));
                if let Ok(mut st) = status.lock() {
                    st.phase = Phase::Running;
                    st.message.clear();
                    st.engine_label = "RustRoute".to_string();
                    st.started_at = Some(Instant::now());
                }
            }
            Ok(Cmd::Stop) => {
                if let Ok(mut st) = status.lock() {
                    st.phase = Phase::Stopping;
                    st.message = crate::i18n::t("Остановка…").to_string();
                }
                stop_all(&mut engine, &mut tun);
                push_log(&status, LogLevel::Info, "VpnService", crate::i18n::t("VPN остановлен"));
                if let Ok(mut st) = status.lock() {
                    st.phase = Phase::Stopped;
                    st.message.clear();
                    st.tun_name.clear();
                    st.engine_label.clear();
                    st.started_at = None;
                }
            }
            Ok(Cmd::Log {
                level,
                tag,
                message,
            }) => push_log(&status, level, tag, message),
            Ok(Cmd::Shutdown) => {
                stop_all(&mut engine, &mut tun);
                break;
            }
            Err(mpsc::RecvTimeoutError::Timeout) => {
                if let Some(handle) = tun.as_mut() {
                    if !handle.is_alive() {
                        push_log(
                            &status,
                            LogLevel::Error,
                            "Tun",
                            crate::i18n::t("hev-socks5-tunnel неожиданно завершился"),
                        );
                        stop_all(&mut engine, &mut tun);
                        if let Ok(mut st) = status.lock() {
                            st.phase = Phase::Error;
                            st.message = crate::i18n::t("TUN-процесс hev завершился").to_string();
                            st.tun_name.clear();
                            st.engine_label.clear();
                            st.started_at = None;
                        }
                    }
                }
            }
            Err(mpsc::RecvTimeoutError::Disconnected) => {
                stop_all(&mut engine, &mut tun);
                break;
            }
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Screen {
    Home,
    Telegram,
    Settings,
    Logs,
    Domains,
    WarpDomains,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum TelegramPhase {
    Stopped,
    Starting,
    Running,
    Error,
}

#[derive(Clone, Debug)]
pub struct TelegramUiState {
    pub phase: TelegramPhase,
    pub port: u16,
    pub secret: String,
    pub error: Option<String>,
    pub last_event: Option<String>,
    pub channel: Option<String>,
    pub probing: bool,
}

impl TelegramUiState {
    fn new(secret: String, port: u16) -> Self {
        Self {
            phase: TelegramPhase::Stopped,
            port,
            secret,
            error: None,
            last_event: None,
            channel: None,
            probing: false,
        }
    }
}

#[derive(Clone, Debug)]
pub enum Modal {
    None,
    PresetPicker,
    Faq,
    ClearLogConfirm,
    AdminNeeded,
    BackupImportConfirm(PathBuf),
    Onboarding,
    TextReport { title: String, text: String },
}

pub struct Notice {
    pub text: String,
    pub until: Instant,
}

pub struct App {
    pub settings: Settings,
    pub data_dir: PathBuf,
    pub worker: Worker,
    pub screen: Screen,
    pub is_admin: bool,
    pub conflict: Option<String>,
    pub notice: Option<Notice>,
    pub modal: Modal,
    pub log_search: String,
    pub settings_search: String,
    pub log_filter: Option<LogLevel>,
    pub log_level_menu_open: bool,
    pub lang_draft: String,
    pub domains_whitelist: String,
    pub domains_blacklist: String,
    pub warp_domains_edit: String,
    pub warp_domains_search: String,
    pub telegram: TelegramUiState,
    pub pending_start: bool,
    pub first_frame: bool,
    pub exit_after_elevate: bool,
    pub positioned: bool,
    pub telegram_child: Option<std::process::Child>,
    pub telegram_start_rx: Option<Receiver<Result<tgws::StartedTelegram, String>>>,
    pub launch_tg_autostart: bool,
    pub applied_theme: String,
    pub theme_pick_day: Option<bool>,
    pub log_tag_filter: Option<String>,
    pub net_rx: Option<Receiver<diagnostics::NetSummary>>,
    pub net: diagnostics::NetSummary,
    pub strategy_rx: Option<Receiver<String>>,
    pub strategy_running: bool,
    pub strategy_report: Option<String>,
    pub warp_registering: bool,
    pub warp_register_rx: Option<Receiver<Result<warp::WarpCredentials, String>>>,
    pub tray: Option<TrayHandle>,
    pub window_hwnd: isize,
    pub exiting: bool,
}

impl App {
    pub fn new(cc: &eframe::CreationContext<'_>) -> Self {
        let args: Vec<String> = std::env::args().skip(1).collect();
        let window_hwnd = main_window_hwnd(cc);
        let data_dir = config::data_dir();
        let _ = std::fs::create_dir_all(&data_dir);
        init_app_log(&data_dir);
        let mut settings = config::load_settings(&data_dir);
        crate::i18n::set_language(&settings.language);
        if !theme::valid_theme(&settings.theme) {
            settings.theme = "default".to_string();
        }
        if !theme::valid_theme(&settings.theme_day) {
            settings.theme_day = "default".to_string();
        }
        if !theme::valid_theme(&settings.theme_night) {
            settings.theme_night = "midnight".to_string();
        }
        settings.log_limit = settings.log_limit.clamp(100, 5000);
        set_log_limit(settings.log_limit);
        let effective = effective_theme_id(&settings);
        theme::set_theme(&effective);
        theme::install(&cc.egui_ctx);
        let palette = theme::current();
        platform::apply_window_chrome(
            window_hwnd,
            palette.surface,
            palette.text_primary,
            palette.outline,
            palette.is_dark,
        );
        if settings.tg_secret.is_empty() {
            settings.tg_secret = generate_secret();
            let _ = config::save_settings(&data_dir, &settings);
        }
        let worker = Worker::new(data_dir.clone());
        if settings.log_limit != 500 {
            worker.set_log_limit(settings.log_limit);
        }
        let conflict = platform::detect_conflict();
        if args.iter().any(|a| a == "--elevated-start") {
            // On macOS the TUN helper (.command / Terminal sudo) passes this
            // flag explicitly; make sure a previous SOCKS5-only choice does
            // not prevent the elevated launch from bringing up the TUN.
            settings.tun_enabled = true;
        }
        let pending_start = args
            .iter()
            .any(|a| a == "--start" || a == "--elevated-start")
            || (args.iter().any(|a| a == "--autostart") && settings.autostart_vpn);
        let onboarding = !settings.onboarding_done && !args.iter().any(|a| a == "--headless");
        if onboarding {
            settings.onboarding_done = true;
            let _ = config::save_settings(&data_dir, &settings);
        }
        let app = Self {
            settings: settings.clone(),
            data_dir,
            worker,
            screen: Screen::Home,
            is_admin: platform::is_elevated(),
            conflict,
            notice: None,
            modal: if onboarding { Modal::Onboarding } else { Modal::None },
            log_search: String::new(),
            settings_search: String::new(),
            log_filter: None,
            log_level_menu_open: false,
            lang_draft: settings.language.clone(),
            domains_whitelist: String::new(),
            domains_blacklist: String::new(),
            warp_domains_edit: String::new(),
            warp_domains_search: String::new(),
            telegram: TelegramUiState::new(settings.tg_secret.clone(), settings.tg_port),
            pending_start,
            first_frame: true,
            exit_after_elevate: false,
            positioned: false,
            telegram_child: None,
            telegram_start_rx: None,
            launch_tg_autostart: args.iter().any(|a| a == "--autostart") && settings.autostart_proxy,
            applied_theme: effective,
            theme_pick_day: None,
            log_tag_filter: None,
            net_rx: Some(diagnostics::spawn_net_monitor()),
            net: diagnostics::NetSummary::default(),
            strategy_rx: None,
            strategy_running: false,
            strategy_report: None,
            warp_registering: false,
            warp_register_rx: None,
            tray: TrayHandle::install(cc.egui_ctx.clone(), window_hwnd),
            window_hwnd,
            exiting: false,
        };
        app.worker.log(
            LogLevel::Info,
            "MainActivity",
            crate::trf!("Запуск приложения v{APP_VERSION} ({})", "Starting app v{APP_VERSION} ({})", "正在启动应用 v{APP_VERSION}（{}）", platform::platform_name()),
        );
        if pending_start {
            app.worker.log(
                LogLevel::Info,
                "MainActivity",
                crate::i18n::t("Автозапуск: старт обхода"),
            );
        }
        app
    }

    pub fn toast(&mut self, text: impl Into<String>) {
        self.notice = Some(Notice {
            text: text.into(),
            until: Instant::now() + Duration::from_millis(2800),
        });
    }

    pub fn poll_background(&mut self) {
        if let Some(rx) = &self.net_rx {
            while let Ok(info) = rx.try_recv() {
                self.net = info;
            }
        }
        if let Some(rx) = &self.strategy_rx {
            match rx.try_recv() {
                Ok(text) => {
                    self.strategy_running = false;
                    self.strategy_rx = None;
                    self.strategy_report = Some(text.clone());
                    self.modal = Modal::TextReport {
                        title: crate::i18n::t("Проверка стратегии").to_string(),
                        text,
                    };
                }
                Err(mpsc::TryRecvError::Empty) => {}
                Err(mpsc::TryRecvError::Disconnected) => {
                    self.strategy_running = false;
                    self.strategy_rx = None;
                }
            }
        }
        self.poll_warp_registration();
    }

    fn poll_warp_registration(&mut self) {
        let mut outcome: Option<Result<warp::WarpCredentials, String>> = None;
        if let Some(rx) = &self.warp_register_rx {
            match rx.try_recv() {
                Ok(result) => outcome = Some(result),
                Err(mpsc::TryRecvError::Empty) => {}
                Err(mpsc::TryRecvError::Disconnected) => {
                    outcome = Some(Err(
                        crate::i18n::t("поток регистрации WARP завершился").to_string()
                    ));
                }
            }
        }
        let Some(result) = outcome else { return };
        self.warp_register_rx = None;
        self.warp_registering = false;
        match result {
            Ok(creds) => {
                self.settings.warp_endpoint = creds.endpoint;
                self.settings.warp_ports = creds.ports;
                self.settings.warp_sni = creds.sni;
                self.settings.warp_client_cert = creds.client_cert;
                self.settings.warp_client_key = creds.client_key;
                self.settings.warp_peer_public_key = creds.peer_public_key;
                self.settings.warp_device_id = creds.device_id;
                self.settings.warp_addr_v4 = creds.addr_v4;
                self.settings.warp_registered_at = creds.registered_at;
                self.settings.warp_enabled = true;
                self.save_settings_silent();
                self.log(
                    LogLevel::Info,
                    "Warp",
                    format!(
                        "WARP device registered: {} endpoint={}",
                        self.settings.warp_device_id, self.settings.warp_endpoint
                    ),
                );
                self.log(LogLevel::Info, "Warp", crate::i18n::t("WARP-фолбэк: включён"));
                self.toast(crate::i18n::t("WARP включён. Перезапускаем обход…"));
                self.restart_if_running();
            }
            Err(error) => {
                self.settings.warp_enabled = false;
                self.save_settings_silent();
                self.log(
                    LogLevel::Error,
                    "Warp",
                    crate::trf!("Регистрация WARP не удалась: {error}", "WARP registration failed: {error}", "WARP 注册失败：{error}"),
                );
                let short: String = error.chars().take(110).collect();
                self.toast(crate::trf!("Не удалось зарегистрировать WARP: {short}", "Failed to register WARP: {short}", "无法注册 WARP：{short}"));
            }
        }
    }

    pub fn toggle_warp(&mut self) {
        if self.warp_registering {
            return;
        }
        if self.settings.warp_enabled {
            self.settings.warp_enabled = false;
            self.save_settings_silent();
            self.log(LogLevel::Info, "Warp", crate::i18n::t("WARP-фолбэк: выключен"));
            self.toast(crate::i18n::t("WARP-фолбэк выключен"));
            self.restart_if_running();
            return;
        }
        if !warp::has_config(&self.settings) {
            self.warp_registering = true;
            self.log(LogLevel::Info, "Warp", crate::i18n::t("Регистрация устройства в Cloudflare…"));
            let (tx, rx) = mpsc::channel();
            self.warp_register_rx = Some(rx);
            std::thread::spawn(move || {
                let _ = tx.send(warp::register());
            });
            self.toast(crate::i18n::t("Регистрируем устройство в Cloudflare…"));
            return;
        }
        self.settings.warp_enabled = true;
        self.save_settings_silent();
        self.log(
            LogLevel::Info,
            "Warp",
            crate::trf!("WARP-фолбэк: включён endpoint={}", "WARP fallback: enabled endpoint={}", "WARP 后备：已启用 endpoint={}",
                self.settings.warp_endpoint
            ),
        );
        self.toast(crate::i18n::t("WARP включён. Перезапускаем обход…"));
        self.restart_if_running();
    }

    pub fn start_strategy_check(&mut self, status: &Status) {
        if self.strategy_running {
            return;
        }
        if status.phase != Phase::Running {
            self.toast(crate::i18n::t("Сначала включите обход (VPN), затем повторите проверку"));
            return;
        }
        let (tx, rx) = mpsc::channel();
        let port = status.port;
        let preset = status.preset.clone();
        let engine_label = if status.engine_label.is_empty() {
            "RustRoute".to_string()
        } else {
            status.engine_label.clone()
        };
        std::thread::spawn(move || {
            let report = diagnostics::run_strategy_check(port, &preset, &engine_label);
            let _ = tx.send(report);
        });
        self.strategy_rx = Some(rx);
        self.strategy_running = true;
    }

    pub fn apply_theme_now(&mut self, ctx: &egui::Context) {
        let effective = effective_theme_id(&self.settings);
        if effective != self.applied_theme {
            theme::set_theme(&effective);
            theme::apply_visuals(ctx);
            let palette = theme::current();
            platform::apply_window_chrome(
                self.window_hwnd,
                palette.surface,
                palette.text_primary,
                palette.outline,
                palette.is_dark,
            );
            self.applied_theme = effective;
        }
    }

    pub fn switch_theme_to(&mut self, id: &str, ctx: &egui::Context) {
        self.settings.theme = id.to_string();
        self.settings.theme_schedule = false;
        self.theme_pick_day = None;
        self.save_settings_silent();
        self.apply_theme_now(ctx);
    }

    pub fn log(&self, level: LogLevel, tag: &str, message: impl Into<String>) {
        self.worker.log(level, tag, message);
    }

    pub fn save_settings_silent(&mut self) -> bool {
        match config::save_settings(&self.data_dir, &self.settings) {
            Ok(()) => true,
            Err(e) => {
                self.toast(e);
                false
            }
        }
    }

    pub fn toggle_power(&mut self) {
        let status = self.worker.status();
        match status.phase {
            Phase::Running | Phase::Starting => {
                self.log(LogLevel::Info, "MainActivity", "Пользователь нажал «Выключить»");
                self.worker.stop();
            }
            Phase::Stopping => {}
            Phase::Stopped | Phase::Error => self.start_flow(),
        }
    }

    pub fn start_flow(&mut self) {
        if self.settings.tun_enabled && !self.is_admin && !cfg!(target_os = "macos") {
            self.modal = Modal::AdminNeeded;
            return;
        }
        self.start_with_current_settings();
    }

    pub fn start_with_current_settings(&mut self) {
        self.log(LogLevel::Info, "MainActivity", "Передаём команду START");
        if self.settings.port < 1024 {
            self.toast(crate::i18n::t("Порт должен быть в диапазоне 1024–65535"));
            return;
        }
        if !self.save_settings_silent() {
            return;
        }
        let config_toml = config::build_native_config(&self.settings);
        if self.settings.warp_enabled && warp::has_config(&self.settings) {
            self.log(
                LogLevel::Info,
                "Warp",
                crate::trf!("WARP-фолбэк активен: {}", "WARP fallback active: {}", "WARP 后备运行中：{}",
                    self.settings.warp_endpoint.trim()
                ),
            );
        }
        self.worker.start(self.settings.clone(), config_toml);
    }

    pub fn restart_if_running(&mut self) {
        let status = self.worker.status();
        if matches!(status.phase, Phase::Running | Phase::Starting) {
            self.log(LogLevel::Info, "VpnService", "Перезапуск VPN для применения настроек");
            if self.settings.tun_enabled && !self.is_admin && !cfg!(target_os = "macos") {
                self.modal = Modal::AdminNeeded;
                return;
            }
            self.start_with_current_settings();
        }
    }

    pub fn open_domains(&mut self) {
        self.domains_whitelist = self.settings.whitelist.clone();
        self.domains_blacklist = self.settings.blacklist.clone();
        self.screen = Screen::Domains;
        self.log(LogLevel::Info, "Domains", "Открыт редактор списков доменов");
    }

    pub fn open_warp_domains(&mut self) {
        self.warp_domains_edit = self.settings.warp_force_domains.clone();
        self.warp_domains_search.clear();
        self.screen = Screen::WarpDomains;
        self.log(LogLevel::Info, "Warp", "Открыт список доменов для WARP");
    }

    pub fn save_warp_domains(&mut self) {
        let domains = config::normalize_domains(&self.warp_domains_edit);
        self.settings.warp_force_domains = domains.join("\n");
        self.warp_domains_edit = self.settings.warp_force_domains.clone();
        self.save_settings_silent();
        self.log(
            LogLevel::Info,
            "Warp",
            crate::trf!("Сохранён список доменов для WARP: {}", "Saved WARP domain list: {}", "已保存 WARP 域名列表：{}", domains.len()),
        );
        self.toast(crate::trf!("Сохранено доменов для WARP: {}", "Saved WARP domains: {}", "已保存 WARP 域名数：{}", domains.len()));
        if self.settings.warp_enabled && warp::has_config(&self.settings) {
            self.restart_if_running();
        }
        self.screen = Screen::Settings;
    }

    pub fn save_domains(&mut self) {
        let white = config::normalize_domains(&self.domains_whitelist);
        let black = config::normalize_domains(&self.domains_blacklist);
        self.settings.whitelist = if white.is_empty() {
            String::new()
        } else {
            white.join("\n") + "\n"
        };
        self.settings.blacklist = if black.is_empty() {
            String::new()
        } else {
            black.join("\n") + "\n"
        };
        self.domains_whitelist = self.settings.whitelist.clone();
        self.domains_blacklist = self.settings.blacklist.clone();
        self.save_settings_silent();
        self.log(
            LogLevel::Info,
            "Domains",
            crate::trf!("Сохранены списки: белый={} чёрный={}", "Lists saved: whitelist={} blacklist={}", "列表已保存：白名单={}，黑名单={}", white.len(), black.len()),
        );
        // Применяем изменения сразу: без перезапуска движок продолжает
        // работать со старым whitelist/blacklist.
        self.toast(crate::trf!("Сохранено: белый {}, чёрный {}", "Saved: whitelist {}, blacklist {}", "已保存：白名单 {}，黑名单 {}",
            white.len(),
            black.len()
        ));
        let status = self.worker.status();
        let active = matches!(
            status.phase,
            Phase::Running | Phase::Starting | Phase::Stopping
        );
        self.screen = Screen::Settings;
        if active {
            self.toast(crate::i18n::t("Перезапускаем VPN…"));
            self.restart_if_running();
        }
    }

    pub fn choose_preset(&mut self, name: &str) {
        if name.is_empty() {
            self.settings.preset = config::DEFAULT_PRESET.to_string();
            self.settings.preset_manual = false;
            self.save_settings_silent();
            self.log(
                LogLevel::Info,
                "Autopilot",
                crate::i18n::t("Возвращено к автоматике: PER_HOST_YT"),
            );
            self.toast(crate::i18n::t("Возвращено к автоматике."));
        } else {
            self.settings.preset = config::resolve_preset_name(name);
            self.settings.preset_manual = true;
            self.save_settings_silent();
            self.log(
                LogLevel::Info,
                "Autopilot",
                crate::trf!("Выбран пресет: {}, автоподбор отключён", "Preset selected: {}, autopilot disabled", "已选择预设：{}，已关闭自动选择", name),
            );
            self.toast(crate::trf!("Пресет: {name}", "Preset: {name}", "预设：{name}"));
        }
        self.modal = Modal::None;
        self.restart_if_running();
    }

    pub fn reset_preset(&mut self) {
        self.settings.preset = config::DEFAULT_PRESET.to_string();
        self.settings.preset_manual = false;
        self.save_settings_silent();
        self.log(
            LogLevel::Info,
            "Autopilot",
            crate::i18n::t("Возвращено к автоматике: PER_HOST_YT"),
        );
        self.toast(crate::i18n::t("Возвращено к автоматике."));
        self.restart_if_running();
    }

    pub fn preset_display(&self) -> String {
        let base = config::resolve_preset_name(&self.settings.preset);
        if self.settings.preset_manual {
            crate::trf!("{base} (ручной)", "{base} (manual)", "{base}（手动）")
        } else {
            base
        }
    }

    pub fn export_logs(&mut self) {
        let entries = self.worker.status().logs;
        let text = entries
            .iter()
            .map(LogEntry::to_display_line)
            .collect::<Vec<_>>()
            .join("\n");
        let default_name = format!(
            "zapret-log-{}-{}.txt",
            APP_VERSION,
            Local::now().format("%Y%m%d-%H%M%S")
        );
        let path = rfd::FileDialog::new()
            .set_file_name(default_name)
            .add_filter("Text", &["txt", "log"])
            .save_file();
        if let Some(path) = path {
            match std::fs::write(&path, text) {
                Ok(()) => {
                    self.log(
                        LogLevel::Info,
                        "LogExporter",
                        crate::trf!("Логи сохранены: {}", "Logs saved: {}", "日志已保存：{}", path.display()),
                    );
                    self.toast(crate::i18n::t("Логи сохранены"));
                }
                Err(e) => {
                    self.log(LogLevel::Error, "LogExporter", crate::trf!("Ошибка сохранения: {e}", "Save error: {e}", "保存错误：{e}"));
                    self.toast(crate::i18n::t("Не удалось сохранить логи"));
                }
            }
        }
    }

    pub fn export_backup(&mut self) {
        let default_name = format!(
            "zapret-settings-{}.json",
            Local::now().format("%Y%m%d-%H%M%S")
        );
        let path = rfd::FileDialog::new()
            .set_file_name(default_name)
            .add_filter("JSON", &["json"])
            .save_file();
        if let Some(path) = path {
            // The WARP private key and registration stay on this device and
            // are never written into a user-facing backup file.
            let mut backup = self.settings.clone();
            backup.warp_enabled = false;
            backup.warp_endpoint.clear();
            backup.warp_client_cert.clear();
            backup.warp_client_key.clear();
            backup.warp_peer_public_key.clear();
            backup.warp_device_id.clear();
            backup.warp_addr_v4.clear();
            backup.warp_registered_at = 0;
            backup.warp_force_domains.clear();
            match serde_json::to_string_pretty(&backup)
                .map_err(|e| e.to_string())
                .and_then(|text| std::fs::write(&path, text).map_err(|e| e.to_string()))
            {
                Ok(()) => {
                    self.log(
                        LogLevel::Info,
                        "Settings",
                        crate::trf!("Настройки сохранены: {}", "Settings saved: {}", "设置已保存：{}", path.display()),
                    );
                    self.toast(crate::i18n::t("Настройки сохранены"));
                }
                Err(e) => {
                    self.log(LogLevel::Error, "Settings", crate::trf!("Ошибка экспорта: {e}", "Export error: {e}", "导出错误：{e}"));
                    self.toast(crate::i18n::t("Не удалось сохранить настройки"));
                }
            }
        }
    }

    pub fn pick_backup_import(&mut self) {
        if let Some(path) = rfd::FileDialog::new()
            .add_filter("JSON", &["json", "txt"])
            .pick_file()
        {
            self.modal = Modal::BackupImportConfirm(path);
        }
    }

    pub fn import_backup(&mut self, path: PathBuf) {
        let parsed = std::fs::read_to_string(&path)
            .map_err(|e| e.to_string())
            .and_then(|text| serde_json::from_str::<Settings>(&text).map_err(|e| e.to_string()));
        match parsed {
            Ok(new_settings) => {
                self.settings = new_settings;
                self.settings.preset = config::resolve_preset_name(&self.settings.preset);
                self.lang_draft = self.settings.language.clone();
                crate::i18n::set_language(&self.settings.language);
                self.telegram.port = self.settings.tg_port;
                self.telegram.secret = self.settings.tg_secret.clone();
                self.warp_registering = false;
                self.warp_register_rx = None;
                if self.settings.warp_ports.trim().is_empty() {
                    self.settings.warp_ports = warp::DEFAULT_PORTS.to_string();
                }
                if self.settings.warp_sni.trim().is_empty() {
                    self.settings.warp_sni = warp::DEFAULT_SNI.to_string();
                }
                if self.settings.warp_enabled && !warp::has_config(&self.settings) {
                    self.settings.warp_enabled = false;
                }
                self.save_settings_silent();
                self.log(LogLevel::Info, "Settings", crate::i18n::t("Настройки восстановлены из копии"));
                self.toast(crate::i18n::t("Настройки загружены"));
                self.modal = Modal::None;
                self.restart_if_running();
            }
            Err(e) => {
                self.log(LogLevel::Error, "Settings", crate::trf!("Импорт не удался: {e}", "Import failed: {e}", "导入失败：{e}"));
                self.toast(crate::i18n::t("Файл не подошёл или повреждён"));
                self.modal = Modal::None;
            }
        }
    }

    pub fn apply_admin_choice_proxy(&mut self) {
        self.modal = Modal::None;
        self.settings.tun_enabled = false;
        self.save_settings_silent();
        self.toast(crate::i18n::t("Запуск в режиме SOCKS5-прокси"));
        self.start_with_current_settings();
    }

    #[cfg_attr(not(any(windows, target_os = "macos")), allow(dead_code))]
    pub fn try_relaunch_elevated(&mut self) {
        self.modal = Modal::None;
        match platform::relaunch_elevated(&["--elevated-start"]) {
            Ok(()) => {
                self.exit_after_elevate = true;
            }
            Err(e) => {
                self.log(LogLevel::Error, "VpnService", &e);
                self.toast(e);
            }
        }
    }
}

impl App {
    pub fn clear_logs_immediate(&mut self) {
        if let Ok(mut st) = self.worker.status.lock() {
            st.logs.clear();
        }
        self.worker.log(LogLevel::Info, "LogActivity", crate::i18n::t("Журнал очищен"));
    }

    pub fn apply_autostart_settings(&mut self) {
        self.save_settings_silent();
        let enabled = self.settings.autostart_vpn || self.settings.autostart_proxy;
        if let Err(e) = platform::apply_autostart(enabled) {
            self.log(LogLevel::Warn, "Autostart", crate::trf!("Автозапуск: {e}", "Autostart: {e}", "自动启动：{e}"));
            self.toast(crate::trf!("Не удалось настроить автозапуск: {e}", "Failed to configure autostart: {e}", "无法配置自动启动：{e}"));
        }
    }

    pub fn telegram_channel_label(&self) -> String {
        if !self.settings.tg_cf_enabled {
            crate::i18n::t("напрямую через WS").to_string()
        } else {
            "Cloudflare HTTPS 443 (H2 media)".to_string()
        }
    }

    pub fn telegram_link(&self) -> Option<String> {
        if self.telegram.phase != TelegramPhase::Running {
            return None;
        }
        Some(format!(
            "tg://proxy?server=127.0.0.1&port={}&secret=dd{}",
            self.telegram.port, self.telegram.secret
        ))
    }

    pub fn telegram_apply_link(&mut self) -> bool {
        let Some(link) = self.telegram_link() else {
            self.toast(crate::i18n::t("Сначала запустите WS-прокси"));
            return false;
        };
        match platform::open_url(&link) {
            Ok(()) => {
                self.log(LogLevel::Info, "Telegram", crate::i18n::t("Ссылка на прокси открыта в Telegram"));
                true
            }
            Err(e) => {
                self.log(LogLevel::Warn, "Telegram", crate::trf!("Не удалось открыть Telegram: {e}", "Failed to open Telegram: {e}", "无法打开 Telegram：{e}"));
                false
            }
        }
    }

    pub fn telegram_stop_internal(&mut self, log_reason: Option<&str>) {
        if let Some(mut child) = self.telegram_child.take() {
            tgws::kill_process_tree(&mut child);
        }
        self.telegram.phase = TelegramPhase::Stopped;
        self.telegram.error = None;
        self.telegram.probing = false;
        self.telegram.last_event = log_reason.map(str::to_string);
    }

    pub fn telegram_toggle(&mut self) {
        match self.telegram.phase {
            TelegramPhase::Running | TelegramPhase::Starting => {
                if self.telegram.phase == TelegramPhase::Starting {
                    return;
                }
                self.telegram_stop_internal(Some(crate::i18n::t("Прокси остановлен")));
                self.log(LogLevel::Info, "Telegram", crate::i18n::t("Telegram WS-прокси остановлен"));
            }
            TelegramPhase::Stopped | TelegramPhase::Error => {
                self.telegram.phase = TelegramPhase::Starting;
                self.telegram.error = None;
                self.telegram.last_event = None;
                self.telegram.probing = true;
                self.log(
                    LogLevel::Info,
                    "Telegram",
                    crate::trf!("Запуск Telegram WS-прокси (канал: {})", "Starting Telegram WS proxy (channel: {})", "正在启动 Telegram WS 代理（通道：{}）",
                        self.telegram_channel_label()
                    ),
                );
                let data_dir = self.data_dir.clone();
                let settings = self.settings.clone();
                let preferred = self.settings.tg_port;
                let (tx, rx) = mpsc::channel();
                self.telegram_start_rx = Some(rx);
                std::thread::spawn(move || {
                    let result = tgws::start_blocking(&data_dir, preferred, &settings);
                    let _ = tx.send(result);
                });
            }
        }
    }

    pub fn poll_telegram_start(&mut self) {
        let mut outcome: Option<Result<tgws::StartedTelegram, String>> = None;
        let mut clear = false;
        if let Some(rx) = &self.telegram_start_rx {
            match rx.try_recv() {
                Ok(result) => {
                    outcome = Some(result);
                    clear = true;
                }
                Err(mpsc::TryRecvError::Disconnected) => {
                    outcome = Some(Err(crate::i18n::t("Поток запуска Telegram WS-прокси завершился").to_string()));
                    clear = true;
                }
                Err(mpsc::TryRecvError::Empty) => {}
            }
        }
        if clear {
            self.telegram_start_rx = None;
        }
        if let Some(result) = outcome {
            match result {
                Ok(started) => {
                    if self.settings.tg_secret != started.secret {
                        self.settings.tg_secret = started.secret.clone();
                        let _ = config::save_settings(&self.data_dir, &self.settings);
                    }
                    self.telegram.phase = TelegramPhase::Running;
                    self.telegram.port = started.port;
                    self.telegram.secret = started.secret;
                    self.telegram.error = None;
                    self.telegram.probing = false;
                    self.telegram.channel = Some(self.telegram_channel_label());
                    self.telegram.last_event = None;
                    self.telegram_child = Some(started.child);
                    self.log(
                        LogLevel::Info,
                        "Telegram",
                        crate::trf!("Telegram WS-прокси работает: 127.0.0.1:{}, канал: {}", "Telegram WS proxy running: 127.0.0.1:{}, channel: {}", "Telegram WS 代理运行中：127.0.0.1：{}，通道：{}",
                            self.telegram.port,
                            self.telegram_channel_label()
                        ),
                    );
                }
                Err(e) => {
                    self.telegram.phase = TelegramPhase::Error;
                    self.telegram.error = Some(e.clone());
                    self.telegram.probing = false;
                    self.log(LogLevel::Error, "Telegram", e);
                }
            }
        }
    }

    pub fn poll_telegram_process(&mut self) {
        let exited = match self.telegram_child.as_mut() {
            Some(child) => match child.try_wait() {
                Ok(Some(status)) => Some(status),
                _ => None,
            },
            None => None,
        };
        if let Some(status) = exited {
            self.telegram_child = None;
            if matches!(self.telegram.phase, TelegramPhase::Running | TelegramPhase::Starting) {
                self.telegram.phase = TelegramPhase::Error;
                let msg = crate::trf!("Процесс TgWsProxy завершился (код {})", "TgWsProxy process exited (code {})", "TgWsProxy 进程已退出（代码 {}）",
                    status.code().unwrap_or(-1)
                );
                self.telegram.error = Some(msg.clone());
                self.telegram.probing = false;
                self.log(LogLevel::Error, "Telegram", msg);
            }
        }
    }
}

impl Drop for App {
    fn drop(&mut self) {
        let _ = self.tray.take();
        if let Some(mut child) = self.telegram_child.take() {
            tgws::kill_process_tree(&mut child);
        }
        if let Some(rx) = self.telegram_start_rx.take() {
            drop(rx);
        }
    }
}

pub fn generate_secret() -> String {
    let nanos = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    let pid = std::process::id() as u128;
    let mut state = nanos ^ (pid << 64) ^ 0x9e3779b97f4a7c15_u128;
    let mut out = String::with_capacity(32);
    for _ in 0..16 {
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        let byte = (state & 0xff) as u8;
        out.push_str(&format!("{byte:02x}"));
    }
    out
}

pub fn effective_theme_id(settings: &Settings) -> String {
    if settings.theme_schedule {
        let hour = Local::now().hour();
        let scheduled = if (7..=18).contains(&hour) {
            &settings.theme_day
        } else {
            &settings.theme_night
        };
        if theme::valid_theme(scheduled) {
            return scheduled.clone();
        }
    }
    if theme::valid_theme(&settings.theme) {
        settings.theme.clone()
    } else {
        "default".to_string()
    }
}

impl eframe::App for App {
    fn update(&mut self, ctx: &egui::Context, _frame: &mut eframe::Frame) {
        self.poll_background();
        self.apply_theme_now(ctx);
        let close_requested = ctx.input(|i| i.viewport().close_requested());
        if close_requested && !self.exiting && self.tray.is_some() {
            // Closing with the window X hides the window to the notification
            // area; the VPN and Telegram proxy keep running in background.
            ctx.send_viewport_cmd(egui::ViewportCommand::CancelClose);
            ctx.send_viewport_cmd(egui::ViewportCommand::Visible(false));
            self.log(
                LogLevel::Info,
                "MainActivity",
                crate::i18n::t("Окно свёрнуто в трей — обход продолжает работать"),
            );
        }
        if let Some(tray) = &self.tray {
            while let Some(command) = tray.poll_command() {
                match command {
                    TrayCommand::Show => {
                        ctx.send_viewport_cmd(egui::ViewportCommand::Visible(true));
                        ctx.send_viewport_cmd(egui::ViewportCommand::Minimized(false));
                        ctx.send_viewport_cmd(egui::ViewportCommand::Focus);
                    }
                    TrayCommand::Quit => {
                        self.exiting = true;
                        ctx.send_viewport_cmd(egui::ViewportCommand::Close);
                    }
                }
            }
        }
        if !self.positioned {
            if let Some(mon) = ctx.input(|i| i.viewport().monitor_size) {
                // Оставляем запас на строку меню macOS, Dock и заголовок окна,
                // но не фиксируем размер: окно можно тянуть и разворачивать,
                // чтобы нижняя панель вкладок всегда была доступна.
                let inner_w = 430.0_f32.min((mon.x - 24.0).max(360.0));
                let inner_h = (mon.y - 140.0).clamp(520.0, 900.0);
                ctx.send_viewport_cmd(egui::ViewportCommand::InnerSize(egui::vec2(
                    inner_w, inner_h,
                )));
                let outer_w = inner_w + 16.0;
                let outer_h = inner_h + 39.0;
                let x = ((mon.x - outer_w) * 0.5).max(0.0);
                let y = ((mon.y - outer_h) * 0.5).max(0.0);
                ctx.send_viewport_cmd(egui::ViewportCommand::OuterPosition(egui::pos2(x, y)));
                self.positioned = true;
            }
        }
        if self.first_frame {
            self.first_frame = false;
            if self.pending_start {
                self.start_flow();
            }
            if self.launch_tg_autostart {
                self.telegram_toggle();
            }
        }
        self.poll_telegram_start();
        self.poll_telegram_process();
        if self.exit_after_elevate {
            ctx.send_viewport_cmd(egui::ViewportCommand::Close);
            return;
        }
        if let Some(notice) = &self.notice {
            if Instant::now() >= notice.until {
                self.notice = None;
            }
        }
        ctx.request_repaint_after(Duration::from_millis(250));
        let status = self.worker.status();

        // Нижняя навигация, как в BottomNavigationView на телефоне.
        if !matches!(self.screen, Screen::Domains | Screen::WarpDomains) {
            egui::TopBottomPanel::bottom("phone_bottom_nav")
                .exact_height(80.0)
                .show_separator_line(false)
                .frame(
                    egui::Frame::new()
                        .fill(theme::card())
                        .inner_margin(egui::Margin::same(0)),
                )
                .show(ctx, |ui| {
                    self.render_bottom_nav(ui);
                });
        }

        egui::CentralPanel::default()
            .frame(
                egui::Frame::new()
                    .fill(theme::surface())
                    .inner_margin(egui::Margin::same(0)),
            )
            .show(ctx, |ui| match self.screen {
                Screen::Home => self.render_home(ui, &status),
                Screen::Telegram => self.render_telegram(ui),
                Screen::Settings => self.render_settings(ui),
                Screen::Logs => self.render_logs(ui, &status),
                Screen::Domains => self.render_domains(ui),
                Screen::WarpDomains => self.render_warp_domains(ui),
            });

        self.render_modals(ctx);

        if let Some(notice) = &self.notice {
            widgets::toast_area(ctx, &notice.text);
        }
    }
}

fn main_window_hwnd(cc: &eframe::CreationContext<'_>) -> isize {
    #[cfg(windows)]
    {
        use raw_window_handle::{HasWindowHandle, RawWindowHandle};
        if let Ok(handle) = cc.window_handle() {
            if let RawWindowHandle::Win32(win32) = handle.as_raw() {
                return win32.hwnd.get() as isize;
            }
        }
    }
    let _ = cc;
    0
}

pub fn run_gui() -> eframe::Result<()> {
    let icon = egui::IconData {
        rgba: include_bytes!("../assets/icon.rgba").to_vec(),
        width: 128,
        height: 128,
    };
    let options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_title("ZapretDesyncDPI")
            .with_icon(icon)
            .with_inner_size([430.0, 860.0])
            .with_min_inner_size([360.0, 520.0])
            .with_resizable(true),
        ..Default::default()
    };
    eframe::run_native(
        "ZapretDesyncDPI",
        options,
        Box::new(|cc| Ok(Box::new(App::new(cc)))),
    )
}

/// Минимальный headless-режим для диагностики и автотестов:
/// `ZapretDesyncDPI --headless [--tun] [--port 1080] [--duration 30] [--preset NAME] [--config-file PATH]`.
pub fn run_headless(args: &[String]) -> Result<(), String> {
    let data_dir = config::data_dir();
    let _ = std::fs::create_dir_all(&data_dir);
    init_app_log(&data_dir);
    let mut settings = config::load_settings(&data_dir);
    let tun_enabled = args.iter().any(|a| a == "--tun");
    settings.tun_enabled = tun_enabled;
    if let Some(pos) = args.iter().position(|a| a == "--port") {
        settings.port = args
            .get(pos + 1)
            .and_then(|v| v.parse().ok())
            .ok_or_else(|| "некорректный --port".to_string())?;
    }
    if let Some(pos) = args.iter().position(|a| a == "--preset") {
        settings.preset = args
            .get(pos + 1)
            .cloned()
            .ok_or_else(|| "некорректный --preset".to_string())?;
    }
    let duration = if let Some(pos) = args.iter().position(|a| a == "--duration") {
        Some(
            args.get(pos + 1)
                .and_then(|v| v.parse::<u64>().ok())
                .ok_or_else(|| "некорректный --duration".to_string())?,
        )
    } else {
        None
    };

    let mut config_toml = config::build_native_config(&settings);
    if let Some(pos) = args.iter().position(|a| a == "--config-file") {
        let path = args
            .get(pos + 1)
            .ok_or_else(|| "некорректный --config-file".to_string())?;
        config_toml = std::fs::read_to_string(path)
            .map_err(|e| format!("не удалось прочитать {path}: {e}"))?;
    }
    let mut tun = None;
    let mut headless_iface: Option<platform::DefaultInterface> = None;
    if tun_enabled {
        let iface = platform::default_interface()
            .ok_or_else(|| "не найден физический интерфейс по умолчанию".to_string())?;
        platform::set_bind_interface(iface.if_index);
        println!("physical interface {} (ifIndex {})", iface.name, iface.if_index);
        headless_iface = Some(iface);
    } else {
        platform::set_bind_interface(0);
    }
    let mut engine = match engine::start(&config_toml, settings.port, &data_dir) {
        Ok(handle) => {
            println!("RustRoute SOCKS5 listening on 127.0.0.1:{}", settings.port);
            Some(handle)
        }
        Err(e) => return Err(e),
    };
    if tun_enabled {
        match tunnel::start_tun(&data_dir, settings.port, settings.mtu, headless_iface.as_ref()) {
            Ok(handle) => {
                println!("TUN ready: {}", handle.tun_name);
                tun = Some(handle);
            }
            Err(e) => {
                stop_all(&mut engine, &mut tun);
                return Err(e);
            }
        }
    }
    if let Some(secs) = duration {
        let deadline = Instant::now() + Duration::from_secs(secs);
        while Instant::now() < deadline {
            if let Some(handle) = tun.as_mut() {
                if !handle.is_alive() {
                    println!("TUN process exited");
                    break;
                }
            }
            std::thread::sleep(Duration::from_millis(200));
        }
    } else {
        println!("{}", crate::i18n::t("Нажмите Enter для остановки..."));
        let mut line = String::new();
        let _ = std::io::stdin().read_line(&mut line);
    }
    stop_all(&mut engine, &mut tun);
    println!("stopped");
    Ok(())
}
