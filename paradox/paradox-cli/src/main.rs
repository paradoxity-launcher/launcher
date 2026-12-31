// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
use std::collections::BTreeMap;
use std::path::{Path, PathBuf};
use std::time::Instant;

use clap::{Parser, Subcommand, ValueEnum};
use paradox_core::{
    pack_directory, update_quick_meta, ArtSlot, DecompProgress, ExtraInput, PackKind, PackMagic,
    PackOptions, PackProfile, ParadoxError, ParadoxVfs, PortDescriptor, Result,
};

mod apk;
mod bench;
mod feed;
mod kit;
mod pieces;

#[derive(Parser)]
#[command(
    name = "paradox",
    version,
    about = "Packer, inspector, mod tools and VFS benchmark for .paradox archives (Android native ports)"
)]
struct Cli {
    #[command(subcommand)]
    command: Commands,
}

#[derive(Copy, Clone, ValueEnum)]
enum ProfileArg {
    Lossless,
    Handheld,
    Ultra,
}

impl From<ProfileArg> for PackProfile {
    fn from(p: ProfileArg) -> Self {
        match p {
            ProfileArg::Lossless => PackProfile::Lossless,
            ProfileArg::Handheld => PackProfile::Handheld,
            ProfileArg::Ultra => PackProfile::Ultra,
        }
    }
}

#[derive(Subcommand)]
enum Commands {
    /// Pack a native port directory into a single playable `.paradox` archive
    Pack {
        /// Source directory containing game assets (and optional port.json)
        input_dir: PathBuf,
        /// Output archive path (`.paradox`; a `.gpack` name writes the legacy magic)
        #[arg(short, long)]
        output: PathBuf,
        /// lossless (default): bit-exact, reads as fast as loose files, compresses only clear wins.
        /// handheld: smaller, slightly slower reads. ultra: smallest. Only --transcode and
        /// --strip-langs ever change file contents; without them every profile is bit-exact.
        #[arg(short, long, value_enum, default_value_t = ProfileArg::Lossless)]
        profile: ProfileArg,
        /// Seekable chunk size in KiB (default: 128)
        #[arg(long, default_value_t = 128)]
        chunk_kb: usize,
        /// Enable FFmpeg H.265 video & Opus audio transcoding (handheld/ultra profiles)
        #[arg(long)]
        transcode: bool,
        /// Comma-separated language codes to strip (e.g. fr,de,es,it,nl)
        #[arg(long, value_delimiter = ',')]
        strip_langs: Vec<String>,
        /// Add a source directory at a virtual prefix. Repeat to add more directories.
        #[arg(long, value_name = "VPREFIX=DIR", value_parser = parse_extra_input)]
        add: Vec<ExtraInput>,
        /// Exclude a file by name or virtual path pattern. Repeat for multiple patterns.
        #[arg(long, value_name = "PATTERN")]
        exclude: Vec<String>,
        /// Disable Blake3 chunk deduplication
        #[arg(long)]
        no_dedup: bool,
        /// Disable Zstd dictionary training
        #[arg(long)]
        no_dict: bool,
        /// Keep a chunk compressed only if that saves at least this percent of it; other chunks
        /// are stored as-is and read at full storage speed (default: lossless 50, handheld 10,
        /// ultra 2)
        #[arg(long, value_name = "PERCENT", value_parser = clap::value_parser!(u32).range(0..=99))]
        min_saving: Option<u32>,
        /// Override game title in manifest
        #[arg(long)]
        title: Option<String>,
        /// Override game ID slug in manifest
        #[arg(long)]
        id: Option<String>,
        /// Write the pre-rename `GPACK01` magic, for launchers that only read `.gpack`
        #[arg(long)]
        legacy_gpack: bool,
        /// The build players have now (the last one you published). Its dictionary is reused
        /// and unchanged chunks are copied byte for byte, so the launcher update only downloads
        /// what changed. May be the output file itself.
        #[arg(long, value_name = "OLD_PACK")]
        base: Option<PathBuf>,
        /// With --base: train a new dictionary anyway (makes the next update bigger)
        #[arg(long, requires = "base")]
        retrain_dict: bool,
    },
    /// Inspect header, port metadata, and file/category breakdown of an archive
    Inspect {
        archive: PathBuf,
        /// Emit raw QuickMeta JSON
        #[arg(long)]
        json: bool,
    },
    /// Verify Blake3 integrity of every chunk inside an archive
    Verify { archive: PathBuf },
    /// Whose work is inside this tool, and their licences
    Licences,
    /// Benchmark reads through the Play-From-Archive VFS, optionally against an unpacked copy
    Bench {
        archive: PathBuf,
        /// RAM LRU cache budget in MiB
        #[arg(long, default_value_t = 64)]
        cache_mb: usize,
        /// Unpacked copy of the same files. Each file is also read from here, so the two can be
        /// compared for speed, and every byte is checked to be identical.
        #[arg(long)]
        raw_dir: Option<PathBuf>,
        /// Size of each sequential read in KiB
        #[arg(long, default_value_t = 256)]
        read_kb: usize,
        /// Number of random reads
        #[arg(long, default_value_t = 4000)]
        random_reads: usize,
        /// Size of each random read in KiB
        #[arg(long, default_value_t = 16)]
        random_kb: usize,
        /// Drop the OS page cache for the files before each timed pass, so reads come from storage
        #[arg(long)]
        cold: bool,
    },
    /// Extract files from an archive to a directory
    Extract {
        archive: PathBuf,
        #[arg(short, long)]
        output: PathBuf,
        /// Only extract this virtual path. Repeat for multiple files.
        #[arg(long, value_name = "PATH")]
        file: Vec<String>,
    },
    /// Mods: pack a folder as a mod, list a mod's files, check mods against a game
    Mod {
        #[command(subcommand)]
        command: ModCommands,
    },
    /// Cover, fanart and icon carried inside a pack
    Art {
        #[command(subcommand)]
        command: ArtCommands,
    },
    /// A game's data pack from the player's own disc image (ISO, RVZ, WBFS, CISO)
    Disc {
        #[command(subcommand)]
        command: DiscCommands,
    },
    /// Update feeds: publish packs (and the launcher's APK) so the launcher downloads only what changed
    Feed {
        #[command(subcommand)]
        command: feed::FeedCommand,
    },
    /// Record decompilation progress (shown as a ring on the cover in Developer mode)
    Progress {
        archive: PathBuf,
        /// Share of code matched, 0-100
        #[arg(long)]
        percent: f64,
        #[arg(long, default_value_t = 0)]
        matched: u32,
        #[arg(long, default_value_t = 0)]
        total: u32,
        /// When the numbers were taken (ISO-8601)
        #[arg(long, default_value = "")]
        updated: String,
    },
}

#[derive(Subcommand)]
enum ModCommands {
    /// Pack a folder (with an optional mod.json) as a `kind: mod` pack
    Pack {
        input_dir: PathBuf,
        #[arg(short, long)]
        output: PathBuf,
        /// Id of the game the mod is for (refused on any other game)
        #[arg(long)]
        game: Option<String>,
        /// The game's own pack: records which build the mod was made for
        #[arg(long, value_name = "GAME_PACK")]
        base: Option<PathBuf>,
        /// Pack as a glyph pack for this controller layout instead of a mod
        #[arg(long, value_name = "xbox|playstation|nintendo")]
        glyphs: Option<String>,
        /// Pack the look of a game's menu (a folder with skin.json) instead of a mod. Needs --game
        #[arg(long, conflicts_with = "glyphs")]
        look: bool,
        #[arg(short, long, value_enum, default_value_t = ProfileArg::Lossless)]
        profile: ProfileArg,
    },
    /// Print a mod's id, the files it adds or replaces, and what it removes (JSON)
    Index {
        /// A mod pack or a mod folder
        path: PathBuf,
    },
    /// Stack mods over a game (highest priority first) and report what each one changes
    Check {
        game: PathBuf,
        mods: Vec<PathBuf>,
    },
}

#[derive(Subcommand)]
enum DiscCommands {
    /// Print a disc image's game id and title
    Probe { image: PathBuf },
    /// Pack a data pack again with this version's packing (no disc needed)
    Repack {
        pack: PathBuf,
        #[arg(short, long)]
        output: PathBuf,
        /// The game pack's id (the data pack's target)
        #[arg(long)]
        game: String,
        #[arg(long, default_value = "")]
        title: String,
    },
    /// Pack sys/main.dol, sys/fst.bin and files/ from the image into a data pack
    Data {
        image: PathBuf,
        #[arg(short, long)]
        output: PathBuf,
        /// The game pack's id (the data pack's target)
        #[arg(long)]
        game: String,
        #[arg(long, default_value = "")]
        title: String,
        /// Game id the image must have, e.g. ABCDE1
        #[arg(long, default_value = "")]
        disc_id: String,
        /// SHA-256 main.dol must have
        #[arg(long, default_value = "")]
        dol_sha256: String,
        #[arg(long, default_value = "data")]
        prefix: String,
    },
}

#[derive(Subcommand)]
enum ArtCommands {
    /// Embed images in a pack (side-car images next to the pack still override them)
    Set {
        archive: PathBuf,
        #[arg(long)]
        cover: Option<PathBuf>,
        #[arg(long)]
        fanart: Option<PathBuf>,
        #[arg(long)]
        icon: Option<PathBuf>,
        /// Short muted mp4 played behind the title in the launcher
        #[arg(long)]
        trailer: Option<PathBuf>,
        /// The game's name as a png or webp with a clear background
        #[arg(long)]
        logo: Option<PathBuf>,
    },
}

fn parse_extra_input(argument: &str) -> std::result::Result<ExtraInput, String> {
    let (prefix, dir) = argument
        .split_once('=')
        .filter(|(prefix, dir)| !prefix.is_empty() && !dir.is_empty())
        .ok_or_else(|| "expected a nonempty virtual prefix and directory (VPREFIX=DIR)".to_owned())?;
    Ok(ExtraInput {
        virtual_prefix: prefix.to_owned(),
        source_dir: PathBuf::from(dir),
    })
}

fn fmt_bytes(b: u64) -> String {
    const KB: f64 = 1024.0;
    const MB: f64 = KB * 1024.0;
    const GB: f64 = MB * 1024.0;
    let bf = b as f64;
    if bf >= GB {
        format!("{:.2} GB", bf / GB)
    } else if bf >= MB {
        format!("{:.2} MB", bf / MB)
    } else if bf >= KB {
        format!("{:.1} KB", bf / KB)
    } else {
        format!("{b} B")
    }
}

fn image_mime(path: &Path) -> &'static str {
    match path.extension().and_then(|e| e.to_str()).map(str::to_ascii_lowercase).as_deref() {
        Some("png") => "image/png",
        Some("webp") => "image/webp",
        Some("mp4") => "video/mp4",
        _ => "image/jpeg",
    }
}

fn print_pack_report(rep: &paradox_core::PackReport, kind: PackKind) {
    let pct = if rep.original_raw_bytes > 0 {
        100.0 * (1.0 - (rep.archive_file_bytes as f64 / rep.original_raw_bytes as f64))
    } else {
        0.0
    };
    println!("=== PARADOX {} created ===", kind.label());
    if !rep.unknown.is_empty() {
        println!("NOT IN IT    : {} (this version doesn't know that from port.json: a typing mistake, or the tool is too old)", rep.unknown.join(", "));
    }
    println!("Output       : {}", rep.output_path.display());
    println!("Profile      : {}", rep.profile.label());
    println!(
        "Files        : {} (stripped lang files: {})",
        rep.file_count, rep.skipped_language_files
    );
    println!("Chunks       : {} unique / {} total", rep.unique_chunks, rep.total_chunks);
    println!("Raw Size     : {}", fmt_bytes(rep.original_raw_bytes));
    println!("Packed Size  : {} ({pct:.1}% saved)", fmt_bytes(rep.archive_file_bytes));
    println!("Dedup Saved  : {}", fmt_bytes(rep.dedup_saved_bytes));
    println!("Transcode    : {}", fmt_bytes(rep.transcode_saved_bytes));
    println!(
        "Zstd Dict    : {}{}",
        fmt_bytes(rep.dict_size_bytes as u64),
        if rep.reused_dictionary { " (from base)" } else { "" }
    );
    if rep.reused_chunks > 0 || rep.reused_dictionary {
        let new_chunks = rep.unique_chunks - rep.reused_chunks;
        println!(
            "From base    : {} of {} chunks unchanged ({}); {} new",
            rep.reused_chunks,
            rep.unique_chunks,
            fmt_bytes(rep.reused_stored_bytes),
            new_chunks
        );
    }
    println!("Elapsed      : {} ms", rep.elapsed_ms);
    if !rep.categories.is_empty() {
        println!("\nCategory Breakdown:");
        let mut cats: Vec<_> = rep.categories.iter().collect();
        cats.sort_by(|a, b| b.1.original_bytes.cmp(&a.1.original_bytes));
        for (class, st) in cats {
            println!(
                "  {:18} | {:4} files | {:>10} -> {:>10}",
                format!("{class:?}"),
                st.file_count,
                fmt_bytes(st.original_bytes),
                fmt_bytes(st.compressed_bytes)
            );
        }
    }
}

fn inspect(archive: &Path, json: bool) -> Result<()> {
    let (hdr, meta) = ParadoxVfs::read_quick_meta(archive)?;
    if json {
        println!("{}", serde_json::to_string_pretty(&meta).unwrap());
        return Ok(());
    }
    let saved = if meta.original_raw_bytes > 0 {
        100.0 * (1.0 - (meta.archive_file_bytes as f64 / meta.original_raw_bytes as f64))
    } else {
        0.0
    };
    println!("=== PARADOX archive ({}) ===", meta.kind.label());
    if meta.kind.is_layer() {
        println!("Mod          : {} {} ({}) by {}", meta.name, meta.version, meta.id, meta.author);
        if !meta.target_game.is_empty() {
            println!("For game     : {}", meta.target_game);
        }
        if !meta.glyph_layout.is_empty() {
            println!("Glyph layout : {}", meta.glyph_layout);
        }
        println!("Changes      : {} files, {} removed", meta.files.len(), meta.remove.len());
    } else {
        println!("Title        : {} ({})", meta.title, meta.id);
        println!("Engine / API : {} / {}", meta.engine, meta.graphics_api);
        println!("Entry        : {} :: {}", meta.entry_lib, meta.entry_symbol);
        println!("Driver Hint  : {}", meta.recommended_driver);
        if !meta.content_hash.is_empty() {
            println!("Build        : {}", &meta.content_hash[..16.min(meta.content_hash.len())]);
        }
        if let Some(d) = &meta.decomp {
            println!("Decompiled   : {:.1}% ({}/{} functions)", d.percent, d.matched, d.total);
        }
    }
    println!(
        "Format       : {} v{} | profile={} | chunk={} KiB | dict={}",
        match hdr.magic {
            PackMagic::Paradox => "PARADOX",
            PackMagic::Gpack => "GPACK01 (legacy)",
        },
        hdr.version,
        meta.profile.label(),
        hdr.chunk_size / 1024,
        fmt_bytes(hdr.dict_len as u64)
    );
    println!("Files/Chunks : {} files, {} unique chunks", meta.file_count, meta.unique_chunks);
    println!(
        "Size         : {} -> {} ({saved:.1}% saved)",
        fmt_bytes(meta.original_raw_bytes),
        fmt_bytes(meta.archive_file_bytes)
    );
    println!("Dedup Saved  : {}", fmt_bytes(meta.dedup_saved_bytes));
    println!("Transcode    : {}", fmt_bytes(meta.transcode_saved_bytes));
    for (slot, blob) in [("cover", &meta.art.cover), ("fanart", &meta.art.fanart), ("icon", &meta.art.icon), ("touch", &meta.art.touch), ("trailer", &meta.art.trailer), ("logo", &meta.art.logo)] {
        if let Some(b) = blob {
            println!("Art {slot:<9}: {} ({})", fmt_bytes(b.len), b.mime);
        }
    }

    let vfs = ParadoxVfs::mount(archive, None, 1 << 20)?;
    // [stored, zstd, zstd+dict] -> (chunks, raw bytes, bytes in archive)
    let mut by_codec = [(0u64, 0u64, 0u64); 3];
    for chunk in vfs.chunk_entries() {
        let slot = &mut by_codec[chunk.codec as usize];
        slot.0 += 1;
        slot.1 += chunk.raw_len as u64;
        slot.2 += chunk.compressed_len as u64;
    }
    for (name, (count, raw, packed)) in ["Stored", "Zstd", "Zstd+dict"].iter().zip(by_codec) {
        if count > 0 {
            println!(
                "{name:<13}: {count} chunks, {} -> {} ({:.1}% saved)",
                fmt_bytes(raw),
                fmt_bytes(packed),
                100.0 * (1.0 - packed as f64 / raw.max(1) as f64)
            );
        }
    }
    Ok(())
}

/// Id, files and removals of a mod pack or folder.
fn mod_index(path: &Path) -> Result<serde_json::Value> {
    if path.is_dir() {
        let desc: Option<PortDescriptor> = std::fs::read_to_string(path.join("mod.json"))
            .ok()
            .map(|t| serde_json::from_str(&t))
            .transpose()?;
        let mut files = Vec::new();
        let mut stack = vec![path.to_path_buf()];
        while let Some(dir) = stack.pop() {
            for entry in std::fs::read_dir(&dir)? {
                let p = entry?.path();
                if p.is_dir() {
                    stack.push(p);
                } else if let Ok(rel) = p.strip_prefix(path) {
                    let rel = rel.to_string_lossy().replace('\\', "/");
                    if rel != "mod.json" {
                        files.push(rel);
                    }
                }
            }
        }
        files.sort();
        let fallback = path.file_name().and_then(|n| n.to_str()).unwrap_or("mod").to_string();
        Ok(serde_json::json!({
            "id": desc.as_ref().map_or(fallback, |d| d.id.clone()),
            "files": files,
            "remove": desc.map(|d| d.remove).unwrap_or_default(),
        }))
    } else {
        let (_, meta) = ParadoxVfs::read_quick_meta(path)?;
        if !meta.kind.is_layer() {
            return Err(ParadoxError::LayerRefused(format!("{} is a game pack, not a mod", path.display())));
        }
        Ok(serde_json::json!({ "id": meta.id, "files": meta.files, "remove": meta.remove }))
    }
}

fn mod_check(game: &Path, mods: &[PathBuf]) -> Result<()> {
    let vfs = ParadoxVfs::mount(game, None, 4 << 20)?;
    println!("Game: {} ({})", vfs.quick_meta().title, vfs.quick_meta().id);
    let mut owners: BTreeMap<String, Vec<String>> = BTreeMap::new();
    for path in mods {
        match vfs.add_layer(path) {
            Ok(info) => {
                let index = mod_index(path)?;
                for f in index["files"].as_array().into_iter().flatten().filter_map(|v| v.as_str()) {
                    owners.entry(f.to_string()).or_default().push(info.id.clone());
                }
                let build = match info.base_matches {
                    Some(true) => "made for this build",
                    Some(false) => "MADE FOR ANOTHER BUILD",
                    None => "build not recorded",
                };
                println!(
                    "  + {:<24} {} files, {} removed, {build}{}",
                    info.id,
                    info.files,
                    info.removes,
                    if info.skipped_native.is_empty() {
                        String::new()
                    } else {
                        format!(", {} native libraries ignored", info.skipped_native.len())
                    }
                );
            }
            Err(e) => println!("  x {}: {e}", path.display()),
        }
    }
    let conflicts: Vec<_> = owners.iter().filter(|(_, o)| o.len() > 1).collect();
    if conflicts.is_empty() {
        println!("No two mods change the same file.");
    } else {
        println!("{} files changed by more than one mod (the first listed wins):", conflicts.len());
        for (file, who) in conflicts {
            println!("  {file}: {}", who.join(" > "));
        }
    }
    Ok(())
}

/// Windows gives a program's first thread 1 MB. Reading this many commands takes more than that in a developer build, so the work
/// gets a thread of its own with room enough.
fn main() {
    let done = std::thread::Builder::new().stack_size(16 << 20).spawn(run).map(|t| t.join());
    if !matches!(done, Ok(Ok(()))) { std::process::exit(101); }
}

fn run() {
    let cli = Cli::parse();
    let for_makers = matches!(cli.command, Commands::Pack { .. } | Commands::Verify { .. } | Commands::Inspect { json: false, .. });
    let res = match cli.command {
        Commands::Pack {
            input_dir,
            output,
            profile,
            chunk_kb,
            transcode,
            strip_langs,
            add,
            exclude,
            no_dedup,
            no_dict,
            min_saving,
            title,
            id,
            legacy_gpack,
            base,
            retrain_dict,
        } => {
            let legacy = legacy_gpack
                || output.extension().and_then(|e| e.to_str()).is_some_and(|e| e.eq_ignore_ascii_case("gpack"));
            if legacy {
                eprintln!("Note: writing the legacy GPACK01 magic (readable by pre-Paradox launchers).");
            }
            let opts = PackOptions {
                profile: profile.into(),
                chunk_size: chunk_kb * 1024,
                enable_dedup: !no_dedup,
                train_dictionary: !no_dict,
                transcode_media: transcode,
                strip_languages: strip_langs,
                title_override: title,
                id_override: id,
                engine_override: None,
                extra_inputs: add,
                exclude_patterns: exclude,
                min_saving_percent: min_saving,
                magic: if legacy { PackMagic::Gpack } else { PackMagic::Paradox },
                base_pack: base,
                retrain_dictionary: retrain_dict,
                ..PackOptions::default()
            };
            pack_directory(&input_dir, &output, &opts).map(|rep| print_pack_report(&rep, PackKind::Game))
        }
        Commands::Inspect { archive, json } => inspect(&archive, json),
        Commands::Licences => {
            print!("{}", include_str!("licences.txt"));
            Ok(())
        }
        Commands::Verify { archive } => {
            let start = Instant::now();
            ParadoxVfs::mount(&archive, None, 16 * 1024 * 1024).and_then(|vfs| {
                let count = vfs.verify_integrity()?;
                println!(
                    "OK: Verified all {count} unique chunks with Blake3 in {} ms.",
                    start.elapsed().as_millis()
                );
                Ok(())
            })
        }
        Commands::Bench {
            archive,
            cache_mb,
            raw_dir,
            read_kb,
            random_reads,
            random_kb,
            cold,
        } => bench::run(&bench::Options {
            archive,
            cache_mb,
            raw_dir,
            read_kb,
            random_reads,
            random_kb,
            cold,
        }),
        Commands::Extract { archive, output, file } => {
            let start = Instant::now();
            ParadoxVfs::mount(&archive, None, 32 * 1024 * 1024).and_then(|vfs| {
                let n = if file.is_empty() {
                    vfs.extract_all(&output)? as usize
                } else {
                    for path in &file {
                        vfs.extract_file(path, &output)?;
                    }
                    file.len()
                };
                println!(
                    "Extracted {n} files to {} in {} ms.",
                    output.display(),
                    start.elapsed().as_millis()
                );
                Ok(())
            })
        }
        Commands::Mod { command } => match command {
            ModCommands::Pack { input_dir, output, game, base, glyphs, look, profile } => (|| {
                let base_hash = match &base {
                    Some(pack) => Some(ParadoxVfs::mount(pack, None, 1 << 20)?.base_content_hash().to_string()),
                    None => None,
                };
                let game = match (game, &base) {
                    (Some(g), _) => Some(g),
                    (None, Some(pack)) => Some(ParadoxVfs::read_quick_meta(pack)?.1.id),
                    (None, None) => None,
                };
                if look && game.is_none() {
                    return Err(ParadoxError::InvalidPath("a look needs --game: the id of the game it is for".into()));
                }
                let kind = match (&glyphs, look) {
                    (_, true) => PackKind::Look,
                    (Some(_), _) => PackKind::Glyphs,
                    _ => PackKind::Mod,
                };
                let opts = PackOptions {
                    profile: profile.into(),
                    kind_override: Some(kind),
                    target_game: game,
                    base_hash,
                    ..PackOptions::default()
                };
                let rep = pack_directory(&input_dir, &output, &opts)?;
                if let Some(layout) = glyphs {
                    update_quick_meta(&output, &[], |m| m.glyph_layout = layout.to_ascii_lowercase())?;
                }
                print_pack_report(&rep, kind);
                Ok(())
            })(),
            ModCommands::Index { path } => {
                mod_index(&path).map(|v| println!("{}", serde_json::to_string_pretty(&v).unwrap()))
            }
            ModCommands::Check { game, mods } => mod_check(&game, &mods),
        },
        Commands::Disc { command } => match command {
            DiscCommands::Probe { image } => paradox_core::disc::probe(&image).map(|p| {
                println!("{} · {} (disc {}, revision {})", p.game_id, p.title, p.disc_num + 1, p.revision);
            }),
            DiscCommands::Repack { pack, output, game, title } => {
                let spec = paradox_core::disc::DataPackSpec {
                    title: if title.is_empty() { game.clone() } else { title },
                    game,
                    disc_id: String::new(),
                    dol_sha256: String::new(),
                    prefix: String::new(),
                };
                let cancel = std::sync::atomic::AtomicBool::new(false);
                paradox_core::disc::repack_data_pack(&pack, None, &output, &spec, &|_, _| {}, &cancel)
                    .map(|rep| print_pack_report(&rep, PackKind::Data))
            }
            DiscCommands::Data { image, output, game, title, disc_id, dol_sha256, prefix } => {
                let spec = paradox_core::disc::DataPackSpec { title: if title.is_empty() { game.clone() } else { title }, game, disc_id, dol_sha256, prefix };
                let cancel = std::sync::atomic::AtomicBool::new(false);
                let last = std::sync::atomic::AtomicU64::new(0);
                let progress = |done: u64, total: u64| {
                    let pct = done * 100 / total.max(1);
                    if last.swap(pct, std::sync::atomic::Ordering::Relaxed) != pct && pct % 10 == 0 {
                        println!("  {pct}%");
                    }
                };
                paradox_core::disc::build_data_pack(&image, &output, &spec, &progress, &cancel)
                    .map(|rep| print_pack_report(&rep, PackKind::Data))
            }
        },
        Commands::Art { command } => match command {
            ArtCommands::Set { archive, cover, fanart, icon, trailer, logo } => (|| {
                let mut art = Vec::new();
                for (slot, path) in [(ArtSlot::Cover, cover), (ArtSlot::Fanart, fanart), (ArtSlot::Icon, icon), (ArtSlot::Trailer, trailer), (ArtSlot::Logo, logo)] {
                    if let Some(path) = path {
                        art.push((slot, std::fs::read(&path)?, image_mime(&path).to_string()));
                    }
                }
                if art.is_empty() {
                    return Err(ParadoxError::InvalidPath("give --cover, --fanart, --icon, --trailer and/or --logo".into()));
                }
                let meta = update_quick_meta(&archive, &art, |_| {})?;
                println!("Embedded {} image(s) in {} ({}).", art.len(), archive.display(), fmt_bytes(meta.archive_file_bytes));
                Ok(())
            })(),
        },
        Commands::Feed { command } => {
            if let Err(err) = feed::run(command) {
                eprintln!("Error: {err}");
                std::process::exit(1);
            }
            Ok(())
        }
        Commands::Progress { archive, percent, matched, total, updated } => {
            update_quick_meta(&archive, &[], |m| {
                m.decomp = Some(DecompProgress { percent: percent.clamp(0.0, 100.0), matched, total, updated });
            })
            .map(|m| {
                let d = m.decomp.unwrap_or_default();
                println!("{}: {:.1}% decompiled ({}/{}).", archive.display(), d.percent, d.matched, d.total);
            })
        }
    };

    if for_makers {
        kit::hint();
    }
    if let Err(err) = res {
        eprintln!("Error: {err}");
        std::process::exit(1);
    }
}
