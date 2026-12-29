//! QUIC transport (Protocol v3) using `quinn` with RFC 9221 Unreliable Datagrams,
//! TLS 1.3 mutual Ed25519 authentication, BBR congestion control, and connection migration.

use crate::identity::{NodeIdentity, PinnedPubKeyVerifier};
use crate::multipath::{MultiPathSocket, RelayBridge};
use crate::proto::ALPN_V3;
use quinn::congestion::BbrConfig;
use quinn::crypto::rustls::{QuicClientConfig, QuicServerConfig};
use quinn::{ClientConfig, Connection, Endpoint, EndpointConfig, ServerConfig, TransportConfig};
use std::collections::HashSet;
use std::net::SocketAddr;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::net::UdpSocket;
use tokio::sync::mpsc;

pub fn build_transport_config() -> TransportConfig {
    let mut cfg = TransportConfig::default();
    cfg.max_idle_timeout(Some(Duration::from_secs(15).try_into().unwrap()));
    cfg.keep_alive_interval(Some(Duration::from_secs(3)));
    cfg.datagram_receive_buffer_size(Some(2 * 1024 * 1024));
    cfg.datagram_send_buffer_size(1024 * 1024);
    cfg.congestion_controller_factory(Arc::new(BbrConfig::default()));
    cfg
}

pub fn build_server_config(
    id: &NodeIdentity,
    allowed: Arc<Mutex<HashSet<[u8; 32]>>>,
    allow_any_during_pairing: bool,
) -> Result<ServerConfig, String> {
    let verifier = Arc::new(PinnedPubKeyVerifier::new(allowed, allow_any_during_pairing));
    let mut tls = rustls::ServerConfig::builder_with_provider(Arc::new(rustls::crypto::ring::default_provider()))
        .with_protocol_versions(&[&rustls::version::TLS13])
        .map_err(|e| e.to_string())?
        .with_client_cert_verifier(verifier)
        .with_single_cert(id.cert_chain(), id.private_key())
        .map_err(|e| e.to_string())?;
    tls.alpn_protocols = vec![ALPN_V3.to_vec()];
    let quic_tls = QuicServerConfig::try_from(tls).map_err(|e| e.to_string())?;
    let mut sc = ServerConfig::with_crypto(Arc::new(quic_tls));
    sc.transport_config(Arc::new(build_transport_config()));
    Ok(sc)
}

pub fn build_client_config(
    id: &NodeIdentity,
    allowed: Arc<Mutex<HashSet<[u8; 32]>>>,
    allow_any_during_pairing: bool,
) -> Result<ClientConfig, String> {
    let verifier = Arc::new(PinnedPubKeyVerifier::new(allowed, allow_any_during_pairing));
    let mut tls = rustls::ClientConfig::builder_with_provider(Arc::new(rustls::crypto::ring::default_provider()))
        .with_protocol_versions(&[&rustls::version::TLS13])
        .map_err(|e| e.to_string())?
        .dangerous()
        .with_custom_certificate_verifier(verifier)
        .with_client_auth_cert(id.cert_chain(), id.private_key())
        .map_err(|e| e.to_string())?;
    tls.alpn_protocols = vec![ALPN_V3.to_vec()];
    let quic_tls = QuicClientConfig::try_from(tls).map_err(|e| e.to_string())?;
    let mut cc = ClientConfig::new(Arc::new(quic_tls));
    cc.transport_config(Arc::new(build_transport_config()));
    Ok(cc)
}

pub struct QuicNode {
    pub endpoint: Endpoint,
    pub relay_bridge: RelayBridge,
    pub relay_out_rx: Option<mpsc::UnboundedReceiver<(u16, Vec<u8>)>>,
}

impl QuicNode {
    pub async fn bind_server(
        bind_addr: SocketAddr,
        id: &NodeIdentity,
        allowed: Arc<Mutex<HashSet<[u8; 32]>>>,
        allow_any_during_pairing: bool,
    ) -> Result<Self, String> {
        let udp = UdpSocket::bind(bind_addr).await.map_err(|e| e.to_string())?;
        let (sock, relay_bridge, out_rx) = MultiPathSocket::new(udp);
        let sc = build_server_config(id, allowed, allow_any_during_pairing)?;
        let endpoint = Endpoint::new_with_abstract_socket(
            EndpointConfig::default(),
            Some(sc),
            Arc::new(sock),
            Arc::new(quinn::TokioRuntime),
        )
        .map_err(|e| e.to_string())?;
        Ok(Self {
            endpoint,
            relay_bridge,
            relay_out_rx: Some(out_rx),
        })
    }

    pub async fn bind_client(
        bind_addr: SocketAddr,
        id: &NodeIdentity,
        allowed: Arc<Mutex<HashSet<[u8; 32]>>>,
        allow_any_during_pairing: bool,
    ) -> Result<Self, String> {
        let udp = UdpSocket::bind(bind_addr).await.map_err(|e| e.to_string())?;
        let (sock, relay_bridge, out_rx) = MultiPathSocket::new(udp);
        let cc = build_client_config(id, allowed, allow_any_during_pairing)?;
        let mut endpoint = Endpoint::new_with_abstract_socket(
            EndpointConfig::default(),
            None,
            Arc::new(sock),
            Arc::new(quinn::TokioRuntime),
        )
        .map_err(|e| e.to_string())?;
        endpoint.set_default_client_config(cc);
        Ok(Self {
            endpoint,
            relay_bridge,
            relay_out_rx: Some(out_rx),
        })
    }

    pub async fn connect(&self, addr: SocketAddr) -> Result<Connection, String> {
        self.endpoint
            .connect(addr, "pairup.local")
            .map_err(|e| e.to_string())?
            .await
            .map_err(|e| e.to_string())
    }
}

/// UniFFI-exported Core Peer handle for Android Kotlin.
#[derive(uniffi::Object)]
pub struct PairUpCore {
    runtime: tokio::runtime::Runtime,
    identity: NodeIdentity,
    allowed: Arc<Mutex<HashSet<[u8; 32]>>>,
}

#[uniffi::export]
impl PairUpCore {
    #[uniffi::constructor]
    pub fn new(pkcs8_der: Vec<u8>) -> Result<Self, CoreError> {
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .enable_all()
            .build()
            .map_err(|e| CoreError::Io(e.to_string()))?;
        let identity = if pkcs8_der.is_empty() {
            NodeIdentity::generate().map_err(CoreError::Crypto)?
        } else {
            NodeIdentity::from_pkcs8(&pkcs8_der).map_err(CoreError::Crypto)?
        };
        Ok(Self {
            runtime,
            identity,
            allowed: Arc::new(Mutex::new(HashSet::new())),
        })
    }

    pub fn public_key(&self) -> Vec<u8> {
        self.identity.public_key.to_vec()
    }

    pub fn pkcs8_der(&self) -> Vec<u8> {
        self.identity.pkcs8_der.clone()
    }

    pub fn trust_peer(&self, pubkey: Vec<u8>) -> Result<(), CoreError> {
        let pk: [u8; 32] = pubkey
            .try_into()
            .map_err(|_| CoreError::Crypto("expected 32-byte Ed25519 key".into()))?;
        self.allowed.lock().unwrap().insert(pk);
        Ok(())
    }

    pub fn ping_rtt_test(&self, host_port: String) -> Result<u32, CoreError> {
        let addr: SocketAddr = host_port.parse().map_err(|_| CoreError::Io("invalid addr".into()))?;
        let id = self.identity.clone();
        let allowed = self.allowed.clone();
        self.runtime.block_on(async move {
            let client = QuicNode::bind_client("0.0.0.0:0".parse().unwrap(), &id, allowed, false)
                .await
                .map_err(CoreError::Io)?;
            let t0 = std::time::Instant::now();
            let conn = client.connect(addr).await.map_err(CoreError::Io)?;
            let rtt = t0.elapsed().as_millis() as u32;
            conn.close(0u32.into(), b"bye");
            Ok(rtt)
        })
    }
}

#[derive(Debug, uniffi::Error)]
pub enum CoreError {
    Io(String),
    Crypto(String),
}

impl std::fmt::Display for CoreError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Io(s) | Self::Crypto(s) => f.write_str(s),
        }
    }
}

impl std::error::Error for CoreError {}

#[cfg(test)]
mod tests {
    use super::*;
    use bytes::Bytes;

    #[tokio::test]
    async fn quic_mutual_auth_datagram_and_migration() {
        let server_id = NodeIdentity::generate().unwrap();
        let client_id = NodeIdentity::generate().unwrap();
        let untrusted_id = NodeIdentity::generate().unwrap();

        let srv_allowed = Arc::new(Mutex::new(HashSet::from([client_id.public_key])));
        let cli_allowed = Arc::new(Mutex::new(HashSet::from([server_id.public_key])));

        let srv = QuicNode::bind_server("127.0.0.1:0".parse().unwrap(), &server_id, srv_allowed, false)
            .await
            .unwrap();
        let srv_addr = srv.endpoint.local_addr().unwrap();

        let accept_task = tokio::spawn(async move {
            loop {
                let incoming = srv.endpoint.accept().await.unwrap();
                if let Ok(conn) = incoming.await {
                    let dg = conn.read_datagram().await.unwrap();
                    conn.send_datagram(dg).unwrap();
                    let (mut send, mut recv) = conn.accept_bi().await.unwrap();
                    let msg = recv.read_to_end(1024).await.unwrap();
                    send.write_all(&msg).await.unwrap();
                    send.finish().unwrap();
                    return conn;
                }
            }
        });

        // Untrusted client must be rejected by the server's ClientCertVerifier
        let bad = QuicNode::bind_client("127.0.0.1:0".parse().unwrap(), &untrusted_id, cli_allowed.clone(), false)
            .await
            .unwrap();
        if let Ok(bad_conn) = bad.connect(srv_addr).await {
            let reason = bad_conn.closed().await;
            assert!(!matches!(reason, quinn::ConnectionError::LocallyClosed));
        }

        // Trusted client connects, exchanges datagram & stream, and migrates to a new socket
        let cli = QuicNode::bind_client("127.0.0.1:0".parse().unwrap(), &client_id, cli_allowed, false)
            .await
            .unwrap();
        let conn = cli.connect(srv_addr).await.unwrap();
        conn.send_datagram(Bytes::from_static(b"\x16hello")).unwrap();
        assert_eq!(conn.read_datagram().await.unwrap(), Bytes::from_static(b"\x16hello"));

        // Rebind client endpoint to a new local port (simulating Wi-Fi -> 5G migration)
        let new_udp = std::net::UdpSocket::bind("127.0.0.1:0").unwrap();
        cli.endpoint.rebind(new_udp).unwrap();

        let (mut send, mut recv) = conn.open_bi().await.unwrap();
        send.write_all(b"migrated-stream").await.unwrap();
        send.finish().unwrap();
        let echoed = recv.read_to_end(1024).await.unwrap();
        assert_eq!(echoed, b"migrated-stream");

        let _srv_conn = accept_task.await.unwrap();
    }
}
