//! Minimal Tokio SOCKS5 server: handshake, target connect, reply, relay.
//!
//! Strategy primitives are exposed by `primitives::plan`; wiring them into the
//! first client flight is Stage 2 work because it needs the Android protect()
//! path and the real write backend.

use crate::hotswap::HotSwapRouter;
use crate::pipeline::plan_first_flight;
use crate::relay;
use crate::socks5::{accept_handshake, send_reply, Target};
use crate::strategy::Strategy;
use crate::writer::{write_raw_segments, RawTransport};
use std::io;
use std::sync::atomic::{AtomicU16, AtomicUsize, Ordering};
use std::sync::Arc;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};

static LAST_FIRST_FLIGHT_SEGMENTS: AtomicUsize = AtomicUsize::new(usize::MAX);
static SEND_TRACE: std::sync::Mutex<Vec<String>> = std::sync::Mutex::new(Vec::new());
static RULE_TRACE: std::sync::Mutex<Vec<String>> = std::sync::Mutex::new(Vec::new());
static CONNECTION_TRACE: std::sync::Mutex<String> = std::sync::Mutex::new(String::new());
static HEDGE_STATS: std::sync::Mutex<String> = std::sync::Mutex::new(String::new());
static UDP_ASSOCIATIONS: AtomicUsize = AtomicUsize::new(0);
const MAX_UDP_ASSOCIATIONS: usize = 64;
const UDP_IDLE_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(60);
const QUIC_FAKE_COUNT: usize = 11;
static UDP_PROTECT_TRACE: std::sync::Mutex<String> = std::sync::Mutex::new(String::new());
static MSS_CLAMP: AtomicU16 = AtomicU16::new(0);

pub fn set_mss_clamp(mss: u16) {
    MSS_CLAMP.store(mss, Ordering::Release);
}

pub fn mss_clamp() -> u16 {
    MSS_CLAMP.load(Ordering::Acquire)
}

pub fn protect_raw_fd(fd: i32) -> bool {
    #[cfg(unix)]
    {
        protect_fd(fd)
    }
    #[cfg(not(unix))]
    {
        let _ = fd;
        false
    }
}

/// Minimal protected UDP probe outside the relay: bind, protect, DNS query.
#[cfg(unix)]
pub fn protected_udp_probe() -> String {
    use std::net::UdpSocket;
    let socket = match UdpSocket::bind(("0.0.0.0", 0)) {
        Ok(s) => s,
        Err(e) => return format!("bind_failed={e}"),
    };
    let fd = {
        use std::os::fd::AsRawFd;
        socket.as_raw_fd()
    };
    let protected = protect_raw_fd(fd);
    let query: [u8; 29] = [
        0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x07, b'e', b'x',
        b'a', b'm', b'p', b'l', b'e', 0x03, b'c', b'o', b'm', 0x00, 0x00, 0x01, 0x00, 0x01,
    ];
    if let Err(e) = socket.send_to(&query, ("8.8.8.8", 53)) {
        return format!("fd={fd} protected={protected} send_failed={e}");
    }
    let _ = socket.set_read_timeout(Some(std::time::Duration::from_secs(2)));
    let mut buf = [0u8; 512];
    match socket.recv_from(&mut buf) {
        Ok((n, src)) => format!("fd={fd} protected={protected} response={n} from={src}"),
        Err(e) => format!("fd={fd} protected={protected} recv_failed={e}"),
    }
}

#[cfg(not(unix))]
pub fn protected_udp_probe() -> String {
    "unsupported".into()
}

pub fn udp_protect_trace() -> String {
    UDP_PROTECT_TRACE
        .lock()
        .map(|s| s.clone())
        .unwrap_or_default()
}

pub fn hedge_stats() -> String {
    HEDGE_STATS.lock().map(|s| s.clone()).unwrap_or_default()
}

pub fn last_connection_trace() -> String {
    CONNECTION_TRACE
        .lock()
        .map(|s| s.clone())
        .unwrap_or_default()
}

pub fn last_rule() -> String {
    RULE_TRACE.lock().map(|v| v.join(" | ")).unwrap_or_default()
}

pub fn clear_send_trace() {
    if let Ok(mut t) = SEND_TRACE.lock() {
        t.clear();
    }
}

pub fn send_trace() -> Vec<String> {
    SEND_TRACE.lock().map(|t| t.clone()).unwrap_or_default()
}

fn trace_send(len: usize, oob: bool) {
    if let Ok(mut t) = SEND_TRACE.lock() {
        t.push(format!("send(len={len},oob={oob})"));
    }
}
static PROTECT_FD: AtomicUsize = AtomicUsize::new(0);

pub fn set_protect_fd_callback(callback: Option<extern "C" fn(i32) -> bool>) {
    PROTECT_FD.store(callback.map(|f| f as usize).unwrap_or(0), Ordering::Release);
}

#[cfg(unix)]
fn protect_fd(fd: i32) -> bool {
    let ptr = PROTECT_FD.load(Ordering::Acquire);
    if ptr == 0 {
        return false;
    }
    let cb: extern "C" fn(i32) -> bool = unsafe { std::mem::transmute(ptr) };
    cb(fd)
}

struct LiveTransport<'a> {
    stream: &'a mut TcpStream,
}

impl RawTransport for LiveTransport<'_> {
    fn send(&mut self, data: &[u8], oob: bool) -> io::Result<()> {
        trace_send(data.len(), oob);
        #[cfg(unix)]
        {
            use std::os::fd::AsRawFd;
            let fd = self.stream.as_raw_fd();
            if oob {
                let on: libc::c_int = 1;
                unsafe {
                    libc::setsockopt(
                        fd,
                        libc::SOL_SOCKET,
                        libc::SO_OOBINLINE,
                        &on as *const _ as *const libc::c_void,
                        std::mem::size_of_val(&on) as libc::socklen_t,
                    );
                }
            }
            // ciadpi -o P sends the byte at the split position as the TCP
            // urgent byte; the suffix remains normal stream data. Sending the
            // last byte of the whole suffix is a different primitive.
            let mut sent = 0usize;
            if oob && !data.is_empty() {
                // ciadpi send_oob() replaces the split byte with the OOB
                // character (default 'a') before sending it urgent.
                let urgent = [b'a'];
                let n = unsafe {
                    libc::send(fd, urgent.as_ptr() as *const libc::c_void, 1, libc::MSG_OOB)
                };
                if n < 0 {
                    return Err(io::Error::last_os_error());
                }
                sent = 1;
            }
            while sent < data.len() {
                let n = unsafe {
                    libc::send(
                        fd,
                        data[sent..].as_ptr() as *const libc::c_void,
                        data.len() - sent,
                        0,
                    )
                };
                if n < 0 {
                    return Err(io::Error::last_os_error());
                }
                sent += n as usize;
            }
            return Ok(());
        }
        #[cfg(not(unix))]
        {
            let _ = oob;
            let mut sent = 0usize;
            while sent < data.len() {
                match self.stream.try_write(&data[sent..]) {
                    Ok(0) => return Err(io::Error::new(io::ErrorKind::WriteZero, "write zero")),
                    Ok(n) => sent += n,
                    Err(e) if e.kind() == io::ErrorKind::WouldBlock => std::thread::yield_now(),
                    Err(e) => return Err(e),
                }
            }
            Ok(())
        }
    }

    fn send_oob(&mut self, prefix: &[u8], suffix: &[u8]) -> io::Result<()> {
        trace_send(prefix.len() + 1, true);
        trace_send(suffix.len(), false);
        #[cfg(unix)]
        {
            use std::os::fd::AsRawFd;
            let fd = self.stream.as_raw_fd();
            let on: libc::c_int = 1;
            unsafe {
                libc::setsockopt(
                    fd,
                    libc::SOL_SOCKET,
                    libc::SO_OOBINLINE,
                    &on as *const _ as *const libc::c_void,
                    std::mem::size_of_val(&on) as libc::socklen_t,
                );
            }
            // Exactly ciadpi send_oob(): prefix + 'a' in one MSG_OOB call.
            let mut combined = prefix.to_vec();
            combined.push(b'a');
            let n = unsafe {
                libc::send(
                    fd,
                    combined.as_ptr() as *const libc::c_void,
                    combined.len(),
                    libc::MSG_OOB,
                )
            };
            if n < 0 {
                return Err(io::Error::last_os_error());
            }
            let mut sent = 0usize;
            while sent < suffix.len() {
                let n = unsafe {
                    libc::send(
                        fd,
                        suffix[sent..].as_ptr() as *const libc::c_void,
                        suffix.len() - sent,
                        0,
                    )
                };
                if n < 0 {
                    return Err(io::Error::last_os_error());
                }
                sent += n as usize;
            }
            return Ok(());
        }
        #[cfg(not(unix))]
        {
            if !prefix.is_empty() {
                self.send(prefix, false)?;
            }
            self.send(b"a", true)?;
            if !suffix.is_empty() {
                self.send(suffix, false)?;
            }
            Ok(())
        }
    }

    fn set_ttl(&mut self, ttl: u8) -> io::Result<()> {
        #[cfg(not(unix))]
        {
            let _ = ttl;
        }
        #[cfg(unix)]
        {
            use std::os::fd::AsRawFd;
            let fd = self.stream.as_raw_fd();
            let value = ttl as libc::c_int;
            let rc = unsafe {
                libc::setsockopt(
                    fd,
                    libc::IPPROTO_IP,
                    libc::IP_TTL,
                    &value as *const _ as *const libc::c_void,
                    std::mem::size_of_val(&value) as libc::socklen_t,
                )
            };
            if rc != 0 {
                return Err(io::Error::last_os_error());
            }
        }
        Ok(())
    }

    fn delay(&mut self, millis: u64) {
        if millis > 0 {
            std::thread::sleep(std::time::Duration::from_millis(millis));
        }
    }
}

/// Runtime flag carried by the native config. Hedging is opt-in.
#[derive(Debug, Clone, Copy)]
pub struct HedgeSettings {
    pub enabled: bool,
    pub max_parallel: usize,
}

impl Default for HedgeSettings {
    fn default() -> Self {
        Self {
            enabled: false,
            max_parallel: 3,
        }
    }
}

fn alt_strategy() -> Strategy {
    Strategy {
        schema: 1,
        name: "hedge-split1".into(),
        default: vec![crate::strategy::Primitive::Split { pos: 1 }],
        position_policy: crate::strategy::PositionPolicy::Auto,
        hosts: Default::default(),
    }
}

#[derive(Default)]
struct HostGate {
    success: bool,
    last_failure_ms: Option<u64>,
    last_race_ms: Option<u64>,
}

static HEDGE_GATE: std::sync::Mutex<Option<std::collections::HashMap<String, HostGate>>> =
    std::sync::Mutex::new(None);

fn now_ms() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn should_hedge_host(host: &str) -> bool {
    let now = now_ms();
    let mut guard = HEDGE_GATE.lock().ok();
    let Some(map) = guard.as_mut() else {
        return false;
    };
    let map = map.get_or_insert_with(Default::default);
    let Some(g) = map.get(host) else {
        return false;
    };
    g.success
        && g.last_failure_ms
            .is_some_and(|t| now.saturating_sub(t) <= 60_000)
        && g.last_race_ms
            .is_none_or(|t| now.saturating_sub(t) >= 60_000)
}

fn mark_hedge_success(host: &str) {
    if let Ok(mut guard) = HEDGE_GATE.lock() {
        guard
            .get_or_insert_with(Default::default)
            .entry(host.to_string())
            .or_default()
            .success = true;
    }
}

fn mark_hedge_failure(host: &str) {
    if let Ok(mut guard) = HEDGE_GATE.lock() {
        let g = guard
            .get_or_insert_with(Default::default)
            .entry(host.to_string())
            .or_default();
        g.last_failure_ms = Some(now_ms());
    }
}

fn mark_hedge_race(host: &str) {
    if let Ok(mut guard) = HEDGE_GATE.lock() {
        guard
            .get_or_insert_with(Default::default)
            .entry(host.to_string())
            .or_default()
            .last_race_ms = Some(now_ms());
    }
}

/// Listener path with optional production hedging. When enabled, one client
/// connection races the active strategy against OOB3.
pub async fn serve_with_router_hedged(
    listener: TcpListener,
    router: Arc<HotSwapRouter>,
    settings: HedgeSettings,
) -> io::Result<()> {
    loop {
        let (client, _) = listener.accept().await?;
        let snap = router.snapshot_arc();
        if settings.enabled {
            let mut strategies = vec![(*snap.strategy).clone(), alt_strategy()];
            strategies.truncate(settings.max_parallel.clamp(2, 3));
            tokio::spawn(async move {
                if let Err(e) = serve_connection_hedged(client, strategies).await {
                    tracing::warn!(error = %e, "hedged SOCKS5 connection failed");
                }
            });
        } else {
            tokio::spawn(async move {
                if let Err(e) =
                    serve_connection_with_strategy(client, Some((*snap.strategy).clone())).await
                {
                    tracing::warn!(error = %e, "router SOCKS5 connection failed");
                }
            });
        }
    }
}

/// Hedged first-flight path: one incoming connection races 2..3 strategies.
/// The first target that acknowledges the first flight wins; the other target
/// futures are aborted immediately. This is the production-shape integration
/// point for `hedging::HedgingRouter`.
pub async fn serve_connection_hedged(
    client: TcpStream,
    strategies: Vec<Strategy>,
) -> io::Result<()> {
    if strategies.len() < 2 {
        return serve_connection_with_strategy_count(client, strategies.into_iter().next())
            .await
            .map(|_| ());
    }
    let (mut reader, mut writer) = client.into_split();
    let request = accept_handshake(&mut reader, &mut writer)
        .await
        .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?;
    let (host, port) = match &request.target {
        Target::Domain(host, port) => (host.clone(), *port),
        Target::Ipv4(ip, port) => (ip.to_string(), *port),
        Target::Ipv6(ip, port) => (ip.to_string(), *port),
    };
    send_reply(&mut writer, 0, None)
        .await
        .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?;
    let mut client = reader
        .reunite(writer)
        .map_err(|_| io::Error::other("reunite failed"))?;

    let mut first = Vec::with_capacity(8192);
    let mut buf = [0u8; 4096];
    loop {
        let n = tokio::time::timeout(std::time::Duration::from_secs(3), client.read(&mut buf))
            .await
            .map_err(|_| {
                io::Error::new(io::ErrorKind::TimedOut, "hedged first flight timeout")
            })??;
        if n == 0 {
            return Ok(());
        }
        first.extend_from_slice(&buf[..n]);
        let parsed = strategies
            .iter()
            .all(|s| plan_first_flight(&first, s, &host).is_ok());
        if parsed {
            break;
        }
        if first.len() > 16_384 {
            return Err(io::Error::new(
                io::ErrorKind::InvalidData,
                "first flight too large",
            ));
        }
    }

    let route_host = crate::tls::parse_client_hello(&first)
        .ok()
        .and_then(|h| h.sni)
        .unwrap_or_else(|| host.clone());
    let mut strategies = strategies;
    let gated = strategies.len() > 1 && should_hedge_host(&route_host);
    if gated {
        mark_hedge_race(&route_host);
    } else {
        strategies.truncate(1);
    }
    let sent_log = Arc::new(std::sync::Mutex::new(Vec::<(usize, usize)>::new()));
    let mut set = tokio::task::JoinSet::new();
    for (index, strategy) in strategies.into_iter().take(3).enumerate() {
        let first = first.clone();
        let host = host.clone();
        let route_host = route_host.clone();
        let sent_log = sent_log.clone();
        set.spawn(async move {
            let mut target = connect_protected(&host, port).await?;
            target.set_nodelay(true)?;
            let plan = plan_first_flight(&first, &strategy, &route_host)
                .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?;
            let sent = plan.iter().map(|s| s.data.len()).sum::<usize>();
            if let Ok(mut log) = sent_log.lock() {
                log.push((index, sent));
            }
            {
                let mut transport = LiveTransport {
                    stream: &mut target,
                };
                write_raw_segments(&mut transport, &plan)?;
            }
            target.flush().await?;
            let mut response = [0u8; 4096];
            let n = tokio::time::timeout(
                std::time::Duration::from_millis(2_000),
                target.read(&mut response),
            )
            .await
            .map_err(|_| io::Error::new(io::ErrorKind::TimedOut, "hedged target timeout"))??;
            if n == 0 {
                return Err(io::Error::new(
                    io::ErrorKind::UnexpectedEof,
                    "hedged target eof",
                ));
            }
            Ok::<_, io::Error>((target, response[..n].to_vec(), sent, index))
        });
    }
    while let Some(joined) = set.join_next().await {
        match joined {
            Ok(Ok((target, response, sent, winner))) => {
                set.abort_all();
                let entries = sent_log.lock().map(|v| v.clone()).unwrap_or_default();
                let losers: usize = entries
                    .iter()
                    .filter(|(i, _)| *i != winner)
                    .map(|(_, b)| *b)
                    .sum();
                if let Ok(mut slot) = HEDGE_STATS.lock() {
                    *slot = format!(
                        "winner={winner} sent_winner={sent} sent_loser_bytes={losers} attempts={} gated={gated}",
                        entries.len()
                    );
                }
                mark_hedge_success(&host);
                client.write_all(&response).await?;
                let stats = relay::relay(client, target).await?;
                tracing::debug!(?stats, sent, "hedged winner relay done");
                return Ok(());
            }
            _ => continue,
        }
    }
    if gated {
        mark_hedge_failure(&host);
    }
    Err(io::Error::new(
        io::ErrorKind::ConnectionAborted,
        "all hedge attempts failed",
    ))
}

fn parse_udp_datagram(packet: &[u8]) -> Option<(Target, Vec<u8>)> {
    if packet.len() < 4 || packet[0] != 0 || packet[1] != 0 || packet[2] != 0 {
        return None;
    }
    let atyp = packet[3];
    let (target, used) = match atyp {
        1 => {
            if packet.len() < 10 {
                return None;
            }
            let ip = std::net::Ipv4Addr::new(packet[4], packet[5], packet[6], packet[7]);
            (
                Target::Ipv4(ip, u16::from_be_bytes([packet[8], packet[9]])),
                10,
            )
        }
        3 => {
            let len = *packet.get(4)? as usize;
            if packet.len() < 5 + len + 2 {
                return None;
            }
            let host = String::from_utf8(packet[5..5 + len].to_vec()).ok()?;
            let port = u16::from_be_bytes([packet[5 + len], packet[6 + len]]);
            (Target::Domain(host, port), 7 + len)
        }
        4 => {
            if packet.len() < 22 {
                return None;
            }
            let mut octets = [0u8; 16];
            octets.copy_from_slice(&packet[4..20]);
            (
                Target::Ipv6(
                    std::net::Ipv6Addr::from(octets),
                    u16::from_be_bytes([packet[20], packet[21]]),
                ),
                22,
            )
        }
        _ => return None,
    };
    Some((target, packet[used..].to_vec()))
}

async fn serve_udp_associate(
    mut reader: tokio::net::tcp::OwnedReadHalf,
    mut writer: tokio::net::tcp::OwnedWriteHalf,
    _request: crate::socks5::Request,
) -> io::Result<()> {
    if UDP_ASSOCIATIONS.fetch_add(1, Ordering::AcqRel) >= MAX_UDP_ASSOCIATIONS {
        UDP_ASSOCIATIONS.fetch_sub(1, Ordering::AcqRel);
        let _ = send_reply(&mut writer, 5, None).await;
        return Err(io::Error::new(
            io::ErrorKind::WouldBlock,
            "too many UDP associations",
        ));
    }
    // Two sockets: client-facing relay (loopback) and target-facing egress
    // (wildcard). Both must be protected; the target-facing socket must not
    // be bound to 127.0.0.1 or external replies can never return.
    // Bind the client-facing relay on the wildcard as well: hev may send
    // its UDP association from the device address, not from loopback.
    let client_relay = tokio::net::UdpSocket::bind(("0.0.0.0", 0)).await?;
    let target_socket = tokio::net::UdpSocket::bind(("0.0.0.0", 0)).await?;
    #[cfg(unix)]
    {
        use std::os::fd::AsRawFd;
        let client_ok = protect_fd(client_relay.as_raw_fd());
        let target_ok = protect_fd(target_socket.as_raw_fd());
        if let Ok(mut slot) = UDP_PROTECT_TRACE.lock() {
            *slot = format!(
                "client_ok={client_ok} target_ok={target_ok} client_fd={} target_fd={}",
                client_relay.as_raw_fd(),
                target_socket.as_raw_fd()
            );
        }
    }
    let relay_port = client_relay.local_addr()?.port();
    let relay_addr: std::net::SocketAddr = (std::net::Ipv4Addr::LOCALHOST, relay_port).into();
    send_reply(&mut writer, 0, Some(relay_addr))
        .await
        .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?;
    let mut client_addr: Option<std::net::SocketAddr> = None;
    let mut client_buf = vec![0u8; 65535];
    let mut target_buf = vec![0u8; 65535];
    let mut control = [0u8; 1];
    let result = loop {
        tokio::select! {
            _ = tokio::time::sleep(UDP_IDLE_TIMEOUT) => break Ok(()),
            closed = reader.read(&mut control) => {
                if let Err(e) = closed { break Err(e); }
                break Ok(());
            }
            received = client_relay.recv_from(&mut client_buf) => {
                let (n, src) = match received { Ok(v) => v, Err(e) => break Err(e) };
                client_addr = Some(src);
                let Some((target, payload)) = parse_udp_datagram(&client_buf[..n]) else { continue; };
                let host = target.host();
                let port = target.port();
                let resolved = match tokio::net::lookup_host((host.as_str(), port)).await {
                    Ok(mut it) => it.find(|a| !a.is_ipv6()),
                    Err(_) => continue,
                };
                if let Some(addr) = resolved {
                    if port == 443 && payload.first().is_some_and(|b| b & 0xc0 == 0xc0) {
                        for _ in 0..QUIC_FAKE_COUNT {
                            let _ = target_socket
                                .send_to(include_bytes!("../assets/quic_initial.bin"), addr)
                                .await;
                        }
                    }
                    let _ = target_socket.send_to(&payload, addr).await;
                }
            }
            received = target_socket.recv_from(&mut target_buf) => {
                let (n, src) = match received { Ok(v) => v, Err(e) => break Err(e) };
                let Some(client) = client_addr else { continue; };
                let mut out = Vec::with_capacity(22 + n);
                out.extend_from_slice(&[0, 0, 0]);
                match src.ip() {
                    std::net::IpAddr::V4(ip) => { out.push(1); out.extend_from_slice(&ip.octets()); }
                    std::net::IpAddr::V6(ip) => { out.push(4); out.extend_from_slice(&ip.octets()); }
                }
                out.extend_from_slice(&src.port().to_be_bytes());
                out.extend_from_slice(&target_buf[..n]);
                let _ = client_relay.send_to(&out, client).await;
            }
        }
    };
    UDP_ASSOCIATIONS.fetch_sub(1, Ordering::AcqRel);
    result
}

async fn connect_protected(host: &str, port: u16) -> io::Result<TcpStream> {
    let mut last = None;
    for addr in tokio::net::lookup_host((host, port)).await? {
        // Android tunnel is IPv4-only; an IPv6 socket can connect but its
        // response path is not protected by the legacy VPN route.
        if addr.is_ipv6() {
            continue;
        }
        let socket = tokio::net::TcpSocket::new_v4()?;
        #[cfg(unix)]
        {
            use std::os::fd::AsRawFd;
            let _ = protect_fd(socket.as_raw_fd());
            let mss = MSS_CLAMP.load(Ordering::Acquire);
            if mss > 0 {
                let value: libc::c_int = mss as libc::c_int;
                unsafe {
                    let _ = libc::setsockopt(
                        socket.as_raw_fd(),
                        libc::IPPROTO_TCP,
                        libc::TCP_MAXSEG,
                        &value as *const _ as *const libc::c_void,
                        std::mem::size_of::<libc::c_int>() as libc::socklen_t,
                    );
                }
            }
        }
        match socket.connect(addr).await {
            Ok(stream) => return Ok(stream),
            Err(e) => last = Some(e),
        }
    }
    Err(last.unwrap_or_else(|| io::Error::new(io::ErrorKind::AddrNotAvailable, "no address")))
}

pub fn last_first_flight_segments() -> usize {
    LAST_FIRST_FLIGHT_SEGMENTS.load(Ordering::Acquire)
}

pub async fn serve(listener: TcpListener) -> io::Result<()> {
    loop {
        let (client, peer) = listener.accept().await?;
        tracing::debug!(?peer, "accepted SOCKS5 client");
        tokio::spawn(async move {
            if let Err(e) = serve_connection(client).await {
                tracing::warn!(error = %e, "SOCKS5 connection failed");
            }
        });
    }
}

pub async fn serve_with_router(
    listener: TcpListener,
    router: Arc<HotSwapRouter>,
) -> io::Result<()> {
    loop {
        let (client, _) = listener.accept().await?;
        let snap = router.snapshot_arc();
        tokio::spawn(async move {
            if let Err(e) =
                serve_connection_with_strategy(client, Some((*snap.strategy).clone())).await
            {
                tracing::warn!(error = %e, "router SOCKS5 connection failed");
            }
        });
    }
}

pub async fn serve_connection(client: TcpStream) -> io::Result<()> {
    serve_connection_with_strategy(client, None).await
}

/// Production/Tokio path with an optional strategy. The first client flight
/// is read, planned and written to the target before the normal relay starts.
pub async fn serve_connection_with_strategy(
    client: TcpStream,
    strategy: Option<Strategy>,
) -> io::Result<()> {
    serve_connection_with_strategy_count(client, strategy)
        .await
        .map(|_| ())
}

/// Same path, returning the number of first-flight segments actually written.
pub async fn serve_connection_with_strategy_count(
    client: TcpStream,
    strategy: Option<Strategy>,
) -> io::Result<usize> {
    let (mut reader, mut writer) = client.into_split();
    let request = accept_handshake(&mut reader, &mut writer)
        .await
        .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?;
    if request.command == 3 {
        return serve_udp_associate(reader, writer, request)
            .await
            .map(|_| 0);
    }
    let (host, port) = match &request.target {
        Target::Domain(host, port) => (host.clone(), *port),
        Target::Ipv4(ip, port) => (ip.to_string(), *port),
        Target::Ipv6(ip, port) => (ip.to_string(), *port),
    };
    if let Some(strategy) = &strategy {
        let pattern = strategy.matched_pattern(&host).unwrap_or("<default>");
        if pattern != "<default>" {
            let primitives = strategy
                .for_host(&host)
                .iter()
                .map(|p| p.label())
                .collect::<Vec<_>>()
                .join("+");
            if let Ok(mut trace) = RULE_TRACE.lock() {
                trace.push(format!("target {host} -> {pattern} [{primitives}]"));
                if trace.len() > 20 {
                    trace.remove(0);
                }
            }
        }
    }
    let mut target = match connect_protected(&host, port).await {
        Ok(stream) => stream,
        Err(e) => {
            if let Some(strategy) = &strategy {
                let rule = strategy.matched_pattern(&host).unwrap_or("<default>");
                let primitives = strategy
                    .for_host(&host)
                    .iter()
                    .map(|p| p.label())
                    .collect::<Vec<_>>()
                    .join("+");
                if let Ok(mut slot) = CONNECTION_TRACE.lock() {
                    *slot = format!(
                        "host={host} sni=? rule={rule} primitives=[{primitives}] sends=[] failure_phase=connect error={e}"
                    );
                }
            }
            let _ = send_reply(&mut writer, 5, None).await;
            return Err(e);
        }
    };
    send_reply(&mut writer, 0, target.peer_addr().ok())
        .await
        .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?;
    let mut client = reader
        .reunite(writer)
        .map_err(|_| io::Error::other("reunite failed"))?;

    let mut segments_written = 0usize;
    if let Some(strategy) = strategy {
        clear_send_trace();
        // A desync split must reach the target as separate TCP segments.
        // Without TCP_NODELAY the kernel can coalesce the two writes.
        target.set_nodelay(true)?;
        let mut first = Vec::with_capacity(8192);
        let mut buf = [0u8; 4096];
        loop {
            let n = tokio::time::timeout(std::time::Duration::from_secs(3), client.read(&mut buf))
                .await
                .map_err(|_| io::Error::new(io::ErrorKind::TimedOut, "first flight timeout"))??;
            if n == 0 {
                return Ok(0);
            }
            first.extend_from_slice(&buf[..n]);
            let route_host = crate::tls::parse_client_hello(&first)
                .ok()
                .and_then(|h| h.sni)
                .unwrap_or_else(|| host.clone());
            match plan_first_flight(&first, &strategy, &route_host) {
                Ok(plan) => {
                    if let Ok(h) = crate::tls::parse_client_hello(&first) {
                        if let Some(sni) = h.sni.as_deref() {
                            let pattern = strategy.matched_pattern(sni).unwrap_or("<default>");
                            if pattern != "<default>" {
                                if let Ok(mut trace) = RULE_TRACE.lock() {
                                    trace.push(format!("{sni} -> {pattern}"));
                                    if trace.len() > 20 {
                                        trace.remove(0);
                                    }
                                }
                            }
                        }
                    }
                    LAST_FIRST_FLIGHT_SEGMENTS.store(plan.len(), Ordering::Release);
                    {
                        let mut transport = LiveTransport {
                            stream: &mut target,
                        };
                        write_raw_segments(&mut transport, &plan)?;
                    }
                    target.flush().await?;
                    let rule = strategy.matched_pattern(&route_host).unwrap_or("<default>");
                    let primitives = strategy
                        .for_host(&host)
                        .iter()
                        .map(|p| p.label())
                        .collect::<Vec<_>>()
                        .join("+");
                    let sends = send_trace().join("|");
                    let sni = crate::tls::parse_client_hello(&first)
                        .ok()
                        .and_then(|h| h.sni)
                        .unwrap_or_else(|| "?".into());
                    let target_ip = target
                        .peer_addr()
                        .map(|a| a.ip().to_string())
                        .unwrap_or_else(|_| "?".into());
                    if let Ok(mut slot) = CONNECTION_TRACE.lock() {
                        *slot = format!(
                            "host={host} sni={sni} target_ip={target_ip} rule={rule} primitives=[{primitives}] sends=[{sends}] failure_phase=ok"
                        );
                    }
                    segments_written += plan.len();
                    tracing::debug!("first flight written through strategy");
                    break;
                }
                // Incomplete TLS: wait for the next TCP segment (not an error).
                Err(crate::pipeline::PipelineError::Tls(crate::tls::ParseError::Truncated {
                    ..
                })) => continue,
                Err(e) => {
                    let rule = strategy.matched_pattern(&route_host).unwrap_or("<default>");
                    let primitives = strategy
                        .for_host(&host)
                        .iter()
                        .map(|p| p.label())
                        .collect::<Vec<_>>()
                        .join("+");
                    let sni = crate::tls::parse_client_hello(&first)
                        .ok()
                        .and_then(|h| h.sni)
                        .unwrap_or_else(|| "?".into());
                    let target_ip = target
                        .peer_addr()
                        .map(|a| a.ip().to_string())
                        .unwrap_or_else(|_| "?".into());
                    if let Ok(mut slot) = CONNECTION_TRACE.lock() {
                        *slot = format!(
                            "host={host} sni={sni} target_ip={target_ip} rule={rule} primitives=[{primitives}] sends=[] failure_phase=first-flight error={e}"
                        );
                    }
                    return Err(io::Error::new(io::ErrorKind::InvalidData, e));
                }
            }
        }
    }
    let stats = relay::relay(client, target).await?;
    tracing::debug!(?stats, "SOCKS5 relay done");
    Ok(segments_written)
}

#[cfg(test)]
mod hedge_gate_tests {
    use super::*;

    #[test]
    fn hedge_gate_requires_success_recent_failure_and_cooldown() {
        let host = "gate-test.invalid";
        assert!(
            !should_hedge_host(host),
            "healthy/no history must not hedge"
        );
        mark_hedge_success(host);
        assert!(
            !should_hedge_host(host),
            "success without failure must not hedge"
        );
        mark_hedge_failure(host);
        assert!(
            should_hedge_host(host),
            "success + recent failure must open gate"
        );
        mark_hedge_race(host);
        assert!(!should_hedge_host(host), "cooldown must close gate");
    }
}
#[cfg(test)]
mod hedge_default_tests {
    use super::*;
    #[test]
    fn hedge_settings_default_off() {
        assert!(!HedgeSettings::default().enabled);
        assert_eq!(HedgeSettings::default().max_parallel, 3);
    }
}

#[cfg(test)]
mod udp_tests {
    use super::*;

    #[test]
    fn udp_demux_parses_domain_and_preserves_payload() {
        let host = b"example.com";
        let mut packet = vec![0, 0, 0, 3, host.len() as u8];
        packet.extend_from_slice(host);
        packet.extend_from_slice(&443u16.to_be_bytes());
        packet.extend_from_slice(b"payload");
        let (target, payload) = parse_udp_datagram(&packet).unwrap();
        assert_eq!(target.host(), "example.com");
        assert_eq!(target.port(), 443);
        assert_eq!(payload, b"payload");
    }

    #[test]
    fn fake_initial_count_matches_ciadpi() {
        assert_eq!(QUIC_FAKE_COUNT, 11, "ciadpi -a 11");
    }

    #[test]
    fn udp_limits_are_bounded() {
        assert_eq!(MAX_UDP_ASSOCIATIONS, 64);
        assert_eq!(UDP_IDLE_TIMEOUT, std::time::Duration::from_secs(60));
    }

    #[test]
    fn udp_demux_parses_ipv4_and_rejects_fragments() {
        let mut packet = vec![0, 0, 0, 1, 1, 2, 3, 4];
        packet.extend_from_slice(&53u16.to_be_bytes());
        packet.extend_from_slice(b"dns");
        assert_eq!(parse_udp_datagram(&packet).unwrap().1, b"dns");
        packet[2] = 1; // FRAG != 0
        assert!(parse_udp_datagram(&packet).is_none());
    }
}
