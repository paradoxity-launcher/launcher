// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! In-place edits of a finished pack's metadata: art and fields such as how much is decompiled.

use std::fs::{File, OpenOptions};
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::Path;

use crate::error::Result;
use crate::format::{EmbeddedBlob, PackHeader, QuickMeta, HEADER_SIZE};

/// Which art slot a blob fills.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ArtSlot {
    Cover,
    Fanart,
    Icon,
    Trailer,
    Logo,
}

/// Appends `art` blobs and a new QuickMeta (after `edit` runs on a copy of the current one) to
/// the end of the pack, then points the header at the new QuickMeta.
///
/// Nothing is overwritten until the final 80-byte header write, so an interrupted edit leaves
/// the old metadata in force. Replaced blobs and the old QuickMeta stay behind as dead bytes
/// (small next to a game; repack to drop them).
pub fn update_quick_meta(
    pack: &Path,
    art: &[(ArtSlot, Vec<u8>, String)],
    edit: impl FnOnce(&mut QuickMeta),
) -> Result<QuickMeta> {
    let mut file = OpenOptions::new().read(true).write(true).open(pack)?;
    let mut header_buf = [0u8; HEADER_SIZE];
    file.read_exact(&mut header_buf)?;
    let mut header = PackHeader::from_bytes(&header_buf)?;
    let mut meta = read_meta(&mut file, &header)?;

    let mut cursor = file.seek(SeekFrom::End(0))?;
    for (slot, bytes, mime) in art {
        file.write_all(bytes)?;
        let blob = Some(EmbeddedBlob {
            offset: cursor,
            len: bytes.len() as u64,
            mime: mime.clone(),
        });
        cursor += bytes.len() as u64;
        match slot {
            ArtSlot::Cover => meta.art.cover = blob,
            ArtSlot::Fanart => meta.art.fanart = blob,
            ArtSlot::Icon => meta.art.icon = blob,
            ArtSlot::Trailer => meta.art.trailer = blob,
            ArtSlot::Logo => meta.art.logo = blob,
        }
    }
    edit(&mut meta);

    // `archive_file_bytes` is the final length, which depends on the JSON's own length.
    let meta_offset = cursor;
    let mut json = Vec::new();
    for _ in 0..3 {
        meta.archive_file_bytes = meta_offset + json.len() as u64;
        json = serde_json::to_vec(&meta)?;
        if meta.archive_file_bytes == meta_offset + json.len() as u64 {
            break;
        }
    }
    file.write_all(&json)?;
    file.sync_data()?;

    header.meta_offset = meta_offset;
    header.meta_len = json.len() as u32;
    file.seek(SeekFrom::Start(0))?;
    file.write_all(&header.to_bytes())?;
    file.sync_data()?;
    Ok(meta)
}

fn read_meta(file: &mut File, header: &PackHeader) -> Result<QuickMeta> {
    file.seek(SeekFrom::Start(header.meta_offset))?;
    let mut buf = vec![0u8; header.meta_len as usize];
    file.read_exact(&mut buf)?;
    Ok(serde_json::from_slice(&buf)?)
}
