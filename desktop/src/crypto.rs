//! Encryption for everything after pairing.
//!
//! Pairing: phone and PC each make a one-time P-256 key pair and swap public keys (ECDH), so the
//! shared key never travels over the network. key = SHA-256(shared secret || "pcremote v2").
//! Every later packet / stream frame is AES-256-GCM: confidential AND tamper-evident.

use aes_gcm::aead::{Aead, Payload};
use aes_gcm::{Aes256Gcm, KeyInit, Nonce};
use sha2::{Digest, Sha256};

#[derive(Clone)]
pub struct Cipher(Aes256Gcm);

impl Cipher {
    pub fn new(key: &[u8; 32]) -> Cipher {
        Cipher(Aes256Gcm::new_from_slice(key).expect("32-byte key"))
    }

    /// nonce(12) || ciphertext+tag. A fresh random nonce per message.
    pub fn seal(&self, aad: &[u8], plain: &[u8]) -> Vec<u8> {
        let mut n = [0u8; 12];
        let _ = getrandom::fill(&mut n);
        let ct = self.0.encrypt(&Nonce::from(n), Payload { msg: plain, aad }).expect("encrypt");
        let mut out = Vec::with_capacity(12 + ct.len());
        out.extend_from_slice(&n);
        out.extend_from_slice(&ct);
        out
    }

    /// None if the data was altered, sealed with another key, or for another purpose (aad).
    pub fn open(&self, aad: &[u8], data: &[u8]) -> Option<Vec<u8>> {
        if data.len() < 12 + 16 {
            return None;
        }
        let n: [u8; 12] = data[..12].try_into().ok()?;
        self.0.decrypt(&Nonce::from(n), Payload { msg: &data[12..], aad }).ok()
    }
}

/// One-time key pair for a single pairing attempt.
pub struct Ephemeral {
    secret: p256::SecretKey,
}

impl Ephemeral {
    pub fn new() -> Ephemeral {
        loop {
            let mut b = [0u8; 32];
            let _ = getrandom::fill(&mut b);
            if let Ok(secret) = p256::SecretKey::from_slice(&b) {
                return Ephemeral { secret };
            }
        }
    }

    /// Uncompressed SEC1 point (65 bytes): what Android's ECPublicKey gives too.
    pub fn public_bytes(&self) -> Vec<u8> {
        self.secret.public_key().to_sec1_bytes().into_vec()
    }

    pub fn shared_key(&self, peer: &[u8]) -> Option<[u8; 32]> {
        let pk = p256::PublicKey::from_sec1_bytes(peer).ok()?;
        let ss = p256::ecdh::diffie_hellman(self.secret.to_nonzero_scalar(), pk.as_affine());
        let mut h = Sha256::new();
        h.update(ss.raw_secret_bytes());
        h.update(b"pcremote v2");
        Some(h.finalize().into())
    }
}

pub fn hex(b: &[u8]) -> String {
    b.iter().map(|x| format!("{x:02x}")).collect()
}

pub fn unhex32(s: &str) -> Option<[u8; 32]> {
    if s.len() != 64 {
        return None;
    }
    let mut out = [0u8; 32];
    for (i, o) in out.iter_mut().enumerate() {
        *o = u8::from_str_radix(&s[i * 2..i * 2 + 2], 16).ok()?;
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn ecdh_and_aead_roundtrip() {
        let a = Ephemeral::new();
        let b = Ephemeral::new();
        assert_eq!(a.public_bytes().len(), 65);
        let ka = a.shared_key(&b.public_bytes()).unwrap();
        let kb = b.shared_key(&a.public_bytes()).unwrap();
        assert_eq!(ka, kb);
        let c = Cipher::new(&ka);
        let sealed = c.seal(b"hdr", b"hello");
        assert_eq!(c.open(b"hdr", &sealed).unwrap(), b"hello");
        assert!(c.open(b"other", &sealed).is_none());
        let mut bad = sealed.clone();
        bad[20] ^= 1;
        assert!(c.open(b"hdr", &bad).is_none());
    }
}
