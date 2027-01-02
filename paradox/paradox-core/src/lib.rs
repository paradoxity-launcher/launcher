// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! `.paradox` packs (ex-`.gpack`): seekable chunked zstd archives that Android ports play
//! straight from, with copy-on-write saves and mod layers.

#[cfg(feature = "disc")]
pub mod disc;
pub mod edit;
pub mod error;
pub mod ffi;
pub mod format;
pub mod needs;
pub mod packer;
#[cfg(feature = "disc")]
pub mod part;
pub mod trust;
pub mod vfs;

pub use edit::{update_quick_meta, ArtSlot};
pub use error::{GpackError, ParadoxError, Result};
pub use format::{
    Credits,
    is_pack_extension, ArchiveManifest, AssetClass, ChunkCodec, ChunkEntry, DecompProgress,
    EmbeddedArt, EmbeddedBlob, GpackHeader, PackHeader, PackKind, PackMagic, PackProfile,
    PortDescriptor, QuickMeta, VfsFileEntry,
};
pub use packer::{pack_directory, pack_with_source, CategoryStats, ExtraInput, PackOptions, PackReport, VirtualSource};
pub use trust::{check_pack, pack_root, sign_pack, PublisherKey};
pub use vfs::{
    content_hash, drop_os_file_cache, GpackVfs, LayerInfo, ParadoxVfs, SyncedExecutable, VfsStat,
    VfsStats,
};

#[cfg(test)]
mod layer_tests;
#[cfg(test)]
mod trust_tests;

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;
    use std::io::SeekFrom;
    use tempfile::tempdir;

    #[test]
    fn parallel_preads_match_source_while_polling_stats() {
        let work = tempdir().unwrap();
        let source = work.path().join("source");
        fs::create_dir(&source).unwrap();
        const CHUNK: usize = 64 * 1024;
        let bytes: Vec<u8> = (0..CHUNK * 8 + 37)
            .map(|i| ((i * 31) ^ (i >> 5) ^ (i >> 16)) as u8)
            .collect();
        fs::write(source.join("data.forge"), &bytes).unwrap();
        let archive = work.path().join("test.gpack");
        let options = PackOptions {
            chunk_size: CHUNK,
            ..PackOptions::default()
        };
        pack_directory(&source, &archive, &options).unwrap();
        let vfs = GpackVfs::mount(&archive, None, CHUNK * 4).unwrap();
        let handle = vfs.open_read("data.forge").unwrap();
        let start = std::sync::Barrier::new(5);
        std::thread::scope(|scope| {
            for worker in 0..4 {
                let vfs = &vfs;
                let bytes = &bytes;
                let start = &start;
                scope.spawn(move || {
                    let mut output = [0; 1024];
                    start.wait();
                    for i in 0..160 {
                        let offset = CHUNK * (1 + ((worker + i / 8) % 7)) - 311 + i % 8;
                        assert_eq!(vfs.pread(handle, offset as u64, &mut output).unwrap(), output.len());
                        assert_eq!(output.as_slice(), &bytes[offset..offset + output.len()]);
                    }
                });
            }
            scope.spawn(|| {
                start.wait();
                for _ in 0..1000 {
                    let _ = vfs.stats();
                    std::thread::yield_now();
                }
            });
        });
        assert_eq!(vfs.seek(handle, SeekFrom::Current(0)).unwrap(), 0);
        vfs.close(handle).unwrap();
        let stats = vfs.stats();
        assert!(stats.cache_hits > 0);
        assert!(stats.cache_misses > 0);
    }

    /// Every profile is bit-exact unless media transcoding or language stripping is asked for,
    /// and every read path (cached, stored, whole-chunk, partial) returns the source bytes.
    #[test]
    fn all_profiles_read_back_bit_exact_through_every_read_path() {
        const CHUNK: usize = 64 * 1024;
        let work = tempdir().unwrap();
        let source = work.path().join("source");
        fs::create_dir_all(source.join("data")).unwrap();
        // Incompressible bytes (stored chunks) next to compressible text (zstd + dictionary).
        let mut noise = vec![0u8; CHUNK * 5 + 4321];
        blake3::Hasher::new()
            .update(b"noise")
            .finalize_xof()
            .fill(&mut noise);
        const LINE: &[u8] = b"spawn(\"drone\", 1.0, 2.0); -- level script\n";
        let text: Vec<u8> = (0..CHUNK * 4 + 999).map(|i| LINE[i % LINE.len()] ^ (i / 5000) as u8).collect();
        fs::write(source.join("data/movie.usm"), &noise).unwrap();
        fs::write(source.join("data/level.lua"), &text).unwrap();
        for i in 0..16 {
            fs::write(source.join(format!("data/s{i}.lua")), &text[i * 977..i * 977 + 9000]).unwrap();
        }

        for profile in [PackProfile::Lossless, PackProfile::Handheld, PackProfile::Ultra] {
            let archive = work.path().join(format!("{}.gpack", profile.label()));
            let options = PackOptions {
                profile,
                chunk_size: CHUNK,
                ..PackOptions::default()
            };
            pack_directory(&source, &archive, &options).unwrap();
            let vfs = GpackVfs::mount(&archive, None, CHUNK * 3).unwrap();
            for (path, expected) in [("data/movie.usm", &noise), ("data/level.lua", &text)] {
                assert_eq!(&vfs.read_all(path).unwrap(), expected, "{path} in {profile:?}");
                let handle = vfs.open_read(path).unwrap();
                let mut seed = 0x9E37_79B9u64;
                for len in [1usize, 17, 4096, CHUNK - 1, CHUNK, CHUNK + 1, 3 * CHUNK + 5] {
                    for _ in 0..12 {
                        seed ^= seed << 13;
                        seed ^= seed >> 7;
                        seed ^= seed << 17;
                        // Whole chunks are read from chunk-aligned offsets half the time.
                        let offset = if seed & 1 == 0 {
                            (seed as usize % (expected.len() / CHUNK)) * CHUNK
                        } else {
                            seed as usize % expected.len()
                        };
                        let mut out = vec![0u8; len];
                        let n = vfs.pread(handle, offset as u64, &mut out).unwrap();
                        assert_eq!(n, len.min(expected.len() - offset));
                        assert_eq!(&out[..n], &expected[offset..offset + n], "{path} @ {offset}+{len}");
                    }
                }
                vfs.close(handle).unwrap();

                // Small in-order reads take the read-ahead path on compressed chunks.
                vfs.drop_caches();
                let handle = vfs.open_read(path).unwrap();
                let mut seen = Vec::new();
                let mut piece = vec![0u8; 3001];
                loop {
                    let n = vfs.read(handle, &mut piece).unwrap();
                    if n == 0 {
                        break;
                    }
                    seen.extend_from_slice(&piece[..n]);
                }
                vfs.close(handle).unwrap();
                assert_eq!(&seen, expected, "{path} read in order in {profile:?}");
            }
            vfs.drop_caches();
            let extracted = work.path().join(format!("out-{}", profile.label()));
            vfs.extract_all(&extracted).unwrap();
            assert_eq!(fs::read(extracted.join("data/movie.usm")).unwrap(), noise);
            assert_eq!(fs::read(extracted.join("data/s7.lua")).unwrap(), &text[7 * 977..7 * 977 + 9000]);
            assert_eq!(vfs.quick_meta().transcode_saved_bytes, 0);
        }
    }

    #[test]
    fn executable_cache_repairs_same_size_corruption() {
        let work = tempdir().unwrap();
        let source = work.path().join("source");
        fs::create_dir(&source).unwrap();
        fs::write(source.join("fixture.so"), b"\x7fELForiginal").unwrap();
        let archive = work.path().join("test.gpack");
        pack_directory(&source, &archive, &PackOptions::default()).unwrap();
        let vfs = GpackVfs::mount(&archive, None, 8).unwrap();
        let cache = work.path().join("cache");
        let first = vfs.sync_executables(&cache).unwrap();
        assert!(first[0].written);
        assert!(!vfs.sync_executables(&cache).unwrap()[0].written);
        fs::write(&first[0].path, b"\x7fELFtampered").unwrap();
        let repaired = vfs.sync_executables(&cache).unwrap();
        assert!(repaired[0].written);
        assert_eq!(fs::read(&repaired[0].path).unwrap(), b"\x7fELForiginal");
        assert!(!vfs.sync_executables(&cache).unwrap()[0].written);
    }

    #[test]
    fn streams_extra_source_with_unaligned_tail() {
        let work = tempdir().unwrap();
        let stage = work.path().join("stage");
        let extra = work.path().join("extra");
        fs::create_dir(&stage).unwrap();
        fs::create_dir(&extra).unwrap();
        fs::write(stage.join("base.txt"), b"base").unwrap();
        const CHUNK: usize = 64 * 1024;
        let payload: Vec<u8> = (0..CHUNK * 3 + 37)
            .map(|i| ((i * 31) ^ (i >> 7)) as u8)
            .collect();
        fs::write(extra.join("data.forge"), &payload).unwrap();
        fs::write(extra.join("exclude.tmp"), b"excluded").unwrap();
        let archive = work.path().join("test.gpack");
        let options = PackOptions {
            chunk_size: CHUNK,
            extra_inputs: vec![ExtraInput {
                virtual_prefix: "game".into(),
                source_dir: extra,
            }],
            exclude_patterns: vec!["*.tmp".into()],
            ..PackOptions::default()
        };
        let report = pack_directory(&stage, &archive, &options).unwrap();
        assert_eq!(report.excluded_files, ["game/exclude.tmp"]);
        let vfs = GpackVfs::mount(&archive, None, 8).unwrap();
        let output = vfs
            .extract_file("game/data.forge", &work.path().join("extracted"))
            .unwrap();
        assert_eq!(fs::read(output).unwrap(), payload);
    }

    #[test]
    fn ffi_lists_directory_children() {
        let work = tempdir().unwrap();
        let source = work.path().join("source");
        fs::create_dir_all(source.join("data/sub")).unwrap();
        fs::write(source.join("data/café"), b"file").unwrap();
        fs::write(source.join("data/sub/nested"), b"nested file").unwrap();
        let archive = work.path().join("test.gpack");
        pack_directory(&source, &archive, &PackOptions::default()).unwrap();
        let vfs = GpackVfs::mount(&archive, None, 8).unwrap();
        let list = |path: &std::ffi::CStr, buf: &mut [u8]| unsafe {
            let ptr = if buf.is_empty() {
                std::ptr::null_mut()
            } else {
                buf.as_mut_ptr().cast()
            };
            ffi::gpack_vfs_list_dir(&vfs, path.as_ptr(), ptr, buf.len())
        };

        let expected = "café\nsub".as_bytes();
        assert_eq!(list(c"data", &mut []), expected.len() as isize);
        let mut short = [0xff; 2];
        assert_eq!(list(c"data", &mut short), expected.len() as isize);
        assert_eq!(short, [0xff; 2]);
        let mut output = vec![0xff; expected.len() + 1];
        assert_eq!(list(c"data", &mut output), expected.len() as isize);
        assert_eq!(&output[..expected.len()], expected);
        assert_eq!(output[expected.len()], 0);
        assert_eq!(list(c"", &mut []), 4);
        assert_eq!(list(c"data/café", &mut []), -1);
        assert_eq!(list(c"missing", &mut []), -1);
    }

    #[test]
    fn roundtrip_pack_dedup_vfs_read_and_cow_saves() {
        let work = tempdir().unwrap();
        let src = work.path().join("game_src");
        let saves = work.path().join("saves");
        let out_gpack = work.path().join("test_game.gpack");
        let extracted = work.path().join("extracted");

        fs::create_dir_all(src.join("data/scripts")).unwrap();
        fs::create_dir_all(src.join("data/levels")).unwrap();
        fs::create_dir_all(src.join("data/audio/fr")).unwrap();
        fs::create_dir_all(src.join("lib/arm64-v8a")).unwrap();

        // Port manifest.
        fs::write(
            src.join("port.json"),
            r#"{
                "id": "island_test",
                "title": "Island Test Port",
                "engine": "C++ Native Port (SDL2)",
                "graphics_api": "Vulkan",
                "entry_lib": "lib/arm64-v8a/libgame.so",
                "entry_symbol": "SDL_main",
                "recommended_driver": "turnip"
            }"#,
        )
        .unwrap();

        // Generate structured game scripts (ideal for Zstd dictionary training).
        for i in 0..24 {
            let script = format!(
                "// Script module {i}\nentity_spawn(\"patrol_drone_{i}\", vec3({i}.0, 12.5, -4.0));\nset_material(\"green_glass\", 0.95, 1.0);\n"
            )
            .repeat(60);
            fs::write(src.join(format!("data/scripts/ai_{i:02}.lua")), script).unwrap();
        }

        // Duplicate 256 KB level asset across two files to verify Blake3 deduplication.
        let mut level_blob = vec![0u8; 256 * 1024];
        for (idx, b) in level_blob.iter_mut().enumerate() {
            *b = ((idx * 31 + (idx >> 8)) & 0xFF) as u8;
        }
        fs::write(src.join("data/levels/north_shore_a.lvl"), &level_blob).unwrap();
        fs::write(src.join("data/levels/north_shore_b.lvl"), &level_blob).unwrap();

        // French audio file to verify language stripping.
        fs::write(src.join("data/audio/fr/voice_intro.wav"), vec![7u8; 64 * 1024]).unwrap();

        // Fake native library executable.
        let fake_so = b"\x7fELF_MOCK_ARM64_SO_PAYLOAD_FOR_TEST".repeat(256);
        fs::write(src.join("lib/arm64-v8a/libgame.so"), &fake_so).unwrap();

        let opts = PackOptions {
            profile: PackProfile::Handheld,
            chunk_size: 64 * 1024,
            enable_dedup: true,
            train_dictionary: true,
            transcode_media: false,
            strip_languages: vec!["fr".to_string()],
            ..Default::default()
        };

        let report = pack_directory(&src, &out_gpack, &opts).unwrap();
        assert_eq!(report.skipped_language_files, 1);
        assert!(report.dedup_saved_bytes >= 256 * 1024, "expected duplicate level blob deduped");
        assert!(report.dict_size_bytes > 0, "expected trained Zstd dictionary");
        assert!(
            report.archive_file_bytes < report.original_raw_bytes / 2,
            "expected >50% compression, got {} vs {}",
            report.archive_file_bytes,
            report.original_raw_bytes
        );

        // QuickMeta sub-millisecond header read (same format Android Kotlin reads!).
        let (_hdr, quick) = GpackVfs::read_quick_meta(&out_gpack).unwrap();
        assert_eq!(quick.id, "island_test");
        assert_eq!(quick.title, "Island Test Port");
        assert_eq!(quick.archive_file_bytes, report.archive_file_bytes);

        // Mount VFS with CoW save overlay & 8 MB LRU cache.
        let vfs = GpackVfs::mount(&out_gpack, Some(&saves), 8 * 1024 * 1024).unwrap();
        assert_eq!(vfs.verify_integrity().unwrap(), report.unique_chunks);
        assert!(!vfs.exists("data/audio/fr/voice_intro.wav"));

        // Random seek + cross-chunk pread from level blob.
        let h = vfs.open_read("data/levels/north_shore_b.lvl").unwrap();
        let mut slice = vec![0u8; 4096];
        let offset = 63 * 1024; // crosses 64 KB chunk boundary!
        let n = vfs.pread(h, offset, &mut slice).unwrap();
        assert_eq!(n, 4096);
        assert_eq!(&slice[..], &level_blob[offset as usize..offset as usize + 4096]);

        // Seek + sequential read check.
        vfs.seek(h, SeekFrom::Start(1024)).unwrap();
        let mut seq = vec![0u8; 512];
        assert_eq!(vfs.read(h, &mut seq).unwrap(), 512);
        assert_eq!(&seq[..], &level_blob[1024..1536]);
        vfs.close(h).unwrap();

        // Second read of identical sector A hits the LRU cache because of Blake3 dedup!
        let hits_before = vfs.stats().cache_hits;
        let all_a = vfs.read_all("data/levels/north_shore_a.lvl").unwrap();
        assert_eq!(all_a, level_blob);
        assert!(vfs.stats().cache_hits > hits_before);

        // Copy-on-Write save write never mutates .gpack and overrides subsequent reads.
        let wh = vfs.open_write("saves/slot0.sav", true).unwrap();
        vfs.write(wh, b"RING_POWER=100;LEVEL=OA").unwrap();
        vfs.close(wh).unwrap();
        assert_eq!(vfs.read_all("saves/slot0.sav").unwrap(), b"RING_POWER=100;LEVEL=OA");
        assert!(vfs.stat("saves/slot0.sav").unwrap().from_cow_overlay);
        assert!(saves.join("saves/slot0.sav").is_file());

        // Copy-up edit of an existing archive file (e.g. engine config override).
        let cfg_h = vfs.open_write("port.json", true).unwrap();
        vfs.write(cfg_h, b"{\"patched\":true}").unwrap();
        vfs.close(cfg_h).unwrap();
        assert_eq!(vfs.read_all("port.json").unwrap(), b"{\"patched\":true}");

        // Archive itself remains intact and verifiable.
        assert_eq!(vfs.verify_integrity().unwrap(), report.unique_chunks);

        // Extract executables helper.
        let exec_dir = work.path().join("code_cache");
        let execs = vfs.extract_executables(&exec_dir).unwrap();
        assert_eq!(execs.len(), 1);
        assert_eq!(fs::read(&execs[0]).unwrap(), fake_so);

        // Full extraction check.
        let count = vfs.extract_all(&extracted).unwrap();
        assert_eq!(count, report.file_count);
    }
}
