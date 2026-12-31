// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! `.paradox` additions: both magics, tolerant metadata, mod layers, saved deletions, in-place
//! metadata edits and the launch-config lookup.

use std::fs;
use std::path::{Path, PathBuf};

use tempfile::tempdir;

use crate::ffi::config_lookup;
use crate::*;

const ELF_SO: &[u8] = b"\x7fELF\x02\x01\x01 base game code";

fn write(root: &Path, rel: &str, bytes: &[u8]) {
    let path = root.join(rel);
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    fs::write(path, bytes).unwrap();
}

fn pack(src: &Path, out: &Path, options: &PackOptions) -> PathBuf {
    pack_directory(src, out, options).unwrap();
    out.to_path_buf()
}

/// A base game: port.json (id "base_game"), three data files and its code.
fn base_game(work: &Path) -> PathBuf {
    let src = work.join("base_src");
    write(&src, "port.json", br#"{"id": "base_game", "title": "Base Game", "controls": ["xbox"], "native_width": 640, "native_height": 480}"#);
    write(&src, "data/a.txt", b"base-a");
    write(&src, "data/b.txt", b"base-b");
    write(&src, "data/c.txt", b"base-c");
    write(&src, "lib/arm64-v8a/libgame.so", ELF_SO);
    pack(&src, &work.join("base.paradox"), &PackOptions::default())
}

#[test]
fn writes_paradox_magic_reads_both_and_legacy_sample() {
    let work = tempdir().unwrap();
    let src = work.path().join("src");
    write(&src, "data/x.bin", b"payload");

    let new = pack(&src, &work.path().join("new.paradox"), &PackOptions::default());
    let legacy = pack(
        &src,
        &work.path().join("old.gpack"),
        &PackOptions { magic: PackMagic::Gpack, ..PackOptions::default() },
    );
    assert_eq!(&fs::read(&new).unwrap()[..8], b"PARADOX\0");
    assert_eq!(&fs::read(&legacy).unwrap()[..8], b"GPACK01\0");
    for archive in [&new, &legacy] {
        let vfs = ParadoxVfs::mount(archive, None, 1 << 20).unwrap();
        assert_eq!(vfs.read_all("data/x.bin").unwrap(), b"payload");
    }
    assert_eq!(ParadoxVfs::read_quick_meta(&legacy).unwrap().0.magic, PackMagic::Gpack);

    let mut garbage = fs::read(&new).unwrap();
    garbage[..8].copy_from_slice(b"NOTAPACK");
    fs::write(work.path().join("bad.paradox"), garbage).unwrap();
    assert!(matches!(
        ParadoxVfs::read_quick_meta(&work.path().join("bad.paradox")),
        Err(ParadoxError::InvalidMagic)
    ));

    // The sample shipped before the rename still mounts.
    let sample = Path::new(env!("CARGO_MANIFEST_DIR")).join("fixtures/first_format.gpack");
    if sample.is_file() {
        let vfs = ParadoxVfs::mount(&sample, None, 1 << 20).unwrap();
        assert_eq!(vfs.header().magic, PackMagic::Gpack);
        assert!(vfs.verify_integrity().unwrap() > 0);
    }
}

#[test]
fn old_and_sparse_quick_meta_still_parse() {
    // QuickMeta exactly as the pre-rename writer produced it: none of the new fields.
    let old = r#"{"id":"g","title":"G","engine":"E","graphics_api":"Vulkan","entry_lib":"lib/x.so",
        "entry_symbol":"SDL_main","recommended_driver":"turnip","profile":"handheld","file_count":3,
        "unique_chunks":3,"dedup_saved_bytes":0,"transcode_saved_bytes":0,"original_raw_bytes":10,
        "stored_raw_bytes":10,"archive_file_bytes":99}"#;
    let meta: QuickMeta = serde_json::from_str(old).unwrap();
    assert_eq!(meta.kind, PackKind::Game);
    assert!(meta.art.is_empty() && meta.remove.is_empty() && meta.decomp.is_none());
    let sparse: QuickMeta = serde_json::from_str(r#"{"id":"m","kind":"mod","unknown_future_field":1}"#).unwrap();
    assert_eq!(sparse.kind, PackKind::Mod);
    // A game's QuickMeta does not spell out defaults.
    let json = serde_json::to_string(&meta).unwrap();
    assert!(!json.contains("\"kind\"") && !json.contains("\"remove\""));
}

#[test]
fn new_metadata_reaches_quick_meta() {
    let work = tempdir().unwrap();
    let base = base_game(work.path());
    let (_, meta) = ParadoxVfs::read_quick_meta(&base).unwrap();
    assert_eq!(meta.controls, ["xbox"]);
    assert_eq!((meta.native_width, meta.native_height), (640, 480));
    let vfs = ParadoxVfs::mount(&base, None, 1 << 20).unwrap();
    assert_eq!(meta.content_hash, content_hash(&vfs.manifest().files, vfs.chunk_entries()));
    assert_eq!(vfs.base_content_hash(), meta.content_hash);
}

#[test]
fn mod_layers_stack_in_priority_order() {
    let work = tempdir().unwrap();
    let base = base_game(work.path());
    let base_hash = ParadoxVfs::read_quick_meta(&base).unwrap().1.content_hash;

    // mod1: a pack that replaces a.txt, adds new.txt and deletes c.txt.
    let m1 = work.path().join("m1");
    write(&m1, "mod.json", format!(r#"{{"id": "hd_text", "name": "HD Text", "version": "1.2", "author": "me",
        "game": "base_game", "base_hash": "{base_hash}", "remove": ["data/c.txt", "lib/"], "preview": "shot.png"}}"#).as_bytes());
    write(&m1, "shot.png", &[0x89, b'P', b'N', b'G', b'!']);
    write(&m1, "data/a.txt", b"mod1-a");
    write(&m1, "data/new.txt", b"mod1-new");
    let m1_pack = pack(&m1, &work.path().join("m1.paradox"), &PackOptions::default());
    let (_, m1_meta) = ParadoxVfs::read_quick_meta(&m1_pack).unwrap();
    assert_eq!(m1_meta.kind, PackKind::Mod);
    assert_eq!(m1_meta.name, "HD Text");
    assert_eq!(m1_meta.files, ["data/a.txt", "data/new.txt"]);
    assert_eq!(m1_meta.target_game, "base_game");
    assert!(m1_meta.art.cover.is_some(), "mod.json's top-level preview is embedded as the cover");

    // mod2: a loose folder that also replaces a.txt and b.txt, and tries to replace the code.
    let m2 = work.path().join("m2");
    write(&m2, "data/a.txt", b"mod2-a");
    write(&m2, "data/b.txt", b"mod2-b");
    write(&m2, "lib/arm64-v8a/libgame.so", b"\x7fELF evil");

    let saves = work.path().join("saves");
    let vfs = ParadoxVfs::mount(&base, Some(&saves), 1 << 20).unwrap();
    let l2 = vfs.add_layer(&m2).unwrap(); // highest priority first
    let l1 = vfs.add_layer(&m1_pack).unwrap();
    assert_eq!(l2.skipped_native, ["lib/arm64-v8a/libgame.so"]);
    assert_eq!(l1.base_matches, Some(true));
    assert_eq!(l1.removes, 1, "the remove entry covering the code is dropped");
    assert_eq!(vfs.layers().iter().map(|l| l.id.as_str()).collect::<Vec<_>>(), ["m2", "hd_text"]);

    assert_eq!(vfs.read_all("data/a.txt").unwrap(), b"mod2-a");
    assert_eq!(vfs.read_all("data/b.txt").unwrap(), b"mod2-b");
    assert_eq!(vfs.read_all("data/new.txt").unwrap(), b"mod1-new");
    assert!(!vfs.exists("data/c.txt"));
    assert!(vfs.stat("data/a.txt").unwrap().from_mod);
    assert_eq!(vfs.list_dir("data").unwrap(), ["a.txt", "b.txt", "new.txt"]);
    let code = vfs.stat("lib/arm64-v8a/libgame.so").unwrap();
    assert!(code.executable && !code.from_mod);
    assert_eq!(vfs.read_all("lib/arm64-v8a/libgame.so").unwrap(), ELF_SO);
    assert!(vfs.stat("lib").unwrap().is_dir);

    // Editing a modded file copies the mod's version up, not the base one.
    let h = vfs.open_write("data/new.txt", false).unwrap();
    vfs.write(h, b"X").unwrap();
    vfs.close(h).unwrap();
    assert_eq!(vfs.read_all("data/new.txt").unwrap(), b"Xod1-new");
    assert_eq!(fs::read(saves.join("data/new.txt")).unwrap(), b"Xod1-new");

    // The executable cache only ever holds base code.
    let execs = vfs.extract_executables(&work.path().join("bins")).unwrap();
    assert_eq!(fs::read(&execs[0]).unwrap(), ELF_SO);
}

#[test]
fn refuses_wrong_layers() {
    let work = tempdir().unwrap();
    let base = base_game(work.path());
    let vfs = ParadoxVfs::mount(&base, None, 1 << 20).unwrap();

    // A game pack is not a mod.
    assert!(matches!(vfs.add_layer(&base), Err(ParadoxError::LayerRefused(_))));

    // A mod for another game.
    let other = work.path().join("other");
    write(&other, "mod.json", br#"{"id": "x", "name": "X", "game": "another_game"}"#);
    write(&other, "data/a.txt", b"x");
    let other_pack = pack(&other, &work.path().join("other.paradox"), &PackOptions::default());
    assert!(matches!(vfs.add_layer(&other_pack), Err(ParadoxError::LayerRefused(_))));

    // A mod made for another build still mounts, flagged.
    let old_build = work.path().join("old_build");
    write(&old_build, "mod.json", br#"{"id": "y", "name": "Y", "base_hash": "0123"}"#);
    write(&old_build, "data/a.txt", b"y");
    assert_eq!(vfs.add_layer(&old_build).unwrap().base_matches, Some(false));

    // The packer refuses native code in a mod.
    let with_code = work.path().join("with_code");
    write(&with_code, "mod.json", br#"{"id": "z", "name": "Z"}"#);
    write(&with_code, "lib/libhack.so", b"\x7fELF hack");
    assert!(pack_directory(&with_code, &work.path().join("z.paradox"), &PackOptions::default()).is_err());
    assert!(vfs.layers().len() == 1);
}

#[test]
fn chunk_cache_keeps_layers_apart() {
    // Both packs hold exactly one compressible chunk, so both use chunk id 0.
    let work = tempdir().unwrap();
    let base_src = work.path().join("base");
    write(&base_src, "data/x.txt", &b"A".repeat(200_000));
    let base = pack(&base_src, &work.path().join("base.paradox"), &PackOptions::default());
    let mod_src = work.path().join("mod");
    write(&mod_src, "mod.json", br#"{"id": "m", "name": "M"}"#);
    write(&mod_src, "data/y.txt", &b"B".repeat(200_000));
    let m = pack(&mod_src, &work.path().join("m.paradox"), &PackOptions::default());

    let vfs = ParadoxVfs::mount(&base, None, 8 << 20).unwrap();
    vfs.add_layer(&m).unwrap();
    for (path, byte) in [("data/x.txt", b'A'), ("data/y.txt", b'B'), ("data/x.txt", b'A')] {
        let h = vfs.open_read(path).unwrap();
        let mut out = [0u8; 10];
        assert_eq!(vfs.pread(h, 5, &mut out).unwrap(), 10);
        assert_eq!(out, [byte; 10], "{path}");
        vfs.close(h).unwrap();
    }
    assert!(vfs.stats().cache_hits > 0);
}

#[test]
fn deletions_persist_across_launches() {
    let work = tempdir().unwrap();
    let base = base_game(work.path());
    let saves = work.path().join("saves");
    let whiteouts = work.path().join("saves.whiteouts");
    {
        let vfs = ParadoxVfs::mount(&base, Some(&saves), 1 << 20).unwrap();
        // A file only in the saves needs no record.
        let h = vfs.open_write("slot0.sav", true).unwrap();
        vfs.write(h, b"save").unwrap();
        vfs.close(h).unwrap();
        vfs.delete_file("slot0.sav").unwrap();
        assert!(!whiteouts.exists());
        // An archive file is hidden and remembered.
        vfs.delete_file("data/a.txt").unwrap();
        assert!(!vfs.exists("data/a.txt"));
        // A deleted file is not copied up again.
        let h = vfs.open_write("data/b.txt", false).unwrap();
        vfs.close(h).unwrap();
        vfs.delete_file("data/b.txt").unwrap();
        let h = vfs.open_write("data/b.txt", false).unwrap();
        vfs.close(h).unwrap();
        assert_eq!(vfs.read_all("data/b.txt").unwrap(), b"");
    }
    assert!(whiteouts.is_file());
    let vfs = ParadoxVfs::mount(&base, Some(&saves), 1 << 20).unwrap();
    assert!(!vfs.exists("data/a.txt"));
    assert_eq!(vfs.read_all("data/c.txt").unwrap(), b"base-c");
    // Writing the file again brings it back, and that is remembered too.
    let h = vfs.open_write("data/a.txt", true).unwrap();
    vfs.write(h, b"new").unwrap();
    vfs.close(h).unwrap();
    drop(vfs);
    let vfs = ParadoxVfs::mount(&base, Some(&saves), 1 << 20).unwrap();
    assert_eq!(vfs.read_all("data/a.txt").unwrap(), b"new");
}

#[test]
fn art_and_progress_are_edited_in_place() {
    let work = tempdir().unwrap();
    let src = work.path().join("src");
    write(&src, "port.json", br#"{"id": "arty", "title": "Arty", "art": {"cover": "art/cover.png"}}"#);
    write(&src, "art/cover.png", b"\x89PNG fake cover");
    write(&src, "data/x.txt", b"x");
    let archive = pack(&src, &work.path().join("arty.paradox"), &PackOptions::default());

    let (_, meta) = ParadoxVfs::read_quick_meta(&archive).unwrap();
    let cover = meta.art.cover.clone().unwrap();
    assert_eq!(cover.mime, "image/png");
    let bytes = fs::read(&archive).unwrap();
    assert_eq!(&bytes[cover.offset as usize..(cover.offset + cover.len) as usize], b"\x89PNG fake cover");
    let vfs = ParadoxVfs::mount(&archive, None, 1 << 20).unwrap();
    assert!(!vfs.exists("art/cover.png"), "art is not a game file");
    drop(vfs);

    let meta = update_quick_meta(
        &archive,
        &[(ArtSlot::Fanart, b"\xFF\xD8 fanart".to_vec(), "image/jpeg".into())],
        |m| {
            m.decomp = Some(DecompProgress { percent: 62.5, matched: 10, total: 16, updated: String::new() })
        },
    )
    .unwrap();
    let bytes = fs::read(&archive).unwrap();
    assert_eq!(meta.archive_file_bytes, bytes.len() as u64);
    let fan = meta.art.fanart.unwrap();
    assert_eq!(&bytes[fan.offset as usize..(fan.offset + fan.len) as usize], b"\xFF\xD8 fanart");
    let (_, reread) = ParadoxVfs::read_quick_meta(&archive).unwrap();
    assert_eq!(reread.decomp.unwrap().percent, 62.5);
    assert_eq!(reread.art.cover.unwrap(), cover, "the cover is kept");
    let vfs = ParadoxVfs::mount(&archive, None, 1 << 20).unwrap();
    assert_eq!(vfs.read_all("data/x.txt").unwrap(), b"x");
    assert!(vfs.verify_integrity().is_ok());
}

/// A word that gets lost on its way into the pack is looked for on a phone, hours later.
#[test]
fn what_port_json_says_arrives_or_is_reported() {
    let dir = tempdir().unwrap();
    let src = dir.path().join("src");
    write(&src, "port.json", br##"{"id": "g", "title": "G", "skin": "look", "makes_skin": true, "start_seconds": 90, "make_skin": true, "$note": "for us"}"##);
    write(&src, "look/skin.json", br##"{"format": 1, "partial": true}"##);
    let out = dir.path().join("g.paradox");
    let report = pack_directory(&src, &out, &PackOptions::default()).unwrap();
    assert_eq!(report.unknown, ["make_skin"]);
    let (_, meta) = ParadoxVfs::read_quick_meta(&out).unwrap();
    assert!(meta.makes_skin);
    assert_eq!((meta.skin.as_str(), meta.start_seconds), ("look", 90));
}

#[test]
fn launch_config_lookup() {
    let json = r#"{"button_layout":"nintendo","button_layout_id":2,"confirm_swapped":false,
        "tweaks":{"r_fov":"88"},"mods":["/a.paradox","/b"],"env":{}}"#;
    assert_eq!(config_lookup(json, "button_layout").as_deref(), Some("nintendo"));
    assert_eq!(config_lookup(json, "button_layout_id").as_deref(), Some("2"));
    assert_eq!(config_lookup(json, "confirm_swapped").as_deref(), Some("false"));
    assert_eq!(config_lookup(json, "tweaks.r_fov").as_deref(), Some("88"));
    assert_eq!(config_lookup(json, "mods.#").as_deref(), Some("2"));
    assert_eq!(config_lookup(json, "mods.1").as_deref(), Some("/b"));
    assert_eq!(config_lookup(json, "tweaks.missing"), None);
    assert_eq!(config_lookup("not json", "x"), None);
}

#[test]
fn game_update_retires_unchanged_copies_and_keeps_edited_ones() {
    let work = tempdir().unwrap();
    let saves = work.path().join("saves/g");
    let src = work.path().join("src");
    write(&src, "port.json", br#"{"id": "g", "title": "G"}"#);
    write(&src, "data/config.ini", b"build-1 config");
    write(&src, "data/slot.sav", b"empty slot from build 1");
    write(&src, "data/same.bin", b"never changes");
    let v1 = pack(&src, &work.path().join("v1.paradox"), &PackOptions::default());

    {
        let vfs = ParadoxVfs::mount(&v1, Some(&saves), 1 << 20).unwrap();
        // Opened read-write but never written: a copy identical to build 1.
        let h = vfs.open_write("data/config.ini", false).unwrap();
        vfs.close(h).unwrap();
        // Really edited by the game.
        let h = vfs.open_write("data/slot.sav", false).unwrap();
        vfs.write(h, b"PLAYER").unwrap();
        vfs.close(h).unwrap();
        let h = vfs.open_write("data/same.bin", false).unwrap();
        vfs.close(h).unwrap();
    }
    assert!(work.path().join("saves/g.origins").is_file());

    // Same build again: nothing changes.
    {
        let vfs = ParadoxVfs::mount(&v1, Some(&saves), 1 << 20).unwrap();
        assert!(vfs.retire_stale_copies().is_empty());
        assert!(saves.join("data/config.ini").is_file());
    }

    // The update changes both files.
    write(&src, "data/config.ini", b"build-2 config");
    write(&src, "data/slot.sav", b"empty slot from build 2");
    let v2 = pack(&src, &work.path().join("v2.paradox"), &PackOptions::default());
    let vfs = ParadoxVfs::mount(&v2, Some(&saves), 1 << 20).unwrap();
    assert_eq!(vfs.read_all("data/config.ini").unwrap(), b"build-2 config");
    assert!(!saves.join("data/config.ini").exists());
    assert_eq!(vfs.read_all("data/slot.sav").unwrap(), b"PLAYERslot from build 1");
    // An unchanged base file keeps its (identical) copy and its record.
    assert!(saves.join("data/same.bin").is_file());
    let origins = fs::read_to_string(work.path().join("saves/g.origins")).unwrap();
    assert!(origins.starts_with("data/same.bin\t"));
    assert_eq!(origins.lines().count(), 1);
}

/// Content that repeats at 2 KB steps, never at chunk borders: stored once, read back exactly at
/// any offset, by itself and as a game's layer.
#[test]
fn block_store_reads_back_and_is_smaller() {
    let work = tempdir().unwrap();
    let mut seed = 7u32;
    let mut noise = |n: usize| -> Vec<u8> {
        (0..n)
            .map(|_| {
                seed ^= seed << 13;
                seed ^= seed >> 17;
                seed ^= seed << 5;
                (seed >> 11) as u8
            })
            .collect()
    };
    let shared = noise(300 * 1024);
    let one = [noise(6 * 1024), shared.clone(), noise(5000)].concat();
    let two = [noise(34 * 1024), shared.clone(), vec![0u8; 200 * 1024], noise(1)].concat();
    let src = work.path().join("data_src");
    write(&src, "port.json", br#"{"id": "base_game.data", "title": "Data", "kind": "data", "target_game": "base_game"}"#);
    write(&src, "data/one.bin", &one);
    write(&src, "data/two.bin", &two);
    write(&src, "data/empty.bin", b"");
    let plain = pack(&src, &work.path().join("plain.paradox"), &PackOptions { kind_override: Some(PackKind::Data), ..PackOptions::default() });
    let options = PackOptions { kind_override: Some(PackKind::Data), block_dedup: true, ..PackOptions::default() };
    let small = pack(&src, &work.path().join("small.paradox"), &options);
    let len = |p: &Path| fs::metadata(p).unwrap().len();
    assert!(len(&small) + 250 * 1024 < len(&plain), "{} against {}", len(&small), len(&plain));

    let vfs = ParadoxVfs::mount(&base_game(work.path()), None, 256 * 1024).unwrap();
    vfs.add_pinned_data(&small, pack_root(&small).unwrap()).unwrap();
    for (path, want) in [("data/one.bin", &one), ("data/two.bin", &two), ("data/empty.bin", &Vec::new())] {
        assert!(vfs.read_all(path).unwrap() == *want, "{path}");
        let handle = vfs.open_read(path).unwrap();
        let mut at = 0usize;
        for step in [1usize, 2047, 2048, 100_000, 131_072, 262_144, 77].iter().cycle() {
            let mut out = vec![0u8; *step];
            let n = vfs.pread(handle, at as u64, &mut out).unwrap();
            assert_eq!(n, (*step).min(want.len() - at));
            assert!(out[..n] == want[at..at + n], "{path} at {at}");
            at += n * 2 / 3 + usize::from(n > 0);
            if at >= want.len() || n == 0 {
                break;
            }
        }
    }

    // Packed again from the old pack: the same bytes as from the source, and only with its root.
    let spec = crate::disc::DataPackSpec { game: "base_game".into(), title: "Data".into(), disc_id: String::new(), dol_sha256: String::new(), prefix: String::new() };
    let again = work.path().join("again.paradox");
    let go = std::sync::atomic::AtomicBool::new(false);
    let root = pack_root(&plain).unwrap();
    crate::disc::repack_data_pack(&plain, Some(root), &again, &spec, &|_, _| {}, &go).unwrap();
    let old = ParadoxVfs::open_data(&again, None).unwrap();
    assert!(old.read_all("data/two.bin").unwrap() == two && old.read_all("data/one.bin").unwrap() == one);
    assert!(crate::disc::repack_data_pack(&plain, Some([1; 32]), &again, &spec, &|_, _| {}, &go).is_err());

    // A game or a mod may not be a block store.
    let bad = PackOptions { kind_override: Some(PackKind::Mod), block_dedup: true, ..PackOptions::default() };
    assert!(pack_directory(&src, &work.path().join("bad.paradox"), &bad).is_err());
}
