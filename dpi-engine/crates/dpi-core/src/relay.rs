use std::io;
use std::pin::Pin;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use std::task::{Context, Poll};
use tokio::io::{AsyncRead, AsyncWrite, ReadBuf};

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct RelayStats {
    pub client_to_target: u64,
    pub target_to_client: u64,
}

/// Wraps one side of the relay so a failure reports which peer and which
/// operation broke, plus byte counters collected before the error. `io::Error`
/// alone cannot tell whether the remote target reset a YouTube stream or the
/// local client aborted a finished range request.
struct Traced<S> {
    inner: S,
    label: &'static str,
    read_total: Arc<AtomicU64>,
}

impl<S: AsyncRead + Unpin> AsyncRead for Traced<S> {
    fn poll_read(
        self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &mut ReadBuf<'_>,
    ) -> Poll<io::Result<()>> {
        let this = self.get_mut();
        let before = buf.filled().len();
        match Pin::new(&mut this.inner).poll_read(cx, buf) {
            Poll::Ready(Ok(())) => {
                let added = buf.filled().len().saturating_sub(before) as u64;
                this.read_total.fetch_add(added, Ordering::Relaxed);
                Poll::Ready(Ok(()))
            }
            Poll::Ready(Err(e)) => Poll::Ready(Err(io::Error::new(
                e.kind(),
                format!("{} read: {e}", this.label),
            ))),
            Poll::Pending => Poll::Pending,
        }
    }
}

impl<S: AsyncWrite + Unpin> AsyncWrite for Traced<S> {
    fn poll_write(
        self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &[u8],
    ) -> Poll<io::Result<usize>> {
        let this = self.get_mut();
        match Pin::new(&mut this.inner).poll_write(cx, buf) {
            Poll::Ready(Ok(n)) => Poll::Ready(Ok(n)),
            Poll::Ready(Err(e)) => Poll::Ready(Err(io::Error::new(
                e.kind(),
                format!("{} write: {e}", this.label),
            ))),
            Poll::Pending => Poll::Pending,
        }
    }

    fn poll_flush(self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        let this = self.get_mut();
        match Pin::new(&mut this.inner).poll_flush(cx) {
            Poll::Ready(Err(e)) => Poll::Ready(Err(io::Error::new(
                e.kind(),
                format!("{} flush: {e}", this.label),
            ))),
            other => other,
        }
    }

    fn poll_shutdown(self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        let this = self.get_mut();
        match Pin::new(&mut this.inner).poll_shutdown(cx) {
            Poll::Ready(Err(e)) => Poll::Ready(Err(io::Error::new(
                e.kind(),
                format!("{} shutdown: {e}", this.label),
            ))),
            other => other,
        }
    }
}

pub async fn relay<C, T>(client: C, target: T) -> io::Result<RelayStats>
where
    C: AsyncRead + AsyncWrite + Unpin,
    T: AsyncRead + AsyncWrite + Unpin,
{
    let mut client = client;
    let mut target = target;
    let to_target = Arc::new(AtomicU64::new(0));
    let from_target = Arc::new(AtomicU64::new(0));
    let mut traced_client = Traced {
        inner: &mut client,
        label: "client",
        read_total: to_target.clone(),
    };
    let mut traced_target = Traced {
        inner: &mut target,
        label: "target",
        read_total: from_target.clone(),
    };
    tracing::debug!("relay started");
    let result = tokio::io::copy_bidirectional(&mut traced_client, &mut traced_target).await;
    match result {
        Ok((from_client, from_target)) => {
            tracing::debug!(
                client_to_target = from_client,
                target_to_client = from_target,
                "relay finished"
            );
            Ok(RelayStats {
                client_to_target: from_client,
                target_to_client: from_target,
            })
        }
        Err(e) => {
            let sent = to_target.load(Ordering::Relaxed);
            let received = from_target.load(Ordering::Relaxed);
            Err(io::Error::new(
                e.kind(),
                format!("{e}; client->target={sent}B target->client={received}B"),
            ))
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::io::duplex;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    #[tokio::test]
    async fn relays_both_directions() {
        let (mut a_client, a_server) = duplex(1024);
        let (b_client, mut b_server) = duplex(1024);
        let task = tokio::spawn(async move { relay(a_server, b_client).await.unwrap() });
        a_client.write_all(b"ping").await.unwrap();
        let mut got = [0u8; 4];
        b_server.read_exact(&mut got).await.unwrap();
        assert_eq!(&got, b"ping");
        b_server.write_all(b"pong").await.unwrap();
        let mut back = [0u8; 4];
        a_client.read_exact(&mut back).await.unwrap();
        assert_eq!(&back, b"pong");
        a_client.shutdown().await.unwrap();
        b_server.shutdown().await.unwrap();
        let stats = task.await.unwrap();
        assert_eq!(stats.client_to_target, 4);
        assert_eq!(stats.target_to_client, 4);
    }
}
