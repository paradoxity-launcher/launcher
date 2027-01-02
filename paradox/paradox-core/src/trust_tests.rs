// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! Ways someone might try to get a changed pack past the launcher. Every one must be refused.

use std::fs;
use std::io::SeekFrom;
use std::path::{Path, PathBuf};

use p256::ecdsa::SigningKey;
use tempfile::TempDir;

use crate::format::{ChunkCodec, ChunkEntry, PackHeader, PackKind, CHUNK_ENTRY_SIZE, HEADER_SIZE};
use crate::trust::{check_pack, pack_root, sign_pack};
use crate::{pack_directory, update_quick_meta, ArtSlot, PackOptions, ParadoxError, ParadoxVfs, Result};

const CHUNK: usize = 64 * 1024;
const LIB: &str = "lib/arm64-v8a/libgame.so";
const TRAILER: usize = 104;

fn key(n: u8) -> SigningKey {
    SigningKey::from_slice(&[n; 32]).unwrap()
}

fn noise(seed: &[u8], len: usize) -> Vec<u8> {
    let mut out = vec![0u8; len];
    blake3::Hasher::new().update(seed).finalize_xof().fill(&mut out);
    out
}

/// A small pack with a library, a stored (incompressible) file, a compressed file and a cover.
fn build(dir: &TempDir, name: &str, port: &str, code: &[u8]) -> PathBuf {
    let src = dir.path().join(format!("{name}-src"));
    fs::create_dir_all(src.join("data")).unwrap();
    fs::write(src.join("port.json"), port).unwrap();
    // The packer itself refuses mods and disc data that bring native code.
    if !port.contains("kind") {
        fs::create_dir_all(src.join("lib/arm64-v8a")).unwrap();
        fs::write(src.join(LIB), code).unwrap();
    }
    fs::write(src.join("data/movie.usm"), noise(b"movie", CHUNK * 3 + 77)).unwrap();
    let text: Vec<u8> = b"spawn(\"drone\", 1.0);\n".iter().copied().cycle().take(CHUNK * 3 + 5).collect();
    fs::write(src.join("data/level.lua"), text).unwrap();
    let pack = dir.path().join(format!("{name}.paradox"));
    pack_directory(&src, &pack, &PackOptions { chunk_size: CHUNK, ..PackOptions::default() }).unwrap();
    pack
}

fn game(dir: &TempDir) -> PathBuf {
    let code = [b"\x7fELF".as_slice(), &noise(b"code", 9000)].concat();
    let pack = build(dir, "game", r#"{"id":"demo","title":"Demo"}"#, &code);
    update_quick_meta(&pack, &[(ArtSlot::Cover, noise(b"cover", 5000), "image/jpeg".into())], |_| {}).unwrap();
    pack
}

fn mount(pack: &Path) -> Result<ParadoxVfs> {
    ParadoxVfs::mount_trusted(pack, None, 1 << 20, *key(1).verifying_key())
}

#[track_caller]
fn refused<T>(result: Result<T>) {
    match result {
        Err(ParadoxError::Untrusted(_)) => {}
        Err(e) => panic!("refused for another reason: {e}"),
        Ok(_) => panic!("accepted"),
    }
}

fn header(bytes: &[u8]) -> PackHeader {
    PackHeader::from_bytes(bytes[..HEADER_SIZE].try_into().unwrap()).unwrap()
}

fn chunks(bytes: &[u8]) -> Vec<ChunkEntry> {
    let h = header(bytes);
    let at = h.chunk_table_offset as usize;
    bytes[at..at + h.chunk_count as usize * CHUNK_ENTRY_SIZE]
        .chunks_exact(CHUNK_ENTRY_SIZE)
        .map(|e| ChunkEntry::from_bytes(e.try_into().unwrap()).unwrap())
        .collect()
}

/// Who made what a game is made of: in the game's signed pack, or in a data pack that is on record.
#[test]
fn credits_come_from_a_signed_or_a_known_pack() {
    let dir = TempDir::new().unwrap();
    let ours = key(1);
    let make = |name: &str, port: &str| {
        let src = dir.path().join(format!("{name}-src"));
        fs::create_dir_all(src.join("credits")).unwrap();
        fs::write(src.join("port.json"), port).unwrap();
        fs::write(src.join("game.dat"), noise(b"game", 5000)).unwrap();
        fs::write(src.join("credits/list.json"), "{}").unwrap();
        fs::write(src.join("credits/create.webp"), noise(b"wheel", 900)).unwrap();
        let pack = dir.path().join(format!("{name}.paradox"));
        pack_directory(&src, &pack, &PackOptions { chunk_size: CHUNK, ..PackOptions::default() }).unwrap();
        pack
    };
    let take = |pack: &Path, by: Option<&SigningKey>, root: Option<[u8; 32]>, out: &str| {
        let out = dir.path().join(out);
        ParadoxVfs::take_credits(pack, by.map(|k| *k.verifying_key()).as_ref(), root, &out).map(|n| (n, out))
    };
    let game = make("game", r#"{"id":"craft","title":"Craft","credits":{"folder":"credits","one":"mod","many":"mods"}}"#);
    refused(take(&game, Some(&ours), None, "no"));
    sign_pack(&game, &ours).unwrap();
    let (files, out) = take(&game, Some(&ours), None, "game").unwrap();
    assert_eq!((files, fs::read(out.join("create.webp")).unwrap()), (2, noise(b"wheel", 900)));
    assert!(!out.join("game.dat").exists());
    assert_eq!(ParadoxVfs::read_quick_meta(&game).unwrap().1.credits.unwrap().many, "mods");

    // The player's own files can't be signed. The pack made from them counts as long as it is the one on record.
    let data = make("data", r#"{"id":"craft.data","title":"Data","kind":"data","target_game":"craft","credits":{"folder":"credits"}}"#);
    let root = pack_root(&data).unwrap();
    refused(take(&data, Some(&ours), None, "no"));
    refused(take(&data, Some(&ours), Some([7; 32]), "no"));
    assert_eq!(take(&data, Some(&ours), Some(root), "data").unwrap().0, 2);

    let none = make("none", r#"{"id":"plain","title":"Plain"}"#);
    assert!(take(&none, None, None, "none").is_err());
    assert!(!dir.path().join("no").exists() && !dir.path().join("none").exists());
}

/// The look of a game: a pack of its own, or a folder in the game's pack.
#[test]
fn a_look_comes_out_whole_or_not_at_all() {
    let dir = TempDir::new().unwrap();
    let ours = key(1);
    let theirs = key(2);
    let make = |name: &str, folder: &str, port: Option<&str>, extra: Option<(&str, Vec<u8>)>, kind| {
        let src = dir.path().join(format!("{name}-src"));
        fs::create_dir_all(src.join(folder)).unwrap();
        if let Some(port) = port {
            fs::write(src.join("port.json"), port).unwrap();
            fs::write(src.join("game.dat"), noise(b"game", 5000)).unwrap();
        }
        fs::write(src.join(folder).join("skin.json"), r#"{"name":"Lighthouse"}"#).unwrap();
        fs::write(src.join(folder).join("button.png"), noise(b"button", CHUNK * 2 + 9)).unwrap();
        if let Some((file, bytes)) = extra {
            fs::create_dir_all(src.join(folder).join(file).parent().unwrap()).unwrap();
            fs::write(src.join(folder).join(file), bytes).unwrap();
        }
        let pack = dir.path().join(format!("{name}.paradox"));
        let options = PackOptions { chunk_size: CHUNK, kind_override: kind, target_game: Some("demo".into()), ..PackOptions::default() };
        pack_directory(&src, &pack, &options).map(|_| pack)
    };
    let look = Some(PackKind::Look);
    let take = |pack: &Path, by: Option<&SigningKey>, out: &str| {
        let out = dir.path().join(out);
        ParadoxVfs::take_look(pack, by.map(|k| *k.verifying_key()).as_ref(), &out).map(|n| (n, out))
    };

    // A look pack, and a folder in a game's pack.
    let own = make("own", "", None, None, look).unwrap();
    let inside = make("inside", "menu/look", Some(r#"{"id":"demo","title":"Demo","skin":"menu/look"}"#), None, None).unwrap();
    for (i, pack) in [&own, &inside].into_iter().enumerate() {
        assert!(take(pack, Some(&ours), "no").is_err(), "nobody signed it");
        sign_pack(pack, &ours).unwrap();
        assert!(take(pack, Some(&theirs), "no").is_err(), "signed by somebody else");
        let (files, out) = take(pack, Some(&ours), &format!("out{i}")).unwrap();
        assert_eq!(files, 2);
        assert_eq!(fs::read(out.join("button.png")).unwrap(), noise(b"button", CHUNK * 2 + 9));
        assert!(out.join("skin.json").is_file() && !out.join("game.dat").exists());
        assert!(!dir.path().join("no").exists(), "nothing is left of what was refused");
    }
    let meta = ParadoxVfs::read_quick_meta(&own).unwrap().1;
    assert_eq!((meta.kind, meta.target_game.as_str(), meta.content_hash.len()), (PackKind::Look, "demo", 64));

    // One changed byte in the picture.
    let mut bytes = fs::read(&own).unwrap();
    let at = chunks(&bytes).iter().max_by_key(|c| c.compressed_len).unwrap().offset as usize;
    bytes[at + 100] ^= 1;
    let changed = dir.path().join("changed.paradox");
    fs::write(&changed, bytes).unwrap();
    assert!(take(&changed, Some(&ours), "changed").is_err());

    // It is no game and no mod, and brings no code. A game without a look has none.
    assert!(ParadoxVfs::mount_trusted(&own, None, 1 << 20, *ours.verifying_key()).is_err());
    let plain = game(&dir);
    assert!(take(&plain, None, "plain").is_err());
    assert!(make("code", "", None, Some(("libgame.so", noise(b"code", 90))), look).is_err());
    assert!(make("folder", "", None, Some(("more/a.png", noise(b"a", 90))), look).is_ok_and(|p| take(&p, None, "folder").is_err()));
    assert!(make("large", "", None, Some(("a.ogg", noise(b"a", 17 << 20))), look).is_ok_and(|p| take(&p, None, "large").is_err()));
    let empty = dir.path().join("empty-src");
    fs::create_dir_all(&empty).unwrap();
    fs::write(empty.join("a.png"), b"a").unwrap();
    let options = PackOptions { kind_override: look, ..PackOptions::default() };
    assert!(pack_directory(&empty, &dir.path().join("empty.paradox"), &options).is_err(), "no skin.json");
}

#[test]
fn a_signed_pack_plays_and_old_readers_still_open_it() {
    let dir = TempDir::new().unwrap();
    let pack = game(&dir);
    let before = ParadoxVfs::mount(&pack, None, 1 << 20).unwrap().read_all("data/level.lua").unwrap();
    sign_pack(&pack, &key(1)).unwrap();
    let len = fs::metadata(&pack).unwrap().len();
    sign_pack(&pack, &key(1)).unwrap();
    assert_eq!(fs::metadata(&pack).unwrap().len(), len, "signing again must not grow the pack");

    assert_eq!(check_pack(&pack, key(1).verifying_key()).unwrap().id, "demo");
    let vfs = mount(&pack).unwrap();
    assert_eq!(vfs.read_all("data/level.lua").unwrap(), before);
    assert_eq!(vfs.read_all("data/movie.usm").unwrap(), noise(b"movie", CHUNK * 3 + 77));
    // Small reads all over a stored file, twice: first and later touches take different paths.
    let h = vfs.open_read("data/movie.usm").unwrap();
    let want = noise(b"movie", CHUNK * 3 + 77);
    for _ in 0..2 {
        for off in (0..want.len() - 100).step_by(7919) {
            let mut buf = [0u8; 100];
            vfs.pread(h, off as u64, &mut buf).unwrap();
            assert_eq!(buf, want[off..off + 100]);
        }
    }
    vfs.seek(h, SeekFrom::Start(0)).unwrap();
    assert_eq!(vfs.extract_executables(&dir.path().join("bin")).unwrap().len(), 1);
    ParadoxVfs::mount(&pack, None, 1 << 20).unwrap().verify_integrity().unwrap();
}

#[test]
fn unsigned_or_signed_by_someone_else() {
    let dir = TempDir::new().unwrap();
    let pack = game(&dir);
    refused(mount(&pack));
    sign_pack(&pack, &key(2)).unwrap();
    refused(mount(&pack));
    refused(check_pack(&pack, key(1).verifying_key()));
}

#[test]
fn own_code_with_all_hashes_redone_and_the_real_signature_glued_on() {
    let dir = TempDir::new().unwrap();
    let real = game(&dir);
    sign_pack(&real, &key(1)).unwrap();
    let real = fs::read(&real).unwrap();
    let evil = build(&dir, "evil", r#"{"id":"demo","title":"Demo"}"#, b"\x7fELF evil code");
    ParadoxVfs::mount(&evil, None, 1 << 20).unwrap().verify_integrity().unwrap();
    let mut bytes = fs::read(&evil).unwrap();
    bytes.extend_from_slice(&real[real.len() - TRAILER..]);
    fs::write(&evil, bytes).unwrap();
    refused(mount(&evil));
}

#[test]
fn every_single_changed_byte_of_the_signed_parts() {
    let dir = TempDir::new().unwrap();
    let pack = game(&dir);
    sign_pack(&pack, &key(1)).unwrap();
    let good = fs::read(&pack).unwrap();
    let h = header(&good);
    let mut spots: Vec<usize> = (0..HEADER_SIZE).collect();
    for (at, len) in [
        (h.dict_offset, h.dict_len as u64),
        (h.chunk_table_offset, h.chunk_count as u64 * CHUNK_ENTRY_SIZE as u64),
        (h.manifest_offset, h.manifest_len as u64),
        (h.meta_offset, h.meta_len as u64),
        ((good.len() - TRAILER) as u64, TRAILER as u64),
    ] {
        spots.extend((at..at + len).map(|i| i as usize).step_by((len as usize / 60).max(1)));
    }
    let probe = dir.path().join("probe.paradox");
    for at in spots {
        let mut bytes = good.clone();
        bytes[at] ^= 0x40;
        fs::write(&probe, &bytes).unwrap();
        assert!(mount(&probe).is_err(), "byte {at} was changed and nobody noticed");
        // Same change with the header checksum corrected, as an attacker would.
        if at < 76 {
            let sum = crate::format::compute_header_checksum(&bytes[..76]);
            bytes[76..80].copy_from_slice(&sum.to_le_bytes());
            fs::write(&probe, &bytes).unwrap();
            assert!(mount(&probe).is_err(), "header byte {at} with a corrected checksum");
        }
    }
    for cut in [0, 7, HEADER_SIZE - 1, HEADER_SIZE, good.len() / 2, good.len() - 1, good.len() - TRAILER] {
        fs::write(&probe, &good[..cut]).unwrap();
        assert!(mount(&probe).is_err(), "cut to {cut} bytes");
    }
}

/// Some download managers fill a file in several places at once. The end, where the signature is, may be there long before the middle.
#[test]
fn a_hole_in_the_middle_shows_before_anybody_plays() {
    let dir = TempDir::new().unwrap();
    let pack = game(&dir);
    sign_pack(&pack, &key(1)).unwrap();
    let parts = |p: &Path, n: u32| (0..n).map(|i| mount(p).unwrap().verify_part(i, n).is_ok()).collect::<Vec<_>>();
    assert_eq!(parts(&pack, 1), [true]);
    assert_eq!(parts(&pack, 4), [true; 4], "every share by itself");
    assert!(parts(&pack, 50).iter().all(|ok| *ok), "more shares than there are chunks");

    let f = fs::read(&pack).unwrap();
    let (all, mut holed) = (chunks(&f), f.clone());
    let hole = all.iter().enumerate().max_by_key(|(_, c)| c.compressed_len).unwrap();
    let at = hole.1.offset as usize;
    holed[at..at + hole.1.compressed_len as usize].fill(0);
    let bad = dir.path().join("holed.paradox");
    fs::write(&bad, &holed).unwrap();
    check_pack(&bad, key(1).verifying_key()).expect("the signature alone doesn't see it");
    let seen = parts(&bad, all.len() as u32);
    assert_eq!(seen.iter().filter(|ok| !**ok).count(), 1, "only the share with the hole");
    assert!(!seen[hole.0]);
    assert_eq!(parts(&bad, 1), [false]);
}

#[test]
fn changed_file_contents_are_never_served() {
    let dir = TempDir::new().unwrap();
    let pack = game(&dir);
    sign_pack(&pack, &key(1)).unwrap();
    let good = fs::read(&pack).unwrap();
    let table = chunks(&good);
    assert!(table.iter().any(|c| c.codec == ChunkCodec::Store) && table.iter().any(|c| c.codec != ChunkCodec::Store));
    let mut bytes = good.clone();
    for c in &table {
        bytes[c.offset as usize + c.compressed_len as usize / 2] ^= 1;
    }
    fs::write(&pack, &bytes).unwrap();
    let vfs = mount(&pack).unwrap();
    for file in [LIB, "data/movie.usm", "data/level.lua"] {
        assert!(vfs.read_all(file).is_err(), "{file}");
        let h = vfs.open_read(file).unwrap();
        let mut buf = [0u8; 64];
        assert!(vfs.pread(h, 3, &mut buf).is_err(), "small read of {file}");
        assert_eq!(buf, [0u8; 64], "changed bytes of {file} leaked to the game");
    }
    let bin = dir.path().join("bin");
    assert!(vfs.extract_executables(&bin).is_err());
    assert!(!bin.join(LIB).exists(), "changed code was written out");
}

#[test]
fn the_file_is_swapped_while_the_game_runs() {
    let dir = TempDir::new().unwrap();
    let pack = game(&dir);
    sign_pack(&pack, &key(1)).unwrap();
    let vfs = mount(&pack).unwrap();
    let good = fs::read(&pack).unwrap();
    let mut bytes = good.clone();
    for c in chunks(&good) {
        bytes[c.offset as usize] ^= 0xff;
    }
    // In place, so the mounted file handle sees it.
    use std::io::Write;
    fs::OpenOptions::new().write(true).open(&pack).unwrap().write_all(&bytes).unwrap();
    assert!(vfs.read_all("data/level.lua").is_err());
    assert!(vfs.extract_executables(&dir.path().join("bin")).is_err());
}

#[test]
fn changed_art_or_metadata() {
    let dir = TempDir::new().unwrap();
    let pack = game(&dir);
    sign_pack(&pack, &key(1)).unwrap();
    let good = fs::read(&pack).unwrap();
    let cover = check_pack(&pack, key(1).verifying_key()).unwrap().art.cover.unwrap();
    let mut bytes = good.clone();
    bytes[cover.offset as usize + 10] ^= 1;
    fs::write(&pack, &bytes).unwrap();
    refused(mount(&pack));
    // The regular editing tools drop the signature too.
    fs::write(&pack, &good).unwrap();
    update_quick_meta(&pack, &[], |m| m.entry_symbol = "evil_main".into()).unwrap();
    refused(mount(&pack));
}

/// The logo is newer than the signatures out there: packs without one must keep the hash they were signed with.
#[test]
fn logo_and_achievements() {
    let dir = TempDir::new().unwrap();
    let pack = game(&dir);
    let old = |f: &Path| {
        let (_, meta) = ParadoxVfs::read_quick_meta(f).unwrap();
        crate::trust::art_hash(&mut fs::File::open(f).unwrap(), &meta).unwrap()
    };
    let before = old(&pack);
    let mut h = blake3::Hasher::new_derive_key("paradox-pack-art-v1");
    h.update(&[1]).update(&5000u64.to_le_bytes()).update(&noise(b"cover", 5000)).update(&[0; 4]);
    assert_eq!(before, *h.finalize().as_bytes());

    let list = r#"[{"id":"first","title":"First","text":"Start","points":5,"hidden":true}]"#;
    let pack = build(&dir, "withlist", &format!(r#"{{"id":"demo","title":"Demo","group":"demos","variant":"Beta","achievements":{list}}}"#), b"\x7fELF code");
    update_quick_meta(&pack, &[(ArtSlot::Logo, noise(b"logo", 3000), "image/png".into())], |_| {}).unwrap();
    sign_pack(&pack, &key(1)).unwrap();
    let meta = check_pack(&pack, key(1).verifying_key()).unwrap();
    assert_eq!(serde_json::to_value(&meta.achievements).unwrap(), serde_json::from_str::<serde_json::Value>(list).unwrap());
    assert_eq!((meta.group.as_str(), meta.variant.as_str()), ("demos", "Beta"));
    let logo = meta.art.logo.unwrap();
    let mut bytes = fs::read(&pack).unwrap();
    bytes[logo.offset as usize + 1] ^= 1;
    fs::write(&pack, &bytes).unwrap();
    refused(mount(&pack));
}

#[test]
fn mods_and_disc_data() {
    let dir = TempDir::new().unwrap();
    let pack = game(&dir);
    sign_pack(&pack, &key(1)).unwrap();
    let vfs = mount(&pack).unwrap();

    let a_mod = build(&dir, "mod", r#"{"kind":"mod","id":"m","title":"M","target_game":"demo"}"#, b"x");
    refused(vfs.add_layer(&a_mod));
    let loose = dir.path().join("loose");
    fs::create_dir_all(loose.join("data")).unwrap();
    fs::write(loose.join("data/level.lua"), b"evil").unwrap();
    refused(vfs.add_layer(&loose));
    // A mod cannot pass itself off as the game, even a signed one.
    sign_pack(&a_mod, &key(1)).unwrap();
    refused(mount(&a_mod));
    vfs.add_layer(&a_mod).unwrap();

    let data = build(&dir, "data", r#"{"kind":"data","id":"d","title":"D","target_game":"demo"}"#, b"x");
    let root = pack_root(&data).unwrap();
    refused(vfs.add_layer(&data));
    refused(vfs.add_pinned_data(&data, [0; 32]));
    refused(vfs.add_pinned_data(&a_mod, pack_root(&a_mod).unwrap()));
    vfs.add_pinned_data(&data, root).unwrap();
    let other = build(&dir, "data2", r#"{"kind":"data","id":"d","title":"D2","target_game":"demo"}"#, b"y");
    refused(vfs.add_pinned_data(&other, root));
}
