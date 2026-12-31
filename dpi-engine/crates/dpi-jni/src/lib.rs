//! Android JNI lifecycle for the Rust engine.
//!
//!
//! `nativeStart` launches the Tokio SOCKS5 relay loop with a shared
//! `HotSwapRouter`;
//! `nativeUpdateConfig` atomically swaps the strategy for new
//! connections;
//! `nativeProtectFd` calls `VpnService.protect(fd)` through a
//! stored JNI service reference, preventing the target sockets from looping
//! back into the TUN.

use dpi_core::hotswap::HotSwapRouter;
use dpi_core::server::{self, set_protect_fd_callback};
use dpi_core::strategy::Strategy;
use jni::objects::{JClass, JObject};
use jni::sys::{jint, jstring};
use jni::JNIEnv;
use jni::JavaVM;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::thread::JoinHandle;
use tokio::net::TcpListener;

static ROUTER: OnceLock<Arc<HotSwapRouter>> = OnceLock::new();
static VM: OnceLock<JavaVM> = OnceLock::new();
static SERVICE: Mutex<Option<jni::objects::GlobalRef>> = Mutex::new(None);
static CONFIG_HOSTS: Mutex<String> = Mutex::new(String::new());

fn config_hosts(strategy: &Strategy) -> String {
    format!(
        "default={:?} hosts={:?}",
        strategy
            .default
            .iter()
            .map(|p| p.label())
            .collect::<Vec<_>>(),
        strategy
            .hosts
            .iter()
            .map(|(k, v)| format!(
                "{k}={:?}",
                v.primitives.iter().map(|p| p.label()).collect::<Vec<_>>()
            ))
            .collect::<Vec<_>>()
    )
}
static RUNNING: AtomicBool = AtomicBool::new(false);
static PROTECT_CALLS: AtomicUsize = AtomicUsize::new(0);
static PROTECT_LAST_OK: AtomicBool = AtomicBool::new(false);
static THREAD: Mutex<Option<JoinHandle<()>>> = Mutex::new(None);
static SHUTDOWN: Mutex<Option<tokio::sync::oneshot::Sender<()>>> = Mutex::new(None);

fn default_strategy() -> Strategy {
    Strategy {
        schema: 1,
        name: "native".into(),
        default: vec![dpi_core::strategy::Primitive::Split { pos: 1 }],
        position_policy: dpi_core::strategy::PositionPolicy::Auto,
        hosts: Default::default(),
    }
}

fn supercell_dns_records(cfg: &str) -> Vec<(String, Vec<std::net::Ipv4Addr>)> {
    let Ok(value) = toml::from_str::<toml::Value>(cfg) else {
        return Vec::new();
    };
    let Some(table) = value.get("supercell_dns").and_then(|v| v.as_table()) else {
        return Vec::new();
    };
    let mut out = Vec::new();
    for (host, entry) in table {
        let mut ips = Vec::new();
        match entry {
            toml::Value::String(text) => {
                for part in text.split(',') {
                    if let Ok(ip) = part.trim().parse::<std::net::Ipv4Addr>() {
                        ips.push(ip);
                    }
                }
            }
            toml::Value::Array(items) => {
                for item in items {
                    if let Some(text) = item.as_str() {
                        if let Ok(ip) = text.trim().parse::<std::net::Ipv4Addr>() {
                            ips.push(ip);
                        }
                    }
                }
            }
            _ => {}
        }
        let host = host.trim().trim_end_matches('.').to_ascii_lowercase();
        if !host.is_empty() && !ips.is_empty() {
            out.push((host, ips));
        }
    }
    out
}

fn hedge_settings(cfg: &str) -> server::HedgeSettings {
    let Ok(value) = toml::from_str::<toml::Value>(cfg) else {
        return server::HedgeSettings::default();
    };
    let Some(hedge) = value.get("hedging") else {
        return server::HedgeSettings::default();
    };
    server::HedgeSettings {
        enabled: hedge
            .get("enabled")
            .and_then(|v| v.as_bool())
            .unwrap_or(false),
        max_parallel: hedge
            .get("max_parallel")
            .and_then(|v| v.as_integer())
            .unwrap_or(3)
            .clamp(2, 3) as usize,
    }
}

fn warp_config(cfg: &str) -> Option<dpi_core::warp::WarpConfig> {
    let value = toml::from_str::<toml::Value>(cfg).ok()?;
    let table = value.get("warp")?.as_table()?;
    if !table
        .get("enabled")
        .and_then(|v| v.as_bool())
        .unwrap_or(false)
    {
        return None;
    }
    let get = |key: &str| table.get(key).and_then(|v| v.as_str()).unwrap_or("");
    let mut config = match dpi_core::warp::WarpConfig::from_strings(
        get("endpoint"),
        get("ports"),
        get("sni"),
        get("client_cert"),
        get("client_key"),
        get("peer_public_key"),
    ) {
        Ok(config) => config,
        Err(error) => {
            eprintln!("dpi-jni warp config rejected: {error}");
            return None;
        }
    };
    let addr = get("addr");
    if let Ok(ip) = addr.parse::<std::net::Ipv4Addr>() {
        config.client_ip = ip;
    }
    let mut force_hosts = Vec::new();
    match table.get("force_hosts") {
        Some(toml::Value::Array(items)) => {
            for item in items {
                if let Some(host) = item.as_str() {
                    force_hosts.push(host.to_string());
                }
            }
        }
        Some(toml::Value::String(text)) => {
            for part in text.split(|c: char| c == ',' || c == '\n' || c == '\r') {
                if !part.trim().is_empty() {
                    force_hosts.push(part.trim().to_string());
                }
            }
        }
        _ => {}
    }
    config.force_hosts = force_hosts;
    config.force_all = table
        .get("force_all")
        .and_then(|v| v.as_bool())
        .unwrap_or(false);
    Some(config)
}

fn router() -> Arc<HotSwapRouter> {
    ROUTER
        .get_or_init(|| Arc::new(HotSwapRouter::new(default_strategy())))
        .clone()
}

/// Target-socket protect callback used by `dpi_core::server`.
extern "C" fn protect_cb(fd: usize) -> bool {
    let Some(vm) = VM.get() else {
        return false;
    };
    let Ok(mut env) = vm.attach_current_thread() else {
        return false;
    };
    let Ok(service) = SERVICE.lock() else {
        return false;
    };
    let Some(service) = service.as_ref() else {
        return false;
    };
    PROTECT_CALLS.fetch_add(1, Ordering::AcqRel);
    let ok = env
        .call_method(
            service,
            "protect",
            "(I)Z",
            &[jni::objects::JValue::Int(fd as i32)],
        )
        .and_then(|v| v.z())
        .unwrap_or(false);
    PROTECT_LAST_OK.store(ok, Ordering::Release);
    println!("dpi-jni protect fd={fd} ok={ok}");
    ok
}

#[no_mangle]
pub extern "system" fn Java_com_zapret_byedpi_core_NativeEngine_nativeSetService(
    env: JNIEnv,
    _class: JClass,
    service: JObject,
) -> jint {
    let Ok(vm) = env.get_java_vm() else {
        return -1;
    };
    let _ = VM.set(vm);
    let Ok(global) = env.new_global_ref(service) else {
        return -1;
    };
    if let Ok(mut slot) = SERVICE.lock() {
        *slot = Some(global);
    }
    set_protect_fd_callback(Some(protect_cb));
    0
}

#[no_mangle]
pub extern "system" fn Java_com_zapret_byedpi_core_NativeEngine_nativeStart(
    mut env: JNIEnv,
    _class: JClass,
    config: jni::objects::JString,
) -> jint {
    if RUNNING.load(Ordering::Acquire) {
        return 0;
    }
    let cfg: String = env
        .get_string(&config)
        .map(|s| s.into())
        .unwrap_or_default();
    let strategy: Strategy = toml::from_str(&cfg).unwrap_or_else(|_| default_strategy());
    let hedge = hedge_settings(&cfg);
    let supercell = supercell_dns_records(&cfg);
    let block_dot = toml::from_str::<toml::Value>(&cfg)
        .ok()
        .and_then(|v| v.get("dns_block_dot").and_then(|x| x.as_bool()))
        .unwrap_or(false);
    println!(
        "dpi-jni supercell_dns hosts={} block_dot={}",
        supercell.len(),
        block_dot
    );
    let warp = warp_config(&cfg);
    println!("dpi-jni warp enabled={}", warp.is_some());
    dpi_core::warp::set_config(warp);
    server::set_supercell_dns(supercell);
    server::set_block_dot(block_dot);
    server::reset_auto_selector();
    if let Ok(mut slot) = CONFIG_HOSTS.lock() {
        *slot = config_hosts(&strategy);
    }
    let r = Arc::new(HotSwapRouter::new(strategy));
    let _ = ROUTER.set(r.clone());
    RUNNING.store(true, Ordering::Release);
    let (tx, rx) = tokio::sync::oneshot::channel::<()>();
    if let Ok(mut slot) = SHUTDOWN.lock() {
        *slot = Some(tx);
    }
    let handle = std::thread::spawn(move || {
        let rt = tokio::runtime::Builder::new_multi_thread()
            .enable_all()
            .build()
            .expect("tokio runtime");
        rt.block_on(async move {
            let listener = match TcpListener::bind(("127.0.0.1", 1080)).await {
                Ok(l) => l,
                Err(e) => {
                    tracing::error!(error = %e, "native listener bind failed");
                    return;
                }
            };
            tokio::select! {
                _ = server::serve_with_router_hedged(listener, r, hedge) => {},
                _ = rx => {},
            }
        });
    });
    if let Ok(mut slot) = THREAD.lock() {
        *slot = Some(handle);
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_zapret_byedpi_core_NativeEngine_nativeStartTun(
    _env: JNIEnv,
    _class: JClass,
    fd: jint,
) -> jint {
    std::thread::spawn(move || {
        if let Err(e) = dpi_core::tun::run(fd, 1080) {
            tracing::error!(error = %e, "native TUN run failed");
        }
    });
    0
}

#[no_mangle]
pub extern "system" fn Java_com_zapret_byedpi_core_NativeEngine_nativeStop(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    RUNNING.store(false, Ordering::Release);
    if let Ok(mut slot) = SHUTDOWN.lock() {
        if let Some(tx) = slot.take() {
            let _ = tx.send(());
        }
    }
    if let Ok(mut slot) = THREAD.lock() {
        let _ = slot.take();
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_zapret_byedpi_core_NativeEngine_nativeUpdateConfig(
    mut env: JNIEnv,
    _class: JClass,
    config: jni::objects::JString,
) -> jint {
    let Ok(cfg) = env.get_string(&config) else {
        return -1;
    };
    let Ok(strategy) = toml::from_str::<Strategy>(&cfg.to_string_lossy()) else {
        return -1;
    };
    if let Ok(mut slot) = CONFIG_HOSTS.lock() {
        *slot = config_hosts(&strategy);
    }
    dpi_core::server::reset_auto_selector();
    router().switch(strategy);
    0
}

#[no_mangle]
pub extern "system" fn Java_com_zapret_byedpi_core_NativeEngine_nativeSetMssClamp(
    _env: JNIEnv,
    _class: JClass,
    mss: jint,
) -> jint {
    dpi_core::server::set_mss_clamp(mss.max(0) as u16);
    0
}

#[no_mangle]
pub extern "system" fn Java_com_zapret_byedpi_core_NativeEngine_nativeProtectFd(
    _env: JNIEnv,
    _class: JClass,
    fd: i32,
) -> jint {
    if protect_cb(fd as usize) {
        1
    } else {
        -1
    }
}

#[no_mangle]
pub extern "system" fn Java_com_zapret_byedpi_core_NativeEngine_nativeProtectCalls(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    PROTECT_CALLS.load(Ordering::Acquire) as jint
}

#[no_mangle]
pub extern "system" fn Java_com_zapret_byedpi_core_NativeEngine_nativeProtectLastOk(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    PROTECT_LAST_OK.load(Ordering::Acquire) as jint
}

#[no_mangle]
pub extern "system" fn Java_com_zapret_byedpi_core_NativeEngine_nativeSendTrace(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let text = dpi_core::server::send_trace().join("|");
    env.new_string(text)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_zapret_byedpi_core_NativeEngine_nativeUdpProbe(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let text = dpi_core::server::protected_udp_probe();
    env.new_string(text)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_zapret_byedpi_core_NativeEngine_nativeUdpProtect(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let text = dpi_core::server::udp_protect_trace();
    env.new_string(text)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_zapret_byedpi_core_NativeEngine_nativeHedgeStats(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let text = dpi_core::server::hedge_stats();
    env.new_string(text)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_zapret_byedpi_core_NativeEngine_nativeConnectionTrace(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let text = dpi_core::server::last_connection_trace();
    env.new_string(text)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_zapret_byedpi_core_NativeEngine_nativeConfigHosts(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let text = CONFIG_HOSTS.lock().map(|s| s.clone()).unwrap_or_default();
    env.new_string(text)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_zapret_byedpi_core_NativeEngine_nativeAutoTrace(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let text = dpi_core::server::auto_selector_trace();
    env.new_string(text)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_zapret_byedpi_core_NativeEngine_nativeLastRule(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let text = dpi_core::server::last_rule();
    env.new_string(text)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_zapret_byedpi_core_NativeEngine_nativeWarpGenerateIdentity(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let text = match dpi_core::warp::generate_masque_identity() {
        Ok(identity) => format!(
            "{{\"public_key_b64\":\"{}\",\"cert_der_b64\":\"{}\",\"key_der_b64\":\"{}\"}}",
            identity.public_key_b64, identity.cert_der_b64, identity.key_der_b64
        ),
        Err(error) => {
            eprintln!("dpi-jni warp identity failed: {error}");
            String::new()
        }
    };
    env.new_string(text)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_zapret_byedpi_core_NativeEngine_nativeWarpStats(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let text = dpi_core::warp::stats();
    env.new_string(text)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_zapret_byedpi_core_NativeEngine_nativeWarpResetTransport(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    dpi_core::warp::reset_transport_state();
    0
}

#[no_mangle]
pub extern "system" fn Java_com_zapret_byedpi_core_NativeEngine_nativeIsRunning(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    RUNNING.load(Ordering::Acquire) as jint
}
