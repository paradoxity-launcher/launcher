// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
use std::cell::RefCell;
use std::collections::{HashMap, HashSet};
use std::ffi::OsString;
use std::fs::{self, File, OpenOptions};
use std::io::{BufWriter, Read, Seek, SeekFrom, Write};
use std::num::NonZeroUsize;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock, RwLock};

use lru::LruCache;
use zstd::bulk::Decompressor;

use crate::error::{ParadoxError, Result};
use crate::format::{
    is_shared_object_name, normalize_virtual_path, remove_entry_covers, ArchiveManifest,
    ChunkCodec, ChunkEntry, PackHeader, PackKind, PortDescriptor, QuickMeta, VfsFileEntry,
    CHUNK_ENTRY_SIZE, HEADER_SIZE,
};
use crate::trust::{self, PublisherKey};

#[derive(Debug, Clone, Default)]
pub struct VfsStats {
    pub cache_hits: u64,
    pub cache_misses: u64,
    pub bytes_served: u64,
    pub bytes_read_compressed: u64,
    pub cached_chunks: usize,
    pub cached_bytes: usize,
    pub cow_reads: u64,
    pub cow_writes: u64,
}

#[derive(Debug, Clone)]
pub struct VfsStat {
    pub size: u64,
    pub is_dir: bool,
    pub from_cow_overlay: bool,
    pub executable: bool,
    /// Served by a mod layer rather than the base pack or the saves.
    pub from_mod: bool,
}

/// One executable placed in the code cache by [`ParadoxVfs::sync_executables`].
#[derive(Debug, Clone)]
pub struct SyncedExecutable {
    pub path: PathBuf,
    /// False when the existing copy was already up to date and nothing was written.
    pub written: bool,
}

/// What [`ParadoxVfs::add_layer`] mounted.
#[derive(Debug, Clone)]
pub struct LayerInfo {
    /// The mod's id (`mod.json` / QuickMeta `id`, else the file or folder name).
    pub id: String,
    pub path: PathBuf,
    pub kind: PackKind,
    /// Files the layer adds or replaces.
    pub files: usize,
    /// `remove` entries (base files or folders the layer deletes).
    pub removes: usize,
    /// Native libraries in the mod that were left out: mods cannot replace code.
    pub skipped_native: Vec<String>,
    /// `Some(false)` when the mod was made for a different build of the game.
    pub base_matches: Option<bool>,
}

/// Reads exactly `buf.len()` bytes at `offset` without touching any shared file cursor,
/// so any number of threads can read the archive at once without a lock.
#[cfg(unix)]
fn read_exact_at(file: &File, buf: &mut [u8], offset: u64) -> std::io::Result<()> {
    use std::os::unix::fs::FileExt;
    file.read_exact_at(buf, offset)
}

/// Windows variant: `seek_read` takes an explicit offset. It does move the file cursor,
/// which nothing relies on once the archive is mounted.
#[cfg(windows)]
fn read_exact_at(file: &File, mut buf: &mut [u8], mut offset: u64) -> std::io::Result<()> {
    use std::os::windows::fs::FileExt;
    while !buf.is_empty() {
        match file.seek_read(buf, offset) {
            Ok(0) => return Err(std::io::ErrorKind::UnexpectedEof.into()),
            Ok(n) => {
                offset += n as u64;
                buf = &mut buf[n..];
            }
            Err(e) if e.kind() == std::io::ErrorKind::Interrupted => {}
            Err(e) => return Err(e),
        }
    }
    Ok(())
}

fn with_suffix(path: &Path, suffix: &str) -> PathBuf {
    let mut raw: OsString = path.as_os_str().to_owned();
    raw.push(suffix);
    PathBuf::from(raw)
}

/// Asks the OS to forget its cached pages of `file`, so the next read comes from storage.
/// Used by benchmarks to measure cold reads; a no-op where the OS offers no such call.
pub fn drop_os_file_cache(file: &File) {
    #[cfg(unix)]
    {
        use std::os::fd::AsRawFd;
        // SAFETY: plain advisory syscall on a descriptor we own for the duration of the call.
        unsafe {
            libc::posix_fadvise(file.as_raw_fd(), 0, 0, libc::POSIX_FADV_DONTNEED);
        }
    }
    #[cfg(not(unix))]
    let _ = file;
}

/// Blake3 of a file on disk (hex), or None when it cannot be read.
fn hash_disk_file(path: &Path) -> Option<String> {
    let mut f = File::open(path).ok()?;
    let mut hasher = blake3::Hasher::new();
    let mut buf = vec![0u8; 1 << 20];
    loop {
        match f.read(&mut buf) {
            Ok(0) => break,
            Ok(n) => {
                hasher.update(&buf[..n]);
            }
            Err(e) if e.kind() == std::io::ErrorKind::Interrupted => {}
            Err(_) => return None,
        }
    }
    Some(hasher.finalize().to_hex().to_string())
}

/// Identifies a game build: Blake3 over every file's path, size and chunk hashes, so it needs
/// no decompression. A mod records the value of the build it was made for (`base_hash`).
pub fn content_hash(files: &[VfsFileEntry], chunks: &[ChunkEntry]) -> String {
    let mut order: Vec<&VfsFileEntry> = files.iter().collect();
    order.sort_by(|a, b| a.path.cmp(&b.path));
    let mut hasher = blake3::Hasher::new();
    hasher.update(b"paradox-content-v1");
    for f in order {
        hasher.update(f.path.as_bytes());
        hasher.update(&[0]);
        hasher.update(&f.size.to_le_bytes());
        for &id in &f.chunks {
            if let Some(c) = chunks.get(id as usize) {
                hasher.update(&c.raw_len.to_le_bytes());
                hasher.update(&c.blake3_hash);
            }
        }
        for r in &f.runs {
            hasher.update(&r.at.to_le_bytes());
            hasher.update(&r.len.to_le_bytes());
        }
    }
    hasher.finalize().to_hex().to_string()
}

/// Threads that decompress the chunks of one large read side by side. Kept small so a game's
/// own threads are not crowded out; idle threads sleep.
fn decode_pool() -> &'static rayon::ThreadPool {
    static POOL: OnceLock<rayon::ThreadPool> = OnceLock::new();
    POOL.get_or_init(|| {
        let threads = std::thread::available_parallelism().map_or(2, |n| n.get()).clamp(2, 4);
        rayon::ThreadPoolBuilder::new()
            .num_threads(threads)
            .thread_name(|i| format!("paradox-decode-{i}"))
            .build()
            .expect("could not start the paradox decode threads")
    })
}

thread_local! {
    /// Per-thread buffer for compressed chunk bytes, so a chunk read allocates nothing.
    static COMPRESSED_SCRATCH: RefCell<Vec<u8>> = const { RefCell::new(Vec::new()) };
}

/// Reusable zstd decompression contexts. Creating a context, and above all loading the trained
/// dictionary into one, costs far more than decompressing a small chunk, so each context is
/// built once and handed back after use. The pools grow to the number of threads reading at once.
#[derive(Default)]
struct DecoderPool {
    plain: Mutex<Vec<Decompressor<'static>>>,
    with_dict: Mutex<Vec<Decompressor<'static>>>,
}

impl DecoderPool {
    /// Decompresses one chunk into `dst`, which must be exactly the chunk's raw length.
    fn decompress(&self, codec: ChunkCodec, dict: &[u8], src: &[u8], dst: &mut [u8]) -> Result<()> {
        let pool = match codec {
            ChunkCodec::ZstdRaw => &self.plain,
            ChunkCodec::ZstdDict => &self.with_dict,
            ChunkCodec::Store => unreachable!("stored chunks are not decompressed"),
        };
        let reused = pool.lock().unwrap().pop();
        let mut decoder = match reused {
            Some(decoder) => decoder,
            None if codec == ChunkCodec::ZstdDict => Decompressor::with_dictionary(dict)?,
            None => Decompressor::new()?,
        };
        let written = decoder
            .decompress_to_buffer(src, dst)
            .map_err(|e| ParadoxError::Compression(e.to_string()))?;
        // A context is only returned after a clean frame, so a failed one is never reused.
        pool.lock().unwrap().push(decoder);
        if written != dst.len() {
            return Err(ParadoxError::Corrupted(format!(
                "chunk decompressed to {written} bytes, expected {}",
                dst.len()
            )));
        }
        Ok(())
    }
}

#[derive(Default)]
struct Counters {
    cache_hits: AtomicU64,
    cache_misses: AtomicU64,
    bytes_served: AtomicU64,
    bytes_read_compressed: AtomicU64,
    cow_reads: AtomicU64,
    cow_writes: AtomicU64,
}

fn bump(counter: &AtomicU64, by: u64) {
    counter.fetch_add(by, Ordering::Relaxed);
}

/// Compressed chunks decoded ahead, in parallel, when a file is being read in order.
const READAHEAD_CHUNKS: usize = 4;

/// Adds every folder above `path` (not the root) to `dirs`.
fn add_parent_dirs(path: &str, dirs: &mut HashSet<String>) {
    for (at, b) in path.bytes().enumerate() {
        if b == b'/' {
            dirs.insert(path[..at].to_string());
        }
    }
}

/// One mounted archive: the base game, or a mod pack layered over it.
struct PackLayer {
    /// Namespace of this layer's chunks in the shared chunk cache.
    id: u32,
    path: PathBuf,
    /// Only ever read positionally after mount (see [`read_exact_at`]).
    file: File,
    header: PackHeader,
    quick_meta: QuickMeta,
    manifest: ArchiveManifest,
    dict_bytes: Vec<u8>,
    decoders: DecoderPool,
    chunk_table: Vec<ChunkEntry>,
    /// Visible files. For a mod, native libraries are left out.
    path_index: HashMap<String, usize>,
    /// Every folder that holds a visible file (the root is implied).
    dirs: HashSet<String>,
    /// Native libraries left out of a mod layer.
    skipped_native: Vec<String>,
    /// Trusted mounts: one bit per chunk, set once its bytes matched the signed hash. Whole
    /// chunks are hashed on every load; the bit only spares later partial reads of stored ones.
    seen_good: Option<Vec<AtomicU64>>,
}

/// What a pack must prove before anything in it is parsed.
pub(crate) enum Check<'a> {
    Nothing,
    /// Signed by this publisher.
    Signed(&'a PublisherKey),
    /// Exactly the pack this device built earlier (its [`trust::pack_root`]).
    Pinned([u8; 32]),
}

impl PackLayer {
    fn open(archive_path: &Path, id: u32, allow_native: bool, check: Check) -> Result<Self> {
        let mut f = File::open(archive_path)?;
        // Everything is read once, checked, and only then parsed from the same bytes, so a file
        // swapped in between changes nothing and an untrusted manifest never reaches a parser.
        let sections = trust::Sections::read(&mut f)?;
        let art = match &check {
            Check::Nothing => None,
            Check::Signed(key) => Some(trust::check_signature(&mut f, &sections, key)?),
            Check::Pinned(root) => {
                if sections.root() != *root {
                    return Err(ParadoxError::Untrusted(
                        "this disc data was changed after it was built on this device".into(),
                    ));
                }
                None
            }
        };
        let trust::Sections { header, dict: dict_bytes, table, manifest: manifest_comp, meta: meta_buf, .. } = sections;
        let chunk_table = table
            .chunks_exact(CHUNK_ENTRY_SIZE)
            .map(|e| ChunkEntry::from_bytes(e.try_into().unwrap()))
            .collect::<Result<Vec<_>>>()?;
        let manifest_raw = zstd::bulk::decompress(&manifest_comp, header.manifest_raw_len as usize)
            .map_err(|e| ParadoxError::Compression(e.to_string()))?;
        let manifest: ArchiveManifest = serde_json::from_slice(&manifest_raw)?;
        let quick_meta: QuickMeta = serde_json::from_slice(&meta_buf)?;
        if let Some(signed) = art {
            if trust::art_hash(&mut f, &quick_meta)? != signed {
                return Err(ParadoxError::Untrusted(trust::CHANGED.into()));
            }
        }
        let seen_good = (!matches!(check, Check::Nothing))
            .then(|| (0..chunk_table.len().div_ceil(64)).map(|_| AtomicU64::new(0)).collect());

        if manifest.files.iter().any(|f| !f.runs.is_empty()) {
            let size = u64::from(header.chunk_size);
            let last = chunk_table.len().saturating_sub(1);
            let even = size > 0 && chunk_table.iter().enumerate().all(|(i, c)| if i < last { u64::from(c.raw_len) == size } else { u64::from(c.raw_len) <= size });
            let store: u64 = chunk_table.iter().map(|c| u64::from(c.raw_len)).sum();
            let whole = |f: &VfsFileEntry| {
                f.runs.iter().try_fold(0u64, |sum, r| (r.at.checked_add(r.len)? <= store).then(|| sum.checked_add(r.len)).flatten()) == Some(f.size)
            };
            if !even || !manifest.files.iter().all(|f| f.size == 0 || (!f.runs.is_empty() && f.chunks.is_empty() && whole(f))) {
                return Err(ParadoxError::Corrupted("the file list does not fit the content".into()));
            }
        }

        let mut path_index = HashMap::with_capacity(manifest.files.len());
        let mut dirs = HashSet::new();
        let mut skipped_native = Vec::new();
        for (idx, entry) in manifest.files.iter().enumerate() {
            if !allow_native && (entry.executable || is_shared_object_name(&entry.path)) {
                skipped_native.push(entry.path.clone());
                continue;
            }
            add_parent_dirs(&entry.path, &mut dirs);
            path_index.insert(entry.path.clone(), idx);
        }

        Ok(Self {
            id,
            path: archive_path.to_path_buf(),
            file: f,
            header,
            quick_meta,
            manifest,
            dict_bytes,
            decoders: DecoderPool::default(),
            chunk_table,
            path_index,
            dirs,
            skipped_native,
            seen_good,
        })
    }

    /// True once this stored chunk was hashed in full, so a part of it may be read directly.
    fn is_marked_good(&self, chunk_id: u32) -> bool {
        self.seen_good.as_ref().is_some_and(|bits| {
            bits[chunk_id as usize / 64].load(Ordering::Relaxed) & (1 << (chunk_id % 64)) != 0
        })
    }

    fn mark_good(&self, chunk_id: u32) {
        if let Some(bits) = &self.seen_good {
            bits[chunk_id as usize / 64].fetch_or(1 << (chunk_id % 64), Ordering::Relaxed);
        }
    }

    fn chunk_entry(&self, chunk_id: u32) -> Result<&ChunkEntry> {
        self.chunk_table
            .get(chunk_id as usize)
            .ok_or_else(|| ParadoxError::Corrupted(format!("chunk id out of bounds: {chunk_id}")))
    }

    fn cache_key(&self, chunk_id: u32) -> u64 {
        (u64::from(self.id) << 32) | u64::from(chunk_id)
    }
}

/// A file served by a mod layer.
enum Hit {
    Pack(Arc<PackLayer>, usize),
    Disk(PathBuf, u64),
}

enum LayerFiles {
    Pack(Arc<PackLayer>),
    /// A loose mod folder, indexed once when it is added.
    Folder {
        root: PathBuf,
        files: HashMap<String, u64>,
        dirs: HashSet<String>,
    },
}

struct ModLayer {
    info: LayerInfo,
    files: LayerFiles,
    /// Normalized `remove` entries; a trailing `/` covers a whole folder.
    removes: Vec<String>,
    /// The player's data only: what the game's own pack leaves out of it or brings itself (its `remove`), written the same way.
    without: Vec<String>,
}

impl ModLayer {
    fn leaves_out(&self, norm: &str) -> bool {
        self.without.iter().any(|r| remove_entry_covers(r, norm))
    }

    fn lookup(&self, norm: &str) -> Option<Hit> {
        if self.leaves_out(norm) {
            return None;
        }
        match &self.files {
            LayerFiles::Pack(p) => p.path_index.get(norm).map(|&i| Hit::Pack(Arc::clone(p), i)),
            LayerFiles::Folder { root, files, .. } => {
                files.get(norm).map(|&size| Hit::Disk(root.join(norm), size))
            }
        }
    }

    /// True when this layer deletes `norm` from the layers below it. Native libraries are never
    /// hidden: the host checks the entry library through the VFS before it runs the port.
    fn hides(&self, norm: &str) -> bool {
        !self.removes.is_empty()
            && !is_shared_object_name(norm)
            && self.removes.iter().any(|r| remove_entry_covers(r, norm))
    }

    fn has_dir(&self, norm: &str) -> bool {
        match &self.files {
            LayerFiles::Pack(p) => p.dirs.contains(norm),
            LayerFiles::Folder { dirs, .. } => dirs.contains(norm),
        }
    }

    fn for_each_path(&self, mut f: impl FnMut(&str)) {
        match &self.files {
            LayerFiles::Pack(p) => p.path_index.keys().filter(|k| !self.leaves_out(k)).for_each(|k| f(k)),
            LayerFiles::Folder { files, .. } => files.keys().for_each(|k| f(k)),
        }
    }
}

/// Where a virtual path resolves.
enum Found {
    Cow(PathBuf, u64),
    Mod(Hit),
    Base(usize),
    Dir { from_cow: bool, from_mod: bool },
}

enum OpenFileKind {
    Archive {
        layer: Arc<PackLayer>,
        file_index: usize,
        size: u64,
        cursor: u64,
        /// Where the previous read ended; a read starting here continues a sequential scan.
        next_offset: u64,
    },
    /// A real file: the saves overlay, or a loose mod file (read-only).
    Disk {
        file: File,
        writable: bool,
        cow: bool,
    },
}

struct OpenHandle {
    #[allow(dead_code)]
    virtual_path: String,
    kind: OpenFileKind,
}

struct ChunkCache {
    /// Keyed by (layer id << 32 | chunk id), so chunk ids of two packs never collide.
    lru: LruCache<u64, Arc<Vec<u8>>>,
    current_bytes: usize,
    max_bytes: usize,
}

impl ChunkCache {
    fn new(max_bytes: usize) -> Self {
        let cap = NonZeroUsize::new((max_bytes / (16 * 1024)).max(16)).unwrap();
        Self {
            lru: LruCache::new(cap),
            current_bytes: 0,
            max_bytes: max_bytes.max(1024 * 1024),
        }
    }

    fn get(&mut self, key: u64) -> Option<Arc<Vec<u8>>> {
        self.lru.get(&key).cloned()
    }

    fn put(&mut self, key: u64, data: Arc<Vec<u8>>) {
        let incoming = data.len();
        if let Some(old) = self.lru.put(key, data) {
            self.current_bytes = self.current_bytes.saturating_sub(old.len());
        }
        self.current_bytes += incoming;
        while self.current_bytes > self.max_bytes && self.lru.len() > 1 {
            if let Some((_, evicted)) = self.lru.pop_lru() {
                self.current_bytes = self.current_bytes.saturating_sub(evicted.len());
            } else {
                break;
            }
        }
    }
}

/// Play-From-Archive virtual filesystem. A path resolves through, in order:
/// deletions → saves (writable copy-on-write folder) → mod layers (highest priority first) →
/// the base pack. Native libraries only ever come from the base pack.
pub struct ParadoxVfs {
    base: Arc<PackLayer>,
    /// Set by [`ParadoxVfs::mount_trusted`]: every layer must be signed by this publisher.
    publisher: Option<PublisherKey>,
    /// Highest priority first.
    mods: RwLock<Vec<ModLayer>>,
    next_layer_id: AtomicU32,
    base_hash: OnceLock<String>,
    cow_root: Option<PathBuf>,
    /// Paths deleted through the VFS. Persisted next to the saves folder
    /// (`<saves>.whiteouts`), so a deleted archive file stays deleted across launches.
    whiteouts: Mutex<HashSet<String>>,
    whiteout_file: Option<PathBuf>,
    /// Base-pack files copied into the saves to be edited: path → (base file hash, hash of the
    /// copy as made). Persisted as `<saves>.origins`. After a game update, a copy the game never
    /// changed is removed at mount, so the updated file shows instead of the stale copy.
    origins: Mutex<HashMap<String, (String, String)>>,
    origin_file: Option<PathBuf>,
    cache: Mutex<ChunkCache>,
    counters: Counters,
    handles: Mutex<HashMap<u64, OpenHandle>>,
    next_handle: AtomicU64,
}

/// The pre-rename name.
pub type GpackVfs = ParadoxVfs;

impl ParadoxVfs {
    /// Reads only the 80-byte header and uncompressed `QuickMeta` JSON (sub-millisecond scan).
    pub fn read_quick_meta(archive_path: &Path) -> Result<(PackHeader, QuickMeta)> {
        let mut f = File::open(archive_path)?;
        let mut header_buf = [0u8; HEADER_SIZE];
        f.read_exact(&mut header_buf)?;
        let header = PackHeader::from_bytes(&header_buf)?;

        f.seek(SeekFrom::Start(header.meta_offset))?;
        let mut meta_buf = vec![0u8; header.meta_len as usize];
        f.read_exact(&mut meta_buf)?;
        let meta: QuickMeta = serde_json::from_slice(&meta_buf)?;
        Ok((header, meta))
    }

    /// Mounts a pack for zero-extraction streaming with a bounded RAM chunk cache and an
    /// optional writable copy-on-write saves folder.
    pub fn mount(
        archive_path: &Path,
        cow_save_dir: Option<&Path>,
        cache_budget_bytes: usize,
    ) -> Result<Self> {
        Self::mount_checked(archive_path, cow_save_dir, cache_budget_bytes, None)
    }

    /// Opens a disc data pack by itself, to read its files again. `root` is what the pack was when
    /// this device built it ([`trust::pack_root`]); anything else is refused.
    pub fn open_data(path: &Path, root: Option<[u8; 32]>) -> Result<Self> {
        let vfs = Self::mount_with(path, None, 16 << 20, None, root.map_or(Check::Nothing, Check::Pinned))?;
        if vfs.base.quick_meta.kind != PackKind::Data {
            return Err(ParadoxError::InvalidPath("this is not a disc data pack".into()));
        }
        Ok(vfs)
    }

    /// Copies the look a pack brings for the launcher's menu into the empty folder `out`: all of a
    /// look pack, or the folder a game's `skin` names. With a `publisher` only what that key signed.
    /// Plain files with plain names, a few of them, not large. Anything else is refused as a whole.
    pub fn take_look(pack: &Path, publisher: Option<&PublisherKey>, out: &Path) -> Result<u32> {
        let vfs = Self::mount_with(pack, None, 4 << 20, None, publisher.map_or(Check::Nothing, Check::Signed))?;
        let meta = &vfs.base.quick_meta;
        let folder = match meta.kind {
            PackKind::Look => "",
            PackKind::Game if !meta.skin.is_empty() => meta.skin.trim_matches('/'),
            _ => return Err(ParadoxError::InvalidPath("this pack brings no look".into())),
        };
        vfs.copy_folder(folder, "a look", 64, 16 << 20, out)
    }

    /// Copies the list of who made what, with its pictures, into the empty folder `out`. It lies in the game's pack,
    /// or in a data pack made on this side, which is known by its `root`.
    pub fn take_credits(pack: &Path, publisher: Option<&PublisherKey>, root: Option<[u8; 32]>, out: &Path) -> Result<u32> {
        let check = root.map_or(publisher.map_or(Check::Nothing, Check::Signed), Check::Pinned);
        let vfs = Self::mount_with(pack, None, 4 << 20, None, check)?;
        let folder = vfs.base.quick_meta.credits.as_ref().map(|c| c.folder.trim_matches('/')).filter(|f| !f.is_empty());
        let Some(folder) = folder else { return Err(ParadoxError::InvalidPath("this pack brings no credits".into())) };
        vfs.copy_folder(folder, "a list of credits", 2048, 48 << 20, out)
    }

    /// The files of one folder, all of them or none.
    fn copy_folder(&self, folder: &str, what: &str, most: usize, most_bytes: u64, out: &Path) -> Result<u32> {
        let vfs = self;
        let refuse = |why: String| Err(ParadoxError::InvalidPath(why));
        let names = vfs.list_dir(folder)?;
        if names.len() > most {
            return refuse(format!("{what} has at most {most} files, this one {}", names.len()));
        }
        let mut files = Vec::with_capacity(names.len());
        let mut bytes = 0;
        for name in names {
            let plain = !name.starts_with('.') && name.chars().all(|c| c.is_ascii_alphanumeric() || "._-".contains(c));
            let path = if folder.is_empty() { name.clone() } else { format!("{folder}/{name}") };
            let st = vfs.stat(&path)?;
            if !plain || st.is_dir {
                return refuse(format!("{what} has only files with plain names, not {name}"));
            }
            bytes += st.size;
            files.push((path, name));
        }
        if bytes > most_bytes {
            return refuse(format!("{what} has at most {} MB, this one {}", most_bytes >> 20, bytes >> 20));
        }
        fs::create_dir_all(out)?;
        for (path, name) in &files {
            fs::write(out.join(name), vfs.read_all(path)?)?;
        }
        Ok(files.len() as u32)
    }

    /// Like [`Self::mount`], but only for packs `publisher` signed. Mods must be signed too, and
    /// every chunk is compared with its signed hash when it is read.
    pub fn mount_trusted(
        archive_path: &Path,
        cow_save_dir: Option<&Path>,
        cache_budget_bytes: usize,
        publisher: PublisherKey,
    ) -> Result<Self> {
        Self::mount_checked(archive_path, cow_save_dir, cache_budget_bytes, Some(publisher))
    }

    fn mount_checked(
        archive_path: &Path,
        cow_save_dir: Option<&Path>,
        cache_budget_bytes: usize,
        publisher: Option<PublisherKey>,
    ) -> Result<Self> {
        let key = publisher.clone();
        let check = key.as_ref().map_or(Check::Nothing, Check::Signed);
        Self::mount_with(archive_path, cow_save_dir, cache_budget_bytes, publisher, check)
    }

    fn mount_with(
        archive_path: &Path,
        cow_save_dir: Option<&Path>,
        cache_budget_bytes: usize,
        publisher: Option<PublisherKey>,
        check: Check,
    ) -> Result<Self> {
        let base = PackLayer::open(archive_path, 0, true, check)?;
        if publisher.is_some() && base.quick_meta.kind != PackKind::Game {
            return Err(ParadoxError::Untrusted("this pack is not a game".into()));
        }

        let cow_root = if let Some(dir) = cow_save_dir {
            fs::create_dir_all(dir)?;
            // Without trailing separators, so the whiteout file lands next to the folder.
            Some(dir.components().collect::<PathBuf>())
        } else {
            None
        };
        let whiteout_file = cow_root.as_deref().map(|root| with_suffix(root, ".whiteouts"));
        let whiteouts = whiteout_file
            .as_deref()
            .and_then(|p| fs::read_to_string(p).ok())
            .map(|text| {
                text.lines()
                    .filter_map(|l| normalize_virtual_path(l).ok())
                    .filter(|l| !l.is_empty())
                    .collect()
            })
            .unwrap_or_default();

        let origin_file = cow_root.as_deref().map(|root| with_suffix(root, ".origins"));
        let origins = origin_file
            .as_deref()
            .and_then(|p| fs::read_to_string(p).ok())
            .map(|text| {
                text.lines()
                    .filter_map(|l| {
                        let mut parts = l.split('\t');
                        let path = normalize_virtual_path(parts.next()?).ok()?;
                        let base = parts.next()?.to_string();
                        let copy = parts.next()?.to_string();
                        (!path.is_empty()).then_some((path, (base, copy)))
                    })
                    .collect()
            })
            .unwrap_or_default();

        let vfs = Self {
            base: Arc::new(base),
            publisher,
            mods: RwLock::new(Vec::new()),
            next_layer_id: AtomicU32::new(1),
            base_hash: OnceLock::new(),
            cow_root,
            whiteouts: Mutex::new(whiteouts),
            whiteout_file,
            origins: Mutex::new(origins),
            origin_file,
            cache: Mutex::new(ChunkCache::new(cache_budget_bytes)),
            counters: Counters::default(),
            handles: Mutex::new(HashMap::new()),
            next_handle: AtomicU64::new(10_000),
        };
        vfs.retire_stale_copies();
        Ok(vfs)
    }

    /// Saved copies of base files whose base file has since changed (a game update) or gone:
    /// a copy the game never changed is deleted, so the new file shows through; a copy the game
    /// did change is the player's data and stays (it is no longer tracked). Returns the paths
    /// of the deleted copies.
    pub fn retire_stale_copies(&self) -> Vec<String> {
        let mut retired = Vec::new();
        let mut origins = self.origins.lock().unwrap();
        if origins.is_empty() {
            return retired;
        }
        let before = origins.len();
        origins.retain(|path, (base_hash, copy_hash)| {
            let current = self
                .base
                .path_index
                .get(path)
                .and_then(|&idx| self.file_content_hash(&self.base.manifest.files[idx]).ok());
            if current.as_deref() == Some(base_hash.as_str()) {
                return true;
            }
            let Some(cow) = self.cow_path_for(path) else {
                return false;
            };
            if hash_disk_file(&cow).is_some_and(|h| h == *copy_hash) && fs::remove_file(&cow).is_ok() {
                retired.push(path.clone());
            }
            false
        });
        let changed = origins.len() != before;
        drop(origins);
        if changed {
            self.save_origins();
        }
        retired
    }

    fn save_origins(&self) {
        let Some(path) = &self.origin_file else {
            return;
        };
        let origins = self.origins.lock().unwrap();
        let mut lines: Vec<String> = origins
            .iter()
            .map(|(p, (base, copy))| format!("{p}\t{base}\t{copy}"))
            .collect();
        drop(origins);
        lines.sort();
        if lines.is_empty() {
            let _ = fs::remove_file(path);
            return;
        }
        let partial = with_suffix(path, ".partial");
        if fs::write(&partial, lines.join("\n") + "\n").is_ok() {
            let _ = fs::rename(&partial, path);
        }
    }

    /// Stacks a mod (a `kind: mod`/`glyphs` pack, or a loose folder with an optional `mod.json`)
    /// over the base pack. Each call adds a layer **below** the mods added before it, so add
    /// them highest priority first. Call this before the game starts reading.
    ///
    /// Refused: game packs, and mods whose `target_game` names another game. Native libraries
    /// in a mod are left out (listed in [`LayerInfo::skipped_native`]).
    pub fn add_layer(&self, path: &Path) -> Result<LayerInfo> {
        let check = self.publisher.as_ref().map_or(Check::Nothing, Check::Signed);
        self.add_layer_checked(path, check)
    }

    /// Adds the disc data pack this device built itself, recognised by the root recorded then.
    /// It cannot carry a publisher signature, because it is made from the player's own disc.
    ///
    /// Its files go before those of the game's own pack, except the ones that pack names under `remove`: those count as not there,
    /// and when our pack has a file of that name it is used instead. So an update can change or drop any file of the game's data.
    pub fn add_pinned_data(&self, path: &Path, root: [u8; 32]) -> Result<LayerInfo> {
        self.add_layer_checked(path, Check::Pinned(root))
    }

    fn add_layer_checked(&self, path: &Path, check: Check) -> Result<LayerInfo> {
        let pinned = matches!(check, Check::Pinned(_));
        if path.is_dir() && !matches!(check, Check::Nothing) {
            return Err(ParadoxError::Untrusted("loose mod folders cannot be signed; pack the mod first".into()));
        }
        let id = self.next_layer_id.fetch_add(1, Ordering::Relaxed);
        let base_id = self.base.quick_meta.id.clone();
        let (desc_id, kind, target, base_hash, raw_removes, files, file_count, skipped) = if path.is_dir() {
            let desc: Option<PortDescriptor> = fs::read_to_string(path.join("mod.json"))
                .ok()
                .map(|t| serde_json::from_str(&t))
                .transpose()?;
            let mut files = HashMap::new();
            let mut dirs = HashSet::new();
            let mut skipped = Vec::new();
            for entry in walkdir::WalkDir::new(path).follow_links(false) {
                let entry = entry.map_err(|e| std::io::Error::other(e.to_string()))?;
                if !entry.file_type().is_file() {
                    continue;
                }
                let rel = entry
                    .path()
                    .strip_prefix(path)
                    .map_err(|e| ParadoxError::InvalidPath(e.to_string()))?
                    .to_string_lossy()
                    .replace('\\', "/");
                let norm = normalize_virtual_path(&rel)?;
                if norm == "mod.json" {
                    continue;
                }
                if is_shared_object_name(&norm) {
                    skipped.push(norm);
                    continue;
                }
                add_parent_dirs(&norm, &mut dirs);
                files.insert(norm, entry.metadata().map(|m| m.len()).unwrap_or(0));
            }
            let count = files.len();
            let fallback = path.file_name().and_then(|n| n.to_str()).unwrap_or("mod").to_string();
            let (desc_id, kind, target, base_hash, removes) = match desc {
                Some(d) => (d.id, if d.kind.is_layer() { d.kind } else { PackKind::Mod }, d.target_game, d.base_hash, d.remove),
                None => (fallback, PackKind::Mod, String::new(), String::new(), Vec::new()),
            };
            let layer = LayerFiles::Folder { root: path.to_path_buf(), files, dirs };
            (desc_id, kind, target, base_hash, removes, layer, count, skipped)
        } else {
            let pack = PackLayer::open(path, id, false, check)?;
            let meta = &pack.quick_meta;
            if pinned && meta.kind != PackKind::Data {
                return Err(ParadoxError::Untrusted("this is not a disc data pack".into()));
            }
            if !meta.kind.is_layer() {
                return Err(ParadoxError::LayerRefused(format!(
                    "{} is a game pack, not a mod",
                    path.display()
                )));
            }
            let mut removes = pack.manifest.port.remove.clone();
            if removes.is_empty() {
                removes = meta.remove.clone();
            }
            let (desc_id, kind, target, base_hash) =
                (meta.id.clone(), meta.kind, meta.target_game.clone(), meta.base_hash.clone());
            let skipped = pack.skipped_native.clone();
            let count = pack.path_index.len();
            (desc_id, kind, target, base_hash, removes, LayerFiles::Pack(Arc::new(pack)), count, skipped)
        };

        if !target.is_empty() && target != base_id {
            return Err(ParadoxError::LayerRefused(format!(
                "{} is a mod for '{target}', not for '{base_id}'",
                path.display()
            )));
        }
        let mut removes = Vec::with_capacity(raw_removes.len());
        for r in &raw_removes {
            let norm = normalize_virtual_path(r)?;
            if norm.is_empty() {
                continue;
            }
            let entry = if r.ends_with('/') { format!("{norm}/") } else { norm };
            // A mod cannot delete the game's code, nor a folder holding it.
            let covers_code = self
                .base
                .manifest
                .files
                .iter()
                .any(|f| (f.executable || is_shared_object_name(&f.path)) && remove_entry_covers(&entry, &f.path));
            if !covers_code {
                removes.push(entry);
            }
        }
        let mut without = Vec::new();
        if kind == PackKind::Data {
            for r in &self.base.manifest.port.remove {
                let norm = normalize_virtual_path(r)?;
                if !norm.is_empty() { without.push(if r.ends_with('/') { format!("{norm}/") } else { norm }); }
            }
        }
        let base_matches = (!base_hash.is_empty()).then(|| base_hash == *self.base_content_hash());
        let info = LayerInfo {
            id: desc_id,
            path: path.to_path_buf(),
            kind,
            files: file_count,
            removes: removes.len(),
            skipped_native: skipped,
            base_matches,
        };
        self.mods.write().unwrap().push(ModLayer { info: info.clone(), files, removes, without });
        Ok(info)
    }

    /// The mounted mod layers, highest priority first.
    pub fn layers(&self) -> Vec<LayerInfo> {
        self.mods.read().unwrap().iter().map(|m| m.info.clone()).collect()
    }

    /// The base pack's build identity (see [`content_hash`]).
    pub fn base_content_hash(&self) -> &str {
        self.base_hash.get_or_init(|| {
            if self.base.quick_meta.content_hash.is_empty() {
                content_hash(&self.base.manifest.files, &self.base.chunk_table)
            } else {
                self.base.quick_meta.content_hash.clone()
            }
        })
    }

    /// Empties the chunk cache and asks the OS to drop its cached pages of every mounted pack,
    /// so the next reads are cold. For benchmarks.
    pub fn drop_caches(&self) {
        let mut cache = self.cache.lock().unwrap();
        cache.lru.clear();
        cache.current_bytes = 0;
        drop(cache);
        drop_os_file_cache(&self.base.file);
        for m in self.mods.read().unwrap().iter() {
            if let LayerFiles::Pack(p) = &m.files {
                drop_os_file_cache(&p.file);
            }
        }
    }

    pub fn archive_path(&self) -> &Path {
        &self.base.path
    }

    pub fn header(&self) -> &PackHeader {
        &self.base.header
    }

    pub fn quick_meta(&self) -> &QuickMeta {
        &self.base.quick_meta
    }

    pub fn manifest(&self) -> &ArchiveManifest {
        &self.base.manifest
    }

    pub fn chunk_entries(&self) -> &[ChunkEntry] {
        &self.base.chunk_table
    }

    pub fn stats(&self) -> VfsStats {
        let c = &self.counters;
        let cache = self.cache.lock().unwrap();
        VfsStats {
            cache_hits: c.cache_hits.load(Ordering::Relaxed),
            cache_misses: c.cache_misses.load(Ordering::Relaxed),
            bytes_served: c.bytes_served.load(Ordering::Relaxed),
            bytes_read_compressed: c.bytes_read_compressed.load(Ordering::Relaxed),
            cached_chunks: cache.lru.len(),
            cached_bytes: cache.current_bytes,
            cow_reads: c.cow_reads.load(Ordering::Relaxed),
            cow_writes: c.cow_writes.load(Ordering::Relaxed),
        }
    }

    /// Resolves a normalized path through deletions → saves (when `include_cow`) → mods → base.
    fn find(&self, norm: &str, include_cow: bool) -> Option<Found> {
        if self.whiteouts.lock().unwrap().contains(norm) {
            return None;
        }
        if include_cow {
            if let Some(cow_path) = self.cow_path_for(norm) {
                if let Ok(meta) = fs::metadata(&cow_path) {
                    return Some(if meta.is_dir() {
                        Found::Dir { from_cow: true, from_mod: false }
                    } else {
                        Found::Cow(cow_path, meta.len())
                    });
                }
            }
        }
        let mods = self.mods.read().unwrap();
        // Files: the first layer that has the path wins; a layer that removes it ends the search.
        let mut hidden = false;
        for m in mods.iter() {
            if let Some(hit) = m.lookup(norm) {
                return Some(Found::Mod(hit));
            }
            if m.hides(norm) {
                hidden = true;
                break;
            }
        }
        if !hidden {
            if let Some(&idx) = self.base.path_index.get(norm) {
                return Some(Found::Base(idx));
            }
        }
        // Folders.
        if norm.is_empty() {
            return Some(Found::Dir { from_cow: false, from_mod: false });
        }
        for m in mods.iter() {
            if m.has_dir(norm) {
                return Some(Found::Dir { from_cow: false, from_mod: true });
            }
            if m.hides(norm) {
                return None;
            }
        }
        self.base
            .dirs
            .contains(norm)
            .then_some(Found::Dir { from_cow: false, from_mod: false })
    }

    /// Checks whether a virtual path exists (saves, mods or the base pack).
    pub fn exists(&self, virtual_path: &str) -> bool {
        self.stat(virtual_path).is_ok()
    }

    pub fn stat(&self, virtual_path: &str) -> Result<VfsStat> {
        let norm = normalize_virtual_path(virtual_path)?;
        let st = |size, is_dir, from_cow_overlay, executable, from_mod| VfsStat {
            size,
            is_dir,
            from_cow_overlay,
            executable,
            from_mod,
        };
        match self.find(&norm, true) {
            Some(Found::Cow(_, size)) => Ok(st(size, false, true, false, false)),
            Some(Found::Mod(Hit::Disk(_, size))) => Ok(st(size, false, false, false, true)),
            Some(Found::Mod(Hit::Pack(layer, idx))) => {
                Ok(st(layer.manifest.files[idx].size, false, false, false, true))
            }
            Some(Found::Base(idx)) => {
                let entry = &self.base.manifest.files[idx];
                Ok(st(entry.size, false, false, entry.executable, false))
            }
            Some(Found::Dir { from_cow, from_mod }) => Ok(st(0, true, from_cow, false, from_mod)),
            None => Err(ParadoxError::NotFound(norm)),
        }
    }

    /// Lists immediate children of a virtual directory, merging saves, mods and the base pack.
    pub fn list_dir(&self, virtual_dir: &str) -> Result<Vec<String>> {
        let norm = normalize_virtual_path(virtual_dir)?;
        let prefix = if norm.is_empty() {
            String::new()
        } else {
            format!("{norm}/")
        };
        let whiteouts = self.whiteouts.lock().unwrap();
        let mods = self.mods.read().unwrap();
        let mut children: HashSet<String> = HashSet::new();
        let mut take = |path: &str, above: &[ModLayer]| {
            if let Some(rest) = path.strip_prefix(&prefix) {
                if let Some(first) = rest.split('/').next() {
                    if !first.is_empty()
                        && !children.contains(first)
                        && !whiteouts.contains(path)
                        && !above.iter().any(|m| m.hides(path))
                    {
                        children.insert(first.to_string());
                    }
                }
            }
        };

        for (i, m) in mods.iter().enumerate() {
            m.for_each_path(|p| take(p, &mods[..i]));
        }
        for entry in &self.base.manifest.files {
            take(&entry.path, &mods);
        }
        drop(mods);
        drop(whiteouts);

        if let Some(cow_dir) = self.cow_path_for(&norm) {
            if let Ok(rd) = fs::read_dir(&cow_dir) {
                for item in rd.flatten() {
                    if let Some(name) = item.file_name().to_str() {
                        children.insert(name.to_string());
                    }
                }
            }
        }

        let mut list: Vec<String> = children.into_iter().collect();
        list.sort();
        Ok(list)
    }

    /// Opens a file for reading from the topmost layer that has it.
    pub fn open_read(&self, virtual_path: &str) -> Result<u64> {
        let norm = normalize_virtual_path(virtual_path)?;
        let kind = match self.find(&norm, true) {
            Some(Found::Cow(path, _)) => OpenFileKind::Disk {
                file: File::open(&path)?,
                writable: false,
                cow: true,
            },
            Some(Found::Mod(Hit::Disk(path, _))) => OpenFileKind::Disk {
                file: File::open(&path)?,
                writable: false,
                cow: false,
            },
            Some(Found::Mod(Hit::Pack(layer, idx))) => OpenFileKind::Archive {
                size: layer.manifest.files[idx].size,
                layer,
                file_index: idx,
                cursor: 0,
                next_offset: 0,
            },
            Some(Found::Base(idx)) => OpenFileKind::Archive {
                layer: Arc::clone(&self.base),
                file_index: idx,
                size: self.base.manifest.files[idx].size,
                cursor: 0,
                next_offset: 0,
            },
            Some(Found::Dir { .. }) | None => return Err(ParadoxError::NotFound(norm)),
        };

        Ok(self.alloc_handle(OpenHandle {
            virtual_path: norm,
            kind,
        }))
    }

    /// Opens or creates a writable file in the copy-on-write saves folder. Without `truncate`,
    /// a file that exists only in a lower layer (a mod or the base pack) is copied up first, so
    /// editing a modded file starts from the mod's version.
    pub fn open_write(&self, virtual_path: &str, truncate: bool) -> Result<u64> {
        let norm = normalize_virtual_path(virtual_path)?;
        let cow_path = self.cow_path_for(&norm).ok_or(ParadoxError::ReadOnlyHandle)?;

        if let Some(parent) = cow_path.parent() {
            fs::create_dir_all(parent)?;
        }

        if !truncate && !cow_path.exists() {
            match self.find(&norm, false) {
                Some(Found::Base(idx)) => {
                    let bytes = self.read_entire_layer_file(&self.base, idx)?;
                    fs::write(&cow_path, &bytes)?;
                    if let Ok(base_hash) = self.file_content_hash(&self.base.manifest.files[idx]) {
                        let copy_hash = blake3::hash(&bytes).to_hex().to_string();
                        self.origins.lock().unwrap().insert(norm.clone(), (base_hash, copy_hash));
                        self.save_origins();
                    }
                }
                Some(Found::Mod(Hit::Pack(layer, idx))) => {
                    let bytes = self.read_entire_layer_file(&layer, idx)?;
                    fs::write(&cow_path, &bytes)?;
                }
                Some(Found::Mod(Hit::Disk(path, _))) => {
                    fs::copy(&path, &cow_path)?;
                }
                _ => {}
            }
        }

        let removed = self.whiteouts.lock().unwrap().remove(&norm);
        if removed {
            self.save_whiteouts();
        }
        let file = OpenOptions::new()
            .create(true)
            .read(true)
            .write(true)
            .truncate(truncate)
            .open(&cow_path)?;

        Ok(self.alloc_handle(OpenHandle {
            virtual_path: norm,
            kind: OpenFileKind::Disk {
                file,
                writable: true,
                cow: true,
            },
        }))
    }

    /// Random-access read at an explicit byte offset without modifying the handle cursor.
    pub fn pread(&self, handle_id: u64, offset: u64, out: &mut [u8]) -> Result<usize> {
        let mut handles = self.handles.lock().unwrap();
        let handle = handles
            .get_mut(&handle_id)
            .ok_or(ParadoxError::InvalidHandle(handle_id))?;

        match &mut handle.kind {
            OpenFileKind::Disk { file, cow, .. } => {
                let prev = file.stream_position()?;
                file.seek(SeekFrom::Start(offset))?;
                let n = file.read(out)?;
                file.seek(SeekFrom::Start(prev))?;
                if *cow {
                    bump(&self.counters.cow_reads, 1);
                }
                bump(&self.counters.bytes_served, n as u64);
                Ok(n)
            }
            OpenFileKind::Archive {
                layer,
                file_index,
                size,
                next_offset,
                ..
            } => {
                let layer = Arc::clone(layer);
                let fidx = *file_index;
                let fsize = *size;
                let readahead = if offset == *next_offset { READAHEAD_CHUNKS } else { 0 };
                drop(handles);
                let n = self.pread_archive_file(&layer, fidx, fsize, offset, out, readahead)?;
                if let Some(handle) = self.handles.lock().unwrap().get_mut(&handle_id) {
                    if let OpenFileKind::Archive { next_offset, .. } = &mut handle.kind {
                        *next_offset = offset + n as u64;
                    }
                }
                Ok(n)
            }
        }
    }

    /// Sequential read advancing the virtual handle cursor.
    pub fn read(&self, handle_id: u64, out: &mut [u8]) -> Result<usize> {
        let (offset, is_disk) = {
            let handles = self.handles.lock().unwrap();
            let handle = handles
                .get(&handle_id)
                .ok_or(ParadoxError::InvalidHandle(handle_id))?;
            match &handle.kind {
                OpenFileKind::Archive { cursor, .. } => (*cursor, false),
                OpenFileKind::Disk { .. } => (0, true),
            }
        };

        if is_disk {
            let mut handles = self.handles.lock().unwrap();
            let handle = handles
                .get_mut(&handle_id)
                .ok_or(ParadoxError::InvalidHandle(handle_id))?;
            if let OpenFileKind::Disk { file, cow, .. } = &mut handle.kind {
                let n = file.read(out)?;
                if *cow {
                    bump(&self.counters.cow_reads, 1);
                }
                bump(&self.counters.bytes_served, n as u64);
                return Ok(n);
            }
        }

        let n = self.pread(handle_id, offset, out)?;
        if let Some(handle) = self.handles.lock().unwrap().get_mut(&handle_id) {
            if let OpenFileKind::Archive { cursor, .. } = &mut handle.kind {
                *cursor += n as u64;
            }
        }
        Ok(n)
    }

    pub fn write(&self, handle_id: u64, data: &[u8]) -> Result<usize> {
        let mut handles = self.handles.lock().unwrap();
        let handle = handles
            .get_mut(&handle_id)
            .ok_or(ParadoxError::InvalidHandle(handle_id))?;
        match &mut handle.kind {
            OpenFileKind::Disk { file, writable, .. } if *writable => {
                let n = file.write(data)?;
                bump(&self.counters.cow_writes, 1);
                Ok(n)
            }
            _ => Err(ParadoxError::ReadOnlyHandle),
        }
    }

    pub fn seek(&self, handle_id: u64, pos: SeekFrom) -> Result<u64> {
        let mut handles = self.handles.lock().unwrap();
        let handle = handles
            .get_mut(&handle_id)
            .ok_or(ParadoxError::InvalidHandle(handle_id))?;
        match &mut handle.kind {
            OpenFileKind::Disk { file, .. } => Ok(file.seek(pos)?),
            OpenFileKind::Archive { size, cursor, .. } => {
                let next: i128 = match pos {
                    SeekFrom::Start(s) => s as i128,
                    SeekFrom::Current(d) => (*cursor as i128) + (d as i128),
                    SeekFrom::End(d) => (*size as i128) + (d as i128),
                };
                if next < 0 {
                    return Err(ParadoxError::InvalidPath("seek before start of file".into()));
                }
                *cursor = next as u64;
                Ok(*cursor)
            }
        }
    }

    pub fn close(&self, handle_id: u64) -> Result<()> {
        self.handles
            .lock()
            .unwrap()
            .remove(&handle_id)
            .map(|_| ())
            .ok_or(ParadoxError::InvalidHandle(handle_id))
    }

    /// Deletes a virtual file: removes its saved copy and, when a mod or the base pack also has
    /// it, records a deletion that hides it from then on (also on later launches).
    pub fn delete_file(&self, virtual_path: &str) -> Result<()> {
        let norm = normalize_virtual_path(virtual_path)?;
        if let Some(cow_path) = self.cow_path_for(&norm) {
            if cow_path.is_file() {
                fs::remove_file(&cow_path)?;
            }
        }
        if self.origins.lock().unwrap().remove(&norm).is_some() {
            self.save_origins();
        }
        let below = matches!(self.find(&norm, false), Some(Found::Base(_) | Found::Mod(_)));
        if below && self.whiteouts.lock().unwrap().insert(norm) {
            self.save_whiteouts();
        }
        Ok(())
    }

    /// Writes the deletion list next to the saves folder (best effort: a failure only means a
    /// deleted file comes back on the next launch).
    fn save_whiteouts(&self) {
        let Some(path) = &self.whiteout_file else {
            return;
        };
        let mut list: Vec<String> = self.whiteouts.lock().unwrap().iter().cloned().collect();
        list.sort();
        let partial = with_suffix(path, ".partial");
        let mut text = list.join("\n");
        text.push('\n');
        if list.is_empty() {
            let _ = fs::remove_file(path);
        } else if fs::write(&partial, text).is_ok() {
            let _ = fs::rename(&partial, path);
        }
    }

    pub fn read_all(&self, virtual_path: &str) -> Result<Vec<u8>> {
        let h = self.open_read(virtual_path)?;
        let st = self.stat(virtual_path)?;
        let mut buf = vec![0u8; st.size as usize];
        let mut total = 0usize;
        while total < buf.len() {
            let n = self.read(h, &mut buf[total..])?;
            if n == 0 {
                break;
            }
            total += n;
        }
        buf.truncate(total);
        self.close(h)?;
        Ok(buf)
    }

    /// Extracts the entire base pack to `out_dir` (for inspection or legacy fallback).
    pub fn extract_all(&self, out_dir: &Path) -> Result<u32> {
        fs::create_dir_all(out_dir)?;
        let mut count = 0u32;
        for (idx, entry) in self.base.manifest.files.iter().enumerate() {
            let dest = out_dir.join(normalize_virtual_path(&entry.path)?);
            self.write_archive_file(idx, &dest)?;
            count += 1;
        }
        Ok(count)
    }

    /// Extracts one base-pack file (saves and mods are ignored) to `out_dir/<virtual_path>`.
    pub fn extract_file(&self, virtual_path: &str, out_dir: &Path) -> Result<PathBuf> {
        let norm = normalize_virtual_path(virtual_path)?;
        let &idx = self
            .base
            .path_index
            .get(&norm)
            .ok_or_else(|| ParadoxError::NotFound(norm.clone()))?;
        let dest = out_dir.join(&norm);
        self.write_archive_file(idx, &dest)?;
        Ok(dest)
    }

    /// Extracts only executable `.so` libraries to a private Android executable directory
    /// so Android's SELinux `W^X` policy allows `dlopen()`. Returns every executable's path,
    /// whether it had to be written or was already current.
    pub fn extract_executables(&self, exec_dir: &Path) -> Result<Vec<PathBuf>> {
        Ok(self
            .sync_executables(exec_dir)?
            .into_iter()
            .map(|exe| exe.path)
            .collect())
    }

    /// Brings the executables in `exec_dir` up to date from the base pack (mods never provide
    /// code). A file is left alone when it has the expected size, its `<file>.b3` side file
    /// identifies the archive content, and its actual bytes match the archive's chunk hashes.
    pub fn sync_executables(&self, exec_dir: &Path) -> Result<Vec<SyncedExecutable>> {
        fs::create_dir_all(exec_dir)?;
        let mut synced = Vec::new();
        for (idx, entry) in self.base.manifest.files.iter().enumerate() {
            if !entry.executable {
                continue;
            }
            let dest = exec_dir.join(normalize_virtual_path(&entry.path)?);
            let hash_file = with_suffix(&dest, ".b3");
            let hash = self.file_content_hash(entry)?;
            let current = fs::symlink_metadata(&dest)
                .is_ok_and(|m| m.is_file() && m.len() == entry.size)
                && fs::read_to_string(&hash_file).is_ok_and(|saved| saved.trim() == hash)
                && self.executable_matches(entry, &dest)?;
            if !current {
                // Drop the old hash first so an interrupted write can never look current.
                match fs::remove_file(&hash_file) {
                    Err(e) if e.kind() != std::io::ErrorKind::NotFound => return Err(e.into()),
                    _ => {}
                }
                self.write_archive_file(idx, &dest)?;
                fs::write(&hash_file, &hash)?;
            }
            synced.push(SyncedExecutable {
                path: dest,
                written: !current,
            });
        }
        Ok(synced)
    }

    /// Blake3 hash identifying a file's content, built from its size and the per-chunk Blake3
    /// digests in the chunk table, so comparing it needs no decompression.
    fn file_content_hash(&self, entry: &VfsFileEntry) -> Result<String> {
        let mut hasher = blake3::Hasher::new();
        hasher.update(&entry.size.to_le_bytes());
        for &chunk_id in &entry.chunks {
            let chunk = self.base.chunk_entry(chunk_id)?;
            hasher.update(&chunk.raw_len.to_le_bytes());
            hasher.update(&chunk.blake3_hash);
        }
        Ok(hasher.finalize().to_hex().to_string())
    }

    fn executable_matches(&self, entry: &VfsFileEntry, path: &Path) -> Result<bool> {
        let Ok(mut file) = File::open(path) else {
            return Ok(false);
        };
        let mut buffer = Vec::new();
        for &id in &entry.chunks {
            let chunk = self.base.chunk_entry(id)?;
            buffer.resize(chunk.raw_len as usize, 0);
            if file.read_exact(&mut buffer).is_err()
                || *blake3::hash(&buffer).as_bytes() != chunk.blake3_hash
            {
                return Ok(false);
            }
        }
        Ok(matches!(file.read(&mut [0u8]), Ok(0)))
    }

    /// Streams one base-pack file to `dest` a chunk at a time, verifying each chunk, through a
    /// temporary file that is renamed into place only when complete.
    fn write_archive_file(&self, file_index: usize, dest: &Path) -> Result<()> {
        if let Some(parent) = dest.parent() {
            fs::create_dir_all(parent)?;
        }
        let partial = with_suffix(dest, ".partial");
        let result = (|| -> Result<()> {
            let entry = &self.base.manifest.files[file_index];
            let mut out = BufWriter::new(File::create(&partial)?);
            let mut written = 0u64;
            let mut buffer = vec![0u8; if entry.runs.is_empty() { 0 } else { 1 << 20 }];
            while !entry.runs.is_empty() && written < entry.size {
                let n = self.pread_archive_file(&self.base, file_index, entry.size, written, &mut buffer, 0)?;
                if n == 0 {
                    break;
                }
                out.write_all(&buffer[..n])?;
                written += n as u64;
            }
            for &chunk_id in &entry.chunks {
                let raw = self.decompress_chunk_uncached(&self.base, chunk_id)?;
                if *blake3::hash(&raw).as_bytes() != self.base.chunk_entry(chunk_id)?.blake3_hash {
                    return Err(ParadoxError::ChunkIntegrityError { chunk_id });
                }
                out.write_all(&raw)?;
                written += raw.len() as u64;
            }
            if written != entry.size {
                return Err(ParadoxError::Corrupted(format!(
                    "{}: expected {} bytes, chunks hold {written}",
                    entry.path, entry.size
                )));
            }
            out.flush()?;
            drop(out);
            fs::rename(&partial, dest)?;
            Ok(())
        })();
        if result.is_err() {
            let _ = fs::remove_file(&partial);
        }
        result
    }

    /// Verifies every chunk of the base pack against its stored 256-bit Blake3 digest.
    pub fn verify_integrity(&self) -> Result<u32> {
        for chunk_id in 0..self.base.chunk_table.len() as u32 {
            let raw = self.decompress_chunk_uncached(&self.base, chunk_id)?;
            let actual = *blake3::hash(&raw).as_bytes();
            if actual != self.base.chunk_table[chunk_id as usize].blake3_hash {
                return Err(ParadoxError::ChunkIntegrityError { chunk_id });
            }
        }
        Ok(self.base.chunk_table.len() as u32)
    }

    /// Checks one of `parts` shares of the base pack the same way, on up to four threads. Whoever asks for one share after the other
    /// knows how far it is, and can stop in between.
    pub fn verify_part(&self, part: u32, parts: u32) -> Result<()> {
        let all = self.base.chunk_table.len() as u64;
        let edge = |n: u32| (all * n.min(parts) as u64 / parts.max(1) as u64) as u32;
        let (next, end) = (AtomicU32::new(edge(part)), edge(part.saturating_add(1)));
        let wrong: Mutex<Option<ParadoxError>> = Mutex::new(None);
        std::thread::scope(|s| {
            for _ in 0..std::thread::available_parallelism().map_or(2, |n| n.get()).clamp(1, 4) {
                s.spawn(|| {
                    while wrong.lock().unwrap().is_none() {
                        let chunk_id = next.fetch_add(1, Ordering::Relaxed);
                        if chunk_id >= end {
                            break;
                        }
                        let good = self
                            .decompress_chunk_uncached(&self.base, chunk_id)
                            .map(|raw| *blake3::hash(&raw).as_bytes() == self.base.chunk_table[chunk_id as usize].blake3_hash);
                        if !good.is_ok_and(|same| same) {
                            wrong.lock().unwrap().get_or_insert(ParadoxError::ChunkIntegrityError { chunk_id });
                        }
                    }
                });
            }
        });
        wrong.into_inner().unwrap().map_or(Ok(()), Err)
    }

    fn alloc_handle(&self, handle: OpenHandle) -> u64 {
        let id = self.next_handle.fetch_add(1, Ordering::Relaxed);
        self.handles.lock().unwrap().insert(id, handle);
        id
    }

    fn cow_path_for(&self, norm: &str) -> Option<PathBuf> {
        self.cow_root.as_ref().map(|root| root.join(norm))
    }

    fn read_entire_layer_file(&self, layer: &PackLayer, idx: usize) -> Result<Vec<u8>> {
        let size = layer.manifest.files[idx].size;
        let mut buf = vec![0u8; size as usize];
        let n = self.pread_archive_file(layer, idx, size, 0, &mut buf, 0)?;
        buf.truncate(n);
        Ok(buf)
    }

    /// Reads from one archive file. With `readahead` > 0 (a sequential scan), a read that has to
    /// decompress also decodes up to that many following compressed chunks into the cache, all
    /// in parallel, so the reads after it are cache hits.
    fn pread_archive_file(
        &self,
        layer: &PackLayer,
        file_index: usize,
        file_size: u64,
        offset: u64,
        out: &mut [u8],
        readahead: usize,
    ) -> Result<usize> {
        if offset >= file_size || out.is_empty() {
            return Ok(0);
        }
        let entry: &VfsFileEntry = &layer.manifest.files[file_index];
        let total = out.len().min((file_size - offset) as usize);
        let out = &mut out[..total];
        if entry.runs.is_empty() {
            return self.pread_chunks(layer, |slot| entry.chunks.get(slot).copied(), offset, out, readahead);
        }
        // The runs this read touches, each a plain stretch of the block store.
        let count = layer.chunk_table.len();
        let in_store = |slot: usize| (slot < count).then_some(slot as u32);
        let mut served = 0usize;
        let mut run_at = 0u64;
        for run in &entry.runs {
            let run_end = run_at + run.len;
            let at = offset + served as u64;
            if at < run_end {
                let skip = at - run_at;
                let take = ((run.len - skip) as usize).min(total - served);
                let dst = &mut out[served..served + take];
                // Read ahead only within the run: what follows it belongs to other files.
                let left = (run.len - skip - take as u64).div_ceil(u64::from(layer.header.chunk_size)) as usize;
                let n = self.pread_chunks(layer, in_store, run.at + skip, dst, readahead.min(left))?;
                served += n;
                if n < take || served == total {
                    break;
                }
            }
            run_at = run_end;
        }
        Ok(served)
    }

    /// The bytes at `offset` of a row of equally long chunks, `chunk_at(0)`, `chunk_at(1)`, ...
    fn pread_chunks(
        &self,
        layer: &PackLayer,
        chunk_at: impl Fn(usize) -> Option<u32>,
        offset: u64,
        out: &mut [u8],
        readahead: usize,
    ) -> Result<usize> {
        let chunk_size = layer.header.chunk_size as u64;
        let mut rest = out;
        let mut cur_offset = offset;
        let mut served = 0usize;
        // Whole compressed chunks missing from the cache. They are decompressed at the end,
        // in parallel when there are several.
        let mut whole: Vec<(&ChunkEntry, &mut [u8])> = Vec::new();
        let mut decoded_partial = false;

        while !rest.is_empty() {
            let chunk_slot = (cur_offset / chunk_size) as usize;
            let in_chunk_off = (cur_offset % chunk_size) as usize;
            let Some(chunk_id) = chunk_at(chunk_slot) else {
                break;
            };
            let meta = layer.chunk_entry(chunk_id)?;
            let raw_len = meta.raw_len as usize;
            if in_chunk_off >= raw_len {
                break;
            }
            let take = rest.len().min(raw_len - in_chunk_off);
            let (dst, tail) = std::mem::take(&mut rest).split_at_mut(take);
            rest = tail;

            let cached = self.cache.lock().unwrap().get(layer.cache_key(chunk_id));
            if let Some(data) = cached {
                bump(&self.counters.cache_hits, 1);
                dst.copy_from_slice(&data[in_chunk_off..in_chunk_off + take]);
            } else if meta.codec == ChunkCodec::Store
                && (layer.seen_good.is_none() || (take < raw_len && layer.is_marked_good(chunk_id)))
            {
                // Stored chunks are plain bytes in the archive, so read just the requested range
                // straight into the caller's buffer: the same single read an unpacked file needs.
                read_exact_at(&layer.file, dst, meta.offset + in_chunk_off as u64)?;
                bump(&self.counters.cache_misses, 1);
                bump(&self.counters.bytes_read_compressed, take as u64);
            } else if take == raw_len {
                // The caller wants the whole chunk: decompress into its buffer and skip the cache,
                // which would only add a copy and evict chunks other readers still need.
                whole.push((meta, dst));
            } else {
                let data = self.load_chunk_into_cache(layer, chunk_id)?;
                dst.copy_from_slice(&data[in_chunk_off..in_chunk_off + take]);
                decoded_partial = true;
            }
            served += take;
            cur_offset += take as u64;
        }

        // Read-ahead: only when this read had to decompress, so a scan over cached or stored
        // data costs nothing extra.
        let mut ahead: Vec<(u32, &ChunkEntry)> = Vec::new();
        if readahead > 0 && (decoded_partial || !whole.is_empty()) {
            let first = cur_offset.div_ceil(chunk_size) as usize;
            let cache = self.cache.lock().unwrap();
            for chunk_id in (first..first + readahead).map_while(&chunk_at) {
                let meta = layer.chunk_entry(chunk_id)?;
                if meta.codec != ChunkCodec::Store
                    && !cache.lru.contains(&layer.cache_key(chunk_id))
                    && !ahead.iter().any(|&(id, _)| id == chunk_id)
                {
                    ahead.push((chunk_id, meta));
                }
            }
        }

        bump(&self.counters.cache_misses, (whole.len() + ahead.len()) as u64);
        if whole.len() + ahead.len() > 1 {
            let decoded: Vec<(u32, Vec<u8>)> = decode_pool().install(|| {
                use rayon::prelude::*;
                let (into_caller, into_cache) = rayon::join(
                    || {
                        whole
                            .into_par_iter()
                            .try_for_each(|(meta, dst)| self.decompress_into(layer, meta, dst))
                    },
                    || {
                        ahead
                            .into_par_iter()
                            .map(|(id, meta)| {
                                let mut raw = vec![0u8; meta.raw_len as usize];
                                self.decompress_into(layer, meta, &mut raw).map(|()| (id, raw))
                            })
                            .collect::<Result<Vec<_>>>()
                    },
                );
                into_caller.and(into_cache)
            })?;
            let mut cache = self.cache.lock().unwrap();
            for (id, raw) in decoded {
                cache.put(layer.cache_key(id), Arc::new(raw));
            }
        } else if let Some((meta, dst)) = whole.pop() {
            self.decompress_into(layer, meta, dst)?;
        } else if let Some((id, _)) = ahead.pop() {
            self.load_chunk_into_cache(layer, id)?;
        }

        bump(&self.counters.bytes_served, served as u64);
        Ok(served)
    }

    fn load_chunk_into_cache(&self, layer: &PackLayer, chunk_id: u32) -> Result<Arc<Vec<u8>>> {
        let raw = Arc::new(self.decompress_chunk_uncached(layer, chunk_id)?);
        layer.mark_good(chunk_id);
        self.cache.lock().unwrap().put(layer.cache_key(chunk_id), Arc::clone(&raw));
        bump(&self.counters.cache_misses, 1);
        Ok(raw)
    }

    fn decompress_chunk_uncached(&self, layer: &PackLayer, chunk_id: u32) -> Result<Vec<u8>> {
        let meta = layer.chunk_entry(chunk_id)?;
        let mut raw = vec![0u8; meta.raw_len as usize];
        self.decompress_into(layer, meta, &mut raw)?;
        Ok(raw)
    }

    /// Reads one chunk from a layer's archive and writes its raw bytes into `dst`, which must be
    /// exactly `meta.raw_len` long.
    fn decompress_into(&self, layer: &PackLayer, meta: &ChunkEntry, dst: &mut [u8]) -> Result<()> {
        self.decode_chunk(layer, meta, dst)?;
        if layer.seen_good.is_some() && *blake3::hash(dst).as_bytes() != meta.blake3_hash {
            dst.fill(0);
            return Err(ParadoxError::Untrusted(trust::CHANGED.into()));
        }
        Ok(())
    }

    fn decode_chunk(&self, layer: &PackLayer, meta: &ChunkEntry, dst: &mut [u8]) -> Result<()> {
        bump(&self.counters.bytes_read_compressed, meta.compressed_len as u64);
        if meta.codec == ChunkCodec::Store {
            if meta.compressed_len != meta.raw_len {
                return Err(ParadoxError::Corrupted(format!(
                    "stored chunk at {} is {} bytes but should hold {}",
                    meta.offset, meta.compressed_len, meta.raw_len
                )));
            }
            return Ok(read_exact_at(&layer.file, dst, meta.offset)?);
        }
        COMPRESSED_SCRATCH.with(|scratch| {
            let mut scratch = scratch.borrow_mut();
            let len = meta.compressed_len as usize;
            if scratch.len() < len {
                scratch.resize(len, 0);
            }
            let src = &mut scratch[..len];
            read_exact_at(&layer.file, src, meta.offset)?;
            layer.decoders.decompress(meta.codec, &layer.dict_bytes, src, dst)
        })
    }
}
