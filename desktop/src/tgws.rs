use crate::config::Settings;
use std::fs;
use std::io::Write;
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::time::{Duration, Instant};

#[cfg(windows)]
const BIN_NAME: &str = "TgWsProxy.exe";
#[cfg(not(windows))]
const BIN_NAME: &str = "TgWsProxy";
const DATA_DIR_NAME: &str = "TgWsProxy_data";
#[cfg(target_os = "macos")]
const MAC_APP_NAME: &str = "TgWsProxy.app";

fn push_candidates(candidates: &mut Vec<PathBuf>, root: &Path) {
    candidates.push(root.join(BIN_NAME));
    candidates.push(root.join("runtime").join(runtime_subdir()).join(BIN_NAME));
    #[cfg(target_os = "macos")]
    {
        let app_exe = Path::new(MAC_APP_NAME)
            .join("Contents")
            .join("MacOS")
            .join(BIN_NAME);
        candidates.push(root.join("runtime").join(&app_exe));
        candidates.push(
            root.join("runtime")
                .join(runtime_subdir())
                .join(&app_exe),
        );
    }
}

pub fn find_source() -> Option<PathBuf> {
    if let Some(value) = std::env::var_os("ZAPRET2EASY_TGWS") {
        let path = PathBuf::from(value);
        if path.is_file() {
            return Some(path);
        }
    }
    let mut candidates: Vec<PathBuf> = Vec::new();
    if let Ok(exe) = std::env::current_exe() {
        if let Some(dir) = exe.parent() {
            push_candidates(&mut candidates, dir);
        }
    }
    let manifest = PathBuf::from(env!("CARGO_MANIFEST_DIR"));
    push_candidates(&mut candidates, &manifest);
    if let Ok(cwd) = std::env::current_dir() {
        push_candidates(&mut candidates, &cwd);
        candidates.push(cwd.join("desktop").join("runtime").join(runtime_subdir()).join(BIN_NAME));
        #[cfg(target_os = "macos")]
        {
            let app_exe = Path::new(MAC_APP_NAME)
                .join("Contents")
                .join("MacOS")
                .join(BIN_NAME);
            candidates.push(cwd.join("desktop").join("runtime").join(app_exe));
        }
    }
    candidates.into_iter().find(|p| p.is_file())
}

fn runtime_subdir() -> &'static str {
    #[cfg(target_os = "macos")]
    {
        if cfg!(target_arch = "aarch64") {
            "macos-arm64"
        } else {
            "macos-x64"
        }
    }
    #[cfg(target_os = "linux")]
    {
        "linux-x64"
    }
    #[cfg(not(any(target_os = "macos", target_os = "linux")))]
    {
        "windows-x64"
    }
}

#[cfg(target_os = "macos")]
fn copy_dir_all(src: &Path, dst: &Path) -> Result<(), String> {
    use std::os::unix::fs::symlink;
    fs::create_dir_all(dst)
        .map_err(|e| format!("не удалось создать {}: {e}", dst.display()))?;
    let entries = fs::read_dir(src)
        .map_err(|e| format!("не удалось прочитать {}: {e}", src.display()))?;
    for entry in entries {
        let entry = entry.map_err(|e| e.to_string())?;
        let from = entry.path();
        let to = dst.join(entry.file_name());
        let ty = entry.file_type().map_err(|e| e.to_string())?;
        if ty.is_symlink() {
            let target = fs::read_link(&from).map_err(|e| e.to_string())?;
            let _ = fs::remove_file(&to);
            symlink(&target, &to).map_err(|e| {
                format!("не удалось создать ссылку {}: {e}", to.display())
            })?;
        } else if ty.is_dir() {
            copy_dir_all(&from, &to)?;
        } else {
            fs::copy(&from, &to).map_err(|e| {
                format!("не удалось скопировать {}: {e}", from.display())
            })?;
        }
    }
    Ok(())
}

pub fn staged_exe(data_dir: &Path) -> Result<PathBuf, String> {
    let source = find_source().ok_or_else(|| {
        "Не найден TgWsProxy (Flowseal/tg-ws-proxy). Запустите scripts/build-tgws.ps1 (Windows), scripts/build-tgws.sh (macOS) или scripts/build-tgws-linux.sh (Linux) либо положите TgWsProxy рядом с приложением."
            .to_string()
    })?;
    let dir = data_dir.join("tgws");
    fs::create_dir_all(&dir)
        .map_err(|e| format!("не удалось создать каталог {}: {e}", dir.display()))?;
    // Официальный macOS-релиз Flowseal — это .app-бандл с onedir
    // PyInstaller-рантаймом (Contents/Frameworks и Contents/Resources), а не
    // одиночный бинарник. Копируем весь бандл в пользовательский каталог,
    // сохраняя symlink'и фреймворков, и запускаем внутренний исполняемый файл.
    #[cfg(target_os = "macos")]
    {
        if let Some(app_root) = source
            .ancestors()
            .find(|p| p.file_name().and_then(|n| n.to_str()) == Some(MAC_APP_NAME))
        {
            let dest_app = dir.join(MAC_APP_NAME);
            let dest = dest_app.join("Contents").join("MacOS").join(BIN_NAME);
            let need_copy = match (fs::metadata(&source), fs::metadata(&dest)) {
                (Ok(src), Ok(dst)) => {
                    src.len() != dst.len()
                        || match (src.modified(), dst.modified()) {
                            (Ok(src_m), Ok(dst_m)) => src_m > dst_m,
                            _ => true,
                        }
                }
                _ => true,
            };
            if need_copy {
                let _ = fs::remove_dir_all(&dest_app);
                copy_dir_all(app_root, &dest_app)?;
            }
            {
                use std::os::unix::fs::PermissionsExt;
                let _ = fs::set_permissions(&dest, fs::Permissions::from_mode(0o755));
            }
            return Ok(dest);
        }
    }
    let dest = dir.join(BIN_NAME);
    let need_copy = match (fs::metadata(&source), fs::metadata(&dest)) {
        (Ok(src), Ok(dst)) => {
            src.len() != dst.len()
                || match (src.modified(), dst.modified()) {
                    (Ok(src_m), Ok(dst_m)) => src_m > dst_m,
                    _ => true,
                }
        }
        _ => true,
    };
    if need_copy {
        fs::copy(&source, &dest)
            .map_err(|e| format!("не удалось скопировать TgWsProxy: {e}"))?;
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = fs::set_permissions(&dest, fs::Permissions::from_mode(0o755));
    }
    Ok(dest)
}

pub fn pick_free_port(preferred: u16) -> u16 {
    let start = preferred.max(1024);
    for offset in 0..20u16 {
        let port = start.saturating_add(offset);
        if port == 0 {
            continue;
        }
        let addr: SocketAddr = ([127, 0, 0, 1], port).into();
        let busy = TcpStream::connect_timeout(&addr, Duration::from_millis(120)).is_ok();
        if busy {
            continue;
        }
        if TcpListener::bind(addr).is_ok() {
            return port;
        }
    }
    // Fallback to an ephemeral port.
    TcpListener::bind(("127.0.0.1", 0))
        .and_then(|l| l.local_addr())
        .map(|a| a.port())
        .unwrap_or(preferred)
}

fn write_config(
    tgws_dir: &Path,
    port: u16,
    settings: &Settings,
) -> Result<(), String> {
    let portable = tgws_dir.join(DATA_DIR_NAME);
    fs::create_dir_all(&portable)
        .map_err(|e| format!("не удалось создать {}: {e}", portable.display()))?;
    let secret = if settings.tg_secret.len() == 32
        && settings
            .tg_secret
            .chars()
            .all(|c| c.is_ascii_hexdigit())
    {
        settings.tg_secret.to_lowercase()
    } else {
        crate::app::generate_secret()
    };
    let language = match settings.language.as_str() {
        "en" => "en",
        "ru" => "ru",
        "zh" => "en",
        _ => "ru",
    };
    let config = serde_json::json!({
        "host": "127.0.0.1",
        "port": port,
        "secret": secret,
        "dc_ip": ["2:149.154.167.220", "4:149.154.167.220"],
        "verbose": false,
        "autostart": false,
        "buf_kb": 512,
        "pool_size": 12,
        "log_max_mb": 5.0,
        "check_updates": false,
        "cfproxy": settings.tg_cf_enabled,
        "h2": true,
        "cfproxy_user_domain_enabled": false,
        "cfproxy_user_domain": [],
        "cfproxy_worker_enabled": false,
        "cfproxy_worker_domain": [],
        "force_test_dc": false,
        "no_secure": false,
        "appearance": "auto",
        "language": language
    });
    let text = serde_json::to_string_pretty(&config)
        .map_err(|e| format!("не удалось сериализовать конфиг TgWsProxy: {e}"))?;
    let config_path = portable.join("config.json");
    let mut file = fs::File::create(&config_path)
        .map_err(|e| format!("не удалось записать {}: {e}", config_path.display()))?;
    file.write_all(text.as_bytes())
        .map_err(|e| format!("не удалось записать конфиг TgWsProxy: {e}"))?;
    // Mark first-run and IPv6 dialogs as already shown so the tray helper
    // starts silently in the background while our UI controls it.
    for marker in [".first_run_done_mtproto", ".ipv6_warned"] {
        let _ = fs::File::create(portable.join(marker));
    }
    Ok(())
}

pub struct StartedTelegram {
    pub child: Child,
    pub port: u16,
    pub secret: String,
}

pub fn start_blocking(
    data_dir: &Path,
    preferred_port: u16,
    settings: &Settings,
) -> Result<StartedTelegram, String> {
    // Never block on a process-name scan: another copy (or Flowseal's tray
    // helper) may share the image name while being unrelated. If the preferred
    // port is busy, pick_free_port simply chooses the next free one.
    let exe = staged_exe(data_dir)?;
    let tgws_dir = exe
        .parent()
        .ok_or_else(|| "Некорректный путь к TgWsProxy".to_string())?
        .to_path_buf();
    let port = pick_free_port(preferred_port);
    write_config(&tgws_dir, port, settings)?;

    let secret = if settings.tg_secret.len() == 32
        && settings
            .tg_secret
            .chars()
            .all(|c| c.is_ascii_hexdigit())
    {
        settings.tg_secret.to_lowercase()
    } else {
        // Config was written with a generated fallback secret; use the same
        // value from the config file we just wrote.
        fs::read_to_string(tgws_dir.join(DATA_DIR_NAME).join("config.json"))
            .ok()
            .and_then(|t| serde_json::from_str::<serde_json::Value>(&t).ok())
            .and_then(|v| v.get("secret").and_then(|s| s.as_str()).map(str::to_string))
            .unwrap_or_default()
    };

    let mut cmd = Command::new(&exe);
    cmd.arg("--portable")
        .current_dir(&tgws_dir)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(0x0800_0000);
    }
    let mut child = cmd
        .spawn()
        .map_err(|e| format!("не удалось запустить TgWsProxy: {e}"))?;

    let addr: SocketAddr = ([127, 0, 0, 1], port).into();
    let deadline = Instant::now() + Duration::from_secs(12);
    while Instant::now() < deadline {
        if TcpStream::connect_timeout(&addr, Duration::from_millis(200)).is_ok() {
            return Ok(StartedTelegram {
                child,
                port,
                secret,
            });
        }
        match child.try_wait() {
            Ok(Some(status)) => {
                let log = fs::read_to_string(tgws_dir.join(DATA_DIR_NAME).join("proxy.log"))
                    .unwrap_or_default();
                let tail = log
                    .lines()
                    .rev()
                    .take(3)
                    .collect::<Vec<_>>()
                    .into_iter()
                    .rev()
                    .collect::<Vec<_>>()
                    .join(" | ");
                return Err(format!(
                    "TgWsProxy завершился при запуске (код {}). {}",
                    status.code().unwrap_or(-1),
                    tail
                ));
            }
            Ok(None) => {}
            Err(e) => return Err(format!("ошибка ожидания TgWsProxy: {e}")),
        }
        std::thread::sleep(Duration::from_millis(200));
    }
    kill_process_tree(&mut child);
    Err(format!(
        "TgWsProxy не начал слушать 127.0.0.1:{port} за 12 секунд"
    ))
}

pub fn kill_process_tree(child: &mut Child) {
    let pid = child.id();
    #[cfg(windows)]
    {
        let mut cmd = Command::new("taskkill.exe");
        cmd.args(["/PID", &pid.to_string(), "/T", "/F"]);
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(0x0800_0000);
        let _ = cmd.output();
    }
    #[cfg(not(windows))]
    {
        let _ = pid;
    }
    let _ = child.kill();
    let _ = child.wait();
}
