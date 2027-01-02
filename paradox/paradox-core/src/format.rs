// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
use std::path::Path;

use serde::{Deserialize, Serialize};

use crate::error::{ParadoxError, Result};

/// Magic of every archive written today (`.paradox`).
pub const PARADOX_MAGIC: &[u8; 8] = b"PARADOX\0";
/// Magic of archives written before the rename (`.gpack`). Still read; written only on request
/// (`--legacy-gpack`) for launchers that predate `.paradox`.
pub const GPACK_MAGIC: &[u8; 8] = b"GPACK01\0";
/// The layout version. Both magics use version 1: only the magic changed with the rename, and
/// readers check the version strictly, so new fields go into the JSON sections instead.
pub const PACK_VERSION: u16 = 1;
/// A pack whose files are [`Run`]s of one block store. Only data packs are written this way.
pub const PACK_VERSION_RUNS: u16 = 2;
/// Repeats are found at every multiple of this inside a file (a Wii disc's own small step).
pub const RUN_BLOCK: usize = 2048;
pub const GPACK_VERSION: u16 = PACK_VERSION;
pub const HEADER_SIZE: usize = 80;
pub const CHUNK_ENTRY_SIZE: usize = 52;

pub const FLAG_HAS_DICT: u8 = 1 << 0;
pub const FLAG_MANIFEST_ZSTD: u8 = 1 << 1;
pub const FLAG_DEDUP_ENABLED: u8 = 1 << 2;
pub const FLAG_TRANSCODED: u8 = 1 << 3;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum PackProfile {
    /// Pure lossless: Seekable Zstd + trained dict + Blake3 dedup. Zero quality loss.
    #[default]
    Lossless = 0,
    /// Handheld sweet-spot: Higher Zstd + optional H.265 1080p / Opus 112k + language strip.
    Handheld = 1,
    /// Ultra-tiny handheld: Max Zstd-19 + optional H.265 720p / Opus 80k + language strip.
    Ultra = 2,
}

impl PackProfile {
    pub fn from_u8(v: u8) -> Result<Self> {
        match v {
            0 => Ok(Self::Lossless),
            1 => Ok(Self::Handheld),
            2 => Ok(Self::Ultra),
            other => Err(ParadoxError::Corrupted(format!("unknown profile id: {other}"))),
        }
    }

    pub fn zstd_level(self) -> i32 {
        match self {
            Self::Lossless => 10,
            Self::Handheld => 15,
            Self::Ultra => 19,
        }
    }

    /// A chunk is kept compressed only when that saves at least this share of its size; otherwise
    /// it is stored as plain bytes, which read straight from the archive at full storage speed
    /// (measured on a Snapdragon 865: stored data reads as fast as loose files, or faster).
    /// Every compressed chunk costs a decompression on each uncached read, so:
    /// Lossless keeps only big wins (reads at loose-file speed), Handheld trades a little speed
    /// for size, and Ultra compresses whatever shrinks.
    pub fn min_saving_percent(self) -> u32 {
        match self {
            Self::Lossless => 50,
            Self::Handheld => 10,
            Self::Ultra => 2,
        }
    }

    pub fn video_max_height(self) -> Option<u32> {
        match self {
            Self::Lossless => None,
            Self::Handheld => Some(1080),
            Self::Ultra => Some(720),
        }
    }

    pub fn video_crf(self) -> Option<u8> {
        match self {
            Self::Lossless => None,
            Self::Handheld => Some(25),
            Self::Ultra => Some(29),
        }
    }

    pub fn opus_bitrate_kbps(self) -> Option<u32> {
        match self {
            Self::Lossless => None,
            Self::Handheld => Some(112),
            Self::Ultra => Some(80),
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            Self::Lossless => "lossless",
            Self::Handheld => "handheld",
            Self::Ultra => "ultra",
        }
    }
}

/// What a pack holds. Older packs have no `kind` and are games.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum PackKind {
    /// A playable port (the base layer).
    #[default]
    Game,
    /// Files layered over a game's base pack (see [`crate::ParadoxVfs::add_layer`]).
    Mod,
    /// A mod that only swaps a game's button-prompt textures for one controller layout.
    Glyphs,
    /// A game's data built on the player's device from their own disc: mounted below every mod,
    /// so the game's code pack (what is downloaded and updated) holds no disc files.
    Data,
    /// How the launcher's menu looks while this game is in front: `skin.json` and its files. Only
    /// the launcher reads it ([`crate::ParadoxVfs::take_look`]), the game never sees it.
    Look,
}

impl PackKind {
    pub fn is_layer(self) -> bool {
        matches!(self, Self::Mod | Self::Glyphs | Self::Data)
    }

    pub fn label(self) -> &'static str {
        match self {
            Self::Game => "game",
            Self::Mod => "mod",
            Self::Glyphs => "glyphs",
            Self::Data => "data",
            Self::Look => "look",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[repr(u8)]
pub enum ChunkCodec {
    Store = 0,
    ZstdRaw = 1,
    ZstdDict = 2,
}

impl ChunkCodec {
    pub fn from_u8(v: u8) -> Result<Self> {
        match v {
            0 => Ok(Self::Store),
            1 => Ok(Self::ZstdRaw),
            2 => Ok(Self::ZstdDict),
            other => Err(ParadoxError::InvalidCodec(other)),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum AssetClass {
    Executable,
    ScriptOrText,
    Texture,
    Audio,
    Video,
    LevelOrData,
    AlreadyCompressed,
}

impl AssetClass {
    pub fn classify(path: &str) -> Self {
        let lower = path.to_ascii_lowercase();
        let ext = lower.rsplit('.').next().unwrap_or("");
        match ext {
            "so" | "dll" | "exe" | "elf" | "dex" | "bin" => Self::Executable,
            "txt" | "json" | "xml" | "ini" | "cfg" | "lua" | "py" | "glsl" | "hlsl" | "spv"
            | "vert" | "frag" | "comp" | "csv" | "yaml" | "yml" | "toml" | "mtl" | "obj"
            | "shader" | "fx" => Self::ScriptOrText,
            "dds" | "tga" | "bmp" | "png" | "ktx" | "ktx2" | "astc" | "pvr" | "tex" | "vtf" => {
                Self::Texture
            }
            "wav" | "aiff" | "aif" | "flac" | "ogg" | "mp3" | "opus" | "fsb" | "wem" | "xma"
            | "adpcm" | "bnk" => Self::Audio,
            "bik" | "bk2" | "wmv" | "mp4" | "mkv" | "webm" | "avi" | "mpg" | "mpeg" | "mov"
            | "m4v" => Self::Video,
            "zip" | "7z" | "gz" | "xz" | "zst" | "lz4" | "jpg" | "jpeg" | "webp" => {
                Self::AlreadyCompressed
            }
            _ => Self::LevelOrData,
        }
    }

    pub fn prefers_dictionary(self) -> bool {
        matches!(self, Self::ScriptOrText | Self::LevelOrData | Self::Executable)
    }
}

/// Which magic an archive starts with.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum PackMagic {
    #[default]
    Paradox,
    /// Pre-rename `GPACK01\0`.
    Gpack,
}

impl PackMagic {
    pub fn bytes(self) -> &'static [u8; 8] {
        match self {
            Self::Paradox => PARADOX_MAGIC,
            Self::Gpack => GPACK_MAGIC,
        }
    }

    /// The magic `buf` starts with, if it is one of ours.
    pub fn detect(buf: &[u8]) -> Option<Self> {
        if buf.starts_with(PARADOX_MAGIC) {
            Some(Self::Paradox)
        } else if buf.starts_with(GPACK_MAGIC) {
            Some(Self::Gpack)
        } else {
            None
        }
    }

    pub fn extension(self) -> &'static str {
        match self {
            Self::Paradox => "paradox",
            Self::Gpack => "gpack",
        }
    }
}

/// True for both archive extensions (`.paradox`, legacy `.gpack`), any case.
pub fn is_pack_extension(path: &Path) -> bool {
    path.extension()
        .and_then(|e| e.to_str())
        .is_some_and(|e| e.eq_ignore_ascii_case("paradox") || e.eq_ignore_ascii_case("gpack"))
}

/// Fixed 80-byte little-endian header at offset 0 of every `.paradox` (and legacy `.gpack`) archive.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PackHeader {
    /// Not stored as a field: bytes 0..8 hold the magic itself.
    pub magic: PackMagic,
    pub version: u16,
    pub profile: PackProfile,
    pub flags: u8,
    pub chunk_size: u32,
    pub dict_offset: u64,
    pub dict_len: u32,
    pub chunk_count: u32,
    pub chunk_table_offset: u64,
    pub manifest_offset: u64,
    pub manifest_len: u32,
    pub manifest_raw_len: u32,
    pub meta_offset: u64,
    pub meta_len: u32,
    pub total_raw_bytes: u64,
}

pub type GpackHeader = PackHeader;

impl PackHeader {
    pub fn to_bytes(&self) -> [u8; HEADER_SIZE] {
        let mut buf = [0u8; HEADER_SIZE];
        buf[0..8].copy_from_slice(self.magic.bytes());
        buf[8..10].copy_from_slice(&self.version.to_le_bytes());
        buf[10] = self.profile as u8;
        buf[11] = self.flags;
        buf[12..16].copy_from_slice(&self.chunk_size.to_le_bytes());
        buf[16..24].copy_from_slice(&self.dict_offset.to_le_bytes());
        buf[24..28].copy_from_slice(&self.dict_len.to_le_bytes());
        buf[28..32].copy_from_slice(&self.chunk_count.to_le_bytes());
        buf[32..40].copy_from_slice(&self.chunk_table_offset.to_le_bytes());
        buf[40..48].copy_from_slice(&self.manifest_offset.to_le_bytes());
        buf[48..52].copy_from_slice(&self.manifest_len.to_le_bytes());
        buf[52..56].copy_from_slice(&self.manifest_raw_len.to_le_bytes());
        buf[56..64].copy_from_slice(&self.meta_offset.to_le_bytes());
        buf[64..68].copy_from_slice(&self.meta_len.to_le_bytes());
        buf[68..76].copy_from_slice(&self.total_raw_bytes.to_le_bytes());
        let checksum = compute_header_checksum(&buf[0..76]);
        buf[76..80].copy_from_slice(&checksum.to_le_bytes());
        buf
    }

    pub fn from_bytes(buf: &[u8; HEADER_SIZE]) -> Result<Self> {
        let Some(magic) = PackMagic::detect(&buf[0..8]) else {
            return Err(ParadoxError::InvalidMagic);
        };
        let expected = u32::from_le_bytes(buf[76..80].try_into().unwrap());
        let actual = compute_header_checksum(&buf[0..76]);
        if expected != actual {
            return Err(ParadoxError::HeaderChecksumMismatch { expected, actual });
        }
        let version = u16::from_le_bytes(buf[8..10].try_into().unwrap());
        if version != PACK_VERSION && version != PACK_VERSION_RUNS {
            return Err(ParadoxError::UnsupportedVersion(version));
        }
        let profile = PackProfile::from_u8(buf[10])?;
        Ok(Self {
            magic,
            version,
            profile,
            flags: buf[11],
            chunk_size: u32::from_le_bytes(buf[12..16].try_into().unwrap()),
            dict_offset: u64::from_le_bytes(buf[16..24].try_into().unwrap()),
            dict_len: u32::from_le_bytes(buf[24..28].try_into().unwrap()),
            chunk_count: u32::from_le_bytes(buf[28..32].try_into().unwrap()),
            chunk_table_offset: u64::from_le_bytes(buf[32..40].try_into().unwrap()),
            manifest_offset: u64::from_le_bytes(buf[40..48].try_into().unwrap()),
            manifest_len: u32::from_le_bytes(buf[48..52].try_into().unwrap()),
            manifest_raw_len: u32::from_le_bytes(buf[52..56].try_into().unwrap()),
            meta_offset: u64::from_le_bytes(buf[56..64].try_into().unwrap()),
            meta_len: u32::from_le_bytes(buf[64..68].try_into().unwrap()),
            total_raw_bytes: u64::from_le_bytes(buf[68..76].try_into().unwrap()),
        })
    }
}

/// IEEE CRC-32 of the first 76 header bytes: the same value `java.util.zip.CRC32` gives, so the
/// launcher's pure-Kotlin reader can check a header without any native code.
pub fn compute_header_checksum(bytes: &[u8]) -> u32 {
    let mut crc: u32 = 0xFFFF_FFFF;
    for &b in bytes {
        crc ^= b as u32;
        for _ in 0..8 {
            if (crc & 1) != 0 {
                crc = (crc >> 1) ^ 0xEDB8_8320;
            } else {
                crc >>= 1;
            }
        }
    }
    !crc
}

/// Fixed 52-byte chunk descriptor inside the chunk table.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ChunkEntry {
    pub offset: u64,
    pub compressed_len: u32,
    pub raw_len: u32,
    pub codec: ChunkCodec,
    pub flags: u8,
    pub blake3_hash: [u8; 32],
}

impl ChunkEntry {
    pub fn to_bytes(&self) -> [u8; CHUNK_ENTRY_SIZE] {
        let mut buf = [0u8; CHUNK_ENTRY_SIZE];
        buf[0..8].copy_from_slice(&self.offset.to_le_bytes());
        buf[8..12].copy_from_slice(&self.compressed_len.to_le_bytes());
        buf[12..16].copy_from_slice(&self.raw_len.to_le_bytes());
        buf[16] = self.codec as u8;
        buf[17] = self.flags;
        buf[18..20].copy_from_slice(&0u16.to_le_bytes());
        buf[20..52].copy_from_slice(&self.blake3_hash);
        buf
    }

    pub fn from_bytes(buf: &[u8; CHUNK_ENTRY_SIZE]) -> Result<Self> {
        let mut hash = [0u8; 32];
        hash.copy_from_slice(&buf[20..52]);
        Ok(Self {
            offset: u64::from_le_bytes(buf[0..8].try_into().unwrap()),
            compressed_len: u32::from_le_bytes(buf[8..12].try_into().unwrap()),
            raw_len: u32::from_le_bytes(buf[12..16].try_into().unwrap()),
            codec: ChunkCodec::from_u8(buf[16])?,
            flags: buf[17],
            blake3_hash: hash,
        })
    }
}

/// A blob stored as plain bytes in the archive (cover art and the like), so the launcher reads
/// it with one positioned read and no decompression.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct EmbeddedBlob {
    pub offset: u64,
    pub len: u64,
    /// `image/jpeg`, `image/png`, `image/webp`.
    #[serde(default)]
    pub mime: String,
}

/// Art carried inside the pack. A side-car `<name>.jpg` / `<name>_fanart.jpg` next to the pack
/// still wins, so users can override it without repacking.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct EmbeddedArt {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub cover: Option<EmbeddedBlob>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub fanart: Option<EmbeddedBlob>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub icon: Option<EmbeddedBlob>,
    /// Sprite sheet of the on-screen pad's button pictures; `touch_skin` maps names to rects.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub touch: Option<EmbeddedBlob>,
    /// A short muted, looping clip (`video/mp4`) the launcher plays behind the title.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub trailer: Option<EmbeddedBlob>,
    /// The game's name as a picture with a clear background (png or webp).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub logo: Option<EmbeddedBlob>,
}

/// What a game is made of, for the page that names everyone who made a part of it. `folder` holds `list.json` and
/// the pictures it names. The words are the launcher's sentences: "501 mods", "Mods", and why they can't be turned off.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Credits {
    pub folder: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub one: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub many: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub why: String,
}

impl EmbeddedArt {
    pub fn is_empty(&self) -> bool {
        self.cover.is_none() && self.fanart.is_none() && self.icon.is_none() && self.touch.is_none() && self.trailer.is_none() && self.logo.is_none()
    }
}

/// How much of the game is decompiled (shown as a ring on the cover in Developer mode).
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct DecompProgress {
    /// Share of code bytes matched, 0–100.
    #[serde(default)]
    pub percent: f64,
    #[serde(default)]
    pub matched: u32,
    #[serde(default)]
    pub total: u32,
    /// ISO-8601 time of the last update.
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub updated: String,
}

fn is_zero_u16(v: &u16) -> bool {
    *v == 0
}
fn is_zero_u32(v: &u32) -> bool {
    *v == 0
}
fn is_game(k: &PackKind) -> bool {
    *k == PackKind::Game
}

/// Uncompressed metadata at the end of every pack, so the Android launcher can scan hundreds of
/// packs in milliseconds without native code. Every field has a default: packs from older
/// writers lack the newer ones, and readers must still parse them.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(default)]
pub struct QuickMeta {
    #[serde(skip_serializing_if = "is_game")]
    pub kind: PackKind,
    pub id: String,
    pub title: String,
    pub engine: String,
    pub graphics_api: String,
    pub entry_lib: String,
    pub entry_symbol: String,
    pub recommended_driver: String,
    pub profile: PackProfile,
    pub file_count: u32,
    pub unique_chunks: u32,
    pub dedup_saved_bytes: u64,
    pub transcode_saved_bytes: u64,
    pub original_raw_bytes: u64,
    pub stored_raw_bytes: u64,
    pub archive_file_bytes: u64,

    #[serde(skip_serializing_if = "String::is_empty")]
    pub synopsis: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub developer: String,
    #[serde(skip_serializing_if = "is_zero_u16")]
    pub release_year: u16,
    #[serde(skip_serializing_if = "EmbeddedArt::is_empty")]
    pub art: EmbeddedArt,
    /// Controller layouts the game's own button prompts support (`xbox`, `playstation`, `nintendo`).
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub controls: Vec<String>,
    /// The resolution the game was made for (Fit / Integer scaling use it).
    #[serde(skip_serializing_if = "is_zero_u32")]
    pub native_width: u32,
    #[serde(skip_serializing_if = "is_zero_u32")]
    pub native_height: u32,
    /// Lowest host SDK version the port needs (`AURORA_PORT_SDK_VERSION`).
    #[serde(skip_serializing_if = "is_zero_u32")]
    pub min_sdk: u32,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub decomp: Option<DecompProgress>,
    /// Identifies a game build: Blake3 over every file's path, size and chunk hashes.
    /// Mods record the value of the build they were made for as `base_hash`.
    #[serde(skip_serializing_if = "String::is_empty")]
    pub content_hash: String,

    // Mods and glyph packs.
    #[serde(skip_serializing_if = "String::is_empty")]
    pub name: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub version: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub author: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub description: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub target_game: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub base_hash: String,
    /// Base-game paths the mod deletes. An entry ending in `/` removes a whole folder.
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub remove: Vec<String>,
    /// Every file a mod adds or replaces, for the launcher's conflict badges.
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub files: Vec<String>,
    /// Glyph packs: `xbox`, `playstation` or `nintendo`.
    #[serde(skip_serializing_if = "String::is_empty")]
    pub glyph_layout: String,
    /// The port's own options, copied from `port.json` as written (the launcher lists them per
    /// game: key, label, group, desc, default, options with an optional impact).
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub settings: Vec<serde_json::Value>,
    /// `port.json` `achievements` as written: id, title, text, points, optional hidden and icon.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub achievements: Vec<serde_json::Value>,
    /// Versions of one game share a `group` (one cover); `variant` is this version's name.
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub group: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub variant: String,
    /// `port.json` `multiplayer` as written (`max_players`, `modes`).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub multiplayer: Option<serde_json::Value>,
    /// `port.json` `tuning` as written: graphics presets (best first, `min_gpu`/`min_cpu`
    /// against the launcher's device scores) and whether the port has a benchmark mode.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub tuning: Option<serde_json::Value>,
    /// `port.json` `touch_actions` as written (on-screen button name to action icon name).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub touch_actions: Option<serde_json::Value>,
    /// `port.json` `touch_accent` (`#RRGGBB`), the game's own colour (the kit's docs/GAME.md).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub touch_accent: Option<serde_json::Value>,
    /// `port.json` `touch_skin`: picture name (`south`, `south_held`, ...) to `[x, y, w, h]`
    /// in the `touch` art sheet.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub touch_skin: Option<serde_json::Value>,
    /// `port.json` `requires_disc`: the disc the game's data comes from (`platform`, `id`,
    /// `dol_sha256`, `bytes`); the launcher builds a `kind: data` pack from the player's image.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub requires_disc: Option<serde_json::Value>,
    /// `port.json` `requires_copy`: the game is made of a player's own copy. `list` is the file in the pack that
    /// says what it needs ([`crate::needs`]), `title`, `bytes`, `where` and `page` are for the player.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub requires_copy: Option<serde_json::Value>,
    /// `port.json` `cloud`: what of the saves goes to the cloud. "off" for nothing, the name of a folder, or a map with
    /// `folder`, `each`, `card` and `note`. Without it: everything.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub cloud: Option<serde_json::Value>,
    /// `port.json` `needs`: the memory of a device the game was made for (`memory_gb`), the room it takes to unpack itself (`room_mb`),
    /// and whether it can do with less memory after it ran out (`less_memory`).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub needs: Option<serde_json::Value>,
    /// `port.json` `credits`: who made what the game is made of (a modpack names its mods).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub credits: Option<Credits>,
    /// `port.json` `skin`: the folder in the pack that holds the look of the launcher's menu.
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub skin: String,
    /// `port.json` `makes_skin`: the port makes the rest of that look on the device, out of the player's own copy (`paradox_port_skin`).
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub makes_skin: bool,
    /// `port.json` `start_seconds`: how long the very first start takes, when it is much longer than ten seconds.
    #[serde(default, skip_serializing_if = "is_zero_u32")]
    pub start_seconds: u32,
}

/// Source art for the packer: paths relative to the input folder (or absolute).
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct ArtSources {
    #[serde(default, alias = "preview", skip_serializing_if = "String::is_empty")]
    pub cover: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub fanart: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub icon: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub touch: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub trailer: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub logo: String,
}

impl ArtSources {
    pub fn is_empty(&self) -> bool {
        self.cover.is_empty() && self.fanart.is_empty() && self.icon.is_empty() && self.touch.is_empty() && self.trailer.is_empty() && self.logo.is_empty()
    }
}

/// The pack descriptor: `port.json` for a game, `mod.json` for a mod. Only `id` and `title`
/// (`name` in `mod.json`) are required.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PortDescriptor {
    #[serde(default, skip_serializing_if = "is_game")]
    pub kind: PackKind,
    pub id: String,
    #[serde(alias = "name")]
    pub title: String,
    #[serde(default = "default_engine")]
    pub engine: String,
    #[serde(default = "default_graphics")]
    pub graphics_api: String,
    #[serde(default = "default_entry_lib")]
    pub entry_lib: String,
    #[serde(default = "default_entry_symbol")]
    pub entry_symbol: String,
    #[serde(default = "default_driver")]
    pub recommended_driver: String,
    #[serde(default)]
    pub synopsis: String,
    #[serde(default)]
    pub release_year: u16,
    #[serde(default)]
    pub developer: String,

    #[serde(default, skip_serializing_if = "ArtSources::is_empty")]
    pub art: ArtSources,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub controls: Vec<String>,
    #[serde(default, skip_serializing_if = "is_zero_u32")]
    pub native_width: u32,
    #[serde(default, skip_serializing_if = "is_zero_u32")]
    pub native_height: u32,
    #[serde(default, skip_serializing_if = "is_zero_u32")]
    pub min_sdk: u32,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub decomp: Option<DecompProgress>,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub version: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub author: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub description: String,
    #[serde(default, alias = "game", skip_serializing_if = "String::is_empty")]
    pub target_game: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub base_hash: String,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub remove: Vec<String>,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub glyph_layout: String,
    /// `mod.json`'s top-level `preview` image: the mod's cover (`art.cover` wins when both are set).
    #[serde(default, skip_serializing)]
    pub preview: String,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub settings: Vec<serde_json::Value>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub achievements: Vec<serde_json::Value>,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub group: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub variant: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub multiplayer: Option<serde_json::Value>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub tuning: Option<serde_json::Value>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub touch_actions: Option<serde_json::Value>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub touch_accent: Option<serde_json::Value>,
    /// `port.json` `touch_skin`: picture name (`south`, `south_held`, ...) to `[x, y, w, h]`
    /// in the `touch` art sheet.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub touch_skin: Option<serde_json::Value>,
    /// `port.json` `requires_disc`: the disc the game's data comes from (`platform`, `id`,
    /// `dol_sha256`, `bytes`); the launcher builds a `kind: data` pack from the player's image.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub requires_disc: Option<serde_json::Value>,
    /// `port.json` `requires_copy`: the game is made of a player's own copy. `list` is the file in the pack that
    /// says what it needs ([`crate::needs`]), `title`, `bytes`, `where` and `page` are for the player.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub requires_copy: Option<serde_json::Value>,
    /// `port.json` `cloud`: what of the saves goes to the cloud. "off" for nothing, the name of a folder, or a map with
    /// `folder`, `each`, `card` and `note`. Without it: everything.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub cloud: Option<serde_json::Value>,
    /// `port.json` `needs`: the memory of a device the game was made for (`memory_gb`), the room it takes to unpack itself (`room_mb`),
    /// and whether it can do with less memory after it ran out (`less_memory`).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub needs: Option<serde_json::Value>,
    /// `port.json` `credits`: who made what the game is made of (a modpack names its mods).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub credits: Option<Credits>,
    /// `port.json` `skin`: the folder in the pack that holds the look of the launcher's menu.
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub skin: String,
    /// `port.json` `makes_skin`: the port makes the rest of that look on the device, out of the player's own copy (`paradox_port_skin`).
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub makes_skin: bool,
    /// `port.json` `start_seconds`: how long the very first start takes, when it is much longer than ten seconds.
    #[serde(default, skip_serializing_if = "is_zero_u32")]
    pub start_seconds: u32,
    /// Words in `port.json` that this version doesn't know. They don't come into the pack, so whoever packs has to hear of them.
    /// A new word gets its place above, in [`QuickMeta`] and in `packer.rs`.
    #[serde(flatten, skip_serializing)]
    pub unknown: std::collections::BTreeMap<String, serde_json::Value>,
}

impl PortDescriptor {
    /// A descriptor with every optional field at its default.
    pub fn new(id: impl Into<String>, title: impl Into<String>) -> Self {
        Self {
            kind: PackKind::Game,
            id: id.into(),
            title: title.into(),
            engine: default_engine(),
            graphics_api: default_graphics(),
            entry_lib: default_entry_lib(),
            entry_symbol: default_entry_symbol(),
            recommended_driver: default_driver(),
            synopsis: String::new(),
            release_year: 0,
            developer: String::new(),
            art: ArtSources::default(),
            controls: Vec::new(),
            native_width: 0,
            native_height: 0,
            min_sdk: 0,
            decomp: None,
            version: String::new(),
            author: String::new(),
            description: String::new(),
            target_game: String::new(),
            base_hash: String::new(),
            remove: Vec::new(),
            glyph_layout: String::new(),
            preview: String::new(),
            settings: Vec::new(),
            achievements: Vec::new(),
            group: String::new(),
            variant: String::new(),
            multiplayer: None,
            tuning: None,
            touch_actions: None,
            touch_accent: None,
            touch_skin: None,
            requires_disc: None,
            requires_copy: None,
            cloud: None,
            skin: String::new(),
            makes_skin: false,
            start_seconds: 0,
            credits: None,
            needs: None,
            unknown: Default::default(),
        }
    }
}

fn default_engine() -> String {
    "C++ Native Port (SDL2)".to_string()
}
fn default_graphics() -> String {
    "Vulkan".to_string()
}
fn default_entry_lib() -> String {
    "lib/arm64-v8a/libgame.so".to_string()
}
fn default_entry_symbol() -> String {
    "SDL_main".to_string()
}
fn default_driver() -> String {
    "turnip".to_string()
}

/// Per-file entry inside the Zstd-compressed Virtual Filesystem Manifest.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VfsFileEntry {
    /// Forward-slash normalized virtual path without leading slash (e.g. "data/levels/one.lvl").
    pub path: String,
    /// Uncompressed size seen by the game in VFS (after any transcode).
    pub size: u64,
    /// Original pre-transcode size on disk (for accurate savings stats).
    pub original_size: u64,
    pub asset_class: AssetClass,
    pub transcoded: bool,
    pub executable: bool,
    /// Ordered list of chunk indices into the chunk table.
    pub chunks: Vec<u32>,
    /// Where the file's bytes are in the block store, in order; `chunks` is empty then.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub runs: Vec<Run>,
}

/// `len` bytes at `at` of the block store: every chunk of the pack, one after the other, each
/// but the last exactly the header's `chunk_size` long.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(from = "(u64, u64)", into = "(u64, u64)")]
pub struct Run {
    pub at: u64,
    pub len: u64,
}

impl From<(u64, u64)> for Run {
    fn from((at, len): (u64, u64)) -> Self {
        Self { at, len }
    }
}

impl From<Run> for (u64, u64) {
    fn from(r: Run) -> Self {
        (r.at, r.len)
    }
}

/// Complete Virtual Filesystem Manifest embedded inside every pack.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ArchiveManifest {
    pub port: PortDescriptor,
    pub files: Vec<VfsFileEntry>,
}

/// Normalizes a virtual path to clean forward-slash format without leading slash or traversal.
pub fn normalize_virtual_path(raw: &str) -> Result<String> {
    let replaced = raw.replace('\\', "/");
    let trimmed = replaced.trim_start_matches('/');
    let mut parts = Vec::new();
    for seg in trimmed.split('/') {
        match seg {
            "" | "." => continue,
            ".." => return Err(ParadoxError::InvalidPath(raw.to_string())),
            s => parts.push(s),
        }
    }
    Ok(parts.join("/"))
}

/// `libfoo.so` or a versioned `libfoo.so.1.2`: native code, which only ever comes from the base
/// pack (mods cannot replace or remove it).
pub fn is_shared_object_name(vpath: &str) -> bool {
    let name = vpath.rsplit('/').next().unwrap_or(vpath).to_ascii_lowercase();
    if name.ends_with(".so") {
        return true;
    }
    match name.find(".so.") {
        Some(at) => name[at + 4..]
            .split('.')
            .all(|part| !part.is_empty() && part.bytes().all(|b| b.is_ascii_digit())),
        None => false,
    }
}

/// True when a mod `remove` entry covers `path`: the exact path, or everything under an entry
/// that ends with `/`.
pub fn remove_entry_covers(entry: &str, path: &str) -> bool {
    match entry.strip_suffix('/') {
        Some(dir) => path == dir || (path.len() > dir.len() && path.starts_with(dir) && path.as_bytes()[dir.len()] == b'/'),
        None => entry == path,
    }
}
