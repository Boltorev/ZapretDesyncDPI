use dpi_core::hotswap::HotSwapRouter;
use dpi_core::server::{self, HedgeSettings};
use dpi_core::strategy::Strategy;
use std::path::Path;
use std::sync::mpsc;
use std::sync::Arc;
use std::thread::JoinHandle;
use std::time::Duration;
use tokio::net::TcpListener;

fn warp_config_from_toml(config_toml: &str) -> Option<dpi_core::warp::WarpConfig> {
    let value = toml::from_str::<toml::Value>(config_toml).ok()?;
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
            eprintln!("desktop warp config rejected: {error}");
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

pub struct EngineHandle {
    shutdown: Option<tokio::sync::oneshot::Sender<()>>,
    join: Option<JoinHandle<()>>,
}

impl EngineHandle {
    pub fn stop(&mut self) {
        if let Some(tx) = self.shutdown.take() {
            let _ = tx.send(());
        }
        if let Some(join) = self.join.take() {
            let _ = join.join();
        }
    }
}

impl Drop for EngineHandle {
    fn drop(&mut self) {
        self.stop();
    }
}

/// Запускает локальный SOCKS5-сервер RustRoute с указанной TOML-стратегией.
/// Поток движка использует tokio и блокируется до команды остановки.
pub fn start(config_toml: &str, port: u16, data_dir: &Path) -> Result<EngineHandle, String> {
    let strategy: Strategy = toml::from_str(config_toml)
        .map_err(|e| format!("ошибка разбора конфигурации движка: {e}"))?;
    let _ = std::fs::create_dir_all(data_dir);
    server::set_diag_log(&data_dir.join("engine.log"));

    // На Windows, macOS и Linux нет DNS-подмены Null's Proxy и X-steering, которые
    // используются в Android-версии. Трафик вне белого списка идёт как есть.
    server::set_supercell_dns(Vec::new());
    server::set_block_dot(false);
    server::set_x_dns_override(false);
    // Desktop TUN points Windows DNS at 10.10.10.1:53 (see tunnel.rs), so
    // the engine's internal DNS relay forwards those queries to Yandex/Quad9
    // instead of the ISP/router resolver that often returns NXDOMAIN.
    server::set_internal_dns_enabled(true);
    server::clear_whitelisted_ips();
    server::set_mss_clamp(0);
    // WARP fallback: parse the optional `[warp]` section emitted by the
    // desktop settings. Without it the previous in-process configuration is
    // cleared so it cannot leak into a new start.
    dpi_core::warp::set_config(warp_config_from_toml(config_toml));
    server::set_protect_fd_callback(Some(crate::platform::protect_socket_callback));

    let (ready_tx, ready_rx) = mpsc::channel::<Result<(), String>>();
    let (shutdown_tx, shutdown_rx) = tokio::sync::oneshot::channel::<()>();

    let join = std::thread::Builder::new()
        .name("dpi-engine".to_string())
        .spawn(move || {
            let runtime = match tokio::runtime::Builder::new_multi_thread()
                .worker_threads(2)
                .enable_all()
                .build()
            {
                Ok(rt) => rt,
                Err(e) => {
                    let _ = ready_tx.send(Err(format!("не удалось создать runtime движка: {e}")));
                    return;
                }
            };
            runtime.block_on(async move {
                let listener = match TcpListener::bind(("127.0.0.1", port)).await {
                    Ok(listener) => listener,
                    Err(e) => {
                        let _ = ready_tx.send(Err(format!(
                            "не удалось занять локальный порт {port}: {e}"
                        )));
                        return;
                    }
                };
                let router = Arc::new(HotSwapRouter::new(strategy));
                let hedge = HedgeSettings {
                    enabled: false,
                    max_parallel: 2,
                };
                let _ = ready_tx.send(Ok(()));
                tokio::select! {
                    _ = server::serve_with_router_hedged(listener, router, hedge) => {},
                    _ = shutdown_rx => {},
                }
            });
        })
        .map_err(|e| format!("не удалось запустить поток движка: {e}"))?;

    match ready_rx.recv_timeout(Duration::from_secs(5)) {
        Ok(Ok(())) => Ok(EngineHandle {
            shutdown: Some(shutdown_tx),
            join: Some(join),
        }),
        Ok(Err(e)) => {
            let _ = join.join();
            Err(e)
        }
        Err(_) => Err("движок не ответил при запуске".to_string()),
    }
}
