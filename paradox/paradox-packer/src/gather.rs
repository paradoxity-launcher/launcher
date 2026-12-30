// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! Finds a player's own copy of a game on this PC, compares it with the list of the game, and packs it into one file for the phone.
//! It only reads the player's folders.

use paradox_core::needs::{Edit, Listed, Needs};
use paradox_core::{pack_with_source, PackKind, PackOptions, PackProfile, VirtualSource};
use rayon::prelude::*;
use std::collections::BTreeMap;
use std::io::{Cursor, Read};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering::Relaxed};

/// Name of a folder in the list (`instance`, `install`) to where it may be, best first.
pub type Folders = BTreeMap<String, Vec<PathBuf>>;
/// Bytes done, and all of them.
pub type Progress<'a> = &'a (dyn Fn(u64, u64) + Sync);

/// What a copy has of what the game needs. Paths are those in the pack.
#[derive(Debug, Default)]
pub struct Look {
    pub there: Vec<(String, PathBuf, u64)>,
    /// Settings, as the player has them.
    pub free: Vec<(String, PathBuf, u64)>,
    pub missing: Vec<String>,
    /// There is a file with this name, but another one.
    pub other: Vec<String>,
}

impl Look {
    pub fn complete(&self) -> bool {
        self.missing.is_empty() && self.other.is_empty()
    }
    pub fn bytes(&self) -> u64 {
        self.there.iter().chain(&self.free).map(|f| f.2).sum()
    }
}

/// Where programs for the PC keep Minecraft.
fn usual() -> Vec<PathBuf> {
    let home = std::env::var_os(if cfg!(windows) { "USERPROFILE" } else { "HOME" }).map(PathBuf::from).unwrap_or_default();
    let roaming = std::env::var_os("APPDATA").map(PathBuf::from).unwrap_or_else(|| home.join(".local/share"));
    let mut all = vec![home.join("curseforge/minecraft"), home.join("Documents/curseforge/minecraft"), home.join("Documents/Curse/Minecraft")];
    if cfg!(windows) {
        all.extend((b'C'..=b'Z').flat_map(|d| ["curseforge/minecraft", "CurseForge/Minecraft", "Games/curseforge/minecraft"].map(|p| PathBuf::from(format!("{}:/{p}", d as char)))));
    }
    all.extend([roaming.join("PrismLauncher"), roaming.join("ModrinthApp"), roaming.join(".minecraft"), home.join(".minecraft")]);
    all.retain(|p| p.is_dir());
    all
}

/// The folders of the copy. `named` is what the player picked: the game's own folder, or one above it.
/// Without it the usual places are searched. Null when nothing there looks like this game.
pub fn folders(needs: &Needs, named: Option<&Path>) -> Option<Folders> {
    let roots: Vec<PathBuf> = match named {
        Some(p) => p.ancestors().take(4).map(Path::to_path_buf).collect(),
        None => usual(),
    };
    let mods: Vec<&str> = needs.files.keys().filter_map(|k| k.strip_prefix("instance/")).filter(|k| k.starts_with("mods/")).collect();
    let fits = |dir: &Path| mods.iter().filter(|m| dir.join(m).is_file()).count();
    let mut games: Vec<PathBuf> = Vec::new();
    for (i, root) in roots.iter().enumerate() {
        games.push(root.clone());
        // Only what the player named, or the folder of a launcher, is searched. Not the whole disk above it.
        if named.is_some() && i > 0 && !root.join("Install").is_dir() && !root.join("libraries").is_dir() {
            continue;
        }
        for list in ["Instances", "instances", "profiles"] {
            for one in std::fs::read_dir(root.join(list)).into_iter().flatten().flatten().map(|e| e.path()) {
                games.extend(["minecraft", ".minecraft"].map(|m| one.join(m)));
                games.push(one);
            }
        }
        if named.is_some() && i == 0 {
            games.extend(std::fs::read_dir(root).into_iter().flatten().flatten().map(|e| e.path()));
        }
    }
    // The first of equals: on Windows one folder has many spellings.
    let (best, game) = games.into_iter().filter(|g| g.join("mods").is_dir()).map(|g| (fits(&g), g)).rev().max_by_key(|g| g.0)?;
    if best * 2 < mods.len().max(1) {
        return None;
    }
    // Minecraft's own files: beside the game first, then wherever else they are.
    let mut install: Vec<PathBuf> = game.ancestors().take(4).flat_map(|a| [a.join("Install"), a.to_path_buf(), a.join("meta")]).collect();
    install.extend(usual().into_iter().flat_map(|u| [u.join("Install"), u.join("meta"), u]));
    install.retain(|p| p.join("libraries").is_dir() || p.join("assets/objects").is_dir());
    install.dedup();
    Some([("instance".to_string(), vec![game]), ("install".to_string(), install)].into())
}

fn sources<'a>(needs: &'a Needs, folders: &'a Folders, path: &'a str) -> impl Iterator<Item = PathBuf> + 'a {
    let place = needs.from.iter().find(|p| path.starts_with(&p.to));
    place.into_iter().flat_map(move |p| {
        let rel = format!("{}{}", p.at, &path[p.to.len()..]);
        folders.get(&p.folder).into_iter().flatten().map(move |f| f.join(&rel))
    })
}

fn hash(file: &Path, cancel: &AtomicBool, read: &dyn Fn(u64)) -> std::io::Result<String> {
    let mut f = std::fs::File::open(file)?;
    let (mut h, mut buf) = (blake3::Hasher::new(), vec![0u8; 1 << 20]);
    loop {
        if cancel.load(Relaxed) {
            return Err(std::io::ErrorKind::Interrupted.into());
        }
        let n = f.read(&mut buf)?;
        if n == 0 {
            return Ok(h.finalize().to_hex().to_string());
        }
        h.update(&buf[..n]);
        read(n as u64);
    }
}

/// The files of Minecraft's own index, as this copy has them. Their names are their hashes.
fn assets(needs: &Needs, folders: &Folders, look: &mut Look, progress: Progress, cancel: &AtomicBool) -> Result<(), String> {
    use sha1::{Digest, Sha1};
    for a in &needs.assets {
        let Some((index, bytes)) = sources(needs, folders, &a.index).find_map(|f| std::fs::read(&f).ok().map(|b| (f, b))) else { look.missing.push(a.index.clone()); continue };
        let named = a.files(&bytes).map_err(|e| e.to_string())?;
        look.there.push((a.index.clone(), index, bytes.len() as u64));
        let (total, done) = (named.values().sum(), AtomicU64::new(0));
        let found: Vec<(String, Option<PathBuf>, u64)> = named.into_par_iter().map(|(path, size)| {
            let want = path.rsplit('/').next().unwrap_or_default().to_string();
            let file = sources(needs, folders, &path).find(|f| {
                !cancel.load(Relaxed) && std::fs::metadata(f).is_ok_and(|m| m.len() == size) && std::fs::read(f).is_ok_and(|b| Sha1::digest(&b).iter().map(|b| format!("{b:02x}")).collect::<String>() == want)
            });
            progress(done.fetch_add(size, Relaxed) + size, total);
            (path, file, size)
        }).collect();
        for (path, file, size) in found {
            match file { Some(f) => look.there.push((path, f, size)), None => look.missing.push(path) }
        }
    }
    Ok(())
}

/// Compares every file with the list.
pub fn look(needs: &Needs, folders: &Folders, progress: Progress, cancel: &AtomicBool) -> Result<Look, String> {
    // A list must never reach out of the folders the player gave.
    if needs.files.keys().map(String::as_str).chain(needs.from.iter().map(|p| p.at.as_str())).chain(needs.free.iter().map(|f| f.under.as_str())).chain(needs.assets.iter().flat_map(|a| [a.index.as_str(), a.objects.as_str()])).any(|p| p.contains('\\') || p.contains(':') || p.starts_with('/') || p.split('/').any(|s| s == "..")) {
        return Err("the list of this game is damaged".into());
    }
    let (total, done) = (needs.bytes(), AtomicU64::new(0));
    enum Is { There(String, PathBuf, u64), Other(String), Missing(String), Fine }
    let mut look = Look::default();
    let all: Vec<Is> = needs.files.par_iter().map(|(path, need)| {
        let mut other = false;
        for file in sources(needs, folders, path) {
            let Ok(m) = std::fs::metadata(&file) else { continue };
            if m.is_file() && m.len() == need.1 && hash(&file, cancel, &|n| progress(done.fetch_add(n, Relaxed) + n, total)).is_ok_and(|h| h == need.0) {
                return Is::There(path.clone(), file, need.1);
            }
            other = true;
        }
        if needs.may_miss(path) { Is::Fine } else if other { Is::Other(path.clone()) } else { Is::Missing(path.clone()) }
    }).collect();
    assets(needs, folders, &mut look, progress, cancel)?;
    if cancel.load(Relaxed) {
        return Err("Stopped.".into());
    }
    for one in all {
        match one { Is::There(p, f, n) => look.there.push((p, f, n)), Is::Other(p) => look.other.push(p), Is::Missing(p) => look.missing.push(p), Is::Fine => {} }
    }
    for rule in &needs.free {
        let Some(root) = sources(needs, folders, &rule.under).next() else { continue };
        for e in walkdir::WalkDir::new(&root).follow_links(false).sort_by_file_name().into_iter().flatten().filter(|e| e.file_type().is_file()) {
            let Some(rel) = e.path().strip_prefix(&root).ok().and_then(|r| r.to_str()).map(|r| r.replace('\\', "/")) else { continue };
            let path = format!("{}{rel}", rule.under);
            let size = e.metadata().map_or(u64::MAX, |m| m.len());
            if !needs.files.contains_key(&path) && size <= rule.most && needs.free(&path) == Some(rule) {
                look.free.push((path, e.path().to_path_buf(), size));
            }
        }
    }
    Ok(look)
}

/// The settings file with the changes a phone needs. What can't be read stays as it is.
pub fn change(edit: &Edit, text: &str) -> String {
    let mut out = text.to_string();
    if !edit.lines.is_empty() {
        let mut open: std::collections::BTreeSet<&String> = edit.lines.keys().collect();
        let nl = if text.contains("\r\n") { "\r\n" } else { "\n" };
        let mut lines: Vec<String> = text.lines().map(|line| {
            let start = line.trim_start();
            match edit.lines.iter().find(|(k, _)| start.starts_with(k.as_str())) {
                Some((k, new)) => { open.remove(k); format!("{}{new}", &line[..line.len() - start.len()]) }
                None => line.to_string(),
            }
        }).collect();
        if edit.add {
            lines.extend(open.into_iter().map(|k| edit.lines[k].clone()));
        }
        out = lines.join(nl) + nl;
    }
    if !edit.json.is_empty() {
        if let Ok(mut v) = serde_json::from_str::<serde_json::Value>(&out) {
            for (at, new) in &edit.json {
                if let Some(slot) = v.pointer_mut(at) { *slot = new.clone(); }
            }
            out = serde_json::to_string_pretty(&v).unwrap_or(out) + "\n";
        }
    }
    out
}

enum Body { File(PathBuf), Bytes(Vec<u8>) }
struct Copy<'a> { files: Vec<(String, Body)>, done: AtomicU64, total: u64, progress: Progress<'a>, cancel: &'a AtomicBool }
struct Counted<'a, R> { from: R, copy: &'a Copy<'a> }

impl<R: Read> Read for Counted<'_, R> {
    fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
        if self.copy.cancel.load(Relaxed) {
            return Err(std::io::ErrorKind::ConnectionAborted.into());
        }
        let n = self.from.read(buf)?;
        (self.copy.progress)((self.copy.done.fetch_add(n as u64, Relaxed) + n as u64).min(self.copy.total), self.copy.total);
        Ok(n)
    }
}

impl VirtualSource for Copy<'_> {
    fn files(&self) -> Vec<String> {
        self.files.iter().map(|f| f.0.clone()).collect()
    }
    fn open(&self, index: usize) -> std::io::Result<Box<dyn Read + Send + '_>> {
        Ok(match &self.files[index].1 {
            Body::File(p) => Box::new(Counted { from: std::fs::File::open(p)?, copy: self }),
            Body::Bytes(b) => Box::new(Counted { from: Cursor::new(&b[..]), copy: self }),
        })
    }
}

/// Writes the data pack to `out`. An unfinished one never has that name. Returns its size.
pub fn pack(needs: &Needs, look: &Look, out: &Path, progress: Progress, cancel: &AtomicBool) -> Result<u64, String> {
    let body = |(path, file, _): &(String, PathBuf, u64)| {
        let edit = needs.edits.iter().find(|e| &e.path == path).and_then(|e| Some(change(e, &std::fs::read_to_string(file).ok()?)));
        (path.clone(), edit.map_or_else(|| Body::File(file.clone()), |t| Body::Bytes(t.into_bytes())))
    };
    let mut files: Vec<(String, Body)> = look.there.iter().chain(&look.free).map(body).collect();
    if let Some(c) = &needs.contents {
        let one = |(path, body): &(String, Body)| -> std::io::Result<Listed> {
            let (size, blake3) = match body {
                Body::Bytes(b) => (b.len() as u64, blake3::hash(b).to_hex().to_string()),
                Body::File(f) => match needs.files.get(path) { Some(n) => (n.1, n.0.clone()), None => (std::fs::metadata(f)?.len(), hash(f, cancel, &|_| {})?) },
            };
            Ok(Listed { path: path.clone(), size, blake3 })
        };
        let mut all: Vec<Listed> = files.par_iter().filter(|f| c.under.iter().any(|u| f.0.starts_with(u.as_str()))).map(one).collect::<Result<_, _>>().map_err(|e| if cancel.load(Relaxed) { "Stopped.".into() } else { e.to_string() })?;
        all.extend(c.with.iter().cloned());
        all.sort();
        files.push((c.path.clone(), Body::Bytes(serde_json::to_vec(&all).map_err(|e| e.to_string())?)));
    }
    let copy = Copy { files, done: AtomicU64::new(0), total: look.bytes(), progress, cancel };
    let part = out.with_extension("part");
    let stage = out.with_extension("stage");
    let clean = || { let _ = std::fs::remove_dir_all(&stage); let _ = std::fs::remove_file(&part); };
    clean();
    let work = || -> Result<u64, String> {
        std::fs::create_dir_all(&stage).map_err(|e| e.to_string())?;
        let about = serde_json::json!({ "id": format!("{}.data", needs.game), "title": format!("{} (your own copy)", needs.title), "kind": "data", "target_game": needs.game });
        std::fs::write(stage.join("port.json"), about.to_string()).map_err(|e| e.to_string())?;
        let options = PackOptions { profile: PackProfile::Handheld, kind_override: Some(PackKind::Data), target_game: Some(needs.game.clone()), ..Default::default() };
        pack_with_source(&stage, &part, &options, Some(&copy)).map_err(|e| if cancel.load(Relaxed) { "Stopped.".into() } else { e.to_string() })?;
        if cancel.load(Relaxed) {
            return Err("Stopped.".into());
        }
        std::fs::rename(&part, out).map_err(|e| e.to_string())?;
        Ok(std::fs::metadata(out).map_err(|e| e.to_string())?.len())
    };
    let done = work();
    clean();
    done
}

#[cfg(test)]
mod tests {
    use super::*;
    use paradox_core::needs::{Assets, Contents, Free, Need, Place};

    #[test]
    fn settings_are_changed_where_they_are() {
        let e = Edit { lines: [("fast:".into(), "fast:true".into()), ("b =".into(), "b = 2".into()), ("new=".into(), "new=1".into())].into(), add: true, ..Default::default() };
        assert_eq!(change(&e, "a:1\r\nfast:false\r\n\tb = 1"), "a:1\r\nfast:true\r\n\tb = 2\r\nnew=1\r\n");
        let j = Edit { json: [("/a/b".into(), 5.into()), ("/none".into(), 1.into())].into(), ..Default::default() };
        assert_eq!(serde_json::from_str::<serde_json::Value>(&change(&j, r#"{"a":{"b":1,"c":2}}"#)).unwrap(), serde_json::json!({"a":{"b":5,"c":2}}));
        assert_eq!(change(&j, "not json"), "not json");
    }

    #[test]
    fn a_copy_is_found_compared_and_packed() {
        let work = tempfile::tempdir().unwrap();
        let root = work.path().join("curse");
        let write = |p: &str, b: &[u8]| { let p = root.join(p); std::fs::create_dir_all(p.parent().unwrap()).unwrap(); std::fs::write(p, b).unwrap() };
        let need = |b: &[u8]| Need(blake3::hash(b).to_hex().to_string(), b.len() as u64);
        write("Install/libraries/x/core.jar", b"core");
        write("Instances/Other/mods/z.jar", b"z");
        write("Install/assets/i.json", br#"{"objects":{"lang/en.json":{"hash":"a9993e364706816aba3e25717850c26c9cd0d89d","size":3}}}"#);
        write("Install/assets/o/a9/a9993e364706816aba3e25717850c26c9cd0d89d", b"abc");
        for (p, b) in [("mods/a.jar", &b"aaa"[..]), ("mods/b.jar", b"bbb"), ("mods/mine.jar", b"another mod"), ("config/a.toml", b"speed = 1\n"), ("config/run.jar", b"no"), ("config/off_x/a.toml", b"x"), ("saves/world/level.dat", b"private")] {
            write(&format!("Instances/Craft/{p}"), b);
        }
        let needs = Needs {
            v: 1, game: "craft".into(), title: "Craft 1".into(),
            from: vec![Place { to: "mc/".into(), folder: "install".into(), at: String::new() }, Place { to: "instance/".into(), folder: "instance".into(), at: String::new() }],
            files: [("mc/libraries/x/core.jar".to_string(), need(b"core")), ("instance/mods/a.jar".to_string(), need(b"aaa")), ("instance/mods/b.jar".to_string(), need(b"bbb"))].into(),
            free: vec![Free { under: "instance/config/".into(), kinds: vec!["toml".into()], most: 100, not: vec!["off_*".into()] }],
            edits: vec![Edit { path: "instance/config/a.toml".into(), lines: [("speed =".into(), "speed = 9".into())].into(), ..Default::default() }],
            contents: Some(Contents { path: "port/all.json".into(), under: vec!["instance/".into()], with: vec![Listed { path: "instance/ours.jar".into(), size: 1, blake3: "aa".into() }] }),
            assets: vec![Assets { index: "mc/assets/i.json".into(), objects: "mc/assets/o/".into(), most: 99 }],
            ..Default::default()
        };
        let no = AtomicBool::new(false);
        for named in ["", "Instances", "Instances/Craft", "Instances/Craft/mods"] {
            let f = folders(&needs, Some(&root.join(named))).unwrap_or_else(|| panic!("from {named}"));
            assert_eq!(f["instance"], [root.join("Instances/Craft")]);
            assert_eq!(f["install"][0], root.join("Install"));
        }
        assert!(folders(&needs, Some(&root.join("Instances/Other/mods"))).is_none_or(|f| f["instance"] == [root.join("Instances/Craft")]));
        let f = folders(&needs, Some(&root)).unwrap();
        let l = look(&needs, &f, &|_, _| {}, &no).unwrap();
        assert!(l.complete());
        assert_eq!(l.free.iter().map(|f| f.0.as_str()).collect::<Vec<_>>(), ["instance/config/a.toml"]);

        // What comes out fits the game's list, and has nothing else of the player in it.
        let (game, code, out) = (work.path().join("game"), work.path().join("game.paradox"), work.path().join("craft.data.paradox"));
        std::fs::create_dir_all(&game).unwrap();
        std::fs::write(game.join("port.json"), r#"{"id":"craft","title":"Craft","requires_copy":{"list":"needs.json"}}"#).unwrap();
        std::fs::write(game.join("needs.json"), serde_json::to_vec(&needs).unwrap()).unwrap();
        paradox_core::pack_directory(&game, &code, &PackOptions::default()).unwrap();
        assert!(pack(&needs, &l, &out, &|_, _| {}, &no).unwrap() > 0);
        paradox_core::needs::check(&code, None, &out, &|_, _| {}, &no).unwrap();
        let vfs = paradox_core::ParadoxVfs::open_data(&out, None).unwrap();
        assert_eq!(vfs.read_all("instance/config/a.toml").unwrap(), b"speed = 9\n");
        let all: Vec<Listed> = serde_json::from_slice(&vfs.read_all("port/all.json").unwrap()).unwrap();
        assert_eq!(all.iter().map(|l| (l.path.as_str(), l.size)).collect::<Vec<_>>(), [("instance/config/a.toml", 10), ("instance/mods/a.jar", 3), ("instance/mods/b.jar", 3), ("instance/ours.jar", 1)]);
        assert_eq!(all[0].blake3, blake3::hash(b"speed = 9\n").to_hex().as_str());
        assert!(!vfs.exists("instance/mods/mine.jar") && !vfs.exists("instance/saves/world/level.dat"));
        assert_eq!(std::fs::read_dir(work.path()).unwrap().count(), 4, "nothing half is left");

        // Another file with the right name, and one that isn't there.
        std::fs::write(root.join("Instances/Craft/mods/a.jar"), b"aab").unwrap();
        std::fs::remove_file(root.join("Install/libraries/x/core.jar")).unwrap();
        write("Install/assets/o/a9/a9993e364706816aba3e25717850c26c9cd0d89d", b"abd");
        let l = look(&needs, &f, &|_, _| {}, &no).unwrap();
        assert_eq!((l.other, l.missing), (vec!["instance/mods/a.jar".to_string()], vec!["mc/assets/o/a9/a9993e364706816aba3e25717850c26c9cd0d89d".to_string(), "mc/libraries/x/core.jar".to_string()]));
        // A list that points out of the folders is refused.
        let mut bad = needs.clone();
        bad.from[0].at = "../../".into();
        assert!(look(&bad, &f, &|_, _| {}, &no).is_err());
    }
}
