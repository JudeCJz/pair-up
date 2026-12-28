//! TLS 1.3 mutual raw public key identity (Ed25519) + PIN/QR pairing rate limiter.
//! Provides per-session Perfect Forward Secrecy (ECDHE) and counter-based nonces via QUIC/TLS 1.3.

use crate::proto::{MAX_PAIR_ATTEMPTS, PAIR_LOCKOUT_SECS};
use rcgen::{CertificateParams, KeyPair, PKCS_ED25519};
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::crypto::{verify_tls12_signature, verify_tls13_signature, CryptoProvider};
use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer, ServerName, UnixTime};
use rustls::server::danger::{ClientCertVerified, ClientCertVerifier};
use rustls::{DigitallySignedStruct, DistinguishedName, Error, SignatureScheme};
use std::collections::HashSet;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

/// Ed25519 identity (PKCS#8 private key + self-signed X.509 wrapper for TLS 1.3 RPK/mutual auth).
#[derive(Clone)]
pub struct NodeIdentity {
    pub public_key: [u8; 32],
    pub pkcs8_der: Vec<u8>,
    pub cert_der: Vec<u8>,
}

impl NodeIdentity {
    pub fn generate() -> Result<Self, String> {
        let kp = KeyPair::generate_for(&PKCS_ED25519).map_err(|e| e.to_string())?;
        Self::from_keypair(kp)
    }

    pub fn from_pkcs8(pkcs8_der: &[u8]) -> Result<Self, String> {
        let kp = KeyPair::try_from(pkcs8_der).map_err(|e| e.to_string())?;
        Self::from_keypair(kp)
    }

    fn from_keypair(kp: KeyPair) -> Result<Self, String> {
        let raw = kp.public_key_raw();
        let public_key: [u8; 32] = raw.try_into().map_err(|_| "invalid Ed25519 public key length")?;
        let params = CertificateParams::new(vec!["pairup.local".to_string()]).map_err(|e| e.to_string())?;
        let cert = params.self_signed(&kp).map_err(|e| e.to_string())?;
        Ok(Self {
            public_key,
            pkcs8_der: kp.serialize_der(),
            cert_der: cert.der().to_vec(),
        })
    }

    pub fn cert_chain(&self) -> Vec<CertificateDer<'static>> {
        vec![CertificateDer::from(self.cert_der.clone())]
    }

    pub fn private_key(&self) -> PrivateKeyDer<'static> {
        PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(self.pkcs8_der.clone()))
    }
}

/// Extracts the raw 32-byte Ed25519 public key from a self-signed Ed25519 X.509 certificate.
pub fn extract_ed25519_pubkey(cert_der: &[u8]) -> Option<[u8; 32]> {
    // Ed25519 SPKI prefix in DER is 12 bytes: 30 2A 30 05 06 03 2B 65 70 03 21 00
    const SPKI_PREFIX: &[u8] = &[0x30, 0x2A, 0x30, 0x05, 0x06, 0x03, 0x2B, 0x65, 0x70, 0x03, 0x21, 0x00];
    let pos = cert_der.windows(SPKI_PREFIX.len()).position(|w| w == SPKI_PREFIX)?;
    let start = pos + SPKI_PREFIX.len();
    let slice = cert_der.get(start..start + 32)?;
    slice.try_into().ok()
}

/// Verifies that the peer's certificate carries an expected/trusted 32-byte Ed25519 public key
/// and validates the TLS 1.3 handshake signature against it.
#[derive(Debug)]
pub struct PinnedPubKeyVerifier {
    allowed: Arc<Mutex<HashSet<[u8; 32]>>>,
    provider: Arc<CryptoProvider>,
    allow_any_during_pairing: bool,
}

impl PinnedPubKeyVerifier {
    pub fn new(allowed: Arc<Mutex<HashSet<[u8; 32]>>>, allow_any_during_pairing: bool) -> Self {
        Self {
            allowed,
            provider: Arc::new(rustls::crypto::ring::default_provider()),
            allow_any_during_pairing,
        }
    }

    fn check_cert(&self, end_entity: &CertificateDer<'_>) -> Result<(), Error> {
        let pk = extract_ed25519_pubkey(end_entity.as_ref())
            .ok_or_else(|| Error::General("missing Ed25519 SPKI".into()))?;
        if self.allow_any_during_pairing {
            return Ok(());
        }
        let g = self.allowed.lock().unwrap();
        if g.contains(&pk) {
            Ok(())
        } else {
            Err(Error::General("untrusted peer public key".into()))
        }
    }
}

impl ServerCertVerifier for PinnedPubKeyVerifier {
    fn verify_server_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _server_name: &ServerName<'_>,
        _ocsp_response: &[u8],
        _now: UnixTime,
    ) -> Result<ServerCertVerified, Error> {
        self.check_cert(end_entity)?;
        Ok(ServerCertVerified::assertion())
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, Error> {
        verify_tls12_signature(message, cert, dss, &self.provider.signature_verification_algorithms)
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, Error> {
        verify_tls13_signature(message, cert, dss, &self.provider.signature_verification_algorithms)
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.provider.signature_verification_algorithms.supported_schemes()
    }
}

impl ClientCertVerifier for PinnedPubKeyVerifier {
    fn root_hint_subjects(&self) -> &[DistinguishedName] {
        &[]
    }

    fn verify_client_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _now: UnixTime,
    ) -> Result<ClientCertVerified, Error> {
        self.check_cert(end_entity)?;
        Ok(ClientCertVerified::assertion())
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, Error> {
        verify_tls12_signature(message, cert, dss, &self.provider.signature_verification_algorithms)
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, Error> {
        verify_tls13_signature(message, cert, dss, &self.provider.signature_verification_algorithms)
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.provider.signature_verification_algorithms.supported_schemes()
    }
}

/// Pairing rate limiter: 5 failed attempts trigger a 60-second lockout.
#[derive(Default)]
pub struct PairingGate {
    fails: u32,
    locked_until: Option<Instant>,
}

impl PairingGate {
    pub fn check_pin(&mut self, expected_pin: &str, attempt: &str, now: Instant) -> Result<(), Duration> {
        if let Some(until) = self.locked_until {
            if now < until {
                return Err(until.duration_since(now));
            }
            self.locked_until = None;
            self.fails = 0;
        }
        if !expected_pin.is_empty() && expected_pin == attempt {
            self.fails = 0;
            Ok(())
        } else {
            self.fails += 1;
            if self.fails >= MAX_PAIR_ATTEMPTS {
                let d = Duration::from_secs(PAIR_LOCKOUT_SECS);
                self.locked_until = Some(now + d);
                Err(d)
            } else {
                Err(Duration::ZERO)
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ed25519_identity_and_pin_lockout() {
        let id = NodeIdentity::generate().expect("generate id");
        assert_eq!(extract_ed25519_pubkey(&id.cert_der), Some(id.public_key));

        let mut gate = PairingGate::default();
        let t0 = Instant::now();
        for i in 0..4 {
            assert_eq!(gate.check_pin("1234", "0000", t0 + Duration::from_secs(i)), Err(Duration::ZERO));
        }
        // 5th failure triggers 60s lockout
        let err = gate.check_pin("1234", "0000", t0 + Duration::from_secs(5)).unwrap_err();
        assert_eq!(err, Duration::from_secs(60));
        // Even the right PIN is rejected during lockout
        assert!(gate.check_pin("1234", "1234", t0 + Duration::from_secs(10)).is_err());
        // After 60s lockout expires, right PIN succeeds
        assert!(gate.check_pin("1234", "1234", t0 + Duration::from_secs(66)).is_ok());
    }
}
