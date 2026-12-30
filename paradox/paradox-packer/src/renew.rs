// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! The program renews itself before it starts: with yesterday's list of a game it would make a file that today's game refuses.
//!
//! New versions stand in the same signed list as the launcher's own updates (`paradox feed thing packer`). Only what the
//! list's signature covers is believed, and only a higher version is taken. Without internet, or in a folder where nothing
//! can be written, the player goes on with the version they have.

use std::io::Read;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;

use paradox_core::trust::{self, Thing as New, LISTS, LIST_KEY as KEY};
use sha2::{Digest, Sha256};

pub const VERSION: &str = env!("PARADOX_PACKER_VERSION");
const MOST: u64 = 64 << 20;

/// What a list offers beyond `have`, if it is ours and can be loaded.
fn newer(list: &[u8], key: &str, have: &str) -> Option<New> {
    trust::newer(list, key, "packer", have).filter(|t| trust::may_load(&t.url) && (1..=MOST).contains(&t.size) && t.sha256.len() == 64)
}

fn load(url: &str, most: u64, wait: Duration, told: &dyn Fn(u64)) -> Result<Vec<u8>, String> {
    let tls = native_tls::TlsConnector::new().map_err(|e| e.to_string())?;
    let agent = ureq::AgentBuilder::new().tls_connector(Arc::new(tls)).https_only(!cfg!(debug_assertions)).timeout_connect(Duration::from_secs(5)).timeout(wait).user_agent("paradox-packer").build();
    let mut from = agent.get(url).call().map_err(|e| e.to_string())?.into_reader().take(most + 1);
    let (mut all, mut part) = (Vec::new(), vec![0u8; 1 << 16]);
    loop {
        let n = from.read(&mut part).map_err(|e| e.to_string())?;
        if n == 0 { break; }
        all.extend_from_slice(&part[..n]);
        told(all.len() as u64);
    }
    if all.len() as u64 > most { return Err("too large".into()); }
    Ok(all)
}

/// Asks the list. A few seconds at most, and no answer means no news.
pub fn look() -> Option<New> {
    if KEY.is_empty() { return None; }
    LISTS.split([',', ' ', ';']).filter(|u| trust::may_load(u)).find_map(|u| load(u, 8 << 20, Duration::from_secs(8), &|_| {}).ok()).and_then(|l| newer(&l, KEY, VERSION))
}

/// Whether these bytes are the ones the list named, and a program for this kind of PC.
fn fits(new: &New, bytes: &[u8]) -> bool {
    let hash: String = Sha256::digest(bytes).iter().map(|b| format!("{b:02x}")).collect();
    bytes.len() as u64 == new.size && hash == new.sha256.to_ascii_lowercase() && (!cfg!(windows) || bytes.starts_with(b"MZ"))
}

fn beside(me: &Path, more: &str) -> PathBuf {
    me.with_file_name(format!("{}{more}", me.file_name().unwrap_or_default().to_string_lossy()))
}

/// Puts the new program where the old one is. A running program can be renamed, so the old one stays until the next start.
fn swap(me: &Path, bytes: &[u8]) -> Result<(), String> {
    let (new, old) = (beside(me, ".new"), beside(me, ".old"));
    let _ = std::fs::remove_file(&old);
    let done = std::fs::write(&new, bytes).and_then(|()| std::fs::set_permissions(&new, std::fs::metadata(me)?.permissions())).and_then(|()| std::fs::rename(me, &old))
        .and_then(|()| std::fs::rename(&new, me).inspect_err(|_| { let _ = std::fs::rename(&old, me); }));
    if done.is_err() { let _ = std::fs::remove_file(&new); }
    done.map_err(|e| e.to_string())
}

/// Loads the new version and puts it in this one's place. After that, whoever starts the program gets the new one.
pub fn take(new: &New, told: &dyn Fn(u64, u64)) -> Result<PathBuf, String> {
    let me = std::env::current_exe().map_err(|e| e.to_string())?;
    let bytes = load(&new.url, new.size, Duration::from_secs(600), &|n| told(n, new.size))?;
    if !fits(new, &bytes) { return Err("it is not the file that the list names".into()); }
    swap(&me, &bytes)?;
    Ok(me)
}

/// The version from before, when this start is the first of a new one.
pub fn tidy() {
    if let Ok(me) = std::env::current_exe() {
        let old = beside(&me, ".old");
        for _ in 0..20 { if !old.exists() || std::fs::remove_file(&old).is_ok() { break; } std::thread::sleep(Duration::from_millis(100)); }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use base64::{engine::general_purpose::STANDARD as B64, Engine};
    use p256::ecdsa::{signature::Signer, Signature, SigningKey};
    use p256::pkcs8::EncodePublicKey;

    fn signed(key: &SigningKey, version: &str, url: &str) -> Vec<u8> {
        let catalog = serde_json::json!({ "format": 1, "things": [{ "id": "server", "version": "9.0.0" }, { "id": "packer", "version": version, "url": url, "size": 4, "sha256": "ab".repeat(32) }] }).to_string();
        let sig: Signature = key.sign(catalog.as_bytes());
        serde_json::json!({ "format": "paradox-feed-1", "key": "x", "catalog": B64.encode(&catalog), "sig": B64.encode(sig.to_der().as_bytes()) }).to_string().into_bytes()
    }

    #[test]
    fn only_a_higher_version_from_our_own_list() {
        let (ours, other) = (SigningKey::from_slice(&[7; 32]).unwrap(), SigningKey::from_slice(&[9; 32]).unwrap());
        let key = B64.encode(ours.verifying_key().to_public_key_der().unwrap().as_bytes());
        let get = |by: &SigningKey, v: &str, url: &str| newer(&signed(by, v, url), &key, "1.9.0").map(|n| n.version);
        assert_eq!(get(&ours, "1.10.0", "https://x.example/p.exe").as_deref(), Some("1.10.0"), "ten is more than nine");
        for (by, v, url) in [(&ours, "1.9.0", "https://x.example/p"), (&ours, "1.8.9", "https://x.example/p"), (&ours, "2.0", "https://x.example/p"), (&ours, "2.0.0", "http://x.example/p"), (&other, "2.0.0", "https://x.example/p")] {
            assert_eq!(get(by, v, url), None, "{v} {url}");
        }
        assert!(newer(b"<html>", &key, "1.0.0").is_none());
    }

    #[test]
    fn the_new_program_takes_the_place_of_the_old_one() {
        let at = tempfile::tempdir().unwrap();
        let me = at.path().join("Paradox Packer.exe");
        std::fs::write(&me, b"old").unwrap();
        swap(&me, b"MZ new").unwrap();
        assert_eq!((std::fs::read(&me).unwrap(), std::fs::read(beside(&me, ".old")).unwrap()), (b"MZ new".to_vec(), b"old".to_vec()));
        swap(&me, b"MZ newer").unwrap();
        assert_eq!((std::fs::read(&me).unwrap(), std::fs::read_dir(at.path()).unwrap().count()), (b"MZ newer".to_vec(), 2));
        let new = New { size: 6, sha256: Sha256::digest(b"MZ new").iter().map(|b| format!("{b:02X}")).collect(), ..New::default() };
        assert!(fits(&new, b"MZ new") && !fits(&new, b"MZ nev") && !fits(&new, b"MZ new "));
    }
}
