//! WARP fallback over TCP/HTTP/2 (MASQUE CONNECT-IP).
//!
//! Some mobile carriers block UDP/QUIC to Cloudflare WARP, so the primary
//! HTTP/3 transport never completes. Cloudflare also exposes the same WARP
//! tunnel as CONNECT-IP capsules over an HTTP/2 connection on TCP 443. This
//! module keeps that HTTP/2 tunnel alive and exposes a small smoltcp client
//! stack so every `connect_host` call still gets an ordinary TCP stream.
//!
//! The implementation is intentionally small: only outbound TCP connections
//! to public IPv4 targets are supported (which is all the upstream relay
//! needs), and the tunnel is only used as a fallback after HTTP/3 fails.

use std::collections::{HashMap, VecDeque};
use std::net::{Ipv4Addr, SocketAddr};
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::{Arc, Mutex as StdMutex};
use std::time::Duration;

use bytes::Bytes;
use netstack_smoltcp::smoltcp;
use smoltcp::iface::{Config as IfaceConfig, Interface, SocketSet};
use smoltcp::phy::{Device, DeviceCapabilities, Medium, RxToken, TxToken};
use smoltcp::socket::tcp;
use smoltcp::time::Instant as SmolInstant;
use smoltcp::wire::{HardwareAddress, IpAddress, IpCidr, Ipv4Address};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::sync::{mpsc, oneshot};

use crate::warp::{build_tls_config_with_alpn, protect_tcp_socket, wlog, WarpConfig};

const H2_SNI: &str = "cloudflare.com";
const H2_CONNECT_AUTHORITY: &str = "cloudflareaccess.com:443";
// Cloudflare serves CONNECT-IP on TCP 443 across the 162.159.198.0/24
// WARP ingress range. Trying a few addresses avoids a single blocked IP.
const H2_DEFAULT_ENDPOINTS: [Ipv4Addr; 5] = [
    Ipv4Addr::new(162, 159, 198, 2),
    Ipv4Addr::new(162, 159, 198, 3),
    Ipv4Addr::new(162, 159, 198, 4),
    Ipv4Addr::new(162, 159, 198, 5),
    Ipv4Addr::new(162, 159, 198, 6),
];
const H2_MTU: usize = 1280;

fn encode_varint(value: u64, out: &mut Vec<u8>) {
    if value < 64 {
        out.push(value as u8);
    } else if value < 1 << 14 {
        out.push(0x40 | ((value >> 8) as u8));
        out.push(value as u8);
    } else if value < 1 << 30 {
        out.push(0x80 | ((value >> 24) as u8));
        out.push((value >> 16) as u8);
        out.push((value >> 8) as u8);
        out.push(value as u8);
    } else {
        out.push(0xc0 | ((value >> 56) as u8));
        out.push((value >> 48) as u8);
        out.push((value >> 40) as u8);
        out.push((value >> 32) as u8);
        out.push((value >> 24) as u8);
        out.push((value >> 16) as u8);
        out.push((value >> 8) as u8);
        out.push(value as u8);
    }
}

fn decode_varint(buf: &[u8]) -> Option<(u64, usize)> {
    let first = *buf.first()?;
    let len = 1usize << (first >> 6);
    if buf.len() < len {
        return None;
    }
    let mut value = (first & 0x3f) as u64;
    for &byte in &buf[1..len] {
        value = (value << 8) | byte as u64;
    }
    Some((value, len))
}

fn frame_ip_packet(packet: &[u8]) -> Vec<u8> {
    let mut frame = Vec::with_capacity(packet.len() + 8);
    encode_varint(0, &mut frame);
    encode_varint(packet.len() as u64, &mut frame);
    frame.extend_from_slice(packet);
    frame
}

fn packet_local_port(packet: &[u8]) -> Option<u16> {
    if packet.len() < 24 || packet[0] >> 4 != 4 || packet[9] != 6 {
        return None;
    }
    let ihl = ((packet[0] & 0x0f) as usize) * 4;
    if ihl < 20 || packet.len() < ihl + 4 {
        return None;
    }
    Some(u16::from_be_bytes([packet[ihl + 2], packet[ihl + 3]]))
}

struct H2TxToken {
    out: mpsc::UnboundedSender<Vec<u8>>,
}

impl TxToken for H2TxToken {
    fn consume<R, F>(self, len: usize, f: F) -> R
    where
        F: FnOnce(&mut [u8]) -> R,
    {
        let mut buffer = vec![0u8; len];
        let result = f(&mut buffer);
        let _ = self.out.send(buffer);
        result
    }
}

struct H2RxToken {
    buffer: Vec<u8>,
}

impl RxToken for H2RxToken {
    fn consume<R, F>(self, f: F) -> R
    where
        F: FnOnce(&[u8]) -> R,
    {
        f(&self.buffer)
    }
}

struct H2Device {
    inbound: VecDeque<Vec<u8>>,
    out: mpsc::UnboundedSender<Vec<u8>>,
}

impl Device for H2Device {
    type RxToken<'a> = H2RxToken;
    type TxToken<'a> = H2TxToken;

    fn receive(&mut self, _timestamp: SmolInstant) -> Option<(Self::RxToken<'_>, Self::TxToken<'_>)> {
        let packet = self.inbound.pop_front()?;
        Some((
            H2RxToken { buffer: packet },
            H2TxToken {
                out: self.out.clone(),
            },
        ))
    }

    fn transmit(&mut self, _timestamp: SmolInstant) -> Option<Self::TxToken<'_>> {
        Some(H2TxToken {
            out: self.out.clone(),
        })
    }

    fn capabilities(&self) -> DeviceCapabilities {
        let mut caps = DeviceCapabilities::default();
        caps.medium = Medium::Ip;
        caps.max_transmission_unit = H2_MTU;
        caps
    }
}

type PendingMap = Arc<StdMutex<HashMap<u16, mpsc::UnboundedSender<Vec<u8>>>>>;

pub struct WarpH2Tunnel {
    client_ip: Ipv4Addr,
    send_tx: mpsc::UnboundedSender<Vec<u8>>,
    pending: PendingMap,
    alive: Arc<AtomicBool>,
    next_port: AtomicU32,
}

impl WarpH2Tunnel {
    pub async fn connect(cfg: &WarpConfig) -> std::io::Result<Arc<Self>> {
        let mut endpoints = vec![cfg.endpoint_ip];
        for ip in H2_DEFAULT_ENDPOINTS {
            if !endpoints.contains(&ip) {
                endpoints.push(ip);
            }
        }
        let mut last_error = None;
        for ip in endpoints {
            match connect_endpoint(cfg, ip).await {
                Ok((send, recv)) => {
                    wlog(&format!("WARP H2 connected {ip}:443"));
                    let pending: PendingMap = Arc::new(StdMutex::new(HashMap::new()));
                    let alive = Arc::new(AtomicBool::new(true));
                    let (send_tx, send_rx) = mpsc::unbounded_channel::<Vec<u8>>();
                    spawn_writer(send, send_rx, pending.clone(), alive.clone());
                    spawn_reader(recv, pending.clone(), alive.clone());
                    return Ok(Arc::new(Self {
                        client_ip: cfg.client_ip,
                        send_tx,
                        pending,
                        alive,
                        next_port: AtomicU32::new(40000),
                    }));
                }
                Err(error) => {
                    wlog(&format!("WARP H2 endpoint {ip}:443 failed: {error}"));
                    last_error = Some(error);
                }
            }
        }
        Err(last_error.unwrap_or_else(|| {
            std::io::Error::new(std::io::ErrorKind::NotConnected, "WARP H2 connect failed")
        }))
    }

    pub fn is_alive(&self) -> bool {
        self.alive.load(Ordering::Acquire)
    }

    pub async fn connect_tcp(
        self: &Arc<Self>,
        target: Ipv4Addr,
        port: u16,
    ) -> std::io::Result<tokio::io::DuplexStream> {
        if !self.is_alive() {
            return Err(std::io::Error::new(
                std::io::ErrorKind::NotConnected,
                "WARP H2 tunnel closed",
            ));
        }
        let local_port = self.allocate_port()?;
        let (in_tx, in_rx) = mpsc::unbounded_channel::<Vec<u8>>();
        {
            let mut pending = self.pending.lock().map_err(|_| {
                std::io::Error::new(std::io::ErrorKind::Other, "WARP H2 pending lock poisoned")
            })?;
            pending.insert(local_port, in_tx);
        }
        let (client_side, bridge_side) = tokio::io::duplex(64 * 1024);
        let (ready_tx, ready_rx) = oneshot::channel();
        let tunnel = self.clone();
        tokio::spawn(async move {
            let result = run_tcp_connection(
                bridge_side,
                in_rx,
                tunnel.send_tx.clone(),
                target,
                port,
                tunnel.client_ip,
                local_port,
                tunnel.alive.clone(),
                ready_tx,
            )
            .await;
            if let Ok(mut pending) = tunnel.pending.lock() {
                pending.remove(&local_port);
            }
            if let Err(error) = result {
                wlog(&format!("WARP H2 TCP {target}:{port} ended: {error}"));
            }
        });
        match tokio::time::timeout(Duration::from_secs(12), ready_rx).await {
            Ok(Ok(Ok(()))) => Ok(client_side),
            Ok(Ok(Err(error))) => Err(error),
            Ok(Err(_)) => Err(std::io::Error::new(
                std::io::ErrorKind::ConnectionAborted,
                "WARP H2 connect task ended",
            )),
            Err(_) => Err(std::io::Error::new(
                std::io::ErrorKind::TimedOut,
                "WARP H2 connect timed out",
            )),
        }
    }

    fn allocate_port(&self) -> std::io::Result<u16> {
        for _ in 0..20000 {
            let raw = self.next_port.fetch_add(1, Ordering::Relaxed);
            let port = (40000 + (raw % 20000)) as u16;
            let pending = self.pending.lock().map_err(|_| {
                std::io::Error::new(std::io::ErrorKind::Other, "WARP H2 pending lock poisoned")
            })?;
            if !pending.contains_key(&port) {
                return Ok(port);
            }
        }
        Err(std::io::Error::new(
            std::io::ErrorKind::AddrInUse,
            "WARP H2 local ports exhausted",
        ))
    }
}

async fn connect_endpoint(
    cfg: &WarpConfig,
    ip: Ipv4Addr,
) -> std::io::Result<(h2::SendStream<Bytes>, h2::RecvStream)> {
    let tls = build_tls_config_with_alpn(cfg, b"h2")
        .map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidInput, e))?;
    let socket = tokio::net::TcpSocket::new_v4()?;
    protect_tcp_socket(&socket);
    socket.set_nodelay(true)?;
    let addr = SocketAddr::from((ip, 443));
    let tcp = match tokio::time::timeout(Duration::from_millis(1500), socket.connect(addr)).await {
        Ok(Ok(stream)) => stream,
        Ok(Err(e)) => {
            return Err(std::io::Error::new(
                e.kind(),
                format!("WARP H2 TCP {addr}: {e}"),
            ))
        }
        Err(_) => {
            return Err(std::io::Error::new(
                std::io::ErrorKind::TimedOut,
                format!("WARP H2 TCP {addr} timed out"),
            ))
        }
    };
    let connector = tokio_rustls::TlsConnector::from(Arc::new(tls));
    let server_name = rustls::pki_types::ServerName::try_from(H2_SNI.to_string())
        .map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidInput, format!("SNI: {e}")))?;
    let tls_stream = match tokio::time::timeout(
        Duration::from_secs(5),
        connector.connect(server_name, tcp),
    )
    .await
    {
        Ok(Ok(stream)) => stream,
        Ok(Err(e)) => {
            return Err(std::io::Error::new(
                std::io::ErrorKind::ConnectionRefused,
                format!("WARP H2 TLS: {e}"),
            ))
        }
        Err(_) => {
            return Err(std::io::Error::new(
                std::io::ErrorKind::TimedOut,
                "WARP H2 TLS timed out",
            ))
        }
    };
    let (send_request, connection) = tokio::time::timeout(
        Duration::from_secs(5),
        h2::client::handshake(tls_stream),
    )
    .await
    .map_err(|_| std::io::Error::new(std::io::ErrorKind::TimedOut, "WARP H2 handshake timed out"))?
    .map_err(|e| {
        std::io::Error::new(
            std::io::ErrorKind::ConnectionRefused,
            format!("WARP H2 handshake: {e}"),
        )
    })?;
    tokio::spawn(async move {
        if let Err(error) = connection.await {
            wlog(&format!("WARP H2 connection closed: {error}"));
        }
    });
    let mut send_request = send_request.ready().await.map_err(|e| {
        std::io::Error::new(
            std::io::ErrorKind::ConnectionRefused,
            format!("WARP H2 ready: {e}"),
        )
    })?;
    let request = http::Request::builder()
        .method(http::Method::CONNECT)
        .uri(H2_CONNECT_AUTHORITY)
        .header("cf-connect-proto", "cf-connect-ip")
        .header("pq-enabled", "false")
        .header("user-agent", "")
        .body(())
        .map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidInput, format!("H2 request: {e}")))?;
    let (response_future, send_stream) = send_request
        .send_request(request, false)
        .map_err(|e| {
            std::io::Error::new(
                std::io::ErrorKind::ConnectionRefused,
                format!("WARP H2 CONNECT request: {e}"),
            )
        })?;
    let response = tokio::time::timeout(Duration::from_secs(6), response_future)
        .await
        .map_err(|_| {
            std::io::Error::new(
                std::io::ErrorKind::TimedOut,
                "WARP H2 CONNECT response timed out",
            )
        })?
        .map_err(|e| {
            std::io::Error::new(
                std::io::ErrorKind::ConnectionRefused,
                format!("WARP H2 CONNECT response: {e}"),
            )
        })?;
    if !response.status().is_success() {
        return Err(std::io::Error::new(
            std::io::ErrorKind::ConnectionRefused,
            format!("WARP H2 CONNECT rejected: {}", response.status()),
        ));
    }
    let (parts, recv_stream) = response.into_parts();
    let _ = parts;
    Ok((send_stream, recv_stream))
}

fn spawn_writer(
    mut send: h2::SendStream<Bytes>,
    mut rx: mpsc::UnboundedReceiver<Vec<u8>>,
    pending: PendingMap,
    alive: Arc<AtomicBool>,
) {
    tokio::spawn(async move {
        while let Some(packet) = rx.recv().await {
            if !alive.load(Ordering::Acquire) {
                break;
            }
            let frame = frame_ip_packet(&packet);
            if let Err(error) = send.send_data(Bytes::from(frame), false) {
                wlog(&format!("WARP H2 send failed: {error}"));
                break;
            }
        }
        alive.store(false, Ordering::Release);
        if let Ok(mut pending) = pending.lock() {
            pending.clear();
        }
    });
}

fn spawn_reader(
    mut recv: h2::RecvStream,
    pending: PendingMap,
    alive: Arc<AtomicBool>,
) {
    tokio::spawn(async move {
        let mut buf: Vec<u8> = Vec::with_capacity(8192);
        let mut flow = recv.flow_control().clone();
        while let Some(chunk) = recv.data().await {
            let chunk = match chunk {
                Ok(chunk) => chunk,
                Err(error) => {
                    wlog(&format!("WARP H2 recv failed: {error}"));
                    break;
                }
            };
            let _ = flow.release_capacity(chunk.len());
            buf.extend_from_slice(&chunk);
            loop {
                let Some((capsule_type, type_len)) = decode_varint(&buf) else {
                    break;
                };
                let Some((capsule_len, len_len)) = decode_varint(&buf[type_len..]) else {
                    break;
                };
                let header_len = type_len + len_len;
                let total = header_len.saturating_add(capsule_len as usize);
                if buf.len() < total {
                    break;
                }
                if capsule_type == 0 {
                    let payload = &buf[header_len..total];
                    if let Some(port) = packet_local_port(payload) {
                        if let Ok(pending) = pending.lock() {
                            if let Some(tx) = pending.get(&port) {
                                let _ = tx.send(payload.to_vec());
                            }
                        }
                    }
                }
                buf.drain(..total);
            }
        }
        alive.store(false, Ordering::Release);
        if let Ok(mut pending) = pending.lock() {
            pending.clear();
        }
    });
}

#[allow(clippy::too_many_arguments)]
async fn run_tcp_connection(
    bridge: tokio::io::DuplexStream,
    mut in_rx: mpsc::UnboundedReceiver<Vec<u8>>,
    out_tx: mpsc::UnboundedSender<Vec<u8>>,
    target_ip: Ipv4Addr,
    target_port: u16,
    local_ip: Ipv4Addr,
    local_port: u16,
    tunnel_alive: Arc<AtomicBool>,
    ready: oneshot::Sender<std::io::Result<()>>,
) -> std::io::Result<()> {
    let mut ready = Some(ready);
    let mut device = H2Device {
        inbound: VecDeque::new(),
        out: out_tx,
    };
    let mut config = IfaceConfig::new(HardwareAddress::Ip);
    config.random_seed = (local_port as u64) ^ ((target_port as u64) << 32);
    let mut iface = Interface::new(config, &mut device, SmolInstant::now());
    iface.update_ip_addrs(|addrs| {
        let _ = addrs.push(IpCidr::new(IpAddress::Ipv4(local_ip), 32));
    });
    let _ = iface
        .routes_mut()
        .add_default_ipv4_route(Ipv4Address::new(172, 16, 0, 1));
    let mut socket = tcp::Socket::new(
        tcp::SocketBuffer::new(vec![0u8; 128 * 1024]),
        tcp::SocketBuffer::new(vec![0u8; 128 * 1024]),
    );
    socket.set_timeout(Some(smoltcp::time::Duration::from_secs(30)));
    let mut sockets = SocketSet::new(vec![]);
    let handle = sockets.add(socket);
    let target_addr = (IpAddress::Ipv4(target_ip), target_port);
    sockets
        .get_mut::<tcp::Socket>(handle)
        .connect(iface.context(), target_addr, local_port)
        .map_err(|e| std::io::Error::new(std::io::ErrorKind::Other, format!("smoltcp connect: {e}")))?;

    let (mut client_r, mut client_w) = tokio::io::split(bridge);
    let mut read_buf = vec![0u8; 16 * 1024];
    let mut pending_up: Vec<u8> = Vec::new();
    let mut pending_down: Vec<u8> = Vec::new();
    let mut connected = false;
    let mut client_eof = false;
    let mut close_sent = false;
    let started = tokio::time::Instant::now();

    loop {
        while let Ok(packet) = in_rx.try_recv() {
            device.inbound.push_back(packet);
        }
        let now = SmolInstant::now();
        iface.poll(now, &mut device, &mut sockets);

        {
            let socket = sockets.get_mut::<tcp::Socket>(handle);
            let state = socket.state();
            if !connected && state == tcp::State::Established {
                connected = true;
                if let Some(tx) = ready.take() {
                    let _ = tx.send(Ok(()));
                }
            }
            if !connected
                && matches!(state, tcp::State::Closed | tcp::State::TimeWait)
            {
                if let Some(tx) = ready.take() {
                    let _ = tx.send(Err(std::io::Error::new(
                        std::io::ErrorKind::ConnectionRefused,
                        "WARP H2 TCP connect failed",
                    )));
                }
                return Ok(());
            }
            while socket.can_recv() {
                let mut chunk = Vec::new();
                let result = socket.recv(|data| {
                    chunk.extend_from_slice(data);
                    (data.len(), ())
                });
                if result.is_err() || chunk.is_empty() {
                    break;
                }
                pending_down.extend_from_slice(&chunk);
            }
            if !pending_up.is_empty() && socket.can_send() {
                if let Ok(n) = socket.send_slice(&pending_up) {
                    if n > 0 {
                        pending_up.drain(..n);
                    }
                }
            }
            if client_eof && !close_sent {
                socket.close();
                close_sent = true;
            }
            if !connected && started.elapsed() > Duration::from_secs(12) {
                if let Some(tx) = ready.take() {
                    let _ = tx.send(Err(std::io::Error::new(
                        std::io::ErrorKind::TimedOut,
                        "WARP H2 TCP connect timed out",
                    )));
                }
                return Ok(());
            }
        }

        if !pending_down.is_empty() {
            if client_w.write_all(&pending_down).await.is_err() {
                break;
            }
            pending_down.clear();
        }

        let (state, may_recv, can_send, can_recv, pending_empty) = {
            let socket = sockets.get_mut::<tcp::Socket>(handle);
            (
                socket.state(),
                socket.may_recv(),
                socket.can_send(),
                socket.can_recv(),
                pending_up.is_empty(),
            )
        };
        if state == tcp::State::Closed || state == tcp::State::TimeWait {
            break;
        }
        if state == tcp::State::CloseWait && pending_empty {
            break;
        }

        let can_read_client =
            connected && !client_eof && pending_up.len() < 64 * 1024 && can_send;
        let wait_timeout = if connected {
            Duration::from_millis(200)
        } else {
            Duration::from_millis(100)
        };
        tokio::select! {
            packet = in_rx.recv() => {
                match packet {
                    Some(packet) => device.inbound.push_back(packet),
                    None => break,
                }
            }
            read = client_r.read(&mut read_buf), if can_read_client => {
                match read {
                    Ok(0) => client_eof = true,
                    Ok(n) => pending_up.extend_from_slice(&read_buf[..n]),
                    Err(_) => break,
                }
            }
            _ = tokio::time::sleep(wait_timeout) => {}
        }
        if !tunnel_alive.load(Ordering::Acquire) && !connected {
            if let Some(tx) = ready.take() {
                let _ = tx.send(Err(std::io::Error::new(
                    std::io::ErrorKind::NotConnected,
                    "WARP H2 tunnel closed",
                )));
            }
            return Ok(());
        }
        let _ = (may_recv, can_recv);
    }
    Ok(())
}
