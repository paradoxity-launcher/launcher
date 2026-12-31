// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! A game's data pack, built on the player's device from their own disc image (ISO, RVZ, WBFS,
//! CISO, ...): the files are read straight out of the image with nod and packed without being
//! extracted first, so the only space used is the pack itself.
//!
//! The pack is a [`PackKind::Data`] layer: the game's code pack (what is downloaded and updated)
//! holds no disc files, and the VFS mounts this one below every mod.
//!
//! Level files repeat each other's content a lot, but not at chunk borders, so the pack is a block
//! store (`PackOptions::block_dedup`). A pack built before that can be packed again without
//! the disc.

use std::io::{self, Cursor, Read};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};

use nod::common::PartitionKind;
use nod::disc::fst::Node;
use nod::read::{DiscOptions, DiscReader, PartitionOptions, PartitionReader};
use sha2::{Digest, Sha256};

use crate::error::{ParadoxError, Result};
use crate::format::{PackKind, PackProfile};
use crate::packer::{pack_with_source, PackOptions, PackReport, VirtualSource};
use crate::vfs::ParadoxVfs;

/// What a disc image is, from its header alone.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DiscProbe {
    /// 6-character game id, e.g. `ABCDE1`.
    pub game_id: String,
    pub title: String,
    pub disc_num: u8,
    pub revision: u8,
}

/// Reads only the disc header (cheap, also for compressed formats).
pub fn probe(path: &Path) -> Result<DiscProbe> {
    let disc = DiscReader::new(path, &DiscOptions::default()).map_err(disc_err)?;
    let h = disc.header();
    Ok(DiscProbe {
        game_id: h.game_id_str().to_string(),
        title: h.game_title_str().to_string(),
        disc_num: h.disc_num,
        revision: h.disc_version,
    })
}

/// What a game's port needs from its disc (port.json `requires_disc`).
#[derive(Debug, Clone)]
pub struct DataPackSpec {
    /// The game's pack id: the data pack's `target_game`.
    pub game: String,
    pub title: String,
    /// Disc game id the image must have, e.g. `ABCDE1`.
    pub disc_id: String,
    /// SHA-256 (hex) of `sys/main.dol`, when the port is built for one revision.
    pub dol_sha256: String,
    /// Where the disc's files go in the pack (`data` gives `data/sys/main.dol`, `data/files/...`).
    pub prefix: String,
}

/// Progress of [`build_data_pack`]: bytes read from the disc of `total`.
pub type Progress<'a> = &'a (dyn Fn(u64, u64) + Sync);

/// Packs `sys/main.dol`, `sys/fst.bin` and every file of the disc's data partition into `out`
/// (written as `out.partial` and renamed when complete). `cancel` stops it between reads.
pub fn build_data_pack(disc_path: &Path, out: &Path, spec: &DataPackSpec, progress: Progress, cancel: &AtomicBool) -> Result<PackReport> {
    let options = DiscOptions { preloader_threads: 2, ..Default::default() };
    let disc = DiscReader::new(disc_path, &options).map_err(disc_err)?;
    let id = disc.header().game_id_str().to_string();
    if !spec.disc_id.is_empty() && id != spec.disc_id {
        return Err(ParadoxError::InvalidPath(format!("this disc is {id}, not {}", spec.disc_id)));
    }
    let mut partition = disc.open_partition_kind(PartitionKind::Data, &PartitionOptions::default()).map_err(disc_err)?;
    let meta = partition.meta().map_err(disc_err)?;
    if !spec.dol_sha256.is_empty() {
        let got: String = Sha256::digest(&meta.raw_dol[..]).iter().map(|b| format!("{b:02x}")).collect();
        if !got.eq_ignore_ascii_case(&spec.dol_sha256) {
            return Err(ParadoxError::InvalidPath(format!(
                "this {id} disc is a different revision (main.dol {}), the port needs {}",
                &got[..12],
                &spec.dol_sha256[..12.min(spec.dol_sha256.len())]
            )));
        }
    }
    let fst = meta.fst().map_err(|e| ParadoxError::InvalidPath(format!("disc file table: {e}")))?;
    let prefix = spec.prefix.trim_matches('/');
    let join = |rel: &str| if prefix.is_empty() { rel.to_string() } else { format!("{prefix}/{rel}") };
    let mut files = vec![
        (join("sys/main.dol"), Entry::Bytes(meta.raw_dol.clone())),
        (join("sys/fst.bin"), Entry::Bytes(meta.raw_fst.clone())),
    ];
    for (_, node, path) in fst.iter() {
        if node.is_file() {
            files.push((join(&format!("files/{path}")), Entry::Node(node)));
        }
    }
    let total = files.iter().map(|(_, e)| e.len()).sum();
    let source = DiscSource { partition: Mutex::new(partition), files, read: AtomicU64::new(0), total, progress, cancel };
    write_data_pack(out, spec, &source, cancel)
}

/// Packs the files of a data pack this device built earlier again, for the smaller size of a
/// newer launcher. `root` is what that pack was when it was built ([`crate::pack_root`]).
pub fn repack_data_pack(old: &Path, root: Option<[u8; 32]>, out: &Path, spec: &DataPackSpec, progress: Progress, cancel: &AtomicBool) -> Result<PackReport> {
    let vfs = ParadoxVfs::open_data(old, root)?;
    if vfs.quick_meta().target_game != spec.game {
        return Err(ParadoxError::InvalidPath(format!("this disc data is for {}, not {}", vfs.quick_meta().target_game, spec.game)));
    }
    let total = vfs.manifest().files.iter().map(|f| f.size).sum();
    let source = OldPack { vfs, read: AtomicU64::new(0), total, progress, cancel };
    write_data_pack(out, spec, &source, cancel)
}

fn write_data_pack(out: &Path, spec: &DataPackSpec, source: &dyn VirtualSource, cancel: &AtomicBool) -> Result<PackReport> {

    // The packer reads its descriptor from a folder: a one-file folder next to the output.
    let stage = with_suffix(out, ".stage");
    let _ = std::fs::remove_dir_all(&stage);
    std::fs::create_dir_all(&stage)?;
    let descriptor = serde_json::json!({
        "id": format!("{}.data", spec.game),
        "title": format!("{} (disc data)", spec.title),
        "kind": "data",
        "target_game": spec.game,
    });
    std::fs::write(stage.join("port.json"), serde_json::to_vec_pretty(&descriptor)?)?;
    let opts = PackOptions {
        profile: PackProfile::Lossless,
        kind_override: Some(PackKind::Data),
        target_game: Some(spec.game.clone()),
        block_dedup: true,
        // Most of a disc is packed already and stays as it is; what does shrink is worth keeping.
        min_saving_percent: Some(12),
        ..Default::default()
    };
    let result = pack_with_source(&stage, out, &opts, Some(source));
    let _ = std::fs::remove_dir_all(&stage);
    if cancel.load(Ordering::Relaxed) {
        let _ = std::fs::remove_file(out);
        return Err(ParadoxError::Io(io::Error::new(io::ErrorKind::Interrupted, "cancelled")));
    }
    result
}

enum Entry {
    Bytes(Arc<[u8]>),
    Node(Node),
}

impl Entry {
    fn len(&self) -> u64 {
        match self {
            Entry::Bytes(b) => b.len() as u64,
            Entry::Node(n) => n.length() as u64,
        }
    }
}

struct DiscSource<'a> {
    partition: Mutex<Box<dyn PartitionReader>>,
    files: Vec<(String, Entry)>,
    read: AtomicU64,
    total: u64,
    progress: Progress<'a>,
    cancel: &'a AtomicBool,
}

impl VirtualSource for DiscSource<'_> {
    fn files(&self) -> Vec<String> {
        self.files.iter().map(|(p, _)| p.clone()).collect()
    }

    fn open(&self, index: usize) -> io::Result<Box<dyn Read + Send + '_>> {
        let inner: Box<dyn Read + Send> = match &self.files[index].1 {
            Entry::Bytes(b) => Box::new(Cursor::new(b.clone())),
            Entry::Node(node) => {
                // Each open file reads through its own copy of the partition reader.
                let part = dyn_clone::clone_box(&**self.partition.lock().unwrap());
                Box::new(part.into_open_file(*node)?)
            }
        };
        Ok(Box::new(Counted { inner, src: self }))
    }
}

struct Counted<'a, 'b> {
    inner: Box<dyn Read + Send>,
    src: &'a DiscSource<'b>,
}

impl Read for Counted<'_, '_> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if self.src.cancel.load(Ordering::Relaxed) {
            return Err(io::Error::new(io::ErrorKind::Interrupted, "cancelled"));
        }
        let n = self.inner.read(buf)?;
        let done = self.src.read.fetch_add(n as u64, Ordering::Relaxed) + n as u64;
        (self.src.progress)(done.min(self.src.total), self.src.total);
        Ok(n)
    }
}

struct OldPack<'a> {
    vfs: ParadoxVfs,
    read: AtomicU64,
    total: u64,
    progress: Progress<'a>,
    cancel: &'a AtomicBool,
}

impl VirtualSource for OldPack<'_> {
    fn files(&self) -> Vec<String> {
        self.vfs.manifest().files.iter().map(|f| f.path.clone()).collect()
    }

    fn open(&self, index: usize) -> io::Result<Box<dyn Read + Send + '_>> {
        let handle = self.vfs.open_read(&self.vfs.manifest().files[index].path).map_err(io::Error::other)?;
        Ok(Box::new(OldFile { src: self, handle }))
    }
}

struct OldFile<'a, 'b> {
    src: &'a OldPack<'b>,
    handle: u64,
}

impl Read for OldFile<'_, '_> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if self.src.cancel.load(Ordering::Relaxed) {
            return Err(io::Error::new(io::ErrorKind::Interrupted, "cancelled"));
        }
        let n = self.src.vfs.read(self.handle, buf).map_err(io::Error::other)?;
        let done = self.src.read.fetch_add(n as u64, Ordering::Relaxed) + n as u64;
        (self.src.progress)(done.min(self.src.total), self.src.total);
        Ok(n)
    }
}

impl Drop for OldFile<'_, '_> {
    fn drop(&mut self) {
        let _ = self.src.vfs.close(self.handle);
    }
}

fn with_suffix(path: &Path, suffix: &str) -> PathBuf {
    let mut s = path.as_os_str().to_owned();
    s.push(suffix);
    PathBuf::from(s)
}

fn disc_err(e: impl std::fmt::Display) -> ParadoxError {
    ParadoxError::InvalidPath(format!("disc: {e}"))
}
