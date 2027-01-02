// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! A complete game in one file holds our part and the player's. Our part can't be renewed in there without the other one.
//!
//! [`keep_data`] leaves only the player's part in that file: the same data pack their disc image or their copy from a PC gives.
//! From then on our part is a file of its own, and every update is small.
//!
//! Nothing is copied, so it takes seconds and no room: the content stays where it is, and a new list of files is written behind it.
//! Until the last 80 bytes, the header, the file is the complete game it was. Our old part stays in it as dead bytes.
//!
//! The same step renews the player's part: what an older file lacks, or has in another version, is brought from whoever made it
//! ([`crate::needs::gap`]) and added behind it. So nobody is asked for the whole game again.

use std::collections::{HashMap, HashSet};
use std::fs::{File, OpenOptions};
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};

use crate::disc::DataPackSpec;
use crate::error::{ParadoxError, Result};
use crate::format::{ArchiveManifest, AssetClass, ChunkCodec, ChunkEntry, PackHeader, PackKind, PortDescriptor, QuickMeta, VfsFileEntry, FLAG_MANIFEST_ZSTD};
use crate::needs::Needs;
use crate::vfs::ParadoxVfs;

/// Bytes looked at so far, and all of them.
pub type Progress<'a> = &'a (dyn Fn(u64, u64) + Sync);

/// Whose files are kept.
pub enum Wants<'a> {
    Disc(&'a DataPackSpec),
    /// The list of the game, and the files our own new part has: what it brings itself isn't the player's.
    /// The last one is a folder with what the file lacks, named by its hash.
    Copy(&'a Needs, &'a HashSet<String>, Option<&'a Path>),
}

impl Wants<'_> {
    /// What the small `game` asks for. Who made that one is a question of the launcher, which checks the result against it again.
    pub fn of_copy(game: &Path) -> Result<(Needs, HashSet<String>)> {
        let ours = ParadoxVfs::mount(game, None, 8 << 20)?.manifest().files.iter().map(|f| f.path.clone()).collect();
        Ok((Needs::of(game, None)?, ours))
    }

    fn game(&self) -> &str {
        match self { Wants::Disc(d) => &d.game, Wants::Copy(n, ..) => &n.game }
    }
}

/// Makes the complete game `whole` its own data pack. When something in it is missing, changed or damaged it stays as it was.
/// A file that is one already is left alone, unless something was brought for it. So an interrupted step can just be made again.
pub fn keep_data(whole: &Path, wants: &Wants, progress: Progress, cancel: &AtomicBool) -> Result<()> {
    let vfs = ParadoxVfs::mount(whole, None, 8 << 20)?;
    let meta = vfs.quick_meta();
    let part = meta.kind == PackKind::Data && meta.target_game == wants.game();
    if part && !matches!(wants, Wants::Copy(_, _, Some(_))) {
        return Ok(());
    }
    if !part && (meta.kind != PackKind::Game || meta.id != wants.game()) {
        return Err(ParadoxError::InvalidPath(format!("this file is {}, not {}", meta.id, wants.game())));
    }
    let (files, extra, title) = match wants {
        Wants::Disc(spec) => (disc_files(&vfs, spec, progress, cancel)?, Vec::new(), format!("{} (disc data)", spec.title)),
        Wants::Copy(needs, ours, brought) => {
            let p = needs.part_of(&vfs, ours, *brought, progress, cancel)?;
            if part && p.new.is_empty() && p.files.len() + p.list.iter().len() == vfs.manifest().files.len() {
                return Ok(());
            }
            let extra = p.list.into_iter().map(|(path, b)| (path, Extra::Bytes(b))).chain(p.new.into_iter().map(|(path, file, hash)| (path, Extra::File(file, hash))));
            (p.files, extra.collect(), format!("{} (your own copy)", needs.title))
        }
    };
    let (header, chunks, game) = (vfs.header().clone(), vfs.chunk_entries().to_vec(), wants.game().to_string());
    drop(vfs);
    let before = std::fs::metadata(whole)?.len();
    write_list(whole, header, chunks, files, extra, &game, &title).inspect_err(|_| {
        // Nothing points at what was added: away with it.
        let _ = OpenOptions::new().write(true).open(whole).and_then(|f| f.set_len(before));
    })
}

/// Everything the disc's own file table names, as it is on the disc.
fn disc_files(vfs: &ParadoxVfs, spec: &DataPackSpec, progress: Progress, cancel: &AtomicBool) -> Result<Vec<VfsFileEntry>> {
    use sha2::{Digest, Sha256};
    let prefix = spec.prefix.trim_matches('/');
    let join = |rel: &str| if prefix.is_empty() { rel.to_string() } else { format!("{prefix}/{rel}") };
    let (program, table) = (join("sys/main.dol"), join("sys/fst.bin"));
    let got: String = Sha256::digest(vfs.read_all(&program)?).iter().map(|b| format!("{b:02x}")).collect();
    if !spec.dol_sha256.is_empty() && !got.eq_ignore_ascii_case(&spec.dol_sha256) {
        return Err(ParadoxError::InvalidPath(format!("the game in this file is a different revision (main.dol {})", &got[..12])));
    }
    let raw = vfs.read_all(&table)?;
    let fst = nod::disc::fst::Fst::new(&raw).map_err(|e| ParadoxError::InvalidPath(format!("disc file table: {e}")))?;
    let has: HashMap<&str, &VfsFileEntry> = vfs.manifest().files.iter().map(|f| (f.path.as_str(), f)).collect();
    let mut files = vec![has[program.as_str()].clone(), has[table.as_str()].clone()];
    let mut missing = Vec::new();
    for (_, node, path) in fst.iter().filter(|(_, n, _)| n.is_file()) {
        let path = join(&format!("files/{path}"));
        match has.get(path.as_str()).filter(|f| f.size == u64::from(node.length())) {
            Some(f) => files.push((*f).clone()),
            None => missing.push(path),
        }
    }
    if let Some(first) = missing.first() {
        return Err(ParadoxError::NotFound(format!("{} files of the disc are missing, such as {first}", missing.len())));
    }
    for part in 0..100 {
        if cancel.load(Ordering::Relaxed) {
            return Err(ParadoxError::InvalidPath("cancelled".into()));
        }
        vfs.verify_part(part, 100)?;
        progress(u64::from(part) + 1, 100);
    }
    Ok(files)
}

/// What is added to the file.
enum Extra {
    Bytes(Vec<u8>),
    /// On this device, and the hash it has to have.
    File(std::path::PathBuf, String),
}

fn write_list(pack: &Path, mut header: PackHeader, mut chunks: Vec<ChunkEntry>, mut files: Vec<VfsFileEntry>, extra: Vec<(String, Extra)>, game: &str, title: &str) -> Result<()> {
    // In a block store every chunk but the last is full, so nothing can follow the last one. Those are the packs of discs, which need nothing more.
    if !extra.is_empty() && files.iter().any(|f| !f.runs.is_empty()) {
        return Err(ParadoxError::InvalidPath("nothing can be added to this file".into()));
    }
    let mut f = OpenOptions::new().read(true).write(true).open(pack)?;
    let mut at = f.seek(SeekFrom::End(0))?;
    let put = |f: &mut File, bytes: &[u8], at: &mut u64| -> Result<u64> { f.write_all(bytes)?; *at += bytes.len() as u64; Ok(*at - bytes.len() as u64) };
    for (path, what) in extra {
        let (mut from, hash): (Box<dyn Read>, _) = match what {
            Extra::Bytes(b) => (Box::new(std::io::Cursor::new(b)), None),
            Extra::File(file, hash) => (Box::new(File::open(file)?), Some(hash)),
        };
        let (mut ids, mut size, mut all) = (Vec::new(), 0, blake3::Hasher::new());
        loop {
            let mut raw = Vec::with_capacity(header.chunk_size as usize);
            from.by_ref().take(u64::from(header.chunk_size)).read_to_end(&mut raw)?;
            if raw.is_empty() { break; }
            let raw = &raw[..];
            size += raw.len() as u64;
            all.update(raw);
            ids.push(chunks.len() as u32);
            chunks.push(ChunkEntry { offset: put(&mut f, raw, &mut at)?, compressed_len: raw.len() as u32, raw_len: raw.len() as u32, codec: ChunkCodec::Store, flags: 0, blake3_hash: *blake3::hash(raw).as_bytes() });
        }
        if hash.is_some_and(|h| all.finalize().to_hex().as_str() != h) {
            return Err(ParadoxError::Untrusted(format!("{path} arrived damaged")));
        }
        files.push(VfsFileEntry { size, original_size: size, asset_class: AssetClass::classify(&path), path, transcoded: false, executable: false, chunks: ids, runs: Vec::new() });
    }
    header.chunk_count = chunks.len() as u32;
    header.chunk_table_offset = put(&mut f, &chunks.iter().flat_map(|c| c.to_bytes()).collect::<Vec<u8>>(), &mut at)?;

    let port: PortDescriptor = serde_json::from_value(serde_json::json!({ "id": format!("{game}.data"), "title": title, "kind": "data", "target_game": game }))?;
    let bytes: u64 = files.iter().map(|f| f.size).sum();
    let mut meta = QuickMeta {
        kind: PackKind::Data,
        id: port.id.clone(),
        title: title.into(),
        name: title.into(),
        target_game: game.into(),
        profile: header.profile,
        file_count: files.len() as u32,
        unique_chunks: header.chunk_count,
        original_raw_bytes: files.iter().map(|f| f.original_size).sum(),
        stored_raw_bytes: bytes,
        files: files.iter().map(|f| f.path.clone()).collect(),
        ..Default::default()
    };
    let list = serde_json::to_vec(&ArchiveManifest { port, files })?;
    let packed = zstd::bulk::compress(&list, 9).map_err(|e| ParadoxError::Compression(e.to_string()))?;
    header.manifest_offset = put(&mut f, &packed, &mut at)?;
    (header.manifest_len, header.manifest_raw_len) = (packed.len() as u32, list.len() as u32);
    header.flags |= FLAG_MANIFEST_ZSTD;
    header.total_raw_bytes = meta.original_raw_bytes;

    // The size of the file stands in the file, and its digits count too.
    let mut json = Vec::new();
    for _ in 0..3 {
        meta.archive_file_bytes = at + json.len() as u64;
        json = serde_json::to_vec(&meta)?;
        if meta.archive_file_bytes == at + json.len() as u64 { break; }
    }
    header.meta_len = json.len() as u32;
    header.meta_offset = put(&mut f, &json, &mut at)?;
    f.sync_data()?;
    f.seek(SeekFrom::Start(0))?;
    f.write_all(&header.to_bytes())?;
    f.sync_data()?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::needs::{Assets, Contents, Free, Listed, Need};
    use crate::packer::{pack_directory, PackOptions};
    use crate::trust::pack_root;
    use std::path::PathBuf;

    fn pack(work: &Path, name: &str, files: &[(&str, &[u8])], options: &PackOptions) -> PathBuf {
        let dir = work.join(name);
        for (p, b) in files {
            std::fs::create_dir_all(dir.join(p).parent().unwrap()).unwrap();
            std::fs::write(dir.join(p), b).unwrap();
        }
        let out = work.join(format!("{name}.paradox"));
        pack_directory(&dir, &out, options).unwrap();
        out
    }

    fn noise(seed: u8, len: usize) -> Vec<u8> {
        let mut b = vec![0u8; len];
        blake3::Hasher::new().update(&[seed]).finalize_xof().fill(&mut b);
        b
    }

    #[test]
    fn a_complete_game_becomes_the_players_copy() {
        let work = tempfile::tempdir().unwrap();
        let (jar, other) = (noise(1, 700_000), noise(2, 50_000));
        let need = |b: &[u8]| Need(blake3::hash(b).to_hex().to_string(), b.len() as u64);
        let sha = "ab".repeat(20);
        let needs = Needs {
            v: 1, game: "craft".into(), title: "Craft 1".into(),
            files: [("mods/a.jar".to_string(), need(&jar)), ("mods/extra.zip".to_string(), need(b"zz"))].into(),
            optional: vec!["mods/extra".into()],
            free: vec![Free { under: "config/".into(), kinds: vec!["toml".into()], most: 50, not: vec![] }],
            assets: vec![Assets { index: "assets/i.json".into(), objects: "assets/o/".into(), most: 9 }],
            contents: Some(Contents { path: "theirs.json".into(), own: "ours.json".into(), under: vec!["mods/".into(), "config/".into()] }),
            ..Default::default()
        };
        let list = serde_json::to_vec(&needs).unwrap();
        let index = format!(r#"{{"objects":{{"lang/en.json":{{"hash":"{sha}","size":3}}}}}}"#);
        let object = format!("assets/o/ab/{sha}");
        let small = pack(work.path(), "small", &[
            ("port.json", br#"{"id":"craft","title":"Craft","version":"2","requires_copy":{"list":"needs.json","title":"Craft 1"}}"#),
            ("needs.json", &list), ("mods/ours.jar", b"new"), ("config/ours.toml", b"new"), ("lib/arm64-v8a/libgame.so", b"\x7fELFnew"),
        ], &PackOptions::default());
        let all: Vec<(&str, &[u8])> = vec![
            ("port.json", br#"{"id":"craft","title":"Craft","version":"1"}"#), ("mods/ours.jar", b"old"), ("config/ours.toml", b"old"), ("lib/arm64-v8a/libgame.so", b"\x7fELFold"),
            ("mods/a.jar", &jar), ("mods/extra.zip", b"zy"), ("config/mine.toml", b"fast=true"), ("config/run.js", b"no"), ("theirs.json", b"[]"), ("assets/i.json", index.as_bytes()), (&object, b"abc"),
        ];
        let options = PackOptions { chunk_size: 16 << 10, ..Default::default() };
        let no = AtomicBool::new(false);
        let (wants, ours) = Wants::of_copy(&small).unwrap();
        let go = |whole: &Path| keep_data(whole, &Wants::Copy(&wants, &ours, None), &|_, _| {}, &no);
        let fits = |data: &Path| crate::needs::check(&small, None, data, &|_, _| {}, &no);

        let whole = pack(work.path(), "whole", &all, &options);
        let size = std::fs::metadata(&whole).unwrap().len();
        go(&whole).unwrap();
        assert!(std::fs::metadata(&whole).unwrap().len() < size + 20_000, "only a list is added");
        let root = fits(&whole).unwrap();
        // Ours on top, the player's below it, as with a copy from a PC.
        let vfs = ParadoxVfs::mount(&small, None, 1 << 20).unwrap();
        vfs.add_pinned_data(&whole, root).unwrap();
        for (path, now) in [("mods/a.jar", &jar[..]), ("mods/ours.jar", b"new"), ("config/ours.toml", b"new"), ("config/mine.toml", b"fast=true"), (&object, b"abc")] {
            assert_eq!(vfs.read_all(path).unwrap(), now, "{path}");
        }
        assert!(!vfs.exists("config/run.js") && !vfs.exists("mods/extra.zip"), "what nobody asked for is not there");
        let named: Vec<Listed> = serde_json::from_slice(&vfs.read_all("theirs.json").unwrap()).unwrap();
        assert_eq!(named.iter().map(|l| l.path.as_str()).collect::<Vec<_>>(), ["config/mine.toml", "mods/a.jar"]);
        assert!(named.iter().all(|l| l.blake3 == blake3::hash(&vfs.read_all(&l.path).unwrap()).to_hex().as_str()));
        ParadoxVfs::open_data(&whole, Some(root)).unwrap().verify_integrity().unwrap();
        // Once more, as after an interruption: nothing happens.
        go(&whole).unwrap();
        assert_eq!(pack_root(&whole).unwrap(), root);

        // Another mod than the list has, or one that is gone: the file stays the game it was, to the last byte.
        for (name, change) in [("changed", Some(&other[..])), ("gone", None)] {
            let files: Vec<(&str, &[u8])> = all.iter().filter_map(|f| if f.0 == "mods/a.jar" { change.map(|b| (f.0, b)) } else { Some(*f) }).collect();
            let whole = pack(work.path(), name, &files, &options);
            let before = std::fs::read(&whole).unwrap();
            assert!(go(&whole).unwrap_err().to_string().contains("1 of 2 files of Craft 1 are missing or others, such as mods/a.jar"));
            assert!(std::fs::read(&whole).unwrap() == before, "{name}");
        }
        let mut same = jar.clone();
        same[300_000] ^= 1;
        let files: Vec<(&str, &[u8])> = all.iter().map(|f| if f.0 == "mods/a.jar" { (f.0, &same[..]) } else { *f }).collect();
        assert!(go(&pack(work.path(), "onebyte", &files, &options)).unwrap_err().to_string().contains("such as mods/a.jar"));
        // Another game, and the small one itself.
        assert!(go(&pack(work.path(), "else", &[("port.json", br#"{"id":"kelp","title":"Kelp"}"#)], &options)).unwrap_err().to_string().contains("this file is kelp, not craft"));
        assert!(go(&small).is_err());
    }

    /// A new version of the game wants other files, and an old copy never had its pictures: only those are brought, and nobody brings the game again.
    #[test]
    fn what_a_copy_lacks_is_added_to_it() {
        let work = tempfile::tempdir().unwrap();
        let (stays, old, next, picture) = (noise(1, 300_000), noise(2, 50_000), noise(3, 70_000), noise(4, 9_000));
        let mut same = noise(5, 20_000);
        let hash = |b: &[u8]| blake3::hash(b).to_hex().to_string();
        let need = |b: &[u8]| Need(hash(b), b.len() as u64);
        let first = same.clone();
        same[77] ^= 1;
        let needs = |title: &str, files: Vec<(&str, &[u8])>| Needs {
            v: 1, game: "craft".into(), title: title.into(), files: files.into_iter().map(|(p, b)| (p.to_string(), need(b))).collect(), optional: vec!["art/".into()],
            free: vec![Free { under: "config/".into(), kinds: vec!["toml".into()], most: 50, not: vec![] }],
            contents: Some(Contents { path: "theirs.json".into(), own: "ours.json".into(), under: vec!["mods/".into(), "art/".into(), "config/".into()] }), ..Default::default()
        };
        let one = needs("Craft 1", vec![("mods/stays.jar", &stays), ("mods/lib.jar", &old), ("mods/same.jar", &first), ("mods/gone.jar", b"gone"), ("art/my back.png", &picture)]);
        let two = needs("Craft 2", vec![("mods/stays.jar", &stays), ("mods/lib.jar", &next), ("mods/same.jar", &same), ("art/my back.png", &picture)]);
        let game = |name: &str, n: &Needs, sources: &[u8]| pack(work.path(), name, &[
            ("port.json", br#"{"id":"craft","title":"Craft","requires_copy":{"list":"needs.json"}}"#),
            ("needs.json", &serde_json::to_vec(n).unwrap()), ("sources.json", sources), ("lib/arm64-v8a/libgame.so", b"\x7fELF"),
        ], &PackOptions::default());
        let places = br#"[{"to":"art/","at":"https://maker.example/art/"},{"to":"mods/lib.jar","at":"https://maker.example/lib-2.jar?x=1"},{"to":"mods/","at":"http://maker.example/"}]"#;
        let (v1, v2) = (game("v1", &one, places), game("v2", &two, places));
        // As the player has it: complete, in one file, and the picture was forgotten.
        let whole = pack(work.path(), "whole", &[("port.json", br#"{"id":"craft","title":"Craft"}"#), ("mods/stays.jar", &stays), ("mods/lib.jar", &old), ("mods/same.jar", &first), ("mods/gone.jar", b"gone"), ("config/mine.toml", b"fast=true")],
            &PackOptions { chunk_size: 16 << 10, ..Default::default() });
        let no = AtomicBool::new(false);
        let lacks = |pack: &Path, file: &Path| crate::needs::gap(pack, None, file).unwrap().into_iter().map(|l| (l.path, l.at, l.must)).collect::<Vec<_>>();
        let back = ("art/my back.png".to_string(), Some("https://maker.example/art/my%20back.png".to_string()), false);
        assert_eq!(lacks(&v1, &whole), [back.clone()]);

        let into = work.path().join("brought");
        std::fs::create_dir_all(&into).unwrap();
        let bring = |b: &[u8]| std::fs::write(into.join(hash(b)), b).unwrap();
        let renew = |game: &Path| {
            let (n, ours) = Wants::of_copy(game).unwrap();
            keep_data(&whole, &Wants::Copy(&n, &ours, Some(&into)), &|_, _| {}, &no)
        };
        let fits = |game: &Path| crate::needs::check(game, None, &whole, &|_, _| {}, &no);
        // It may be missing: the game is joined all the same, and the picture comes another time.
        renew(&v1).unwrap();
        let without = fits(&v1).unwrap();
        bring(&picture);
        renew(&v1).unwrap();
        let root = fits(&v1).unwrap();
        assert!(root != without && lacks(&v1, &whole).is_empty());
        let size = std::fs::metadata(&whole).unwrap().len();
        renew(&v1).unwrap();
        assert_eq!((pack_root(&whole).unwrap(), std::fs::metadata(&whole).unwrap().len()), (root, size), "nothing left to do, nothing written");

        // The next version: a new mod, one with the same size, and one that is gone.
        assert!(fits(&v2).is_err());
        assert_eq!(lacks(&v2, &whole), [("mods/lib.jar".to_string(), Some("https://maker.example/lib-2.jar?x=1".to_string()), true), ("mods/same.jar".to_string(), None, true)]);
        bring(&next);
        let before = std::fs::read(&whole).unwrap();
        assert!(renew(&v2).unwrap_err().to_string().contains("1 of 4 files of Craft 2 are missing or others, such as mods/same.jar"));
        // Something else came than what was asked for.
        std::fs::write(into.join(hash(&same)), &first).unwrap();
        assert!(renew(&v2).unwrap_err().to_string().contains("mods/same.jar arrived damaged"));
        assert!(std::fs::read(&whole).unwrap() == before, "the copy is what it was, to the last byte");
        bring(&same);
        renew(&v2).unwrap();
        let root = fits(&v2).unwrap();
        let vfs = ParadoxVfs::open_data(&whole, Some(root)).unwrap();
        vfs.verify_integrity().unwrap();
        for (path, b) in [("mods/stays.jar", &stays[..]), ("mods/lib.jar", &next), ("mods/same.jar", &same), ("art/my back.png", &picture), ("config/mine.toml", b"fast=true")] {
            assert!(vfs.read_all(path).unwrap() == b, "{path}");
        }
        assert!(!vfs.exists("mods/gone.jar"));
        let named: Vec<Listed> = serde_json::from_slice(&vfs.read_all("theirs.json").unwrap()).unwrap();
        assert_eq!(named.iter().map(|l| l.path.as_str()).collect::<Vec<_>>(), ["art/my back.png", "config/mine.toml", "mods/lib.jar", "mods/same.jar", "mods/stays.jar"]);
        assert!(named.iter().all(|l| l.blake3 == hash(&vfs.read_all(&l.path).unwrap())));
        // A pack from before this, and one of another game.
        let plain = pack(work.path(), "plain", &[("port.json", br#"{"id":"craft","title":"Craft","requires_copy":{"list":"needs.json"}}"#), ("needs.json", &serde_json::to_vec(&one).unwrap())], &PackOptions::default());
        assert!(crate::needs::gap(&plain, None, &whole).unwrap().iter().all(|l| l.at.is_none()));
        assert!(crate::needs::gap(&v1, None, &pack(work.path(), "kelp", &[("port.json", br#"{"id":"kelp","title":"Kelp"}"#)], &PackOptions::default())).is_err());
    }

    #[test]
    fn a_complete_game_becomes_the_disc_data() {
        use sha2::{Digest, Sha256};
        let work = tempfile::tempdir().unwrap();
        let (dol, level, sound) = (noise(3, 90_000), noise(4, 300_000), noise(5, 120_001));
        let mut fst = nod::disc::fst::FstBuilder::new(true);
        fst.add_file("a/level.bin", 0, level.len() as u32);
        fst.add_file("a/twin.bin", 0, level.len() as u32);
        fst.add_file("sound.bin", 0, sound.len() as u32);
        let fst = fst.finalize();
        let dol_sha256: String = Sha256::digest(&dol).iter().map(|b| format!("{b:02x}")).collect();
        let spec = DataPackSpec { game: "ten".into(), title: "Ten".into(), disc_id: "ABCDE1".into(), dol_sha256, prefix: "data".into() };
        let all: Vec<(&str, &[u8])> = vec![
            ("port.json", br#"{"id":"ten","title":"Ten","version":"1"}"#), ("lib/arm64-v8a/libgame.so", b"\x7fELFold"), ("data/ours.txt", b"ours"),
            ("data/sys/main.dol", &dol), ("data/sys/fst.bin", &fst), ("data/files/a/level.bin", &level), ("data/files/a/twin.bin", &level), ("data/files/sound.bin", &sound),
        ];
        let no = AtomicBool::new(false);
        let go = |whole: &Path| keep_data(whole, &Wants::Disc(&spec), &|_, _| {}, &no);
        let options = PackOptions { chunk_size: 16 << 10, ..Default::default() };
        let whole = pack(work.path(), "whole", &all, &options);
        go(&whole).unwrap();
        let data = ParadoxVfs::open_data(&whole, Some(pack_root(&whole).unwrap())).unwrap();
        assert_eq!((data.quick_meta().kind, data.quick_meta().target_game.as_str(), data.manifest().files.len()), (PackKind::Data, "ten", 5));
        assert_eq!((data.read_all("data/files/a/twin.bin").unwrap(), data.read_all("data/files/sound.bin").unwrap(), data.read_all("data/sys/main.dol").unwrap()), (level.clone(), sound.clone(), dol.clone()));
        drop(data);
        // Packed again on the phone for a smaller file, as with the data of a disc.
        let again = work.path().join("again.paradox");
        crate::disc::repack_data_pack(&whole, Some(pack_root(&whole).unwrap()), &again, &spec, &|_, _| {}, &no).unwrap();
        assert_eq!(ParadoxVfs::open_data(&again, None).unwrap().read_all("data/files/sound.bin").unwrap(), sound);
        let less: Vec<(&str, &[u8])> = all.iter().filter(|f| f.0 != "data/files/sound.bin").copied().collect();
        assert!(go(&pack(work.path(), "less", &less, &options)).unwrap_err().to_string().contains("1 files of the disc are missing, such as data/files/sound.bin"));
        let other = DataPackSpec { dol_sha256: "00".repeat(32), ..spec.clone() };
        assert!(keep_data(&pack(work.path(), "rev", &all, &PackOptions::default()), &Wants::Disc(&other), &|_, _| {}, &no).unwrap_err().to_string().contains("different revision"));
    }

    /// The pack of a game changes single files of the player's data, or drops them, without a new disc or copy.
    #[test]
    fn an_update_reaches_the_games_own_data() {
        let work = tempfile::tempdir().unwrap();
        let game = pack(work.path(), "game", &[
            ("port.json", br#"{"id":"ten","title":"Ten","remove":["data/a.txt","data/old/","data/gone.txt"]}"#),
            ("data/a.txt", b"ours"), ("data/old/one.txt", b"ours"), ("data/quiet.txt", b"ours"),
        ], &PackOptions::default());
        let options = PackOptions { kind_override: Some(PackKind::Data), id_override: Some("ten.data".into()), target_game: Some("ten".into()), ..Default::default() };
        let data = pack(work.path(), "data", &[("data/a.txt", b"theirs"), ("data/b.txt", b"theirs"), ("data/gone.txt", b"theirs"), ("data/old/one.txt", b"theirs"), ("data/old/two.txt", b"theirs"), ("data/quiet.txt", b"theirs")], &options);
        let vfs = ParadoxVfs::mount(&game, None, 1 << 20).unwrap();
        vfs.add_pinned_data(&data, pack_root(&data).unwrap()).unwrap();
        for (path, whose) in [("data/a.txt", "ours"), ("data/b.txt", "theirs"), ("data/old/one.txt", "ours"), ("data/quiet.txt", "theirs")] {
            assert_eq!(vfs.read_all(path).unwrap(), whose.as_bytes(), "{path}");
        }
        assert!(!vfs.exists("data/gone.txt") && !vfs.exists("data/old/two.txt"));
        assert_eq!((vfs.list_dir("data").unwrap(), vfs.list_dir("data/old").unwrap()), (["a.txt", "b.txt", "old", "quiet.txt"].map(String::from).to_vec(), vec!["one.txt".to_string()]));
    }
}
