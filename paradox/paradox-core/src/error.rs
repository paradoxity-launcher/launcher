// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
use thiserror::Error;

#[derive(Debug, Error)]
pub enum ParadoxError {
    #[error("I/O error: {0}")]
    Io(#[from] std::io::Error),

    #[error("JSON serialization error: {0}")]
    Json(#[from] serde_json::Error),

    #[error("Not a .paradox archive (expected magic PARADOX or legacy GPACK01)")]
    InvalidMagic,

    #[error("Unsupported archive format version: {0}")]
    UnsupportedVersion(u16),

    #[error("Header checksum mismatch (expected {expected:#010x}, got {actual:#010x})")]
    HeaderChecksumMismatch { expected: u32, actual: u32 },

    #[error("Chunk {chunk_id} integrity failure (Blake3 mismatch)")]
    ChunkIntegrityError { chunk_id: u32 },

    #[error("Invalid codec ID: {0}")]
    InvalidCodec(u8),

    #[error("Compression error: {0}")]
    Compression(String),

    #[error("File not found in VFS: {0}")]
    NotFound(String),

    #[error("Invalid virtual path: {0}")]
    InvalidPath(String),

    #[error("Invalid virtual file handle: {0}")]
    InvalidHandle(u64),

    #[error("Handle is read-only")]
    ReadOnlyHandle,

    #[error("Archive is corrupted: {0}")]
    Corrupted(String),

    /// The pack is not exactly what the publisher signed (see `trust`).
    #[error("{0}")]
    Untrusted(String),

    #[error("Mod layer refused: {0}")]
    LayerRefused(String),
}

/// The pre-rename name, kept so code written against `gpack-core` still compiles.
pub type GpackError = ParadoxError;

pub type Result<T> = std::result::Result<T, ParadoxError>;
