// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! Piece indexes: a pack split at its natural boundaries, each piece listed with its length and
//! hash, so an updater can tell which pieces of a new build it already holds.
//!
//! Index file (`.pidx`), gzip-compressed:
//!
//! ```text
//! "PXIDX01\0"            magic
//! u64 LE                 file size
//! [32]                   SHA-256 of the whole file
//! u32 LE                 piece count
//! count x { u32 LE len, [16] SHA-256 of the piece, first 16 bytes }
//! ```
//!
//! Piece offsets are the running sum of the lengths. The launcher (`update/PieceIndex.kt`)
//! reads the same format and cuts local packs the same way.

use std::collections::HashMap;
use std::fs::File;
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::Path;

use paradox_core::format::{ChunkEntry, PackHeader, QuickMeta, CHUNK_ENTRY_SIZE, HEADER_SIZE};
use sha2::{Digest, Sha256};

pub const INDEX_MAGIC: &[u8; 8] = b"PXIDX01\0";
pub const PIECE_HASH_LEN: usize = 16;
/// Regions with no structure (and very large art) are cut into pieces of at most this size.
pub const MAX_PIECE: u64 = 4 * 1024 * 1024;
/// Pieces the client holds, lying between two it lacks, are downloaded anyway when together
/// they are this small: one request instead of two.
pub const FETCH_GAP_MAX: u64 = 64 * 1024;
/// Longest single range request. Large downloads are split so several connections share them.
pub const FETCH_RANGE_MAX: u64 = 16 * 1024 * 1024;

pub type PieceHash = [u8; PIECE_HASH_LEN];

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PieceIndex {
    pub file_size: u64,
    pub file_sha256: [u8; 32],
    pub lens: Vec<u32>,
    pub hashes: Vec<PieceHash>,
}

impl PieceIndex {
    pub fn offsets(&self) -> Vec<u64> {
        let mut at = 0u64;
        self.lens
            .iter()
            .map(|&l| {
                let o = at;
                at += l as u64;
                o
            })
            .collect()
    }

    /// Piece hash → (offset, len) in this file.
    pub fn locations(&self) -> HashMap<PieceHash, (u64, u32)> {
        let mut map = HashMap::with_capacity(self.lens.len());
        for ((h, &l), o) in self.hashes.iter().zip(&self.lens).zip(self.offsets()) {
            map.entry(*h).or_insert((o, l));
        }
        map
    }

    pub fn encode(&self) -> Vec<u8> {
        let mut raw = Vec::with_capacity(52 + self.lens.len() * (4 + PIECE_HASH_LEN));
        raw.extend_from_slice(INDEX_MAGIC);
        raw.extend_from_slice(&self.file_size.to_le_bytes());
        raw.extend_from_slice(&self.file_sha256);
        raw.extend_from_slice(&(self.lens.len() as u32).to_le_bytes());
        for (l, h) in self.lens.iter().zip(&self.hashes) {
            raw.extend_from_slice(&l.to_le_bytes());
            raw.extend_from_slice(h);
        }
        let mut gz = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::best());
        gz.write_all(&raw).unwrap();
        gz.finish().unwrap()
    }

    pub fn decode(bytes: &[u8]) -> Result<Self, String> {
        let mut raw = Vec::new();
        flate2::read::GzDecoder::new(bytes)
            .read_to_end(&mut raw)
            .map_err(|e| format!("piece index: {e}"))?;
        if raw.len() < 52 || &raw[..8] != INDEX_MAGIC {
            return Err("not a piece index".into());
        }
        let file_size = u64::from_le_bytes(raw[8..16].try_into().unwrap());
        let file_sha256: [u8; 32] = raw[16..48].try_into().unwrap();
        let count = u32::from_le_bytes(raw[48..52].try_into().unwrap()) as usize;
        let body = &raw[52..];
        if body.len() != count * (4 + PIECE_HASH_LEN) {
            return Err("piece index is truncated".into());
        }
        let mut lens = Vec::with_capacity(count);
        let mut hashes = Vec::with_capacity(count);
        for rec in body.chunks_exact(4 + PIECE_HASH_LEN) {
            lens.push(u32::from_le_bytes(rec[..4].try_into().unwrap()));
            hashes.push(rec[4..].try_into().unwrap());
        }
        if lens.iter().map(|&l| l as u64).sum::<u64>() != file_size {
            return Err("piece lengths do not add up to the file size".into());
        }
        Ok(Self { file_size, file_sha256, lens, hashes })
    }
}

pub fn piece_hash(bytes: &[u8]) -> PieceHash {
    Sha256::digest(bytes)[..PIECE_HASH_LEN].try_into().unwrap()
}

/// Where a file is cut into pieces: at every region of a pack (header, dictionary, each stored
/// chunk, art, chunk table, manifest, QuickMeta) or of a zip such as an APK (each entry's header
/// and data, the central directory, the end record), then any stretch longer than [`MAX_PIECE`]
/// in [`MAX_PIECE`] steps from its start. Anything else is cut in plain [`MAX_PIECE`] steps.
/// Returns the sorted cut offsets, from 0 to the file size.
pub fn cut_points(file: &mut File, size: u64) -> std::io::Result<Vec<u64>> {
    let mut cuts = vec![0, size];
    if let Ok(regions) = pack_regions(file, size).or_else(|_| crate::apk::zip_regions(file, size)) {
        for (start, len) in regions {
            if len > 0 && start < size {
                cuts.push(start);
                cuts.push((start + len).min(size));
            }
        }
    }
    cuts.sort_unstable();
    cuts.dedup();
    let mut out = Vec::with_capacity(cuts.len());
    for pair in cuts.windows(2) {
        let mut at = pair[0];
        while at < pair[1] {
            out.push(at);
            at += MAX_PIECE.min(pair[1] - at);
        }
    }
    out.push(size);
    Ok(out)
}

fn pack_regions(file: &mut File, size: u64) -> std::io::Result<Vec<(u64, u64)>> {
    let bad = |m: &str| std::io::Error::new(std::io::ErrorKind::InvalidData, m.to_string());
    if size < HEADER_SIZE as u64 {
        return Err(bad("too small"));
    }
    let mut hb = [0u8; HEADER_SIZE];
    file.seek(SeekFrom::Start(0))?;
    file.read_exact(&mut hb)?;
    let h = PackHeader::from_bytes(&hb).map_err(|e| bad(&e.to_string()))?;
    let table_len = h.chunk_count as u64 * CHUNK_ENTRY_SIZE as u64;
    if h.chunk_table_offset + table_len > size || h.meta_offset + h.meta_len as u64 > size {
        return Err(bad("regions outside the file"));
    }
    let mut regions = vec![
        (0, HEADER_SIZE as u64),
        (h.dict_offset, h.dict_len as u64),
        (h.chunk_table_offset, table_len),
        (h.manifest_offset, h.manifest_len as u64),
        (h.meta_offset, h.meta_len as u64),
    ];
    let mut table = vec![0u8; table_len as usize];
    file.seek(SeekFrom::Start(h.chunk_table_offset))?;
    file.read_exact(&mut table)?;
    for raw in table.chunks_exact(CHUNK_ENTRY_SIZE) {
        let e = ChunkEntry::from_bytes(raw.try_into().unwrap()).map_err(|e| bad(&e.to_string()))?;
        regions.push((e.offset, e.compressed_len as u64));
    }
    let mut meta = vec![0u8; h.meta_len as usize];
    file.seek(SeekFrom::Start(h.meta_offset))?;
    file.read_exact(&mut meta)?;
    if let Ok(q) = serde_json::from_slice::<QuickMeta>(&meta) {
        for blob in [&q.art.cover, &q.art.fanart, &q.art.icon].into_iter().flatten() {
            regions.push((blob.offset, blob.len));
        }
    }
    Ok(regions)
}

/// Cuts a file into pieces and hashes them.
pub fn index_file(path: &Path) -> std::io::Result<PieceIndex> {
    let mut file = File::open(path)?;
    let size = file.metadata()?.len();
    let cuts = cut_points(&mut file, size)?;
    file.seek(SeekFrom::Start(0))?;
    let mut whole = Sha256::new();
    let mut lens = Vec::with_capacity(cuts.len());
    let mut hashes = Vec::with_capacity(cuts.len());
    let mut buf = vec![0u8; MAX_PIECE as usize];
    let mut reader = std::io::BufReader::with_capacity(8 << 20, file);
    for pair in cuts.windows(2) {
        let len = (pair[1] - pair[0]) as usize;
        let piece = &mut buf[..len];
        reader.read_exact(piece)?;
        whole.update(&*piece);
        lens.push(len as u32);
        hashes.push(piece_hash(piece));
    }
    Ok(PieceIndex {
        file_size: size,
        file_sha256: whole.finalize().into(),
        lens,
        hashes,
    })
}

/// A byte range of the new file to download: pieces `first..end`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FetchRange {
    pub offset: u64,
    pub len: u64,
    pub first: usize,
    pub end: usize,
}

#[derive(Debug, Default)]
pub struct Plan {
    /// (piece of the new file, offset of the same bytes in the local file)
    pub copies: Vec<(usize, u64)>,
    pub fetches: Vec<FetchRange>,
    pub copy_bytes: u64,
    pub fetch_bytes: u64,
}

/// Which pieces of `new` come from the local file (`local`: hash → offset, len) and which byte
/// ranges must be downloaded. Pieces already marked in `done` are skipped (resuming).
pub fn plan(new: &PieceIndex, local: &HashMap<PieceHash, (u64, u32)>, done: Option<&[bool]>) -> Plan {
    let n = new.lens.len();
    let offsets = new.offsets();
    let mut have: Vec<Option<u64>> = (0..n)
        .map(|i| {
            local
                .get(&new.hashes[i])
                .filter(|(_, l)| *l == new.lens[i])
                .map(|(o, _)| *o)
        })
        .collect();
    let skip = |i: usize| done.is_some_and(|d| d[i]);

    // A short run of held pieces between two missing ones is cheaper to download than to split
    // the request around.
    let mut i = 0;
    while i < n {
        if have[i].is_none() || skip(i) {
            i += 1;
            continue;
        }
        let start = i;
        let mut run = 0u64;
        while i < n && have[i].is_some() && !skip(i) {
            run += new.lens[i] as u64;
            i += 1;
        }
        let missing = |k: usize| have[k].is_none() && !skip(k);
        if start > 0 && i < n && missing(start - 1) && missing(i) && run <= FETCH_GAP_MAX {
            for h in &mut have[start..i] {
                *h = None;
            }
        }
    }

    let mut p = Plan::default();
    let mut i = 0;
    while i < n {
        if skip(i) {
            i += 1;
            continue;
        }
        if let Some(src) = have[i] {
            p.copies.push((i, src));
            p.copy_bytes += new.lens[i] as u64;
            i += 1;
            continue;
        }
        let first = i;
        let mut len = 0u64;
        while i < n && have[i].is_none() && !skip(i) && (len == 0 || len + new.lens[i] as u64 <= FETCH_RANGE_MAX) {
            len += new.lens[i] as u64;
            i += 1;
        }
        p.fetch_bytes += len;
        p.fetches.push(FetchRange { offset: offsets[first], len, first, end: i });
    }
    p
}

#[cfg(test)]
mod tests {
    use super::*;

    fn index_of(lens: &[u32], ids: &[u8]) -> PieceIndex {
        PieceIndex {
            file_size: lens.iter().map(|&l| l as u64).sum(),
            file_sha256: [0; 32],
            lens: lens.to_vec(),
            hashes: ids.iter().map(|&b| [b; PIECE_HASH_LEN]).collect(),
        }
    }

    #[test]
    fn plan_copies_held_pieces_and_merges_ranges() {
        let new = index_of(&[100, 200_000, 300, 400, 500_000, 600], &[1, 2, 3, 4, 5, 6]);
        let mut local = HashMap::new();
        local.insert([1; PIECE_HASH_LEN], (0, 100));
        local.insert([2; PIECE_HASH_LEN], (1000, 200_000));
        local.insert([4; PIECE_HASH_LEN], (7, 400)); // small, between missing 3 and 5: fetched
        local.insert([6; PIECE_HASH_LEN], (9, 999)); // wrong length: not the same piece
        let p = plan(&new, &local, None);
        assert_eq!(p.copies, vec![(0, 0), (1, 1000)]);
        assert_eq!(p.fetches, vec![FetchRange { offset: 200_100, len: 501_300, first: 2, end: 6 }]);
        assert_eq!(p.copy_bytes + p.fetch_bytes, new.file_size);

        let done = [false, false, true, false, false, false];
        let p = plan(&new, &local, Some(&done));
        assert_eq!(p.copies, vec![(0, 0), (1, 1000), (3, 7)]);
        assert_eq!(p.fetches.iter().map(|f| (f.first, f.end)).collect::<Vec<_>>(), vec![(4, 6)]);
    }

    #[test]
    fn long_downloads_are_split() {
        let new = index_of(&[4 << 20; 9], &[1, 2, 3, 4, 5, 6, 7, 8, 9]);
        let p = plan(&new, &HashMap::new(), None);
        assert_eq!(p.fetches.len(), 3);
        assert!(p.fetches.iter().all(|f| f.len <= FETCH_RANGE_MAX));
        assert_eq!(p.fetch_bytes, new.file_size);
    }

    #[test]
    fn index_round_trips() {
        let idx = index_of(&[5, 7], &[9, 8]);
        assert_eq!(PieceIndex::decode(&idx.encode()).unwrap(), idx);
        assert!(PieceIndex::decode(b"nope").is_err());
    }
}
