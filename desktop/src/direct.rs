//! Direct way to the phone over the internet (v1.9), without the relay in between.
//!
//! The relay carries everything over TCP: one lost packet holds up all behind it, and the way
//! through its server is longer. Input goes straight from phone to PC instead when both routers let
//! it: each side finds out how it looks from outside (its global IPv6 address, and with STUN the
//! address its router gives it), they swap that through the relay (sealed), and send to each other
//! at the same time, so both routers take the packets for answers. If it doesn't work, nothing is
//! lost: the relay stays connected. Only while a phone asks for it (UDP type 0x18).

use crate::proto::Reader;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr, SocketAddrV4, SocketAddrV6, ToSocketAddrs, UdpSocket};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

/// Tells anyone who asks their own address as seen from the internet; learns nothing else.
const STUN: &str = "stun.cloudflare.com:3478";
const COOKIE: [u8; 4] = [0x21, 0x12, 0xA4, 0x42];
const MAX: usize = 6;

fn stun_server() -> String {
    if crate::proto::test_port().is_some() {
        return std::env::var("PAIRUP_TEST_STUN").unwrap_or_default();
    }
    STUN.into()
}

fn stun_request(id: &[u8; 12]) -> [u8; 20] {
    let mut m = [0u8; 20];
    m[1] = 1; // binding request, no attributes
    m[4..8].copy_from_slice(&COOKIE);
    m[8..].copy_from_slice(id);
    m
}

/// The address in a STUN answer to `id`.
fn stun_answer(p: &[u8], id: &[u8; 12]) -> Option<SocketAddrV4> {
    if p.len() < 20 || p[..2] != [1, 1] || p[4..8] != COOKIE || p[8..20] != id[..] {
        return None;
    }
    let mut a = &p[20..];
    while a.len() >= 4 {
        let (ty, len) = (u16::from_be_bytes([a[0], a[1]]), u16::from_be_bytes([a[2], a[3]]) as usize);
        let v = a.get(4..4 + len)?;
        if ty == 0x20 && len >= 8 && v[1] == 1 {
            let port = u16::from_be_bytes([v[2] ^ COOKIE[0], v[3] ^ COOKIE[1]]);
            return Some(SocketAddrV4::new(Ipv4Addr::new(v[4] ^ COOKIE[0], v[5] ^ COOKIE[1], v[6] ^ COOKIE[2], v[7] ^ COOKIE[3]), port));
        }
        a = a.get(4 + len.next_multiple_of(4)..)?;
    }
    None
}

pub fn encode(list: &[SocketAddr]) -> Vec<u8> {
    let mut b = vec![list.len() as u8];
    for a in list {
        match a.ip() {
            IpAddr::V4(ip) => {
                b.push(4);
                b.extend(ip.octets());
            }
            IpAddr::V6(ip) => {
                b.push(6);
                b.extend(ip.octets());
            }
        }
        b.extend(a.port().to_le_bytes());
    }
    b
}

pub fn decode(p: &[u8]) -> Vec<SocketAddr> {
    let mut r = Reader::new(p);
    let n = (r.u8().unwrap_or(0) as usize).min(MAX);
    let mut one = || {
        let ip: IpAddr = match r.u8()? {
            4 => <[u8; 4]>::try_from(r.take(4)?).ok()?.into(),
            6 => <[u8; 16]>::try_from(r.take(16)?).ok()?.into(),
            _ => return None,
        };
        Some(SocketAddr::new(ip, r.u16()?))
    };
    (0..n).map_while(|_| one()).filter(|a| a.port() != 0 && !a.ip().is_multicast() && !a.ip().is_unspecified()).collect()
}

/// Not an address of a home network (or of a VPN such as Tailscale).
pub fn is_public(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(i) => !(i.is_private() || i.is_loopback() || i.is_link_local() || (i.octets()[0] == 100 && i.octets()[1] & 0xC0 == 64)),
        IpAddr::V6(i) => i.segments()[0] & 0xE000 == 0x2000,
    }
}

/// This PC's global IPv6 address, if it has one. Connecting a UDP socket sends nothing.
fn own_v6() -> Option<Ipv6Addr> {
    let s = UdpSocket::bind((Ipv6Addr::UNSPECIFIED, 0)).ok()?;
    s.connect((Ipv6Addr::new(0x2606, 0x4700, 0x4700, 0, 0, 0, 0, 0x1111), 53)).ok()?;
    match s.local_addr().ok()?.ip() {
        IpAddr::V6(i) if is_public(i.into()) => Some(i),
        _ => None,
    }
}

#[derive(Default)]
pub struct Direct {
    v6: Option<Arc<UdpSocket>>,
    tried_v6: bool,
    server: Arc<Mutex<Option<SocketAddr>>>,
    looked_up: Option<Instant>,
    id: [u8; 12],
    asked: Option<Instant>,
    mapped: Option<(SocketAddrV4, Instant)>,
    /// A phone asked for it since the start: strangers' packets may get through to this PC now.
    pub used: bool,
}

impl Direct {
    pub fn send_v6(&self, data: &[u8], to: SocketAddr) {
        if let Some(s) = &self.v6 {
            let _ = s.send_to(data, to);
        }
    }

    /// Finds out this PC's addresses (the outside one arrives a moment later; the phone asks
    /// several times) and returns those known now. `got` takes packets that come in over IPv6.
    pub fn candidates(&mut self, sock: &UdpSocket, got: impl Fn(SocketAddr, &[u8]) + Send + 'static) -> Vec<SocketAddr> {
        self.used = true;
        if !self.tried_v6 {
            self.tried_v6 = true;
            // Rust's std makes IPv6 sockets v6-only on Windows, so this doesn't clash with IPv4.
            self.v6 = UdpSocket::bind((Ipv6Addr::UNSPECIFIED, crate::proto::port())).ok().map(Arc::new);
            if let Some(s) = self.v6.clone() {
                let _ = std::thread::Builder::new().name("net-v6".into()).spawn(move || {
                    let mut b = [0u8; 4096];
                    loop {
                        match s.recv_from(&mut b) {
                            Ok((n, a)) => got(a, &b[..n]),
                            // Windows reports an unreachable phone here; a dead socket must not spin.
                            Err(_) => std::thread::sleep(Duration::from_millis(20)),
                        }
                    }
                });
            }
        }
        self.ask_stun(sock);
        let mut out = Vec::new();
        if self.v6.is_some() {
            if let Some(ip) = own_v6() {
                out.push(SocketAddr::V6(SocketAddrV6::new(ip, crate::proto::port(), 0, 0)));
            }
        }
        if let Some((a, _)) = self.mapped {
            out.push(SocketAddr::V4(a));
        }
        out
    }

    fn ask_stun(&mut self, sock: &UdpSocket) {
        // Routers forget an unused address after 30 s or more.
        if self.mapped.is_some_and(|m| m.1.elapsed() < Duration::from_secs(20)) {
            return;
        }
        let server = *self.server.lock().unwrap();
        if self.looked_up.is_none_or(|t| t.elapsed() > Duration::from_secs(if server.is_some() { 3600 } else { 10 })) {
            self.looked_up = Some(Instant::now());
            let to = self.server.clone();
            let _ = std::thread::Builder::new().name("stun-dns".into()).spawn(move || {
                let a = stun_server().to_socket_addrs().ok().and_then(|mut l| l.find(|a| a.is_ipv4()));
                if a.is_some() {
                    *to.lock().unwrap() = a;
                }
            });
        }
        if let Some(server) = server {
            if self.asked.is_none_or(|t| t.elapsed() > Duration::from_secs(5)) {
                crate::config::random_bytes(&mut self.id);
            }
            self.asked = Some(Instant::now());
            let _ = sock.send_to(&stun_request(&self.id), server);
        }
    }

    /// True if the packet was a STUN answer.
    pub fn stun(&mut self, p: &[u8], from: SocketAddr) -> bool {
        if p.len() < 20 || p[4..8] != COOKIE || Some(from) != *self.server.lock().unwrap() {
            return false;
        }
        if let Some(a) = stun_answer(p, &self.id) {
            self.mapped = Some((a, Instant::now()));
        }
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn addresses_round_trip() {
        let l: Vec<SocketAddr> = vec!["1.2.3.4:5678".parse().unwrap(), "[2001:db8::1]:47800".parse().unwrap()];
        assert_eq!(decode(&encode(&l)), l);
        assert_eq!(decode(&encode(&l)[..10]), l[..1]);
        assert!(decode(&[]).is_empty() && decode(&[200, 9]).is_empty());
        assert!(decode(&encode(&["224.0.0.1:5".parse().unwrap()])).is_empty());
    }

    #[test]
    fn reads_stun() {
        let id = [7u8; 12];
        let mut p = vec![1, 1, 0, 20];
        p.extend(COOKIE);
        p.extend(id);
        p.extend([0x80, 0x22, 0, 3, b'a', b'b', b'c', 0]); // another attribute, padded
        p.extend([0, 0x20, 0, 8, 0, 1, 0x12 ^ 0x21, 0x34 ^ 0x12, 9 ^ 0x21, 8 ^ 0x12, 7 ^ 0xA4, 6 ^ 0x42]);
        assert_eq!(stun_answer(&p, &id), Some("9.8.7.6:4660".parse().unwrap()));
        assert_eq!(stun_answer(&p, &[8; 12]), None);
        for n in 0..p.len() {
            assert_eq!(stun_answer(&p[..n], &id), None);
        }
    }

    #[test]
    fn home_and_internet() {
        for a in ["192.168.1.2", "10.0.0.1", "127.0.0.1", "169.254.1.1", "100.100.1.1", "fe80::1", "fd00::1", "::1"] {
            assert!(!is_public(a.parse().unwrap()), "{a}");
        }
        assert!(is_public("49.37.1.1".parse().unwrap()) && is_public("2405:201::1".parse().unwrap()));
    }
}
