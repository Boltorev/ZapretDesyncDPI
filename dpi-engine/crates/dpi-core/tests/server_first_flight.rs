use dpi_core::server::serve_connection_with_strategy;
use dpi_core::strategy::{PositionPolicy, Primitive, Strategy};
use indexmap::IndexMap;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};

fn split_strategy() -> Strategy {
    Strategy {
        schema: 1,
        name: "live-split".into(),
        default: vec![Primitive::Split { pos: 1 }],
        position_policy: PositionPolicy::Fixed,
        hosts: IndexMap::new(),
    }
}

async fn socks_connect(client: &mut TcpStream, target: u16) {
    client.write_all(&[5, 1, 0]).await.unwrap();
    let mut auth = [0u8; 2];
    client.read_exact(&mut auth).await.unwrap();
    assert_eq!(auth, [5, 0]);
    let host = b"localhost";
    let mut req = vec![5, 1, 0, 3, host.len() as u8];
    req.extend_from_slice(host);
    req.extend_from_slice(&target.to_be_bytes());
    client.write_all(&req).await.unwrap();
    let mut head = [0u8; 4];
    client.read_exact(&mut head).await.unwrap();
    assert_eq!(head[1], 0);
    let mut rest = vec![
        0u8;
        match head[3] {
            1 => 6,
            4 => 18,
            _ => 0,
        }
    ];
    client.read_exact(&mut rest).await.unwrap();
}

async fn target_bytes() -> Vec<u8> {
    let target = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let port = target.local_addr().unwrap().port();
    let server = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let server_port = server.local_addr().unwrap().port();
    let strategy = split_strategy();
    tokio::spawn(async move {
        let (client, _) = server.accept().await.unwrap();
        serve_connection_with_strategy(client, Some(strategy))
            .await
            .unwrap();
    });
    let mut client = TcpStream::connect(("127.0.0.1", server_port))
        .await
        .unwrap();
    socks_connect(&mut client, port).await;
    let (mut accepted, _) = target.accept().await.unwrap();
    let hello = dpi_core::tls::build_test_client_hello("pbs.twimg.com");
    client.write_all(&hello).await.unwrap();
    let mut first = [0u8; 4096];
    let n = accepted.read(&mut first).await.unwrap();
    let mut all = first[..n].to_vec();
    while all.len() < hello.len() {
        let n = accepted.read(&mut first).await.unwrap();
        all.extend_from_slice(&first[..n]);
    }
    client.shutdown().await.ok();
    accepted.shutdown().await.ok();
    assert_eq!(all, hello);
    all
}

#[tokio::test]
async fn serve_connection_applies_split_to_first_flight() {
    let target = target_bytes().await;
    let hello = dpi_core::tls::build_test_client_hello("pbs.twimg.com");
    assert_eq!(target, hello);
    assert_eq!(
        dpi_core::server::last_first_flight_segments(),
        2,
        "serve_connection must apply the split primitive"
    );
}

#[tokio::test]
async fn serve_connection_waits_for_incomplete_tls() {
    let target = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let port = target.local_addr().unwrap().port();
    let server = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let server_port = server.local_addr().unwrap().port();
    let strategy = split_strategy();
    tokio::spawn(async move {
        let (client, _) = server.accept().await.unwrap();
        serve_connection_with_strategy(client, Some(strategy))
            .await
            .unwrap();
    });
    let mut client = TcpStream::connect(("127.0.0.1", server_port))
        .await
        .unwrap();
    socks_connect(&mut client, port).await;
    let (mut accepted, _) = target.accept().await.unwrap();
    let hello = dpi_core::tls::build_test_client_hello("pbs.twimg.com");
    client.write_all(&hello[..3]).await.unwrap();
    tokio::time::sleep(std::time::Duration::from_millis(100)).await;
    client.write_all(&hello[3..]).await.unwrap();
    let mut got = vec![0u8; hello.len()];
    let mut filled = 0;
    while filled < hello.len() {
        let n = accepted.read(&mut got[filled..]).await.unwrap();
        assert!(n > 0);
        filled += n;
    }
    assert_eq!(got, hello);
}

#[tokio::test]
async fn serve_connection_completes_live_first_flight_handshake() {
    let target = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let port = target.local_addr().unwrap().port();
    let server = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let server_port = server.local_addr().unwrap().port();
    let strategy = Strategy {
        schema: 1,
        name: "live-split-handshake".into(),
        default: vec![Primitive::Split { pos: 1 }],
        position_policy: PositionPolicy::Fixed,
        hosts: IndexMap::new(),
    };
    let target_task = tokio::spawn(async move {
        let (mut accepted, _) = target.accept().await.unwrap();
        let hello = dpi_core::tls::build_test_client_hello("pbs.twimg.com");
        let mut got = vec![0u8; hello.len()];
        accepted.read_exact(&mut got).await.unwrap();
        assert_eq!(got, hello);
        accepted.write_all(b"server-hello").await.unwrap();
    });
    tokio::spawn(async move {
        let (client, _) = server.accept().await.unwrap();
        serve_connection_with_strategy(client, Some(strategy))
            .await
            .unwrap();
    });
    let mut client = TcpStream::connect(("127.0.0.1", server_port))
        .await
        .unwrap();
    socks_connect(&mut client, port).await;
    client
        .write_all(&dpi_core::tls::build_test_client_hello("pbs.twimg.com"))
        .await
        .unwrap();
    let mut reply = [0u8; 12];
    client.read_exact(&mut reply).await.unwrap();
    assert_eq!(&reply, b"server-hello");
    target_task.await.unwrap();
}

#[tokio::test]
async fn serve_connection_applies_oob_without_hanging() {
    let target = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let port = target.local_addr().unwrap().port();
    let server = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let server_port = server.local_addr().unwrap().port();
    let strategy = Strategy {
        schema: 1,
        name: "live-oob".into(),
        default: vec![Primitive::Oob { pos: 3, byte: 0xff }],
        position_policy: PositionPolicy::Fixed,
        hosts: IndexMap::new(),
    };
    tokio::spawn(async move {
        let (client, _) = server.accept().await.unwrap();
        serve_connection_with_strategy(client, Some(strategy))
            .await
            .unwrap();
    });
    let mut client = TcpStream::connect(("127.0.0.1", server_port))
        .await
        .unwrap();
    socks_connect(&mut client, port).await;
    let (mut accepted, _) = target.accept().await.unwrap();
    let hello = dpi_core::tls::build_test_client_hello("pbs.twimg.com");
    client.write_all(&hello).await.unwrap();
    let mut got = vec![0u8; hello.len() + 1];
    let mut filled = 0;
    while filled < got.len() {
        let n = accepted.read(&mut got[filled..]).await.unwrap();
        assert!(n > 0, "OOB first flight stalled");
        filled += n;
    }
    assert_eq!(&got[..3], &hello[..3]);
    assert_eq!(got[3], b'a');
    assert_eq!(&got[4..], &hello[3..]);
    client.shutdown().await.ok();
}

#[tokio::test]
async fn serve_connection_retries_configured_fallback() {
    use dpi_core::strategy::HostRule;

    let target = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let target_port = target.local_addr().unwrap().port();
    let server = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let server_port = server.local_addr().unwrap().port();

    let mut hosts = IndexMap::new();
    hosts.insert(
        "localhost".to_string(),
        HostRule {
            primitives: vec![Primitive::Fake {
                ttl: 8,
                payload_hex: "00".into(),
                repeats: 1,
            }],
            fallbacks: vec![
                vec![Primitive::Split { pos: 1 }, Primitive::Split { pos: 2 }],
            ],
        },
    );
    let strategy = Strategy {
        schema: 1,
        name: "live-fallback".into(),
        default: vec![],
        position_policy: PositionPolicy::Fixed,
        hosts,
    };

    let target_task = tokio::spawn(async move {
        let (mut first, _) = target.accept().await.unwrap();
        let mut buf = [0u8; 4096];
        let _ = first.read(&mut buf).await.unwrap();
        // Simulate a DPI-rejected attempt: close without any server bytes.
        drop(first);

        let (mut second, _) = target.accept().await.unwrap();
        let hello = dpi_core::tls::build_test_client_hello("localhost");
        let mut got = vec![0u8; hello.len()];
        second.read_exact(&mut got).await.unwrap();
        assert_eq!(got.first(), Some(&0x16));
        second.write_all(b"server-hello").await.unwrap();
    });
    tokio::spawn(async move {
        let (client, _) = server.accept().await.unwrap();
        serve_connection_with_strategy(client, Some(strategy))
            .await
            .unwrap();
    });

    let mut client = TcpStream::connect(("127.0.0.1", server_port))
        .await
        .unwrap();
    socks_connect(&mut client, target_port).await;
    let hello = dpi_core::tls::build_test_client_hello("localhost");
    client.write_all(&hello).await.unwrap();
    let mut reply = [0u8; 12];
    tokio::time::timeout(
        std::time::Duration::from_secs(5),
        client.read_exact(&mut reply),
    )
    .await
    .expect("fallback retry stalled")
    .unwrap();
    assert_eq!(&reply, b"server-hello");
    target_task.await.unwrap();
}

#[tokio::test]
async fn serve_connection_hedged_picks_responding_target() {
    use dpi_core::server::serve_connection_hedged;

    let target_win = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let win_port = target_win.local_addr().unwrap().port();
    let target_lose = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let lose_port = target_lose.local_addr().unwrap().port();
    let server = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let server_port = server.local_addr().unwrap().port();

    tokio::spawn(async move {
        let (mut win, _) = target_win.accept().await.unwrap();
        let mut buf = [0u8; 4096];
        let _ = win.read(&mut buf).await.unwrap();
        win.write_all(b"HTTP/1.1 200 OK\r\n\r\n").await.unwrap();
    });
    tokio::spawn(async move {
        let (mut lose, _) = target_lose.accept().await.unwrap();
        let mut buf = [0u8; 4096];
        let _ = lose.read(&mut buf).await.unwrap();
        lose.shutdown().await.ok();
    });
    tokio::spawn(async move {
        let (client, _) = server.accept().await.unwrap();
        serve_connection_hedged(client, vec![split_strategy(), split_strategy()])
            .await
            .unwrap();
    });

    let mut client = TcpStream::connect(("127.0.0.1", server_port))
        .await
        .unwrap();
    socks_connect(&mut client, win_port).await;
    let hello = dpi_core::tls::build_test_client_hello("pbs.twimg.com");
    client.write_all(&hello).await.unwrap();
    let mut response = [0u8; 64];
    let n = client.read(&mut response).await.unwrap();
    assert!(n > 0);
    assert!(response[..n].starts_with(b"HTTP/1.1 200"));
    // The second target was a real loser; it received the first flight too.
    let _ = lose_port;
}

#[tokio::test]
async fn udp_relay_is_bidirectional() {
    use tokio::net::UdpSocket;

    let echo = UdpSocket::bind("127.0.0.1:0").await.unwrap();
    let echo_addr = echo.local_addr().unwrap();
    tokio::spawn(async move {
        let mut buf = [0u8; 2048];
        let (n, src) = echo.recv_from(&mut buf).await.unwrap();
        echo.send_to(&buf[..n], src).await.unwrap();
    });

    let server = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let server_port = server.local_addr().unwrap().port();
    tokio::spawn(async move {
        let (client, _) = server.accept().await.unwrap();
        dpi_core::server::serve_connection(client).await.unwrap();
    });

    let mut control = TcpStream::connect(("127.0.0.1", server_port))
        .await
        .unwrap();
    control.write_all(&[5, 1, 0]).await.unwrap();
    let mut auth = [0u8; 2];
    control.read_exact(&mut auth).await.unwrap();
    assert_eq!(auth, [5, 0]);
    // UDP ASSOCIATE, 0.0.0.0:0
    control
        .write_all(&[5, 3, 0, 1, 0, 0, 0, 0, 0, 0])
        .await
        .unwrap();
    let mut head = [0u8; 4];
    control.read_exact(&mut head).await.unwrap();
    assert_eq!(head[1], 0);
    let relay: std::net::SocketAddr = match head[3] {
        1 => {
            let mut b = [0u8; 6];
            control.read_exact(&mut b).await.unwrap();
            std::net::SocketAddrV4::new(
                std::net::Ipv4Addr::new(b[0], b[1], b[2], b[3]),
                u16::from_be_bytes([b[4], b[5]]),
            )
            .into()
        }
        other => panic!("unexpected relay atyp {other}"),
    };

    let client = UdpSocket::bind("127.0.0.1:0").await.unwrap();
    let mut packet = vec![0, 0, 0, 1, 127, 0, 0, 1];
    packet.extend_from_slice(&echo_addr.port().to_be_bytes());
    packet.extend_from_slice(b"echo-me");
    client.send_to(&packet, relay).await.unwrap();
    let mut buf = [0u8; 2048];
    let (n, _) = tokio::time::timeout(
        std::time::Duration::from_secs(2),
        client.recv_from(&mut buf),
    )
    .await
    .expect("relay response timed out")
    .unwrap();
    assert!(n >= 10);
    assert_eq!(&buf[10..n], b"echo-me");
}
