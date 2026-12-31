use std::io::{Read, Write};
use std::net::{SocketAddr, TcpStream, ToSocketAddrs};
use std::sync::mpsc::{self, Receiver};
use std::thread;
use std::time::{Duration, Instant};

#[derive(Clone, Debug, Default)]
pub struct NetSummary {
    pub online: bool,
    pub dns_ok: bool,
}

fn resolve_first(host: &str, port: u16) -> Option<SocketAddr> {
    (host, port).to_socket_addrs().ok()?.next()
}

pub fn check_net() -> NetSummary {
    let online = ["1.1.1.1:53", "8.8.8.8:53"].iter().any(|addr| {
        addr.parse::<SocketAddr>()
            .ok()
            .and_then(|sa| TcpStream::connect_timeout(&sa, Duration::from_millis(900)).ok())
            .is_some()
    });
    let dns_ok = resolve_first("www.youtube.com", 443).is_some();
    NetSummary { online, dns_ok }
}

pub fn spawn_net_monitor() -> Receiver<NetSummary> {
    let (tx, rx) = mpsc::channel();
    thread::spawn(move || loop {
        let _ = tx.send(check_net());
        thread::sleep(Duration::from_secs(4));
    });
    rx
}

const TEST_HOSTS: &[&str] = &[
    "www.youtube.com",
    "discord.com",
    "x.com",
    "www.instagram.com",
    "www.facebook.com",
];

pub fn run_strategy_check(port: u16, preset: &str, engine: &str) -> String {
    let started = Instant::now();
    let mut lines = Vec::new();
    let mut ok_count = 0usize;
    for host in TEST_HOSTS {
        let row_start = Instant::now();
        match probe_http(port, host) {
            Ok(code) => {
                ok_count += 1;
                lines.push(crate::trf!("• {host} — OK (HTTP {code}, {} мс)", "• {host} — OK (HTTP {code}, {} ms)", "• {host} — 正常（HTTP {code}，{} 毫秒）",
                    row_start.elapsed().as_millis()
                ));
            }
            Err(err) => {
                lines.push(crate::trf!("• {host} — ошибка: {err} ({} мс)", "• {host} — error: {err} ({} ms)", "• {host} — 错误：{err}（{} 毫秒）",
                    row_start.elapsed().as_millis()
                ));
            }
        }
    }
    let total = started.elapsed().as_millis();
    crate::trf!("Пресет: {preset} · движок: {engine}\nУспешно: {ok_count} из {} · время: {total} мс\n\n{}", "Preset: {preset} · engine: {engine}\nPassed: {ok_count} of {} · time: {total} ms\n\n{}", "预设：{preset} · 引擎：{engine}\n成功：{ok_count} / {} · 耗时：{total} 毫秒\n\n{}",
        TEST_HOSTS.len(),
        lines.join("\n")
    )
}

fn probe_http(port: u16, host: &str) -> Result<u16, String> {
    let proxy = SocketAddr::from(([127, 0, 0, 1], port));
    let mut stream = TcpStream::connect_timeout(&proxy, Duration::from_millis(1800))
        .map_err(|e| crate::trf!("SOCKS недоступен: {e}", "SOCKS unavailable: {e}", "SOCKS 不可用：{e}"))?;
    let _ = stream.set_read_timeout(Some(Duration::from_millis(3500)));
    let _ = stream.set_write_timeout(Some(Duration::from_millis(2500)));

    stream
        .write_all(&[0x05, 0x01, 0x00])
        .map_err(|e| crate::trf!("SOCKS запись: {e}", "SOCKS write: {e}", "SOCKS 写入：{e}"))?;
    let mut greeting = [0u8; 2];
    stream
        .read_exact(&mut greeting)
        .map_err(|e| crate::trf!("SOCKS нет приветствия: {e}", "SOCKS no greeting: {e}", "SOCKS 无握手响应：{e}"))?;
    if greeting[0] != 5 || greeting[1] != 0 {
        return Err(crate::i18n::t("SOCKS метод не поддерживается").to_string());
    }

    let host_bytes = host.as_bytes();
    if host_bytes.is_empty() || host_bytes.len() > 255 {
        return Err(crate::i18n::t("некорректный хост").to_string());
    }
    let mut req = Vec::with_capacity(7 + host_bytes.len());
    req.extend_from_slice(&[0x05, 0x01, 0x00, 0x03, host_bytes.len() as u8]);
    req.extend_from_slice(host_bytes);
    req.extend_from_slice(&80u16.to_be_bytes());
    stream
        .write_all(&req)
        .map_err(|e| crate::trf!("SOCKS запрос: {e}", "SOCKS request: {e}", "SOCKS 请求：{e}"))?;
    let mut head = [0u8; 4];
    stream
        .read_exact(&mut head)
        .map_err(|_| crate::i18n::t("SOCKS: нет ответа CONNECT").to_string())?;
    if head[1] != 0 {
        return Err(crate::trf!("SOCKS: CONNECT код {}", "SOCKS: CONNECT code {}", "SOCKS：CONNECT 代码 {}", head[1]));
    }
    let addr_len = match head[3] {
        1 => 4usize,
        4 => 16usize,
        3 => {
            let mut len = [0u8; 1];
            stream
                .read_exact(&mut len)
                .map_err(|_| crate::i18n::t("SOCKS: нет длины адреса").to_string())?;
            len[0] as usize
        }
        _ => return Err(crate::i18n::t("SOCKS: неизвестный тип адреса").to_string()),
    };
    if addr_len > 0 {
        let mut skip = vec![0u8; addr_len];
        stream
            .read_exact(&mut skip)
            .map_err(|_| crate::i18n::t("SOCKS: нет адреса").to_string())?;
    }
    let mut port_buf = [0u8; 2];
    stream
        .read_exact(&mut port_buf)
        .map_err(|_| crate::i18n::t("SOCKS: нет порта").to_string())?;

    let request = format!(
        "GET / HTTP/1.1\r\nHost: {host}\r\nUser-Agent: ZapretDesyncDPI-probe\r\nAccept: */*\r\nConnection: close\r\n\r\n"
    );
    stream
        .write_all(request.as_bytes())
        .map_err(|e| crate::trf!("HTTP запись: {e}", "HTTP write: {e}", "HTTP 写入：{e}"))?;
    let mut buf = [0u8; 160];
    let n = stream
        .read(&mut buf)
        .map_err(|_| crate::i18n::t("TLS/HTTP: пустой ответ").to_string())?;
    if n == 0 {
        return Err(crate::i18n::t("TLS/HTTP: пустой ответ").to_string());
    }
    let text = String::from_utf8_lossy(&buf[..n]);
    let first = text.lines().next().unwrap_or("");
    let code = first
        .split_whitespace()
        .nth(1)
        .and_then(|s| s.parse::<u16>().ok())
        .ok_or_else(|| crate::i18n::t("HTTP: не удалось разобрать ответ").to_string())?;
    Ok(code)
}
