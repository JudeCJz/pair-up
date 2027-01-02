//! NectarLink-style biometric unlock: DPAPI-protected enrolled phone EC P-256 keys,
//! one-time challenge generation, and ECDSA P-256 signature verification.
//!
//! Wire format (see PROTOCOL.md):
//! - Signed digest: SHA-256("pairup-unlock-v1" || session_id_le(8) || nonce(32))
//! - Phone signs with a StrongBox/TEE EC P-256 key gated by BIOMETRIC_STRONG + CryptoObject.
//! - PC stores only the phone's 65-byte SEC1 uncompressed public key (never the phone's key
//!   or the user's raw password on the phone).

use p256::ecdsa::{signature::Verifier, DerSignature, VerifyingKey};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant};

pub const DOMAIN_TAG: &[u8] = b"pairup-unlock-v1";
pub const CHALLENGE_NONCE_LEN: usize = 32;
pub const CHALLENGE_TTL: Duration = Duration::from_secs(45);
pub const PUBKEY_SEC1_LEN: usize = 65;

/// UNLOCK_ENROLL_REPLY status codes.
pub const ENROLL_OK: u8 = 0;
pub const ENROLL_NOT_LOCAL: u8 = 1;
pub const ENROLL_FAILED: u8 = 2;

/// UNLOCK_RESPONSE status codes.
pub const RESP_SIGNED: u8 = 0;
pub const RESP_CANCELLED: u8 = 1;
pub const RESP_FAILED: u8 = 2;

#[derive(Clone, Debug)]
pub struct EnrolledKey {
    pub token: u64,
    pub pubkey_sec1: [u8; PUBKEY_SEC1_LEN],
    pub label: String,
    pub windows_user: String,
}

#[derive(Clone, Debug)]
pub struct PendingChallenge {
    pub session_id: u64,
    pub token: u64,
    pub nonce: [u8; CHALLENGE_NONCE_LEN],
    pub created_at: Instant,
    pub state: ChallengeState,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum ChallengeState {
    Waiting,
    Verified,
    Cancelled,
    Failed,
}

static CHALLENGES: OnceLock<Mutex<HashMap<u64, PendingChallenge>>> = OnceLock::new();

fn challenges() -> &'static Mutex<HashMap<u64, PendingChallenge>> {
    CHALLENGES.get_or_init(|| Mutex::new(HashMap::new()))
}

fn store_path() -> Option<PathBuf> {
    let base = std::env::var_os("APPDATA")?;
    Some(PathBuf::from(base).join("PairUp").join("unlock_keys.txt"))
}

/// Computes SHA-256("pairup-unlock-v1" || session_id_le || nonce).
pub fn challenge_digest(session_id: u64, nonce: &[u8; CHALLENGE_NONCE_LEN]) -> [u8; 32] {
    let mut h = Sha256::new();
    h.update(DOMAIN_TAG);
    h.update(session_id.to_le_bytes());
    h.update(nonce);
    let out = h.finalize();
    let mut digest = [0u8; 32];
    digest.copy_from_slice(&out);
    digest
}

/// Verifies a DER-encoded ECDSA P-256 signature over the challenge digest.
pub fn verify_signature(pubkey_sec1: &[u8], session_id: u64, nonce: &[u8; CHALLENGE_NONCE_LEN], der_sig: &[u8]) -> bool {
    if pubkey_sec1.len() != PUBKEY_SEC1_LEN || pubkey_sec1[0] != 0x04 {
        return false;
    }
    let Ok(vk) = VerifyingKey::from_sec1_bytes(pubkey_sec1) else {
        return false;
    };
    let Ok(sig) = DerSignature::from_bytes(der_sig) else {
        return false;
    };
    let digest = challenge_digest(session_id, nonce);
    // Phone signs with SHA256withECDSA over the raw domain-separated message OR prehashed digest.
    // We match Android's Signature.getInstance("SHA256withECDSA").update(domain || session_id_le || nonce).
    let mut msg = Vec::with_capacity(DOMAIN_TAG.len() + 8 + CHALLENGE_NONCE_LEN);
    msg.extend_from_slice(DOMAIN_TAG);
    msg.extend_from_slice(&session_id.to_le_bytes());
    msg.extend_from_slice(nonce);
    let _ = digest; // reserved for fixed-digest verification helpers
    vk.verify(&msg, &sig).is_ok()
}

/// Builds the exact raw message bytes that Android's `SHA256withECDSA` signs.
pub fn challenge_message(session_id: u64, nonce: &[u8; CHALLENGE_NONCE_LEN]) -> Vec<u8> {
    let mut msg = Vec::with_capacity(DOMAIN_TAG.len() + 8 + CHALLENGE_NONCE_LEN);
    msg.extend_from_slice(DOMAIN_TAG);
    msg.extend_from_slice(&session_id.to_le_bytes());
    msg.extend_from_slice(nonce);
    msg
}

/// Creates a fresh one-time challenge for a paired device `token`.
pub fn create_challenge(token: u64) -> PendingChallenge {
    let mut nonce = [0u8; CHALLENGE_NONCE_LEN];
    let _ = getrandom::fill(&mut nonce);
    let session_id = crate::config::random_u64().max(1);
    let ch = PendingChallenge {
        session_id,
        token,
        nonce,
        created_at: Instant::now(),
        state: ChallengeState::Waiting,
    };
    let mut map = challenges().lock().unwrap_or_else(|e| e.into_inner());
    map.retain(|_, c| c.created_at.elapsed() < CHALLENGE_TTL);
    map.insert(session_id, ch.clone());
    ch
}

/// Checks the current status of a pending challenge.
pub fn challenge_state(session_id: u64) -> ChallengeState {
    let mut map = challenges().lock().unwrap_or_else(|e| e.into_inner());
    let Some(ch) = map.get(&session_id) else {
        return ChallengeState::Failed;
    };
    if ch.created_at.elapsed() >= CHALLENGE_TTL && ch.state == ChallengeState::Waiting {
        map.remove(&session_id);
        return ChallengeState::Failed;
    }
    ch.state.clone()
}

/// Validates and records a phone's `UNLOCK_RESPONSE`. Returns the resulting status byte.
pub fn handle_response(token: u64, session_id: u64, status: u8, der_sig: &[u8]) -> u8 {
    let mut map = challenges().lock().unwrap_or_else(|e| e.into_inner());
    let Some(ch) = map.get_mut(&session_id) else {
        return RESP_FAILED;
    };
    if ch.token != token || ch.created_at.elapsed() >= CHALLENGE_TTL || ch.state != ChallengeState::Waiting {
        return RESP_FAILED;
    }
    match status {
        RESP_CANCELLED => {
            ch.state = ChallengeState::Cancelled;
            RESP_CANCELLED
        }
        RESP_SIGNED => {
            let Some(enrolled) = find_key(token) else {
                ch.state = ChallengeState::Failed;
                return RESP_FAILED;
            };
            if verify_signature(&enrolled.pubkey_sec1, session_id, &ch.nonce, der_sig) {
                ch.state = ChallengeState::Verified;
                crate::unlock::record_attempt(token, crate::unlock::ST_OK);
                RESP_SIGNED
            } else {
                ch.state = ChallengeState::Failed;
                crate::unlock::record_attempt(token, crate::unlock::ST_FAILED);
                RESP_FAILED
            }
        }
        _ => {
            ch.state = ChallengeState::Failed;
            RESP_FAILED
        }
    }
}

/// Loads all enrolled unlock keys for the current Windows user.
pub fn load_keys() -> Vec<EnrolledKey> {
    let Some(path) = store_path() else { return Vec::new() };
    let Ok(text) = std::fs::read_to_string(path) else { return Vec::new() };
    let mut out = Vec::new();
    for line in text.lines() {
        let mut parts = line.splitn(4, '\t');
        let (Some(tok_s), Some(enc_pk), Some(user), Some(label)) = (parts.next(), parts.next(), parts.next(), parts.next()) else {
            continue;
        };
        let Ok(token) = tok_s.parse::<u64>() else { continue };
        let Some(pk_bytes) = crate::dpapi::unprotect_hex(enc_pk) else { continue };
        if pk_bytes.len() != PUBKEY_SEC1_LEN || pk_bytes[0] != 0x04 {
            continue;
        }
        let mut pubkey_sec1 = [0u8; PUBKEY_SEC1_LEN];
        pubkey_sec1.copy_from_slice(&pk_bytes);
        out.push(EnrolledKey {
            token,
            pubkey_sec1,
            label: label.to_string(),
            windows_user: user.to_string(),
        });
    }
    out
}

fn save_keys(keys: &[EnrolledKey]) -> bool {
    let Some(path) = store_path() else { return false };
    if let Some(parent) = path.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    let mut buf = String::new();
    for k in keys {
        let Some(enc_pk) = crate::dpapi::protect_hex(&k.pubkey_sec1, true) else {
            continue;
        };
        let clean_label = k.label.replace(['\t', '\r', '\n'], " ");
        let clean_user = k.windows_user.replace(['\t', '\r', '\n'], " ");
        buf.push_str(&format!("{}\t{}\t{}\t{}\n", k.token, enc_pk, clean_user, clean_label));
    }
    std::fs::write(path, buf).is_ok()
}

pub fn find_key(token: u64) -> Option<EnrolledKey> {
    load_keys().into_iter().find(|k| k.token == token)
}

/// Enrolls or updates the EC P-256 public key for paired device `token`.
pub fn enroll_key(token: u64, pubkey_sec1: &[u8], label: &str) -> u8 {
    if pubkey_sec1.len() != PUBKEY_SEC1_LEN || pubkey_sec1[0] != 0x04 {
        return ENROLL_FAILED;
    }
    if VerifyingKey::from_sec1_bytes(pubkey_sec1).is_err() {
        return ENROLL_FAILED;
    }
    let mut pk = [0u8; PUBKEY_SEC1_LEN];
    pk.copy_from_slice(pubkey_sec1);
    let windows_user = std::env::var("USERNAME").unwrap_or_default();
    let mut keys = load_keys();
    keys.retain(|k| k.token != token);
    keys.push(EnrolledKey {
        token,
        pubkey_sec1: pk,
        label: label.chars().take(40).collect(),
        windows_user,
    });
    if save_keys(&keys) { ENROLL_OK } else { ENROLL_FAILED }
}

/// Removes an enrolled unlock key for paired device `token`.
pub fn remove_key(token: u64) {
    let mut keys = load_keys();
    let before = keys.len();
    keys.retain(|k| k.token != token);
    if keys.len() != before {
        let _ = save_keys(&keys);
    }
}

/// Returns the first enrolled key's token (used by the Credential Provider tile).
pub fn primary_enrolled_token() -> Option<u64> {
    load_keys().first().map(|k| k.token)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn challenge_digest_is_deterministic() {
        let nonce = [7u8; CHALLENGE_NONCE_LEN];
        assert_eq!(challenge_digest(123, &nonce), challenge_digest(123, &nonce));
        assert_ne!(challenge_digest(123, &nonce), challenge_digest(124, &nonce));
    }

    #[test]
    fn verify_rejects_bad_pubkey_and_sig() {
        let nonce = [1u8; CHALLENGE_NONCE_LEN];
        assert!(!verify_signature(&[0u8; 32], 1, &nonce, &[0x30, 0x06]));
        assert!(!verify_signature(&[0x04; PUBKEY_SEC1_LEN], 1, &nonce, &[]));
    }
}
