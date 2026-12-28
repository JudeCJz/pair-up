//! Multi-path UDP socket adapter for Quinn (`quinn::AsyncUdpSocket`).
//!
//! Transparently multiplexes real LAN/USB/STUN UDP traffic with Cloudflare WSS relay frames
//! using synthetic ULA IPv6 addresses (`fd00:5052::<slot>`), enabling native QUIC Connection
//! Migration across Wi-Fi, 5G/relay, and USB tethering.

use quinn::udp::{RecvMeta, Transmit};
use quinn::{AsyncUdpSocket, UdpPoller};
use std::collections::VecDeque;
use std::fmt;
use std::io;
use std::net::{IpAddr, Ipv6Addr, SocketAddr, SocketAddrV6};
use std::pin::Pin;
use std::sync::{Arc, Mutex};
use std::task::{Context, Poll, Waker};
use tokio::net::UdpSocket;
use tokio::sync::mpsc;

/// Converts a 2-byte relay slot into a synthetic ULA IPv6 SocketAddr for Quinn.
pub fn relay_addr(slot: u16) -> SocketAddr {
    SocketAddr::V6(SocketAddrV6::new(
        Ipv6Addr::new(0xfd00, 0x5052, 0, 0, 0, 0, 0, slot),
        slot.max(1),
        0,
        0,
    ))
}

/// Extracts the relay slot if `addr` is a synthetic relay ULA address.
pub fn relay_slot(addr: SocketAddr) -> Option<u16> {
    match addr.ip() {
        IpAddr::V6(v6) => {
            let segs = v6.segments();
            if segs[0] == 0xfd00 && segs[1] == 0x5052 && segs[2..7] == [0, 0, 0, 0, 0] {
                Some(segs[7])
            } else {
                None
            }
        }
        _ => None,
    }
}

struct RelayInbox {
    queue: VecDeque<(u16, Vec<u8>)>,
    waker: Option<Waker>,
}

/// Handle used by the Cloudflare WSS relay loop to inject incoming packets and read outgoing ones.
#[derive(Clone)]
pub struct RelayBridge {
    inbox: Arc<Mutex<RelayInbox>>,
    out_tx: mpsc::UnboundedSender<(u16, Vec<u8>)>,
}

impl RelayBridge {
    pub fn push_incoming(&self, slot: u16, packet: Vec<u8>) {
        let mut g = self.inbox.lock().unwrap();
        if g.queue.len() < 1024 {
            g.queue.push_back((slot, packet));
        }
        if let Some(w) = g.waker.take() {
            w.wake();
        }
    }
}

pub struct MultiPathSocket {
    udp: Arc<UdpSocket>,
    relay_inbox: Arc<Mutex<RelayInbox>>,
    relay_out: mpsc::UnboundedSender<(u16, Vec<u8>)>,
}

impl MultiPathSocket {
    pub fn new(udp: UdpSocket) -> (Self, RelayBridge, mpsc::UnboundedReceiver<(u16, Vec<u8>)>) {
        let (out_tx, out_rx) = mpsc::unbounded_channel();
        let inbox = Arc::new(Mutex::new(RelayInbox {
            queue: VecDeque::new(),
            waker: None,
        }));
        let bridge = RelayBridge {
            inbox: inbox.clone(),
            out_tx: out_tx.clone(),
        };
        let sock = Self {
            udp: Arc::new(udp),
            relay_inbox: inbox,
            relay_out: out_tx,
        };
        (sock, bridge, out_rx)
    }
}

impl fmt::Debug for MultiPathSocket {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("MultiPathSocket")
            .field("local_addr", &self.udp.local_addr())
            .finish()
    }
}

#[derive(Debug)]
struct MultiPathPoller {
    udp: Arc<UdpSocket>,
}

impl UdpPoller for MultiPathPoller {
    fn poll_writable(self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        self.udp.poll_send_ready(cx)
    }
}

impl AsyncUdpSocket for MultiPathSocket {
    fn create_io_poller(self: Arc<Self>) -> Pin<Box<dyn UdpPoller>> {
        Box::pin(MultiPathPoller { udp: self.udp.clone() })
    }

    fn try_send(&self, transmit: &Transmit) -> io::Result<()> {
        if let Some(slot) = relay_slot(transmit.destination) {
            let _ = self.relay_out.send((slot, transmit.contents.to_vec()));
            return Ok(());
        }
        self.udp.try_send_to(transmit.contents, transmit.destination).map(|_| ())
    }

    fn poll_recv(
        &self,
        cx: &mut Context<'_>,
        bufs: &mut [io::IoSliceMut<'_>],
        meta: &mut [RecvMeta],
    ) -> Poll<io::Result<usize>> {
        // 1. Drain any pending relay datagrams first.
        {
            let mut g = self.relay_inbox.lock().unwrap();
            if let Some((slot, pkt)) = g.queue.pop_front() {
                if !bufs.is_empty() && !meta.is_empty() {
                    let n = pkt.len().min(bufs[0].len());
                    bufs[0][..n].copy_from_slice(&pkt[..n]);
                    meta[0] = RecvMeta {
                        addr: relay_addr(slot),
                        len: n,
                        stride: n,
                        ecn: None,
                        dst_ip: None,
                    };
                    return Poll::Ready(Ok(1));
                }
            }
            g.waker = Some(cx.waker().clone());
        }

        // 2. Poll real UDP socket.
        let mut read_buf = tokio::io::ReadBuf::new(&mut bufs[0]);
        match self.udp.poll_recv_from(cx, &mut read_buf) {
            Poll::Ready(Ok(addr)) => {
                let n = read_buf.filled().len();
                meta[0] = RecvMeta {
                    addr,
                    len: n,
                    stride: n,
                    ecn: None,
                    dst_ip: None,
                };
                Poll::Ready(Ok(1))
            }
            Poll::Ready(Err(e)) => Poll::Ready(Err(e)),
            Poll::Pending => Poll::Pending,
        }
    }

    fn local_addr(&self) -> io::Result<SocketAddr> {
        self.udp.local_addr()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn relay_addr_roundtrip() {
        let a = relay_addr(42);
        assert_eq!(relay_slot(a), Some(42));
        assert_eq!(relay_slot("127.0.0.1:47800".parse().unwrap()), None);
    }
}
