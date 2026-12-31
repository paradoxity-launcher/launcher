// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
use std::collections::HashMap;
use std::ffi::OsString;
use std::fs::{self, File};
use std::io::{BufReader, BufWriter, Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::process::Command;
use std::time::Instant;

use rayon::prelude::*;
use walkdir::WalkDir;
use zstd::bulk::Compressor;

use crate::error::{ParadoxError, Result};
use crate::format::{
    is_shared_object_name, normalize_virtual_path, ArchiveManifest, AssetClass, ChunkCodec,
    ChunkEntry, EmbeddedArt, EmbeddedBlob, PackHeader, PackKind, PackMagic, PackProfile,
    PortDescriptor, QuickMeta, VfsFileEntry, FLAG_DEDUP_ENABLED, FLAG_HAS_DICT,
    FLAG_MANIFEST_ZSTD, FLAG_TRANSCODED, HEADER_SIZE, PACK_VERSION, PACK_VERSION_RUNS, Run, RUN_BLOCK,
};

/// Unique chunks compressed (in parallel) and written out per batch.
const BATCH_MAX_CHUNKS: usize = 256;
/// Raw-byte cap per batch, so large `--chunk-kb` values don't inflate memory use.
const BATCH_MAX_BYTES: usize = 64 * 1024 * 1024;
/// Read-ahead buffer for source files.
const READ_BUFFER_BYTES: usize = 1024 * 1024;

/// An extra source directory whose files appear under `virtual_prefix/` in the archive.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ExtraInput {
    pub virtual_prefix: String,
    pub source_dir: PathBuf,
}

#[derive(Debug, Clone)]
pub struct PackOptions {
    pub profile: PackProfile,
    pub chunk_size: usize,
    pub enable_dedup: bool,
    pub train_dictionary: bool,
    pub transcode_media: bool,
    pub strip_languages: Vec<String>,
    pub title_override: Option<String>,
    pub id_override: Option<String>,
    pub engine_override: Option<String>,
    /// Additional directories mounted under a virtual prefix, packed without copying them.
    pub extra_inputs: Vec<ExtraInput>,
    /// Wildcard patterns (`*`, `?`) of files to leave out. A pattern without `/` matches the
    /// file name in any directory; otherwise it matches the whole virtual path. Case-insensitive.
    pub exclude_patterns: Vec<String>,
    /// Minimum saving (percent of a chunk) for keeping it compressed. `None` uses the profile's
    /// [`PackProfile::min_saving_percent`].
    pub min_saving_percent: Option<u32>,
    /// `Gpack` writes the pre-rename magic, for launchers that predate `.paradox`.
    pub magic: PackMagic,
    /// Overrides the descriptor's `kind` (`paradox mod pack` sets `Mod`).
    pub kind_override: Option<PackKind>,
    /// Overrides the descriptor's `target_game` (mods).
    pub target_game: Option<String>,
    /// Overrides the descriptor's `base_hash` (mods: the game build they were made for).
    pub base_hash: Option<String>,
    /// The previous build of the same pack. Its dictionary is reused and every chunk it already
    /// holds is copied byte for byte instead of being compressed again, so unchanged content
    /// gives identical bytes and a launcher update only downloads what changed.
    pub base_pack: Option<PathBuf>,
    /// With `base_pack`: train a new dictionary anyway. Every dictionary-coded chunk changes,
    /// so the next update downloads all of them.
    pub retrain_dictionary: bool,
    /// Store every [`RUN_BLOCK`] of the content once, wherever it repeats (data packs only).
    /// Finds far more repeats than whole chunks do, for a little memory while packing.
    pub block_dedup: bool,
}

impl Default for PackOptions {
    fn default() -> Self {
        Self {
            profile: PackProfile::Handheld,
            chunk_size: 128 * 1024,
            enable_dedup: true,
            train_dictionary: true,
            transcode_media: false,
            strip_languages: Vec::new(),
            title_override: None,
            id_override: None,
            engine_override: None,
            extra_inputs: Vec::new(),
            exclude_patterns: Vec::new(),
            min_saving_percent: None,
            magic: PackMagic::Paradox,
            kind_override: None,
            target_game: None,
            base_hash: None,
            base_pack: None,
            retrain_dictionary: false,
            block_dedup: false,
        }
    }
}

#[derive(Debug, Clone, Default)]
pub struct CategoryStats {
    pub file_count: u32,
    pub original_bytes: u64,
    pub stored_raw_bytes: u64,
    pub compressed_bytes: u64,
}

#[derive(Debug, Clone)]
pub struct PackReport {
    pub output_path: PathBuf,
    pub profile: PackProfile,
    pub file_count: u32,
    pub skipped_language_files: u32,
    /// Virtual paths left out because they matched an exclude pattern.
    pub excluded_files: Vec<String>,
    /// Words in `port.json` that nobody knows here. They are not in the pack.
    pub unknown: Vec<String>,
    pub total_chunks: u32,
    pub unique_chunks: u32,
    pub original_raw_bytes: u64,
    pub stored_raw_bytes: u64,
    pub archive_file_bytes: u64,
    pub dedup_saved_bytes: u64,
    pub transcode_saved_bytes: u64,
    pub dict_size_bytes: usize,
    /// Chunks copied unchanged from [`PackOptions::base_pack`], and their stored size.
    pub reused_chunks: u32,
    pub reused_stored_bytes: u64,
    /// True when the dictionary came from the base pack.
    pub reused_dictionary: bool,
    pub elapsed_ms: u128,
    pub categories: HashMap<AssetClass, CategoryStats>,
}

struct SourceFile {
    path: PathBuf,
    virtual_path: String,
    /// Index into the [`VirtualSource`]'s files, when the file is not on disk.
    virtual_index: Option<usize>,
}

/// Files that are not in a directory (e.g. read straight out of a disc image), packed as if
/// they were. `open` may be called more than once per file.
pub trait VirtualSource: Sync {
    /// Virtual path (`/`-separated, relative to the pack root) of every file.
    fn files(&self) -> Vec<String>;
    fn open(&self, index: usize) -> std::io::Result<Box<dyn Read + Send + '_>>;
}

fn open_source<'a>(file: &SourceFile, extra: Option<&'a dyn VirtualSource>) -> Result<Box<dyn Read + Send + 'a>> {
    Ok(match (file.virtual_index, extra) {
        (Some(i), Some(src)) => src.open(i)?,
        _ => Box::new(File::open(&file.path)?),
    })
}

#[derive(Default)]
struct SourceList {
    files: Vec<SourceFile>,
    skipped_language_files: u32,
    excluded_files: Vec<String>,
}

struct PendingChunk {
    raw_data: Vec<u8>,
    hash: [u8; 32],
    prefer_dict: bool,
    /// Category of the first file referencing this chunk (for compressed-size stats).
    owner: AssetClass,
    /// The stored form copied from the base pack, written as is.
    stored: Option<(ChunkCodec, Vec<u8>)>,
}

struct CompressedChunkResult {
    codec: ChunkCodec,
    raw_len: u32,
    hash: [u8; 32],
    payload: Vec<u8>,
}

/// Collects unique chunks, compresses them a batch at a time, and appends them to the archive
/// in chunk-id order. Memory use is bounded by the batch limits, not by the input size.
struct ChunkSink<'a> {
    writer: BufWriter<File>,
    cursor: u64,
    dict_bytes: &'a [u8],
    zstd_level: i32,
    min_saving_percent: u32,
    pending: Vec<PendingChunk>,
    pending_bytes: usize,
    entries: Vec<ChunkEntry>,
}

/// The block store of a data pack while it is written: new blocks fill chunks in order, so a
/// block's number is also its place. Only the hashes are kept, about 25 bytes a block.
struct BlockStore {
    seen: HashMap<[u32; 4], u32>,
    chunk: Vec<u8>,
    chunk_size: usize,
}

impl BlockStore {
    /// Adds `piece` of a file (whole blocks, except at the file's end) to `runs` and returns how
    /// many of its bytes were there already.
    fn add(
        &mut self,
        piece: &[u8],
        owner: AssetClass,
        runs: &mut Vec<Run>,
        sink: &mut ChunkSink,
        categories: &mut HashMap<AssetClass, CategoryStats>,
    ) -> Result<u64> {
        let mut known = 0u64;
        let mut padded = [0u8; RUN_BLOCK];
        for part in piece.chunks(RUN_BLOCK) {
            // A file's last block is filled up with zeros so that every block has the same size.
            let block: &[u8] = if part.len() == RUN_BLOCK {
                part
            } else {
                padded[..part.len()].copy_from_slice(part);
                &padded
            };
            let hash = blake3::hash(block);
            let h = hash.as_bytes();
            let key = std::array::from_fn(|i| u32::from_le_bytes(h[i * 4..i * 4 + 4].try_into().unwrap()));
            let next = u32::try_from(self.seen.len()).map_err(|_| ParadoxError::Compression("too many blocks for one pack".into()))?;
            let number = *self.seen.entry(key).or_insert(next);
            if number == next {
                self.chunk.extend_from_slice(block);
                if self.chunk.len() == self.chunk_size {
                    self.flush(owner, sink, categories)?;
                }
            } else {
                known += part.len() as u64;
            }
            let at = u64::from(number) * RUN_BLOCK as u64;
            match runs.last_mut() {
                Some(r) if r.at + r.len == at => r.len += part.len() as u64,
                _ => runs.push(Run { at, len: part.len() as u64 }),
            }
        }
        Ok(known)
    }

    fn flush(&mut self, owner: AssetClass, sink: &mut ChunkSink, categories: &mut HashMap<AssetClass, CategoryStats>) -> Result<()> {
        if self.chunk.is_empty() {
            return Ok(());
        }
        let raw_data = std::mem::replace(&mut self.chunk, Vec::with_capacity(self.chunk_size));
        let hash = *blake3::hash(&raw_data).as_bytes();
        sink.push(PendingChunk { raw_data, hash, prefer_dict: false, owner, stored: None }, categories)?;
        Ok(())
    }
}

impl ChunkSink<'_> {
    /// Queues a unique chunk and returns its chunk id.
    fn push(
        &mut self,
        chunk: PendingChunk,
        categories: &mut HashMap<AssetClass, CategoryStats>,
    ) -> Result<u32> {
        let id = (self.entries.len() + self.pending.len()) as u32;
        self.pending_bytes += chunk.raw_data.len();
        self.pending.push(chunk);
        if self.pending.len() >= BATCH_MAX_CHUNKS || self.pending_bytes >= BATCH_MAX_BYTES {
            self.flush_batch(categories)?;
        }
        Ok(id)
    }

    fn flush_batch(&mut self, categories: &mut HashMap<AssetClass, CategoryStats>) -> Result<()> {
        let dict = self.dict_bytes;
        let level = self.zstd_level;
        let min_saving = self.min_saving_percent;
        // Rayon's indexed collect keeps the original order.
        let results: Vec<(AssetClass, CompressedChunkResult)> = std::mem::take(&mut self.pending)
            .into_par_iter()
            .map(|chunk| {
                let owner = chunk.owner;
                compress_chunk(chunk, dict, level, min_saving).map(|res| (owner, res))
            })
            .collect::<Result<Vec<_>>>()?;
        self.pending_bytes = 0;

        for (owner, res) in results {
            self.entries.push(ChunkEntry {
                offset: self.cursor,
                compressed_len: res.payload.len() as u32,
                raw_len: res.raw_len,
                codec: res.codec,
                flags: 0,
                blake3_hash: res.hash,
            });
            self.writer.write_all(&res.payload)?;
            self.cursor += res.payload.len() as u64;
            categories.entry(owner).or_default().compressed_bytes += res.payload.len() as u64;
        }
        Ok(())
    }
}

/// Deletes a temporary file when dropped, unless it has been disarmed.
struct TempFile {
    path: PathBuf,
    armed: bool,
}

impl TempFile {
    fn new(path: PathBuf) -> Self {
        Self { path, armed: true }
    }
}

impl Drop for TempFile {
    fn drop(&mut self) {
        if self.armed {
            let _ = fs::remove_file(&self.path);
        }
    }
}

/// The previous build named by [`PackOptions::base_pack`]: its dictionary and an index of its
/// chunks by content hash.
struct BasePack {
    file: File,
    dict: Vec<u8>,
    dict_matches: bool,
    chunks: HashMap<[u8; 32], ChunkEntry>,
}

impl BasePack {
    fn open(path: &Path, chunk_size: usize) -> Result<Self> {
        let mut file = File::open(path)?;
        let mut header_buf = [0u8; HEADER_SIZE];
        file.read_exact(&mut header_buf)?;
        let header = PackHeader::from_bytes(&header_buf)?;
        if header.chunk_size as usize != chunk_size {
            return Err(ParadoxError::Corrupted(format!(
                "base pack {} uses {} KiB chunks; pack with --chunk-kb {} so its chunks can be reused",
                path.display(),
                header.chunk_size / 1024,
                header.chunk_size / 1024
            )));
        }
        let mut dict = vec![0u8; header.dict_len as usize];
        if !dict.is_empty() {
            file.seek(SeekFrom::Start(header.dict_offset))?;
            file.read_exact(&mut dict)?;
        }
        let mut table = vec![0u8; header.chunk_count as usize * crate::format::CHUNK_ENTRY_SIZE];
        file.seek(SeekFrom::Start(header.chunk_table_offset))?;
        file.read_exact(&mut table)?;
        let mut chunks = HashMap::with_capacity(header.chunk_count as usize);
        for raw in table.chunks_exact(crate::format::CHUNK_ENTRY_SIZE) {
            let entry = ChunkEntry::from_bytes(raw.try_into().unwrap())?;
            chunks.entry(entry.blake3_hash).or_insert(entry);
        }
        Ok(Self {
            file,
            dict,
            dict_matches: false,
            chunks,
        })
    }

    /// The base pack's stored form of the chunk with this content hash, when it can be copied.
    fn stored_chunk(&mut self, hash: &[u8; 32], raw_len: usize) -> Result<Option<(ChunkCodec, Vec<u8>)>> {
        let Some(entry) = self.chunks.get(hash) else {
            return Ok(None);
        };
        if entry.raw_len as usize != raw_len || (entry.codec == ChunkCodec::ZstdDict && !self.dict_matches) {
            return Ok(None);
        }
        let mut payload = vec![0u8; entry.compressed_len as usize];
        self.file.seek(SeekFrom::Start(entry.offset))?;
        self.file.read_exact(&mut payload)?;
        Ok(Some((entry.codec, payload)))
    }
}

pub fn pack_directory(
    input_dir: &Path,
    output_path: &Path,
    options: &PackOptions,
) -> Result<PackReport> {
    pack_with_source(input_dir, output_path, options, None)
}

/// [`pack_directory`] plus the files of `extra` (which win nothing: a path in both is an error).
pub fn pack_with_source(
    input_dir: &Path,
    output_path: &Path,
    options: &PackOptions,
    extra: Option<&dyn VirtualSource>,
) -> Result<PackReport> {
    let start = Instant::now();
    if !input_dir.is_dir() {
        return Err(ParadoxError::NotFound(format!(
            "input directory not found: {}",
            input_dir.display()
        )));
    }

    let chunk_size = options.chunk_size.clamp(16 * 1024, 4 * 1024 * 1024);

    // 1. Load port.json (game) or mod.json (mod), or synthesize from the directory name.
    let (mut port, descriptor_file) = load_or_default_port(input_dir, options)?;
    // A name that begins with a sign is a note of whoever wrote it.
    let unknown: Vec<String> = port.unknown.keys().filter(|k| k.starts_with(char::is_alphanumeric)).cloned().collect();
    if let Some(ref title) = options.title_override {
        port.title = title.clone();
    }
    if let Some(ref id) = options.id_override {
        port.id = id.clone();
    }
    if let Some(ref engine) = options.engine_override {
        port.engine = engine.clone();
    }
    if let Some(kind) = options.kind_override {
        port.kind = kind;
    }
    if let Some(ref target) = options.target_game {
        port.target_game = target.clone();
    }
    if let Some(ref hash) = options.base_hash {
        port.base_hash = hash.clone();
    }
    // Art is read from files and stored as plain blobs for the launcher, not as game files.
    let art_files: Vec<(&str, PathBuf)> = [
        ("cover", &port.art.cover),
        ("fanart", &port.art.fanart),
        ("icon", &port.art.icon),
        ("touch", &port.art.touch),
        ("trailer", &port.art.trailer),
        ("logo", &port.art.logo),
    ]
    .into_iter()
    .filter(|(_, rel)| !rel.is_empty())
    .map(|(slot, rel)| (slot, input_dir.join(rel)))
    .collect();
    for (slot, path) in &art_files {
        if !path.is_file() {
            return Err(ParadoxError::NotFound(format!("{slot} art: {}", path.display())));
        }
    }

    if let Some(parent) = output_path.parent() {
        if !parent.as_os_str().is_empty() {
            fs::create_dir_all(parent)?;
        }
    }
    let partial_path = with_suffix(output_path, ".partial");

    // 2. Discover & filter files. Nothing is read yet.
    let mut never_pack: Vec<&Path> = vec![output_path, &partial_path];
    // Neither a mod nor a look may bring code of its own.
    let no_code = port.kind.is_layer() || port.kind == PackKind::Look;
    if no_code {
        // A mod's own descriptor is not one of the game's files.
        if let Some(desc) = &descriptor_file {
            never_pack.push(desc);
        }
    }
    never_pack.extend(art_files.iter().map(|(_, p)| p.as_path()));
    if let Some(base) = &options.base_pack {
        never_pack.push(base);
    }
    let mut blocks = if options.block_dedup {
        if port.kind != PackKind::Data || options.base_pack.is_some() || chunk_size % RUN_BLOCK != 0 {
            return Err(ParadoxError::InvalidPath("block dedup is only for data packs, without a base pack".into()));
        }
        Some(BlockStore { seen: HashMap::new(), chunk: Vec::with_capacity(chunk_size), chunk_size })
    } else {
        None
    };
    let sources = collect_sources(input_dir, options, &never_pack, extra)?;
    // The folder of the look, with its slash: "" for a pack that is nothing else.
    let look = match (port.kind, port.skin.trim_matches('/')) {
        (PackKind::Look, _) => Some(String::new()),
        (_, "") => None,
        (_, folder) => Some(format!("{folder}/")),
    };
    if let Some(folder) = &look {
        let wanted = format!("{folder}skin.json");
        if !sources.files.iter().any(|f| f.virtual_path == wanted) {
            return Err(ParadoxError::NotFound(format!("{wanted}, the description of the look")));
        }
    }
    if no_code {
        if let Some(native) = sources.files.iter().find(|f| is_shared_object_name(&f.virtual_path)) {
            return Err(ParadoxError::InvalidPath(format!(
                "mods cannot contain native libraries: {} (code only comes from the game's own pack)",
                native.virtual_path
            )));
        }
    }

    // 3. The base pack's dictionary (so its chunks can be copied as they are), or a new one
    //    trained on the leading bytes of script/text/data files.
    let mut base = match &options.base_pack {
        Some(path) => Some(BasePack::open(path, chunk_size)?),
        None => None,
    };
    let reused_dictionary = base.is_some() && !options.retrain_dictionary;
    let dict_bytes: Vec<u8> = match &base {
        Some(b) if reused_dictionary => b.dict.clone(),
        _ if options.train_dictionary && blocks.is_none() => train_zstd_dictionary(&sources.files, extra)?,
        _ => Vec::new(),
    };
    if let Some(b) = &mut base {
        // Dictionary-coded chunks only decode with the dictionary they were made with.
        b.dict_matches = b.dict == dict_bytes;
    }
    let mut reused_chunks = 0u32;
    let mut reused_stored_bytes = 0u64;

    // 4. Write the binary layout:
    //    [Header 80B] [Dictionary] [Chunk Payloads...] [Art blobs] [Chunk Table]
    //    [Compressed Manifest] [QuickMeta JSON]
    // The archive is built next to the destination and renamed into place once complete.
    let mut partial = TempFile::new(partial_path);
    let mut writer = BufWriter::new(File::create(&partial.path)?);

    // Reserve header bytes.
    writer.write_all(&[0u8; HEADER_SIZE])?;
    let mut cursor: u64 = HEADER_SIZE as u64;

    // Dictionary section.
    let dict_offset = if dict_bytes.is_empty() { 0 } else { cursor };
    let dict_len = dict_bytes.len() as u32;
    if !dict_bytes.is_empty() {
        writer.write_all(&dict_bytes)?;
        cursor += dict_bytes.len() as u64;
    }

    // 5. Stream every file chunk by chunk: Blake3 dedup, then batched parallel compression.
    let zstd_level = options.profile.zstd_level();
    let mut sink = ChunkSink {
        writer,
        cursor,
        dict_bytes: &dict_bytes,
        zstd_level,
        min_saving_percent: options
            .min_saving_percent
            .unwrap_or_else(|| options.profile.min_saving_percent())
            .min(99),
        pending: Vec::with_capacity(BATCH_MAX_CHUNKS),
        pending_bytes: 0,
        entries: Vec::new(),
    };

    let mut hash_to_chunk_id: HashMap<[u8; 32], u32> = HashMap::new();
    let mut manifest_files: Vec<VfsFileEntry> = Vec::with_capacity(sources.files.len());
    let mut total_chunks = 0u32;
    let mut dedup_saved_bytes = 0u64;
    let mut transcode_saved_bytes = 0u64;
    let mut original_raw_bytes = 0u64;
    let mut stored_raw_bytes = 0u64;
    let mut any_transcoded = false;
    let mut categories: HashMap<AssetClass, CategoryStats> = HashMap::new();
    let mut piece = vec![0u8; chunk_size];

    for source in &sources.files {
        let asset_class = AssetClass::classify(&source.virtual_path);
        // Set from the first chunk: only real ELF shared objects are marked executable.
        let mut starts_with_elf_magic = false;

        // Optional FFmpeg H.265/Opus media transcoding in Handheld/Ultra profiles.
        let transcode = if options.transcode_media && options.profile != PackProfile::Lossless && source.virtual_index.is_none()
            && !look.as_ref().is_some_and(|folder| source.virtual_path.starts_with(folder.as_str()))
        {
            let source_len = fs::metadata(&source.path)?.len();
            try_transcode_media(&source.path, asset_class, options.profile)
                .map(TempFile::new)
                .filter(|tmp| fs::metadata(&tmp.path).is_ok_and(|m| m.len() < source_len))
                .map(|tmp| (tmp, source_len))
        } else {
            None
        };
        let read_path = transcode
            .as_ref()
            .map_or(source.path.as_path(), |(tmp, _)| tmp.path.as_path());

        let prefer_dict = asset_class.prefers_dictionary() && !dict_bytes.is_empty();
        let opened: Box<dyn Read + Send> = if transcode.is_some() { Box::new(File::open(read_path)?) } else { open_source(source, extra)? };
        let mut reader = BufReader::with_capacity(READ_BUFFER_BYTES, opened);
        let mut file_chunk_ids = Vec::new();
        let mut runs = Vec::new();
        let mut stored_size = 0u64;

        loop {
            let filled = read_piece(&mut reader, &mut piece)?;
            if filled == 0 {
                break;
            }
            let slice = &piece[..filled];
            if stored_size == 0 {
                starts_with_elf_magic = slice.starts_with(b"\x7fELF");
            }
            stored_size += filled as u64;
            if let Some(store) = &mut blocks {
                dedup_saved_bytes += store.add(slice, asset_class, &mut runs, &mut sink, &mut categories)?;
                continue;
            }
            total_chunks += 1;

            let hash = *blake3::hash(slice).as_bytes();
            if options.enable_dedup {
                if let Some(&existing_id) = hash_to_chunk_id.get(&hash) {
                    file_chunk_ids.push(existing_id);
                    dedup_saved_bytes += filled as u64;
                    continue;
                }
            }
            let stored = match &mut base {
                Some(b) => b.stored_chunk(&hash, filled)?,
                None => None,
            };
            if let Some((_, payload)) = &stored {
                reused_chunks += 1;
                reused_stored_bytes += payload.len() as u64;
            }
            let new_id = sink.push(
                PendingChunk {
                    raw_data: slice.to_vec(),
                    hash,
                    prefer_dict,
                    owner: asset_class,
                    stored,
                },
                &mut categories,
            )?;
            if options.enable_dedup {
                hash_to_chunk_id.insert(hash, new_id);
            }
            file_chunk_ids.push(new_id);
        }

        let transcoded = transcode.is_some();
        let original_size = match &transcode {
            Some((_, source_len)) => {
                transcode_saved_bytes += source_len.saturating_sub(stored_size);
                any_transcoded = true;
                *source_len
            }
            None => stored_size,
        };

        original_raw_bytes += original_size;
        stored_raw_bytes += stored_size;
        let cat = categories.entry(asset_class).or_default();
        cat.file_count += 1;
        cat.original_bytes += original_size;
        cat.stored_raw_bytes += stored_size;

        manifest_files.push(VfsFileEntry {
            path: source.virtual_path.clone(),
            size: stored_size,
            original_size,
            asset_class,
            transcoded,
            // The launcher copies executables out of the archive (Android only maps code from
            // real files), so only libraries it can actually `dlopen` qualify.
            executable: starts_with_elf_magic && is_shared_object_name(&source.virtual_path),
            chunks: file_chunk_ids,
            runs,
        });
    }
    if let Some(store) = &mut blocks {
        store.flush(AssetClass::classify(""), &mut sink, &mut categories)?;
        total_chunks = (sink.entries.len() + sink.pending.len()) as u32;
    }
    sink.flush_batch(&mut categories)?;

    let ChunkSink {
        mut writer,
        mut cursor,
        entries: chunk_entries,
        ..
    } = sink;

    // Art blobs: plain bytes the launcher reads directly (offsets in QuickMeta `art`).
    let mut art = EmbeddedArt::default();
    for (slot, path) in &art_files {
        let bytes = fs::read(path)?;
        let blob = EmbeddedBlob {
            offset: cursor,
            len: bytes.len() as u64,
            mime: image_mime(path, &bytes).to_string(),
        };
        writer.write_all(&bytes)?;
        cursor += bytes.len() as u64;
        match *slot {
            "cover" => art.cover = Some(blob),
            "fanart" => art.fanart = Some(blob),
            "touch" => art.touch = Some(blob),
            "trailer" => art.trailer = Some(blob),
            "logo" => art.logo = Some(blob),
            _ => art.icon = Some(blob),
        }
    }

    // Chunk table section.
    let chunk_table_offset = cursor;
    for entry in &chunk_entries {
        let bytes = entry.to_bytes();
        writer.write_all(&bytes)?;
        cursor += bytes.len() as u64;
    }

    // Manifest section (Zstd-compressed JSON).
    let manifest = ArchiveManifest {
        port: port.clone(),
        files: manifest_files,
    };
    let manifest_raw = serde_json::to_vec(&manifest)?;
    let manifest_compressed = zstd::bulk::compress(&manifest_raw, zstd_level)
        .map_err(|e| ParadoxError::Compression(e.to_string()))?;
    let manifest_offset = cursor;
    writer.write_all(&manifest_compressed)?;
    cursor += manifest_compressed.len() as u64;

    // QuickMeta section (uncompressed UTF-8 JSON for instant Android launcher scanning).
    let meta_offset = cursor;
    let is_layer = port.kind.is_layer();
    let mut quick_meta = QuickMeta {
        kind: port.kind,
        id: port.id,
        title: port.title.clone(),
        engine: port.engine,
        graphics_api: port.graphics_api,
        entry_lib: port.entry_lib,
        entry_symbol: port.entry_symbol,
        recommended_driver: port.recommended_driver,
        profile: options.profile,
        file_count: manifest.files.len() as u32,
        unique_chunks: chunk_entries.len() as u32,
        dedup_saved_bytes,
        transcode_saved_bytes,
        original_raw_bytes,
        stored_raw_bytes,
        archive_file_bytes: 0,
        synopsis: port.synopsis,
        developer: port.developer,
        release_year: port.release_year,
        art,
        controls: port.controls,
        native_width: port.native_width,
        native_height: port.native_height,
        min_sdk: port.min_sdk,
        decomp: port.decomp,
        content_hash: if is_layer {
            String::new()
        } else {
            crate::vfs::content_hash(&manifest.files, &chunk_entries)
        },
        name: if is_layer { port.title } else { String::new() },
        version: port.version,
        author: port.author,
        description: port.description,
        target_game: port.target_game,
        base_hash: port.base_hash,
        remove: port.remove,
        files: if is_layer {
            manifest.files.iter().map(|f| f.path.clone()).collect()
        } else {
            Vec::new()
        },
        glyph_layout: port.glyph_layout,
        settings: port.settings,
        achievements: port.achievements,
        group: port.group,
        variant: port.variant,
        multiplayer: port.multiplayer,
        tuning: port.tuning,
        touch_actions: port.touch_actions,
        touch_accent: port.touch_accent,
        touch_skin: port.touch_skin,
        requires_disc: port.requires_disc,
        requires_copy: port.requires_copy,
        cloud: port.cloud,
        skin: port.skin,
        makes_skin: port.makes_skin,
        start_seconds: port.start_seconds,
        credits: port.credits,
        needs: port.needs,
    };
    // Two-pass size stabilization so archive_file_bytes matches exact final file length.
    let approx_json = serde_json::to_vec(&quick_meta)?;
    quick_meta.archive_file_bytes = meta_offset + approx_json.len() as u64;
    let mut meta_json = serde_json::to_vec(&quick_meta)?;
    if quick_meta.archive_file_bytes != meta_offset + meta_json.len() as u64 {
        quick_meta.archive_file_bytes = meta_offset + meta_json.len() as u64;
        meta_json = serde_json::to_vec(&quick_meta)?;
        quick_meta.archive_file_bytes = meta_offset + meta_json.len() as u64;
        meta_json = serde_json::to_vec(&quick_meta)?;
    }
    writer.write_all(&meta_json)?;
    let final_file_len = meta_offset + meta_json.len() as u64;

    // Finalize 80-byte header at offset 0.
    let mut flags = FLAG_MANIFEST_ZSTD;
    if !dict_bytes.is_empty() {
        flags |= FLAG_HAS_DICT;
    }
    if options.enable_dedup {
        flags |= FLAG_DEDUP_ENABLED;
    }
    if any_transcoded {
        flags |= FLAG_TRANSCODED;
    }

    let header = PackHeader {
        magic: options.magic,
        version: if blocks.is_some() { PACK_VERSION_RUNS } else { PACK_VERSION },
        profile: options.profile,
        flags,
        chunk_size: chunk_size as u32,
        dict_offset,
        dict_len,
        chunk_count: chunk_entries.len() as u32,
        chunk_table_offset,
        manifest_offset,
        manifest_len: manifest_compressed.len() as u32,
        manifest_raw_len: manifest_raw.len() as u32,
        meta_offset,
        meta_len: meta_json.len() as u32,
        total_raw_bytes: original_raw_bytes,
    };

    writer.flush()?;
    writer.seek(SeekFrom::Start(0))?;
    writer.write_all(&header.to_bytes())?;
    writer.flush()?;
    drop(writer);
    // Windows refuses to replace a file that is still open (`--base` may name the output).
    drop(base);

    fs::rename(&partial.path, output_path)?;
    partial.armed = false;

    Ok(PackReport {
        output_path: output_path.to_path_buf(),
        profile: options.profile,
        file_count: manifest.files.len() as u32,
        skipped_language_files: sources.skipped_language_files,
        excluded_files: sources.excluded_files,
        unknown,
        total_chunks,
        unique_chunks: chunk_entries.len() as u32,
        original_raw_bytes,
        stored_raw_bytes,
        archive_file_bytes: final_file_len,
        dedup_saved_bytes,
        transcode_saved_bytes,
        dict_size_bytes: dict_bytes.len(),
        reused_chunks,
        reused_stored_bytes,
        reused_dictionary,
        elapsed_ms: start.elapsed().as_millis(),
        categories,
    })
}

/// Walks the input directory and every extra input, returning the files to pack sorted by
/// virtual path. `outputs` (the archive being written) are never packed into themselves.
fn collect_sources(input_dir: &Path, options: &PackOptions, outputs: &[&Path], extra: Option<&dyn VirtualSource>) -> Result<SourceList> {
    let mut roots: Vec<(String, &Path)> = vec![(String::new(), input_dir)];
    for extra in &options.extra_inputs {
        let prefix = normalize_virtual_path(&extra.virtual_prefix)?;
        if prefix.is_empty() {
            return Err(ParadoxError::InvalidPath(format!(
                "empty virtual prefix for extra input {}",
                extra.source_dir.display()
            )));
        }
        if !extra.source_dir.is_dir() {
            return Err(ParadoxError::NotFound(format!(
                "input directory not found: {}",
                extra.source_dir.display()
            )));
        }
        roots.push((prefix, extra.source_dir.as_path()));
    }

    let mut list = SourceList::default();
    for (prefix, root) in roots {
        for entry in WalkDir::new(root).follow_links(false) {
            let entry = entry.map_err(|e| std::io::Error::new(std::io::ErrorKind::Other, e))?;
            if !entry.file_type().is_file() || outputs.iter().any(|o| is_same_file(entry.path(), o))
            {
                continue;
            }
            let rel = entry
                .path()
                .strip_prefix(root)
                .map_err(|e| ParadoxError::InvalidPath(e.to_string()))?
                .to_string_lossy()
                .replace('\\', "/");
            let vpath = if prefix.is_empty() {
                rel
            } else {
                format!("{prefix}/{rel}")
            };
            if should_strip_language(&vpath, &options.strip_languages) {
                list.skipped_language_files += 1;
                continue;
            }
            if is_excluded(&vpath, &options.exclude_patterns) {
                list.excluded_files.push(vpath);
                continue;
            }
            list.files.push(SourceFile {
                path: entry.path().to_path_buf(),
                virtual_path: vpath,
                virtual_index: None,
            });
        }
    }
    if let Some(src) = extra {
        for (i, raw) in src.files().into_iter().enumerate() {
            let vpath = normalize_virtual_path(&raw)?;
            if vpath.is_empty() || is_excluded(&vpath, &options.exclude_patterns) {
                continue;
            }
            list.files.push(SourceFile { path: PathBuf::from(&vpath), virtual_path: vpath, virtual_index: Some(i) });
        }
    }

    list.files.sort_by(|a, b| a.virtual_path.cmp(&b.virtual_path));
    list.excluded_files.sort();
    if let Some(pair) = list
        .files
        .windows(2)
        .find(|pair| pair[0].virtual_path == pair[1].virtual_path)
    {
        return Err(ParadoxError::InvalidPath(format!(
            "two inputs map to the same virtual path '{}': {} and {}",
            pair[0].virtual_path,
            pair[0].path.display(),
            pair[1].path.display()
        )));
    }
    Ok(list)
}

fn is_same_file(candidate: &Path, other: &Path) -> bool {
    let same_name = match (candidate.file_name(), other.file_name()) {
        (Some(a), Some(b)) => a.eq_ignore_ascii_case(b),
        _ => false,
    };
    same_name
        && matches!(
            (fs::canonicalize(candidate), fs::canonicalize(other)),
            (Ok(a), Ok(b)) if a == b
        )
}

fn with_suffix(path: &Path, suffix: &str) -> PathBuf {
    let mut raw: OsString = path.as_os_str().to_owned();
    raw.push(suffix);
    PathBuf::from(raw)
}

/// Fills `buf` from `reader`, returning fewer bytes only at end of file.
fn read_piece(reader: &mut impl Read, buf: &mut [u8]) -> std::io::Result<usize> {
    let mut filled = 0;
    while filled < buf.len() {
        match reader.read(&mut buf[filled..]) {
            Ok(0) => break,
            Ok(n) => filled += n,
            Err(e) if e.kind() == std::io::ErrorKind::Interrupted => {}
            Err(e) => return Err(e),
        }
    }
    Ok(filled)
}

/// `image/png`, `image/webp` or `image/jpeg`, from the bytes (falling back to the extension).
fn image_mime(path: &Path, bytes: &[u8]) -> &'static str {
    if bytes.starts_with(b"\x89PNG") {
        "image/png"
    } else if bytes.len() > 12 && &bytes[0..4] == b"RIFF" && &bytes[8..12] == b"WEBP" {
        "image/webp"
    } else if bytes.starts_with(&[0xFF, 0xD8]) {
        "image/jpeg"
    } else if bytes.len() > 8 && &bytes[4..8] == b"ftyp" {
        "video/mp4"
    } else {
        match path.extension().and_then(|e| e.to_str()).map(|e| e.to_ascii_lowercase()).as_deref() {
            Some("png") => "image/png",
            Some("webp") => "image/webp",
            _ => "image/jpeg",
        }
    }
}

/// Reads `port.json`, else `mod.json` (a mod: `kind` defaults to `mod`), else synthesizes a
/// game descriptor from the folder name. Returns the descriptor and the file it came from.
/// A descriptor that does not parse is an error: silently packing defaults would hide typos.
fn load_or_default_port(input_dir: &Path, options: &PackOptions) -> Result<(PortDescriptor, Option<PathBuf>)> {
    for (name, is_mod) in [("port.json", false), ("mod.json", true)] {
        let path = input_dir.join(name);
        let Ok(text) = fs::read_to_string(&path) else {
            continue;
        };
        let mut desc: PortDescriptor = serde_json::from_str(&text)
            .map_err(|e| ParadoxError::Corrupted(format!("{}: {e}", path.display())))?;
        if is_mod && !desc.kind.is_layer() && desc.kind != PackKind::Look {
            desc.kind = PackKind::Mod;
        }
        if desc.art.cover.is_empty() && !desc.preview.is_empty() {
            desc.art.cover = std::mem::take(&mut desc.preview);
        }
        return Ok((desc, Some(path)));
    }
    let dir_name = input_dir
        .file_name()
        .and_then(|n| n.to_str())
        .unwrap_or("native_port")
        .to_string();
    let slug: String = dir_name
        .to_ascii_lowercase()
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() { c } else { '_' })
        .collect();
    let mut desc = PortDescriptor::new(
        options.id_override.clone().unwrap_or(slug),
        options.title_override.clone().unwrap_or(dir_name),
    );
    if let Some(engine) = &options.engine_override {
        desc.engine = engine.clone();
    }
    Ok((desc, None))
}

fn should_strip_language(vpath: &str, strip_langs: &[String]) -> bool {
    if strip_langs.is_empty() {
        return false;
    }
    let lower = vpath.to_ascii_lowercase();
    for lang in strip_langs {
        let l = lang.trim().to_ascii_lowercase();
        if l.is_empty() {
            continue;
        }
        // Match directory segments (/fr/, /german/) or suffix tags (_fr., -de., .es.)
        let patterns = [
            format!("/{l}/"),
            format!("_{l}."),
            format!("-{l}."),
            format!(".{l}."),
            format!("_{l}_"),
            format!("/{l}_"),
        ];
        if lower.starts_with(&format!("{l}/")) || patterns.iter().any(|p| lower.contains(p)) {
            return true;
        }
    }
    false
}

fn is_excluded(vpath: &str, patterns: &[String]) -> bool {
    let lower = vpath.to_ascii_lowercase();
    let file_name = lower.rsplit('/').next().unwrap_or(&lower);
    patterns.iter().any(|raw| {
        let pattern = raw.replace('\\', "/").to_ascii_lowercase();
        if pattern.contains('/') {
            let want: Vec<&str> = pattern.trim_start_matches('/').split('/').collect();
            let have: Vec<&str> = lower.split('/').collect();
            want.len() == have.len()
                && want
                    .iter()
                    .zip(&have)
                    .all(|(p, s)| wildcard_match(p.as_bytes(), s.as_bytes()))
        } else {
            wildcard_match(pattern.as_bytes(), file_name.as_bytes())
        }
    })
}

/// `*` matches any run of bytes, `?` exactly one. Callers pass single path segments.
fn wildcard_match(pattern: &[u8], text: &[u8]) -> bool {
    let (mut p, mut t) = (0, 0);
    let mut backtrack: Option<(usize, usize)> = None;
    while t < text.len() {
        if p < pattern.len() && pattern[p] == b'*' {
            backtrack = Some((p, t));
            p += 1;
        } else if p < pattern.len() && (pattern[p] == b'?' || pattern[p] == text[t]) {
            p += 1;
            t += 1;
        } else if let Some((star, matched)) = backtrack {
            p = star + 1;
            t = matched + 1;
            backtrack = Some((star, t));
        } else {
            return false;
        }
    }
    pattern[p..].iter().all(|&b| b == b'*')
}

fn train_zstd_dictionary(files: &[SourceFile], extra: Option<&dyn VirtualSource>) -> Result<Vec<u8>> {
    const MAX_SAMPLES: usize = 512;
    const SAMPLE_SLICE: usize = 8 * 1024;
    const SAMPLE_PREFIX: u64 = 64 * 1024;
    const MAX_SAMPLE_BYTES: usize = 2 * 1024 * 1024;
    const MAX_DICT_BYTES: usize = 64 * 1024;

    let mut samples: Vec<Vec<u8>> = Vec::new();
    let mut total_sample_bytes = 0usize;
    let mut head = Vec::with_capacity(SAMPLE_PREFIX as usize);

    for file in files {
        if !AssetClass::classify(&file.virtual_path).prefers_dictionary() {
            continue;
        }
        // Only the leading bytes of each eligible file are sampled.
        head.clear();
        open_source(file, extra)?
            .take(SAMPLE_PREFIX)
            .read_to_end(&mut head)?;
        if head.len() < 128 {
            continue;
        }
        for slice in head.chunks(SAMPLE_SLICE) {
            if slice.len() >= 128 {
                samples.push(slice.to_vec());
                total_sample_bytes += slice.len();
                if samples.len() >= MAX_SAMPLES || total_sample_bytes >= MAX_SAMPLE_BYTES {
                    break;
                }
            }
        }
        if samples.len() >= MAX_SAMPLES || total_sample_bytes >= MAX_SAMPLE_BYTES {
            break;
        }
    }

    // Zstd dictionary training requires enough diverse samples to be beneficial.
    if samples.len() < 8 || total_sample_bytes < 32 * 1024 {
        return Ok(Vec::new());
    }
    let target_dict_size = (total_sample_bytes / 16).clamp(8 * 1024, MAX_DICT_BYTES);
    Ok(zstd::dict::from_samples(&samples, target_dict_size).unwrap_or_default())
}

fn compress_chunk(
    work: PendingChunk,
    dict_bytes: &[u8],
    level: i32,
    min_saving_percent: u32,
) -> Result<CompressedChunkResult> {
    let raw_len = work.raw_data.len() as u32;
    if let Some((codec, payload)) = work.stored {
        return Ok(CompressedChunkResult {
            codec,
            raw_len,
            hash: work.hash,
            payload,
        });
    }

    let (codec, candidate) = if work.prefer_dict && !dict_bytes.is_empty() {
        let mut comp = Compressor::with_dictionary(level, dict_bytes)
            .map_err(|e| ParadoxError::Compression(e.to_string()))?;
        let out = comp
            .compress(&work.raw_data)
            .map_err(|e| ParadoxError::Compression(e.to_string()))?;
        (ChunkCodec::ZstdDict, out)
    } else {
        let out = zstd::bulk::compress(&work.raw_data, level)
            .map_err(|e| ParadoxError::Compression(e.to_string()))?;
        (ChunkCodec::ZstdRaw, out)
    };

    // Keep the compressed form only when it saves enough to pay for decompressing on every read.
    let raw = work.raw_data.len() as u64;
    let packed = candidate.len() as u64;
    if packed < raw && packed * 100 <= raw * u64::from(100 - min_saving_percent) {
        Ok(CompressedChunkResult {
            codec,
            raw_len,
            hash: work.hash,
            payload: candidate,
        })
    } else {
        Ok(CompressedChunkResult {
            codec: ChunkCodec::Store,
            raw_len,
            hash: work.hash,
            payload: work.raw_data,
        })
    }
}

/// Optional FFmpeg media transcoder for Handheld / Ultra profiles (H.265 video & Opus audio).
/// Returns the path of a temporary output file, which the caller must delete.
fn try_transcode_media(
    input_path: &Path,
    asset_class: AssetClass,
    profile: PackProfile,
) -> Option<PathBuf> {
    let ext = input_path
        .extension()
        .and_then(|e| e.to_str())
        .map(|s| s.to_ascii_lowercase())?;

    let tmp_dir = std::env::temp_dir();
    let unique_id = blake3::hash(input_path.to_string_lossy().as_bytes()).to_hex();

    match asset_class {
        AssetClass::Audio if matches!(ext.as_str(), "wav" | "aiff" | "aif" | "mp3" | "ogg") => {
            let kbps = profile.opus_bitrate_kbps()?;
            let out_path = tmp_dir.join(format!("gpack_aud_{}.opus", &unique_id[..16]));
            let status = Command::new("ffmpeg")
                .args([
                    "-y",
                    "-v",
                    "error",
                    "-i",
                    input_path.to_str()?,
                    "-c:a",
                    "libopus",
                    "-b:a",
                    &format!("{kbps}k"),
                    out_path.to_str()?,
                ])
                .status()
                .ok()?;
            if status.success() && out_path.is_file() {
                return Some(out_path);
            }
            let _ = fs::remove_file(&out_path);
            None
        }
        AssetClass::Video
            if matches!(
                ext.as_str(),
                "bik" | "bk2" | "wmv" | "avi" | "mpg" | "mpeg" | "mp4" | "mkv" | "mov"
            ) =>
        {
            let max_h = profile.video_max_height()?;
            let crf = profile.video_crf()?;
            let out_path = tmp_dir.join(format!("gpack_vid_{}.mp4", &unique_id[..16]));
            let scale_filter = format!("scale=-2:'min({max_h},ih)'");
            let status = Command::new("ffmpeg")
                .args([
                    "-y",
                    "-v",
                    "error",
                    "-i",
                    input_path.to_str()?,
                    "-vf",
                    &scale_filter,
                    "-c:v",
                    "libx265",
                    "-preset",
                    "medium",
                    "-crf",
                    &crf.to_string(),
                    "-c:a",
                    "libopus",
                    "-b:a",
                    "96k",
                    out_path.to_str()?,
                ])
                .status()
                .ok()?;
            if status.success() && out_path.is_file() {
                return Some(out_path);
            }
            let _ = fs::remove_file(&out_path);
            None
        }
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn exclude_patterns_match_names_and_paths() {
        let pats = |p: &[&str]| p.iter().map(|s| s.to_string()).collect::<Vec<_>>();
        let by_name = pats(&["UplayBrowser.*", "nxeart"]);
        assert!(is_excluded("game/UplayBrowser.xex", &by_name));
        assert!(is_excluded("game/uplaybrowser.dat", &by_name));
        assert!(is_excluded("game/nxeart", &by_name));
        assert!(!is_excluded("game/UplayMedia.dat", &by_name));
        assert!(!is_excluded("game/nxeart.bin", &by_name));

        let by_path = pats(&["game/*.csv"]);
        assert!(is_excluded("game/_manifest.csv", &by_path));
        assert!(!is_excluded("game/sub/_manifest.csv", &by_path));
        assert!(!is_excluded("_manifest.csv", &by_path));

        assert!(wildcard_match(b"a*b?d", b"aXXbbcd"));
        assert!(!wildcard_match(b"a*b?d", b"abd"));
    }

    /// Bytes that compress (text-like) or don't (noise), the same for the same seed.
    fn sample_bytes(seed: u64, len: usize, noisy: bool) -> Vec<u8> {
        let mut x = seed.wrapping_mul(0x9E37_79B9_7F4A_7C15) | 1;
        (0..len)
            .map(|i| {
                x ^= x << 13;
                x ^= x >> 7;
                x ^= x << 17;
                if noisy { x as u8 } else { b"level data entity spawn trigger "[(i + (x as usize % 3)) % 32] }
            })
            .collect()
    }

    #[test]
    fn base_pack_reuses_unchanged_chunks_byte_for_byte() {
        let work = tempfile::tempdir().unwrap();
        let src = work.path().join("src");
        fs::create_dir_all(src.join("lib/arm64-v8a")).unwrap();
        fs::create_dir_all(src.join("data")).unwrap();
        fs::write(src.join("port.json"), r#"{"id":"g","title":"G"}"#).unwrap();
        for i in 0..12u64 {
            fs::write(src.join(format!("data/level{i}.lvl")), sample_bytes(i, 70_000, false)).unwrap();
        }
        fs::write(src.join("data/music.bin"), sample_bytes(99, 300_000, true)).unwrap();
        let mut lib = b"\x7fELF".to_vec();
        lib.extend(sample_bytes(7, 200_000, false));
        fs::write(src.join("lib/arm64-v8a/libgame.so"), &lib).unwrap();

        let opts = PackOptions { chunk_size: 64 * 1024, ..PackOptions::default() };
        let v1 = work.path().join("v1.paradox");
        let r1 = pack_directory(&src, &v1, &opts).unwrap();
        assert!(r1.dict_size_bytes > 0, "the test needs a trained dictionary");

        // A code-only update: one library changes, the data does not.
        let mut lib2 = b"\x7fELF".to_vec();
        lib2.extend(sample_bytes(8, 210_000, false));
        fs::write(src.join("lib/arm64-v8a/libgame.so"), &lib2).unwrap();
        let v2 = work.path().join("v2.paradox");
        let r2 = pack_directory(&src, &v2, &PackOptions { base_pack: Some(v1.clone()), ..opts.clone() }).unwrap();
        assert!(r2.reused_dictionary);
        assert!(r2.reused_chunks > 0);
        assert_eq!(r2.reused_chunks + 4, r2.unique_chunks, "only the library's 4 chunks are new");

        let a = crate::GpackVfs::mount(&v1, None, 1 << 20).unwrap();
        let b = crate::GpackVfs::mount(&v2, None, 1 << 20).unwrap();
        assert_eq!(b.verify_integrity().unwrap(), r2.unique_chunks);
        assert_eq!(b.read_all("lib/arm64-v8a/libgame.so").unwrap(), lib2);
        assert_eq!(b.read_all("data/level3.lvl").unwrap(), sample_bytes(3, 70_000, false));
        // Every chunk present in both packs has the same stored bytes.
        let raw_v1 = fs::read(&v1).unwrap();
        let raw_v2 = fs::read(&v2).unwrap();
        let mut same = 0;
        for e2 in b.chunk_entries() {
            if let Some(e1) = a.chunk_entries().iter().find(|e| e.blake3_hash == e2.blake3_hash) {
                let p1 = &raw_v1[e1.offset as usize..][..e1.compressed_len as usize];
                let p2 = &raw_v2[e2.offset as usize..][..e2.compressed_len as usize];
                assert_eq!(p1, p2);
                same += 1;
            }
        }
        assert_eq!(same, r2.reused_chunks);

        // The base may be the output itself (repacking in place).
        let r3 = pack_directory(&src, &v2, &PackOptions { base_pack: Some(v2.clone()), ..opts.clone() }).unwrap();
        assert_eq!(r3.reused_chunks, r3.unique_chunks);

        // Another chunk size cannot reuse anything and says so.
        let err = pack_directory(&src, &work.path().join("v4.paradox"), &PackOptions {
            chunk_size: 128 * 1024,
            base_pack: Some(v1.clone()),
            ..opts
        });
        assert!(err.is_err());
    }

    #[test]
    fn only_elf_shared_objects_are_executable() {
        assert!(is_shared_object_name("lib/arm64-v8a/libgame.so"));
        assert!(is_shared_object_name("lib/arm64-v8a/libSDL2-2.0.so.0"));
        assert!(is_shared_object_name("LIBFOO.SO.1.2"));
        assert!(!is_shared_object_name("PS3_GAME/USRDIR/EBOOT.BIN"));
        assert!(!is_shared_object_name("game.dll"));
        assert!(!is_shared_object_name("data/sound.so.bak"));

        let work = tempfile::tempdir().unwrap();
        let src = work.path().join("src");
        fs::create_dir_all(src.join("lib/arm64-v8a")).unwrap();
        fs::write(src.join("lib/arm64-v8a/libgame.so"), b"\x7fELF\x02\x01\x01 game").unwrap();
        fs::write(src.join("lib/arm64-v8a/libfake.so"), b"not an elf").unwrap();
        fs::write(src.join("EBOOT.BIN"), b"\x7fELF ppc64 binary").unwrap();
        let out = work.path().join("t.gpack");
        pack_directory(&src, &out, &PackOptions::default()).unwrap();
        let vfs = crate::GpackVfs::mount(&out, None, 1 << 20).unwrap();
        let executables: Vec<&str> = vfs
            .manifest()
            .files
            .iter()
            .filter(|f| f.executable)
            .map(|f| f.path.as_str())
            .collect();
        assert_eq!(executables, ["lib/arm64-v8a/libgame.so"]);
    }
}
