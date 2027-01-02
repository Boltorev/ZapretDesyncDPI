use crate::platform;
use std::fs;
use std::path::{Path, PathBuf};
use std::process::{Child, Stdio};
#[cfg(any(target_os = "macos", target_os = "linux"))]
use std::process::Command;
#[cfg(any(target_os = "macos", target_os = "linux"))]
use std::time::{Duration, Instant};

#[cfg_attr(not(windows), allow(dead_code))]
const HEV_WINDOWS_DIR: &str = "windows-x64";
#[cfg(target_os = "macos")]
const HEV_MACOS_DIR: &str = if cfg!(target_arch = "aarch64") {
    "macos-arm64"
} else {
    "macos-x64"
};
#[cfg(target_os = "linux")]
const HEV_LINUX_DIR: &str = "linux-x64";

pub struct TunnelHandle {
    child: Child,
    #[cfg(windows)]
    data_dir: PathBuf,
    pub note: Option<String>,
    #[cfg(windows)]
    tun_if_index: Option<u32>,
    #[cfg(windows)]
    bypass_ips: Vec<String>,
    #[cfg(windows)]
    bypass_specs: Vec<String>,
    #[cfg(windows)]
    pub tun_name: String,
    #[cfg(any(target_os = "macos", target_os = "linux"))]
    pub tun_name: String,
    #[cfg(any(target_os = "macos", target_os = "linux"))]
    state_file: PathBuf,
    #[cfg(any(target_os = "macos", target_os = "linux"))]
    routes_changed: bool,
    #[cfg(target_os = "macos")]
    stop_file: PathBuf,
    #[cfg(target_os = "macos")]
    helper_mode: bool,
    #[cfg(target_os = "macos")]
    phys_route_if: Option<String>,
}

#[cfg(windows)]
const BYPASS_STATE_FILE: &str = "bypass_routes.txt";

#[cfg(windows)]
fn cleanup_stale_bypass_routes(data_dir: &Path) {
    let path = data_dir.join(BYPASS_STATE_FILE);
    let Ok(text) = fs::read_to_string(&path) else {
        return;
    };
    for line in text.lines() {
        let cols: Vec<&str> = line.split_whitespace().collect();
        if cols.len() == 3 {
            let _ = platform::hidden_command("route.exe")
                .args([
                    "DELETE",
                    cols[0],
                    "MASK",
                    "255.255.255.255",
                    cols[1],
                    "IF",
                    cols[2],
                ])
                .output();
        }
    }
    let _ = fs::remove_file(&path);
}

impl TunnelHandle {
    pub fn is_alive(&mut self) -> bool {
        match self.child.try_wait() {
            Ok(None) => true,
            _ => false,
        }
    }

    pub fn stop(&mut self) {
        #[cfg(windows)]
        {
            if let Some(if_index) = self.tun_if_index.take() {
                for ip in self.bypass_ips.drain(..) {
                    let _ = platform::hidden_command("route.exe")
                        .args(["DELETE", &ip])
                        .output();
                }
                let _ = fs::remove_file(self.data_dir.join(BYPASS_STATE_FILE));
                let script = format!(
                    r#"
$ErrorActionPreference = 'SilentlyContinue'
Remove-NetRoute -DestinationPrefix '0.0.0.0/1' -InterfaceIndex {if_index} -PolicyStore ActiveStore -Confirm:$false | Out-Null
Remove-NetRoute -DestinationPrefix '128.0.0.0/1' -InterfaceIndex {if_index} -PolicyStore ActiveStore -Confirm:$false | Out-Null
"#
                );
                let _ = platform::run_powershell(&script);
            }
        }
        #[cfg(target_os = "linux")]
        {
            if self.routes_changed {
                for route in ["0.0.0.0/1", "128.0.0.0/1"] {
                    let _ = run_ip(&["route", "del", route, "dev", &self.tun_name]);
                }
                self.routes_changed = false;
            }
            let _ = fs::remove_file(&self.state_file);
        }
        #[cfg(target_os = "macos")]
        {
            if self.helper_mode {
                // The root helper watches this file, kills hev and removes
                // both /1 routes and the scoped physical route before exiting;
                // osascript exits after it.
                let _ = fs::write(&self.stop_file, b"stop\n");
                let deadline = Instant::now() + Duration::from_secs(4);
                loop {
                    match self.child.try_wait() {
                        Ok(Some(_)) => break,
                        Ok(None) if Instant::now() < deadline => {
                            std::thread::sleep(Duration::from_millis(50));
                        }
                        _ => {
                            let _ = self.child.kill();
                            let _ = self.child.wait();
                            break;
                        }
                    }
                }
                let _ = fs::remove_file(&self.stop_file);
                let _ = fs::remove_file(&self.state_file);
                return;
            }
            if self.routes_changed {
                for route in ["0.0.0.0/1", "128.0.0.0/1"] {
                    let _ = platform::command_output(
                        "/sbin/route",
                        &["-n", "delete", "-inet", route],
                    );
                }
                self.routes_changed = false;
            }
            if let Some(iface) = self.phys_route_if.take() {
                let _ = platform::command_output(
                    "/sbin/route",
                    &["-n", "delete", "-inet", "0.0.0.0/0", "-ifscope", &iface],
                );
            }
            let _ = fs::remove_file(&self.state_file);
            let _ = self.child.kill();
            let _ = self.child.wait();
            return;
        }
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}

#[cfg(windows)]
fn snapshot_established_remote_ips() -> Vec<String> {
    // `Get-NetTCPConnection` takes ~10s on Windows; netstat is instant.
    let Ok(out) = platform::command_output("netstat.exe", &["-ano", "-p", "TCP"]) else {
        return Vec::new();
    };
    // `tasklist` maps PIDs to image names. Only long-lived OpenCode/AI
    // connections must stay on the existing physical path when TUN starts;
    // keeping a browser's established IPs direct would leave its YouTube
    // connections outside the DPI bypass (throttled/resetting while a fresh
    // connection to the same IP through TUN works fine).
    let mut names: std::collections::HashMap<u32, String> = std::collections::HashMap::new();
    if let Ok(list) = platform::command_output("tasklist.exe", &["/FO", "CSV", "/NH"]) {
        for line in list.lines() {
            let cols: Vec<&str> = line.split("\",\"").collect();
            if cols.len() < 2 {
                continue;
            }
            let name = cols[0].trim_matches('"').to_ascii_lowercase();
            let pid = cols[1].trim_matches('"').parse::<u32>().unwrap_or(0);
            if pid != 0 {
                names.insert(pid, name);
            }
        }
    }
    let mut ips: Vec<String> = Vec::new();
    for line in out.lines() {
        let cols: Vec<&str> = line.split_whitespace().collect();
        if cols.len() < 5 || !cols[0].eq_ignore_ascii_case("TCP") {
            continue;
        }
        if !cols[3].eq_ignore_ascii_case("ESTABLISHED") {
            continue;
        }
        let pid = cols[4].parse::<u32>().unwrap_or(0);
        let keep = names
            .get(&pid)
            .is_some_and(|name| name.starts_with("opencode"));
        if !keep {
            continue;
        }
        let Some((host, _port)) = cols[2].rsplit_once(':') else {
            continue;
        };
        if host.parse::<std::net::Ipv4Addr>().is_ok() && !ips.iter().any(|x| x == host) {
            ips.push(host.to_string());
        }
    }
    ips
}

pub fn find_hev() -> Option<PathBuf> {
    let bin = if cfg!(windows) {
        "hev-socks5-tunnel.exe"
    } else {
        "hev-socks5-tunnel"
    };
    #[cfg(windows)]
    let runtime_subdir = HEV_WINDOWS_DIR;
    #[cfg(target_os = "macos")]
    let runtime_subdir = HEV_MACOS_DIR;
    #[cfg(target_os = "linux")]
    let runtime_subdir = HEV_LINUX_DIR;
    #[cfg(not(any(windows, target_os = "macos", target_os = "linux")))]
    let runtime_subdir = "";

    let mut candidates: Vec<PathBuf> = Vec::new();
    if let Ok(exe) = std::env::current_exe() {
        if let Some(dir) = exe.parent() {
            candidates.push(dir.join(bin));
            candidates.push(dir.join("runtime").join(runtime_subdir).join(bin));
        }
    }
    let manifest = PathBuf::from(env!("CARGO_MANIFEST_DIR"));
    candidates.push(manifest.join("runtime").join(runtime_subdir).join(bin));
    if let Ok(cwd) = std::env::current_dir() {
        candidates.push(cwd.join("runtime").join(runtime_subdir).join(bin));
        candidates.push(cwd.join("desktop").join("runtime").join(runtime_subdir).join(bin));
    }
    candidates.into_iter().find(|path| path.is_file())
}

/// Writes generated tunnel files while tolerating stale root-owned copies
/// left by older elevated macOS launches. Unlinking needs write access to the
/// user-owned data directory, whereas opening a root-owned 0644 file for
/// truncation as the regular user fails with EACCES.
fn write_replacing_file(path: &Path, contents: impl AsRef<[u8]>) -> std::io::Result<()> {
    let _ = fs::remove_file(path);
    fs::write(path, contents)
}

fn write_hev_config(
    data_dir: &Path,
    port: u16,
    mtu: u16,
    post_up_script: Option<&Path>,
) -> Result<PathBuf, String> {
    fs::create_dir_all(data_dir)
        .map_err(|e| format!("не удалось создать каталог {}: {e}", data_dir.display()))?;
    let path = data_dir.join("hev-config.yaml");
    let mut cfg = String::new();
    cfg.push_str("tunnel:\n");
    #[cfg(windows)]
    {
        cfg.push_str("  name: ZapretDPI\n");
        cfg.push_str("  guid: 7a1d3f5e-2c4b-4a6d-9e8f-0b1c2d3e4f50\n");
    }
    #[cfg(target_os = "macos")]
    {
        cfg.push_str("  name: utun\n");
    }
    #[cfg(not(any(windows, target_os = "macos")))]
    {
        cfg.push_str("  name: tun0\n");
    }
    cfg.push_str(&format!("  mtu: {mtu}\n"));
    cfg.push_str("  ipv4: 198.18.0.1\n");
    if let Some(script) = post_up_script {
        let escaped = script.display().to_string().replace('\'', "''");
        cfg.push_str(&format!("  post-up-script: '{}'\n", escaped));
    }
    cfg.push_str("socks5:\n");
    cfg.push_str("  address: 127.0.0.1\n");
    cfg.push_str(&format!("  port: {port}\n"));
    cfg.push_str("  udp: udp\n");
    cfg.push_str("misc:\n");
    cfg.push_str("  task-stack-size: 81920\n");
    cfg.push_str("  connect-timeout: 8000\n");
    cfg.push_str("  tcp-read-write-timeout: 90000\n");
    cfg.push_str("  udp-read-write-timeout: 30000\n");
    cfg.push_str("  max-session-count: 4096\n");
    cfg.push_str("  wintun-ring-capacity: 524288\n");
    cfg.push_str("  log-file: hev.log\n");
    cfg.push_str("  log-level: info\n");
    write_replacing_file(&path, cfg)
        .map_err(|e| format!("не удалось записать {}: {e}", path.display()))?;
    Ok(path)
}

#[cfg(target_os = "macos")]
const MACOS_TUN_HELPER: &str = r#"#!/bin/sh
set -u
DATA_DIR="$1"
HEV="$2"
STATE="$3"
READY="$4"
STOP="$5"
PARENT="$6"
LOG="$7"
PHYS_IF="${8:-}"
PHYS_GW="${9:-}"
exec >>"$LOG" 2>&1
TUN_NAME=""
HEV_PID=""
PHYS_ROUTE_ADDED=0
cleanup() {
  if [ -n "$HEV_PID" ] && kill -0 "$HEV_PID" 2>/dev/null; then
    kill "$HEV_PID" 2>/dev/null || true
    wait "$HEV_PID" 2>/dev/null || true
  fi
  if [ -n "$TUN_NAME" ]; then
    /sbin/route -n delete -inet 0.0.0.0/1 -interface "$TUN_NAME" >/dev/null 2>&1 || true
    /sbin/route -n delete -inet 128.0.0.0/1 -interface "$TUN_NAME" >/dev/null 2>&1 || true
  fi
  if [ "$PHYS_ROUTE_ADDED" = "1" ] && [ -n "$PHYS_IF" ]; then
    /sbin/route -n delete -inet 0.0.0.0/0 -ifscope "$PHYS_IF" >/dev/null 2>&1 || true
  fi
  rm -f "$STATE" "$STOP" "$READY"
}
trap cleanup EXIT
trap 'exit 0' INT TERM HUP
cd "$DATA_DIR" || { echo "error: cd failed" > "$READY"; exit 1; }
rm -f "$STATE" "$READY"
"$HEV" hev-config.yaml &
HEV_PID=$!
i=0
while [ "$i" -lt 120 ]; do
  if ! kill -0 "$HEV_PID" 2>/dev/null; then
    echo "error: hev exited" > "$READY"
    exit 1
  fi
  if [ -s "$STATE" ]; then
    TUN_NAME=$(/usr/bin/awk 'NR==1 {print $1}' "$STATE")
    [ -n "$TUN_NAME" ] && break
  fi
  sleep 0.1
  i=$((i + 1))
done
if [ -z "$TUN_NAME" ]; then
  echo "error: TUN interface did not appear" > "$READY"
  exit 1
fi
if [ -z "$PHYS_IF" ]; then
  echo "error: physical interface unknown" > "$READY"
  exit 1
fi
existing_route=$(/sbin/route -n get -ifscope "$PHYS_IF" default 2>/dev/null || true)
case "$existing_route" in
  *IFSCOPE*)
    ;;
  *)
    if [ -n "$PHYS_GW" ] && [ "${PHYS_GW#link#}" = "$PHYS_GW" ]; then
      if ! /sbin/route -n add -inet 0.0.0.0/0 -ifscope "$PHYS_IF" "$PHYS_GW" >>"$LOG" 2>&1; then
        echo "error: scoped route via $PHYS_IF failed" > "$READY"
        exit 1
      fi
    else
      if ! /sbin/route -n add -inet 0.0.0.0/0 -ifscope "$PHYS_IF" -interface "$PHYS_IF" >>"$LOG" 2>&1; then
        echo "error: scoped route via $PHYS_IF failed" > "$READY"
        exit 1
      fi
    fi
    PHYS_ROUTE_ADDED=1
    ;;
esac
if ! /sbin/route -n add -inet 0.0.0.0/1 -interface "$TUN_NAME" >>"$LOG" 2>&1; then
  echo "error: route 0.0.0.0/1 failed" > "$READY"
  exit 1
fi
if ! /sbin/route -n add -inet 128.0.0.0/1 -interface "$TUN_NAME" >>"$LOG" 2>&1; then
  echo "error: route 128.0.0.0/1 failed" > "$READY"
  exit 1
fi
echo "ok $TUN_NAME" > "$READY"
while kill -0 "$HEV_PID" 2>/dev/null && [ ! -f "$STOP" ] && kill -0 "$PARENT" 2>/dev/null; do
  sleep 0.25
done
"#;

fn log_tail(data_dir: &Path) -> String {
    fs::read_to_string(data_dir.join("hev.log"))
        .ok()
        .map(|text| {
            let lines: Vec<&str> = text.lines().collect();
            lines[lines.len().saturating_sub(6)..].join(" | ")
        })
        .unwrap_or_default()
}

#[cfg(target_os = "macos")]
fn macos_scoped_default_exists(physical_if: &platform::DefaultInterface) -> bool {
    platform::command_output(
        "/sbin/route",
        &["-n", "get", "-ifscope", &physical_if.name, "default"],
    )
    .map(|out| out.contains("IFSCOPE"))
    .unwrap_or(false)
}

/// On macOS `IP_BOUND_IF` route lookup does not fall back to the unscoped
/// default route when a more specific `/1` route points at utun. Add a default
/// route scoped to the physical interface so engine sockets bound to it keep
/// using the physical path while ordinary sockets use the tunnel.
#[cfg(target_os = "macos")]
fn macos_add_scoped_physical_route(
    physical_if: &platform::DefaultInterface,
) -> Result<bool, String> {
    if macos_scoped_default_exists(physical_if) {
        return Ok(false);
    }
    let gateway = physical_if.gateway.trim();
    let mut args = vec![
        "-n",
        "add",
        "-inet",
        "0.0.0.0/0",
        "-ifscope",
        physical_if.name.as_str(),
    ];
    if gateway.is_empty() || gateway.starts_with("link#") {
        args.push("-interface");
        args.push(physical_if.name.as_str());
    } else {
        args.push(gateway);
    }
    platform::command_output("/sbin/route", &args).map(|_| true)
}

pub fn start_tun(
    data_dir: &Path,
    port: u16,
    mtu: u16,
    physical_if: Option<&platform::DefaultInterface>,
) -> Result<TunnelHandle, String> {
    #[cfg(not(windows))]
    let _ = physical_if;
    #[cfg(windows)]
    {
        if !platform::is_elevated() {
            return Err(
                "Для VPN-режима (TUN) на Windows запустите приложение от имени администратора. \
                 Без прав администратора доступен режим «Только SOCKS5-прокси»."
                    .to_string(),
            );
        }
        let hev = find_hev().ok_or_else(|| {
            "Не найден hev-socks5-tunnel.exe. Запустите desktop/scripts/fetch-runtime.ps1 \
             или положите hev-socks5-tunnel.exe и wintun.dll рядом с приложением."
                .to_string()
        })?;
        let runtime_dir = hev
            .parent()
            .ok_or_else(|| "Некорректный путь к hev-socks5-tunnel.exe".to_string())?
            .to_path_buf();
        if !runtime_dir.join("wintun.dll").is_file() {
            return Err(format!(
                "Рядом с hev-socks5-tunnel.exe нет wintun.dll ({})",
                runtime_dir.display()
            ));
        }
        let _ = fs::remove_file(data_dir.join("hev.log"));
        write_hev_config(data_dir, port, mtu, None)?;
        let child = platform::hidden_command(hev.to_string_lossy().as_ref())
            .arg("hev-config.yaml")
            .current_dir(data_dir)
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
            .map_err(|e| format!("не удалось запустить hev-socks5-tunnel: {e}"))?;
        cleanup_stale_bypass_routes(data_dir);
        let mut handle = TunnelHandle {
            child,
            data_dir: data_dir.to_path_buf(),
            note: None,
            tun_if_index: None,
            bypass_ips: Vec::new(),
            bypass_specs: Vec::new(),
            tun_name: "ZapretDPI".to_string(),
        };
        // Wait for the Wintun adapter inside one PowerShell process; spawning
        // PowerShell on every poll made VPN startup take many seconds.
        let script = r#"
$ErrorActionPreference = 'SilentlyContinue'
$deadline = (Get-Date).AddSeconds(12)
while ((Get-Date) -lt $deadline) {
  $n = Get-NetAdapter | Where-Object { $_.Name -eq 'ZapretDPI' -or $_.InterfaceDescription -eq 'Socks5' } | Select-Object -First 1
  if ($n) {
    $ip = Get-NetIPAddress -InterfaceIndex $n.ifIndex -AddressFamily IPv4 -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($ip) { Write-Output $n.ifIndex; exit 0 }
  }
  Start-Sleep -Milliseconds 150
}
"#;
        let if_index = platform::run_powershell(script)
            .ok()
            .and_then(|out| out.lines().find_map(|line| line.trim().parse::<u32>().ok()));
        let Some(if_index) = if_index else {
            if !handle.is_alive() {
                return Err(format!(
                    "hev-socks5-tunnel завершился при запуске: {}",
                    log_tail(data_dir)
                ));
            }
            handle.stop();
            return Err("TUN-адаптер ZapretDPI не появился за 12 секунд".to_string());
        };
        handle.tun_if_index = Some(if_index);
        // Keep already-established TCP connections (for example a long-lived
        // AI/API stream or a download) on the physical interface: switching
        // their route into TUN mid-stream would break them because hev opens
        // a brand-new TCP connection and the server sees a different source
        // port. New connections still go through TUN as usual.
        let physical = physical_if;
        let bypass_ips = if let Some(phys) = physical {
            snapshot_established_remote_ips()
                .into_iter()
                .filter(|ip| {
                    let ip: std::net::Ipv4Addr = ip.parse().unwrap_or(std::net::Ipv4Addr::UNSPECIFIED);
                    !ip.is_unspecified()
                        && !ip.is_loopback()
                        && !ip.is_private()
                        && !ip.is_link_local()
                        && !ip.is_broadcast()
                        && !ip.is_multicast()
                        && !ip.is_documentation()
                })
                .collect::<Vec<_>>()
                .into_iter()
                .map(|ip| (ip, phys))
                .collect::<Vec<_>>()
        } else {
            Vec::new()
        };
        let mut bypass_strings = Vec::new();
        let mut bypass_specs = Vec::new();
        for (ip, phys) in &bypass_ips {
            let gateway = if phys.gateway.trim().is_empty() {
                "0.0.0.0"
            } else {
                phys.gateway.trim()
            };
            let iface = phys.if_index.to_string();
            let output = platform::hidden_command("route.exe")
                .args([
                    "ADD",
                    ip,
                    "MASK",
                    "255.255.255.255",
                    gateway,
                    "METRIC",
                    "1",
                    "IF",
                    &iface,
                ])
                .output();
            if output.is_ok_and(|out| out.status.success()) {
                bypass_specs.push(format!("{ip} {gateway} {iface}"));
                bypass_strings.push(ip.clone());
            }
        }
        handle.bypass_ips = bypass_strings;
        handle.bypass_specs = bypass_specs;
        if !handle.bypass_specs.is_empty() {
            let _ = fs::write(
                data_dir.join(BYPASS_STATE_FILE),
                handle.bypass_specs.join("\n") + "\n",
            );
        }
        let script = format!(
            r#"
$ErrorActionPreference = 'Stop'
Set-NetIPInterface -InterfaceIndex {if_index} -InterfaceMetric 1 -AddressFamily IPv4 -ErrorAction SilentlyContinue | Out-Null
New-NetRoute -DestinationPrefix '0.0.0.0/1' -InterfaceIndex {if_index} -NextHop '0.0.0.0' -RouteMetric 1 -PolicyStore ActiveStore -ErrorAction Stop | Out-Null
New-NetRoute -DestinationPrefix '128.0.0.0/1' -InterfaceIndex {if_index} -NextHop '0.0.0.0' -RouteMetric 1 -PolicyStore ActiveStore -ErrorAction Stop | Out-Null
# Send DNS through the tunnel to the engine's internal resolver (Yandex/Quad9).
Set-DnsClientServerAddress -InterfaceIndex {if_index} -ServerAddresses ('10.10.10.1') -ErrorAction SilentlyContinue | Out-Null
Clear-DnsClientCache -ErrorAction SilentlyContinue
"#
        );
        if let Err(e) = platform::run_powershell(&script) {
            handle.stop();
            return Err(format!("не удалось настроить маршрут TUN: {e}"));
        }
        return Ok(handle);
    }
    #[cfg(target_os = "macos")]
    {
        let elevated = platform::is_elevated();
        let hev = find_hev().ok_or_else(|| {
            "Не найден hev-socks5-tunnel. Запустите desktop/scripts/fetch-runtime.sh \
             или положите hev-socks5-tunnel рядом с приложением."
                .to_string()
        })?;
        let data_dir = data_dir.to_path_buf();
        let phys = physical_if.ok_or_else(|| {
            "Не удалось определить физический интерфейс для TUN".to_string()
        })?;
        fs::create_dir_all(&data_dir)
            .map_err(|e| format!("не удалось создать каталог {}: {e}", data_dir.display()))?;
        let _ = fs::remove_file(data_dir.join("hev.log"));
        let state_file = data_dir.join("hev-tun.state");
        let _ = fs::remove_file(&state_file);
        let script_path = data_dir.join("hev-post-up.sh");
        let state_quoted = sh_quote(&state_file.to_string_lossy());
        let script = format!(
            "#!/bin/sh\nprintf '%s %s\\n' \"$1\" \"$2\" > {state_quoted}\n"
        );
        write_replacing_file(&script_path, script)
            .map_err(|e| format!("не удалось записать post-up script: {e}"))?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(&script_path, fs::Permissions::from_mode(0o755));
            let _ = fs::set_permissions(&hev, fs::Permissions::from_mode(0o755));
        }
        let _ = write_hev_config(&data_dir, port, mtu, Some(&script_path))?;

        if elevated {
            let child = Command::new(&hev)
                .arg("hev-config.yaml")
                .current_dir(&data_dir)
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .spawn()
                .map_err(|e| format!("не удалось запустить hev-socks5-tunnel: {e}"))?;
            let mut handle = TunnelHandle {
                child,
                note: None,
                tun_name: String::new(),
                state_file: state_file.clone(),
                routes_changed: false,
                stop_file: PathBuf::new(),
                helper_mode: false,
                phys_route_if: None,
            };
            let deadline = Instant::now() + Duration::from_secs(12);
            let mut tun_name = None;
            while Instant::now() < deadline {
                if !handle.is_alive() {
                    return Err(format!(
                        "hev-socks5-tunnel завершился при запуске: {}",
                        log_tail(&data_dir)
                    ));
                }
                if let Ok(text) = fs::read_to_string(&state_file) {
                    if let Some(first) = text.split_whitespace().next() {
                        tun_name = Some(first.to_string());
                        break;
                    }
                }
                std::thread::sleep(Duration::from_millis(200));
            }
            let Some(tun_name) = tun_name else {
                handle.stop();
                return Err("TUN-интерфейс utun не появился за 12 секунд".to_string());
            };
            handle.tun_name = tun_name.clone();
            match macos_add_scoped_physical_route(phys) {
                Ok(added) => {
                    if added {
                        handle.phys_route_if = Some(phys.name.clone());
                    }
                }
                Err(e) => {
                    handle.stop();
                    return Err(format!(
                        "не удалось добавить маршрут физического интерфейса {}: {e}",
                        phys.name
                    ));
                }
            }
            // Два маршрута /1 перекрывают default для обычных сокетов.
            // На macOS IP_BOUND_IF не использует обычный default, если есть
            // более специфичный /1 через utun: нужен default, привязанный к
            // физическому интерфейсу через -ifscope (добавлен выше).
            if let Err(e) = platform::command_output(
                "/sbin/route",
                &["-n", "add", "-inet", "0.0.0.0/1", "-interface", &tun_name],
            ) {
                handle.stop();
                return Err(format!(
                    "не удалось добавить маршрут 0.0.0.0/1 через {tun_name}: {e}"
                ));
            }
            handle.routes_changed = true;
            if let Err(e) = platform::command_output(
                "/sbin/route",
                &["-n", "add", "-inet", "128.0.0.0/1", "-interface", &tun_name],
            ) {
                handle.stop();
                return Err(format!(
                    "не удалось добавить маршрут 128.0.0.0/1 через {tun_name}: {e}"
                ));
            }
            // DNS не меняем: на desktop Supercell-подмена не используется,
            // системный DNS продолжает работать через физический интерфейс/туннель.
            return Ok(handle);
        }

        // Обычный запуск GUI от пользователя: TUN/Hев запускается небольшим
        // root-helper'ом через системный диалог пароля macOS (osascript),
        // без перезапуска GUI от root и без Terminal.
        let helper_script = data_dir.join("hev-helper.sh");
        let ready_file = data_dir.join("hev-tun.ready");
        let stop_file = data_dir.join("hev-tun.stop");
        let helper_log = data_dir.join("hev-helper.log");
        let osascript_log = data_dir.join("hev-osascript.log");
        for path in [
            &state_file,
            &ready_file,
            &stop_file,
            &helper_log,
            &osascript_log,
        ] {
            let _ = fs::remove_file(path);
        }
        write_replacing_file(&helper_script, MACOS_TUN_HELPER)
            .map_err(|e| format!("не удалось записать helper TUN: {e}"))?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(
                &helper_script,
                fs::Permissions::from_mode(0o755),
            );
        }
        let helper_cmd = format!(
            "/bin/sh {} {} {} {} {} {} {} {} {} {}",
            sh_quote(&helper_script.to_string_lossy()),
            sh_quote(&data_dir.to_string_lossy()),
            sh_quote(&hev.to_string_lossy()),
            sh_quote(&state_file.to_string_lossy()),
            sh_quote(&ready_file.to_string_lossy()),
            sh_quote(&stop_file.to_string_lossy()),
            std::process::id(),
            sh_quote(&helper_log.to_string_lossy()),
            sh_quote(&phys.name),
            sh_quote(&phys.gateway),
        );
        let escaped = helper_cmd.replace('\\', "\\\\").replace('"', "\\\"");
        let applescript = format!(
            "do shell script \"{}\" with administrator privileges",
            escaped
        );
        let osa_err = fs::File::create(&osascript_log)
            .map_err(|e| format!("не удалось создать лог osascript: {e}"))?;
        let mut child = Command::new("/usr/bin/osascript")
            .arg("-e")
            .arg(&applescript)
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::from(osa_err))
            .spawn()
            .map_err(|e| format!("не удалось вызвать osascript: {e}"))?;

        let deadline = Instant::now() + Duration::from_secs(90);
        let tun_name = loop {
            if let Ok(text) = fs::read_to_string(&ready_file) {
                let text = text.trim();
                if let Some(name) = text.strip_prefix("ok ") {
                    if !name.trim().is_empty() {
                        break name.trim().to_string();
                    }
                }
                if !text.is_empty() {
                    let _ = fs::write(&stop_file, b"stop\n");
                    let wait_until = Instant::now() + Duration::from_secs(2);
                    while Instant::now() < wait_until {
                        if matches!(child.try_wait(), Ok(Some(_))) {
                            break;
                        }
                        std::thread::sleep(Duration::from_millis(50));
                    }
                    let _ = child.kill();
                    let _ = child.wait();
                    let log = fs::read_to_string(&helper_log).unwrap_or_default();
                    let tail = log
                        .lines()
                        .rev()
                        .take(5)
                        .collect::<Vec<_>>()
                        .into_iter()
                        .rev()
                        .collect::<Vec<_>>()
                        .join(" | ");
                    return Err(if tail.is_empty() {
                        format!("Не удалось запустить TUN: {text}")
                    } else {
                        format!("Не удалось запустить TUN: {text} ({tail})")
                    });
                }
            }
            match child.try_wait() {
                Ok(Some(status)) => {
                    let helper_log_text =
                        fs::read_to_string(&helper_log).unwrap_or_default();
                    let osa_text = fs::read_to_string(&osascript_log).unwrap_or_default();
                    let detail = [helper_log_text.trim(), osa_text.trim()]
                        .into_iter()
                        .filter(|s| !s.is_empty())
                        .collect::<Vec<_>>()
                        .join(" | ");
                    let lower = detail.to_lowercase();
                    let _ = fs::remove_file(&ready_file);
                    let _ = fs::remove_file(&stop_file);
                    if lower.contains("-128")
                        || lower.contains("cancel")
                        || lower.contains("отмен")
                    {
                        return Err(
                            "Не удалось получить права администратора: ввод пароля отменён"
                                .to_string(),
                        );
                    }
                    return Err(if detail.is_empty() {
                        format!(
                            "Не удалось получить права администратора (osascript завершился с кодом {:?})",
                            status.code()
                        )
                    } else {
                        format!("Не удалось запустить TUN: {detail}")
                    });
                }
                Ok(None) => {}
                Err(e) => {
                    let _ = child.kill();
                    return Err(format!("ошибка osascript: {e}"));
                }
            }
            if Instant::now() >= deadline {
                let _ = fs::write(&stop_file, b"stop\n");
                let _ = child.kill();
                let _ = child.wait();
                return Err(
                    "Истекло время ожидания ввода пароля администратора / запуска TUN"
                        .to_string(),
                );
            }
            std::thread::sleep(Duration::from_millis(100));
        };
        return Ok(TunnelHandle {
            child,
            note: None,
            tun_name,
            state_file,
            routes_changed: false,
            stop_file,
            helper_mode: true,
            phys_route_if: None,
        });
    }
    #[cfg(target_os = "linux")]
    {
        if !platform::is_elevated() {
            return Err(
                "Для VPN-режима (TUN) на Linux запустите приложение через sudo."
                    .to_string(),
            );
        }
        let hev = find_hev().ok_or_else(|| {
            "Не найден hev-socks5-tunnel. Запустите desktop/scripts/fetch-runtime.sh \
             linux-x86_64 или положите hev-socks5-tunnel рядом с приложением."
                .to_string()
        })?;
        let data_dir = data_dir.to_path_buf();
        fs::create_dir_all(&data_dir)
            .map_err(|e| format!("не удалось создать каталог {}: {e}", data_dir.display()))?;
        let _ = fs::remove_file(data_dir.join("hev.log"));
        let state_file = data_dir.join("hev-tun.state");
        let _ = fs::remove_file(&state_file);
        let script_path = data_dir.join("hev-post-up.sh");
        let state_quoted = sh_quote(&state_file.to_string_lossy());
        let script = format!(
            "#!/bin/sh\nprintf '%s %s\\n' \"$1\" \"$2\" > {state_quoted}\n"
        );
        write_replacing_file(&script_path, script)
            .map_err(|e| format!("не удалось записать post-up script: {e}"))?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(&script_path, fs::Permissions::from_mode(0o755));
            let _ = fs::set_permissions(&hev, fs::Permissions::from_mode(0o755));
        }
        let _ = write_hev_config(&data_dir, port, mtu, Some(&script_path))?;
        let child = Command::new(&hev)
            .arg("hev-config.yaml")
            .current_dir(&data_dir)
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
            .map_err(|e| format!("не удалось запустить hev-socks5-tunnel: {e}"))?;
        let mut handle = TunnelHandle {
            child,
            note: None,
            tun_name: String::new(),
            state_file: state_file.clone(),
            routes_changed: false,
        };
        let deadline = Instant::now() + Duration::from_secs(12);
        let mut tun_name = None;
        while Instant::now() < deadline {
            if !handle.is_alive() {
                return Err(format!(
                    "hev-socks5-tunnel завершился при запуске: {}",
                    log_tail(&data_dir)
                ));
            }
            if let Ok(text) = fs::read_to_string(&state_file) {
                if let Some(first) = text.split_whitespace().next() {
                    tun_name = Some(first.to_string());
                    break;
                }
            }
            std::thread::sleep(Duration::from_millis(200));
        }
        let Some(tun_name) = tun_name else {
            handle.stop();
            return Err("TUN-интерфейс не появился за 12 секунд".to_string());
        };
        handle.tun_name = tun_name.clone();
        if let Err(e) = run_ip(&["route", "add", "0.0.0.0/1", "dev", &tun_name]) {
            handle.stop();
            return Err(format!("не удалось добавить маршрут 0.0.0.0/1 через {tun_name}: {e}"));
        }
        handle.routes_changed = true;
        if let Err(e) = run_ip(&["route", "add", "128.0.0.0/1", "dev", &tun_name]) {
            handle.stop();
            return Err(format!("не удалось добавить маршрут 128.0.0.0/1 через {tun_name}: {e}"));
        }
        Ok(handle)
    }
    #[cfg(not(any(windows, target_os = "macos", target_os = "linux")))]
    {
        let _ = (data_dir, port, mtu);
        Err("VPN-режим поддерживается только на Windows, macOS и Linux".to_string())
    }
}

#[cfg(any(target_os = "macos", target_os = "linux"))]
fn sh_quote(value: &str) -> String {
    format!("'{}'", value.replace('\'', "'\\''"))
}

#[cfg(target_os = "linux")]
fn run_ip(args: &[&str]) -> Result<String, String> {
    platform::command_output("ip", args)
        .or_else(|_| platform::command_output("/sbin/ip", args))
        .or_else(|_| platform::command_output("/usr/sbin/ip", args))
}
