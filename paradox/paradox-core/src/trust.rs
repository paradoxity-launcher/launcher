// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! Publisher signatures: proof that a pack is exactly what its publisher made.
//!
//! The Blake3 hashes inside a pack only catch accidents: whoever changes a pack can write new
//! ones. So the publisher signs those hashes. The signature sits in a small trailer after the
//! end of the pack, which launchers from before signatures simply ignore.
//!
//! What is signed: the header, dictionary, chunk table (with every chunk's hash), manifest and
//! QuickMeta, byte for byte, plus the embedded art. Chunk contents are compared with their
//! signed hashes when they are read, so a huge pack is checked in milliseconds at launch.

use std::fs::{File, OpenOptions};
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::Path;

use base64::{engine::general_purpose::STANDARD as B64, Engine};
use p256::ecdsa::signature::{Signer, Verifier};
use p256::ecdsa::{Signature, SigningKey, VerifyingKey};
use p256::pkcs8::DecodePublicKey;

use crate::error::{ParadoxError, Result};
use crate::format::{PackHeader, QuickMeta, CHUNK_ENTRY_SIZE, HEADER_SIZE};

/// The key a launcher build accepts packs from.
pub type PublisherKey = VerifyingKey;

const TRAILER_MAGIC: &[u8; 8] = b"PDXSIGN1";
/// Magic, art hash, ECDSA P-256 signature (r, s).
const TRAILER_SIZE: usize = 8 + 32 + 64;
/// First bytes of every signed message, so a pack signature can never pass as one over a feed
/// catalog (JSON) made with the same key, or the reverse.
const MESSAGE_PREFIX: &[u8] = b"paradox-pack-signature-v1\0";
/// More than any real manifest, small enough that a crafted header cannot exhaust memory.
const MAX_SECTION: u64 = 512 << 20;

pub(crate) const CHANGED: &str = "this pack was changed after its publisher signed it";
const UNSIGNED: &str = "this pack is not signed by this launcher's publisher";

/// The parts of a pack that describe everything else in it, exactly as read from the file.
pub(crate) struct Sections {
    pub header: PackHeader,
    header_bytes: [u8; HEADER_SIZE],
    pub dict: Vec<u8>,
    pub table: Vec<u8>,
    pub manifest: Vec<u8>,
    pub meta: Vec<u8>,
}

fn read_section(f: &mut File, file_len: u64, offset: u64, len: u64) -> Result<Vec<u8>> {
    if len > MAX_SECTION || offset.checked_add(len).is_none_or(|end| end > file_len) {
        return Err(ParadoxError::Corrupted("a section lies outside the file".into()));
    }
    f.seek(SeekFrom::Start(offset))?;
    let mut buf = vec![0u8; len as usize];
    f.read_exact(&mut buf)?;
    Ok(buf)
}

impl Sections {
    pub fn read(f: &mut File) -> Result<Self> {
        let file_len = f.metadata()?.len();
        let mut header_bytes = [0u8; HEADER_SIZE];
        f.seek(SeekFrom::Start(0))?;
        f.read_exact(&mut header_bytes)?;
        let header = PackHeader::from_bytes(&header_bytes)?;
        if u64::from(header.manifest_raw_len) > MAX_SECTION {
            return Err(ParadoxError::Corrupted("the manifest is too large".into()));
        }
        let dict = if header.dict_len > 0 && header.dict_offset > 0 {
            read_section(f, file_len, header.dict_offset, header.dict_len.into())?
        } else {
            Vec::new()
        };
        let table_len = u64::from(header.chunk_count) * CHUNK_ENTRY_SIZE as u64;
        Ok(Self {
            dict,
            table: read_section(f, file_len, header.chunk_table_offset, table_len)?,
            manifest: read_section(f, file_len, header.manifest_offset, header.manifest_len.into())?,
            meta: read_section(f, file_len, header.meta_offset, header.meta_len.into())?,
            header,
            header_bytes,
        })
    }

    /// One hash standing for the whole pack. The header comes first and fixes the length of
    /// every other section, so two different packs can never feed the hasher the same bytes.
    pub fn root(&self) -> [u8; 32] {
        let mut h = blake3::Hasher::new_derive_key("paradox-pack-root-v1");
        for part in [&self.header_bytes[..], &self.dict, &self.table, &self.manifest, &self.meta] {
            h.update(part);
        }
        *h.finalize().as_bytes()
    }
}

fn message(root: &[u8; 32], art: &[u8; 32]) -> Vec<u8> {
    [MESSAGE_PREFIX, root, art].concat()
}

/// Hash of the pictures and trailer inside the pack, which the chunk table does not cover.
pub(crate) fn art_hash(f: &mut File, meta: &QuickMeta) -> Result<[u8; 32]> {
    let file_len = f.metadata()?.len();
    let art = &meta.art;
    let mut h = blake3::Hasher::new_derive_key("paradox-pack-art-v1");
    // The logo came later: a pack without one keeps the hash (and so the signature) it always had.
    for blob in [&art.cover, &art.fanart, &art.icon, &art.touch, &art.trailer].into_iter().chain(art.logo.is_some().then_some(&art.logo)) {
        let Some(b) = blob else {
            h.update(&[0]);
            continue;
        };
        h.update(&[1]);
        h.update(&b.len.to_le_bytes());
        h.update(&read_section(f, file_len, b.offset, b.len)?);
    }
    Ok(*h.finalize().as_bytes())
}

fn read_trailer(f: &mut File) -> Result<Option<[u8; TRAILER_SIZE]>> {
    let len = f.metadata()?.len();
    if len < (HEADER_SIZE + TRAILER_SIZE) as u64 {
        return Ok(None);
    }
    let mut buf = [0u8; TRAILER_SIZE];
    f.seek(SeekFrom::Start(len - TRAILER_SIZE as u64))?;
    f.read_exact(&mut buf)?;
    Ok(buf.starts_with(TRAILER_MAGIC).then_some(buf))
}

/// Checks the publisher's signature over `sections`. Returns the signed art hash, to compare
/// once the (now trusted) QuickMeta says where the art is.
pub(crate) fn check_signature(f: &mut File, sections: &Sections, key: &PublisherKey) -> Result<[u8; 32]> {
    let trailer = read_trailer(f)?.ok_or_else(|| ParadoxError::Untrusted(UNSIGNED.into()))?;
    let art: [u8; 32] = trailer[8..40].try_into().unwrap();
    let ok = Signature::from_slice(&trailer[40..])
        .is_ok_and(|sig| key.verify(&message(&sections.root(), &art), &sig).is_ok());
    if ok {
        Ok(art)
    } else {
        Err(ParadoxError::Untrusted(format!("{UNSIGNED}, or was changed afterwards")))
    }
}

/// Signs a finished pack in place (replacing an earlier signature). Any later edit of its
/// metadata or art drops the signature, so sign last.
pub fn sign_pack(pack: &Path, key: &SigningKey) -> Result<()> {
    let mut f = OpenOptions::new().read(true).write(true).open(pack)?;
    let sections = Sections::read(&mut f)?;
    let meta: QuickMeta = serde_json::from_slice(&sections.meta)?;
    let art = art_hash(&mut f, &meta)?;
    let sig: Signature = key.sign(&message(&sections.root(), &art));
    let had_trailer = read_trailer(&mut f)?.is_some();
    let len = f.metadata()?.len();
    let at = if had_trailer { len - TRAILER_SIZE as u64 } else { len };
    f.seek(SeekFrom::Start(at))?;
    f.write_all(&[&TRAILER_MAGIC[..], &art, &sig.to_bytes()].concat())?;
    f.sync_data()?;
    Ok(())
}

/// Checks a pack's signature and art without mounting it. Chunk contents are checked when read.
pub fn check_pack(pack: &Path, key: &PublisherKey) -> Result<QuickMeta> {
    let mut f = File::open(pack)?;
    let sections = Sections::read(&mut f)?;
    let signed_art = check_signature(&mut f, &sections, key)?;
    let meta: QuickMeta = serde_json::from_slice(&sections.meta)?;
    if art_hash(&mut f, &meta)? != signed_art {
        return Err(ParadoxError::Untrusted(CHANGED.into()));
    }
    Ok(meta)
}

/// The hash that identifies a pack made on this device (see `ParadoxVfs::add_pinned_data`).
pub fn pack_root(pack: &Path) -> Result<[u8; 32]> {
    Ok(Sections::read(&mut File::open(pack)?)?.root())
}

/// The signed update list (`feed.json`). Gives back what its publisher signed, and nothing of the rest.
pub fn open_list(list: &[u8], key: &PublisherKey) -> Result<Vec<u8>> {
    #[derive(serde::Deserialize)]
    struct Signed { format: String, catalog: String, sig: String }
    let no = |why: &str| ParadoxError::Untrusted(format!("the update list {why}"));
    let s: Signed = serde_json::from_slice(list).map_err(|_| no("can't be read"))?;
    if s.format != "paradox-feed-1" { return Err(no("is of an unknown kind")); }
    let (said, sig) = (B64.decode(s.catalog).map_err(|_| no("can't be read"))?, B64.decode(s.sig).map_err(|_| no("can't be read"))?);
    match Signature::from_der(&sig) { Ok(sig) if key.verify(&said, &sig).is_ok() => Ok(said), _ => Err(no("is not signed by this publisher")) }
}

/// The addresses of our list, with a space between them, and the key it is signed with (build.rs). Empty in a build without them.
pub const LISTS: &str = env!("PARADOX_LIST");
pub const LIST_KEY: &str = env!("PARADOX_LIST_KEY");

/// Something in the list that isn't a game: a tool of ours, as it was last given out.
#[derive(Clone, Debug, Default, serde::Deserialize)]
#[serde(default)]
pub struct Thing { pub id: String, pub version: String, pub url: String, pub size: u64, pub sha256: String }

/// An address our tools load from. A developer build also takes this PC itself, for tools/renew_test.py.
pub fn may_load(url: &str) -> bool { url.starts_with("https://") || cfg!(debug_assertions) && url.starts_with("http://127.0.0.1:") }

/// `1.10.0` as numbers. Nothing for anything else.
fn numbers(v: &str) -> Option<[u32; 3]> {
    let l: Vec<u32> = v.split('.').map(|p| p.parse().ok().filter(|_| p.bytes().all(|b| b.is_ascii_digit()))).collect::<Option<_>>()?;
    l.try_into().ok()
}

/// What our list offers of `id` beyond the version `have`. Nothing when the list isn't ours.
pub fn newer(list: &[u8], key: &str, id: &str, have: &str) -> Option<Thing> {
    #[derive(serde::Deserialize)]
    struct Catalog { #[serde(default)] things: Vec<Thing> }
    let said = open_list(list, &parse_publisher_key(key).ok()?).ok()?;
    let all: Catalog = serde_json::from_slice(&said).ok()?;
    all.things.into_iter().find(|t| t.id == id).filter(|t| numbers(&t.version) > numbers(have))
}

/// A publisher key as the launcher holds it: base64 of the SubjectPublicKeyInfo DER.
pub fn parse_publisher_key(base64: &str) -> Result<PublisherKey> {
    let der = B64.decode(base64.trim()).ok();
    der.and_then(|d| VerifyingKey::from_public_key_der(&d).ok())
        .ok_or_else(|| ParadoxError::Untrusted("this launcher was built without a valid publisher key".into()))
}
