// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! Games made of a player's own copy.
//!
//! Some games may not be handed out: their files belong to others. Such a pack holds only what is
//! ours, and a list of every other file it needs, by its hash. On the player's PC `paradox-packer`
//! gathers those files into a data pack. Nobody can sign that pack, so before a launcher accepts it,
//! [`check`] compares it with the signed list, file by file. After that it is known by its root,
//! like the data made from a disc.

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::path::Path;
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::Mutex;

use crate::error::{ParadoxError, Result};
use crate::format::{PackKind, VfsFileEntry};
use crate::trust::{pack_root, PublisherKey};
use crate::vfs::ParadoxVfs;

/// Bytes looked at so far, and all of them.
pub type Progress<'a> = &'a (dyn Fn(u64, u64) + Sync);

/// What a game needs of a player's own copy. A file of the signed pack, named by `requires_copy.list` in `port.json`.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct Needs {
    pub v: u32,
    /// The id of the game this list belongs to.
    pub game: String,
    /// As its player knows it: "Islands 1.4".
    pub title: String,
    /// Where the files lie on a PC. Only the packer reads this. The first rule that fits is taken.
    #[serde(default)]
    pub from: Vec<Place>,
    /// Path in the pack to the file's Blake3 hash (hex) and size.
    pub files: BTreeMap<String, Need>,
    /// Files that may differ from player to player: settings, never anything that runs.
    #[serde(default)]
    pub free: Vec<Free>,
    /// Minecraft's own pictures, sounds and languages.
    #[serde(default)]
    pub assets: Vec<Assets>,
    /// Folders whose listed files may be missing: some copies don't have them. What is there has to be right.
    #[serde(default)]
    pub optional: Vec<String>,
    /// The game wants a list of all its files. The packer writes it.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub contents: Option<Contents>,
    /// Settings that have to be different on a phone. The packer makes these changes.
    #[serde(default)]
    pub edits: Vec<Edit>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Need(pub String, pub u64);

/// `mc/assets/x` lies at `<folder "install">/assets/x`: `to` is `mc/assets/`, `at` is `assets/`.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Place {
    pub to: String,
    pub folder: String,
    #[serde(default)]
    pub at: String,
}

/// Some games copy their files to a place of their own and need to know all of them. Where that list goes, and what it is about.
/// It names the player's files. Ours are named in a second list that lies in our part, and the game puts both together: so a new
/// version of our part fits every copy that is out there.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Contents {
    pub path: String,
    /// Where the list of our own files goes.
    #[serde(default)]
    pub own: String,
    /// Only files in these folders.
    pub under: Vec<String>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, PartialOrd, Ord, Serialize, Deserialize)]
pub struct Listed {
    pub path: String,
    pub size: u64,
    pub blake3: String,
}

/// Files that are named by their own SHA-1, and one index that names them all. Mojang changes languages of old versions
/// now and then, so their hashes can't stand in the list: the player's own index does it. None of them can run.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Assets {
    /// `mc/assets/indexes/17.json`
    pub index: String,
    /// `mc/assets/objects/`
    pub objects: String,
    /// The most all of them together may have.
    pub most: u64,
}

impl Assets {
    /// Path in the pack and size of every file the index names.
    pub fn files(&self, index: &[u8]) -> Result<BTreeMap<String, u64>> {
        #[derive(Deserialize)]
        struct One { hash: String, size: u64 }
        #[derive(Deserialize)]
        struct Index { objects: BTreeMap<String, One> }
        let damaged = || ParadoxError::InvalidPath(format!("{} is damaged", self.index));
        let index: Index = serde_json::from_slice(index).map_err(|_| damaged())?;
        let plain = |h: &str| h.len() == 40 && h.bytes().all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f'));
        if !index.objects.values().all(|o| plain(&o.hash)) {
            return Err(damaged());
        }
        Ok(index.objects.into_values().map(|o| (format!("{}{}/{}", self.objects, &o.hash[..2], o.hash), o.size)).collect())
    }
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Free {
    /// A folder (`instance/config/`) or one file.
    pub under: String,
    /// Endings without the dot, in small letters.
    pub kinds: Vec<String>,
    /// The largest size of one file.
    pub most: u64,
    /// Names straight in the folder that are left out by the packer.
    #[serde(default)]
    pub not: Vec<String>,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct Edit {
    pub path: String,
    /// Start of a line to the whole new line. A line that isn't there is added when `add` says so.
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pub lines: BTreeMap<String, String>,
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub add: bool,
    /// JSON pointer to its new value. What isn't there stays away.
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pub json: BTreeMap<String, serde_json::Value>,
}

/// Where the makers of the player's files offer them to everybody. These stand in [`SOURCES`], a file of the signed pack beside the list and
/// not in it, because another list would mean that every copy out there is read again. Nor does `port.json` name it: launchers before this
/// compare what that says about the copy word by word, and would take the game for one that wants another copy.
/// So a launcher gets what a copy lacks by itself, from whoever made it. None of it ever lies with us.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Source {
    /// A folder in the pack (`art/`) or one file.
    pub to: String,
    /// The address of that folder or file.
    pub at: String,
}

pub const SOURCES: &str = "sources.json";

impl Source {
    /// The address of `path`, if this rule is about it.
    fn address(&self, path: &str) -> Option<String> {
        let rest = if self.to.ends_with('/') { path.strip_prefix(self.to.as_str())? } else if path == self.to { "" } else { return None };
        if !self.at.starts_with("https://") || rest.is_empty() == self.to.ends_with('/') {
            return None;
        }
        let plain = |b: u8| b.is_ascii_alphanumeric() || b"-._~/".contains(&b);
        Some(self.at.clone() + &rest.bytes().map(|b| if plain(b) { (b as char).to_string() } else { format!("%{b:02X}") }).collect::<String>())
    }
}

/// A file of the list that a copy lacks, or has in another version.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Lack {
    pub path: String,
    pub size: u64,
    pub blake3: String,
    /// Where its maker offers it. Without it only the player can bring it.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub at: Option<String>,
    /// The game can't start without it.
    pub must: bool,
}

/// What of a copy belongs into its data pack ([`Needs::part_of`]).
pub struct Part {
    pub files: Vec<VfsFileEntry>,
    /// Path, file on this device and hash of what the copy lacked and was brought for it.
    pub new: Vec<(String, std::path::PathBuf, String)>,
    /// The list of them a game may want ([`Contents`]).
    pub list: Option<(String, Vec<u8>)>,
}

/// Endings that may never be free: something could run.
const RUNS: [&str; 12] = ["jar", "zip", "class", "js", "mjs", "zs", "so", "dll", "exe", "dex", "apk", "sh"];
const FREE_FILES: usize = 20_000;
const FREE_BYTES: u64 = 256 << 20;

impl Needs {
    pub fn parse(bytes: &[u8]) -> Result<Self> {
        let n: Self = serde_json::from_slice(bytes)?;
        if n.v != 1 {
            return Err(ParadoxError::InvalidPath("this game needs a newer version of Paradox".into()));
        }
        Ok(n)
    }

    /// The list in a game's pack. With a `publisher` only one that key signed.
    pub fn of(pack: &Path, publisher: Option<PublisherKey>) -> Result<Self> {
        Ok(Self::with_sources(pack, publisher)?.0)
    }

    /// The same, and where its files are offered. A pack that says nothing about that has no such places.
    pub fn with_sources(pack: &Path, publisher: Option<PublisherKey>) -> Result<(Self, Vec<Source>)> {
        let vfs = match publisher {
            Some(key) => ParadoxVfs::mount_trusted(pack, None, 8 << 20, key)?,
            None => ParadoxVfs::mount(pack, None, 8 << 20)?,
        };
        let meta = vfs.quick_meta();
        let list = meta.requires_copy.as_ref().and_then(|c| c["list"].as_str()).ok_or_else(|| ParadoxError::InvalidPath("this game needs no copy".into()))?;
        let needs = Self::parse(&vfs.read_all(list)?)?;
        if needs.game != meta.id {
            return Err(ParadoxError::InvalidPath("the list belongs to another game".into()));
        }
        let sources = if vfs.exists(SOURCES) { serde_json::from_slice(&vfs.read_all(SOURCES)?)? } else { Vec::new() };
        Ok((needs, sources))
    }

    /// The files of this list that are missing among `has` (path to size) or are others. `known`: hashes that are already known.
    pub fn lacks(&self, has: &std::collections::HashMap<&str, u64>, known: &BTreeMap<String, String>, sources: &[Source]) -> Vec<Lack> {
        self.files.iter().filter(|(p, Need(hash, n))| has.get(p.as_str()) != Some(n) || known.get(*p).is_some_and(|k| k != hash))
            .map(|(p, Need(hash, n))| Lack { path: p.clone(), size: *n, blake3: hash.clone(), at: sources.iter().find_map(|s| s.address(p)), must: !self.may_miss(p) }).collect()
    }

    pub fn bytes(&self) -> u64 {
        self.files.values().map(|n| n.1).sum()
    }

    /// A copy without this file is still complete.
    pub fn may_miss(&self, path: &str) -> bool {
        self.optional.iter().any(|o| path.starts_with(o.as_str()))
    }

    /// What a complete game or an older copy `vfs` has of the player's files: all of this list, their settings, and the list of them a game
    /// may want ([`Contents`]). Every byte is compared. Files our new part has itself (`ours`) are not theirs. What is missing or another
    /// version is taken from the folder `brought`, where files are named by their hash.
    pub fn part_of(&self, vfs: &ParadoxVfs, ours: &std::collections::HashSet<String>, brought: Option<&Path>, progress: Progress, cancel: &AtomicBool) -> Result<Part> {
        let there = |path: &str| {
            let Need(hash, n) = self.files.get(path)?;
            let file = brought.filter(|_| hash.len() == 64 && hash.bytes().all(|b| b.is_ascii_hexdigit()))?.join(hash);
            file.metadata().is_ok_and(|m| m.is_file() && m.len() == *n).then(|| (path.to_string(), file, hash.clone()))
        };
        let mut new = Vec::new();
        let files: std::collections::HashMap<&str, &VfsFileEntry> = vfs.manifest().files.iter().map(|f| (f.path.as_str(), f)).collect();
        let size = |p: &str| files.get(p).map(|f| f.size);
        let mut bad: Vec<String> = Vec::new();
        let mut keep: BTreeMap<String, Option<&str>> = BTreeMap::new();
        for (path, Need(hash, n)) in &self.files {
            if size(path) == Some(*n) { keep.insert(path.clone(), Some(hash)); } else if let Some(f) = there(path) { new.push(f); } else if !self.may_miss(path) { bad.push(path.clone()); }
        }
        for a in &self.assets {
            if !size(&a.index).is_some_and(|n| n <= 16 << 20) { bad.push(a.index.clone()); continue; }
            keep.insert(a.index.clone(), None);
            for (path, n) in a.files(&vfs.read_all(&a.index)?)? {
                if size(&path) == Some(n) { keep.insert(path, None); } else { bad.push(path); }
            }
        }
        let look: Vec<(&str, u64, &str)> = self.files.iter().filter(|(p, _)| keep.contains_key(*p)).map(|(p, n)| (p.as_str(), n.1, n.0.as_str())).collect();
        for path in differing(vfs, &look, progress, cancel)? {
            keep.remove(&path);
            if let Some(f) = there(&path) { new.push(f); } else if !self.may_miss(&path) { bad.push(path); }
        }
        if let Some(first) = bad.first() {
            return Err(ParadoxError::NotFound(format!("{} of {} files of {} are missing or others, such as {first}", bad.len(), self.files.len(), self.title)));
        }
        for f in &vfs.manifest().files {
            if !keep.contains_key(&f.path) && !self.files.contains_key(&f.path) && !ours.contains(&f.path) && self.free(&f.path).is_some_and(|r| f.size <= r.most) {
                keep.insert(f.path.clone(), None);
            }
        }
        let list = self.contents.as_ref().map(|c| -> Result<_> {
            let mut all = Vec::new();
            for (path, hash) in keep.iter().filter(|(p, _)| c.under.iter().any(|u| p.starts_with(u.as_str()))) {
                let blake3 = match hash { Some(h) => h.to_string(), None => blake3::hash(&vfs.read_all(path)?).to_hex().to_string() };
                all.push(Listed { path: path.clone(), size: files[path.as_str()].size, blake3 });
            }
            all.extend(new.iter().filter(|(p, ..)| c.under.iter().any(|u| p.starts_with(u.as_str()))).map(|(p, _, hash)| Listed { path: p.clone(), size: self.files[p].1, blake3: hash.clone() }));
            all.sort();
            keep.remove(&c.path);
            Ok((c.path.clone(), serde_json::to_vec(&all)?))
        }).transpose()?;
        Ok(Part { files: keep.keys().map(|p| VfsFileEntry { executable: false, ..files[p.as_str()].clone() }).collect(), new, list })
    }

    /// The rule that lets `path` be as the player has it.
    pub fn free(&self, path: &str) -> Option<&Free> {
        let ending = path.rsplit_once('.').map(|(_, e)| e.to_ascii_lowercase()).unwrap_or_default();
        if RUNS.contains(&ending.as_str()) {
            return None;
        }
        self.free.iter().find(|f| {
            let inside = path == f.under || f.under.ends_with('/') && path.starts_with(&f.under);
            inside && f.kinds.contains(&ending) && !f.not.iter().any(|n| path[f.under.len()..].split('/').next().is_some_and(|first| starts(n, first)))
        })
    }
}

/// `name*` fits everything that starts so.
fn starts(pattern: &str, name: &str) -> bool {
    pattern.strip_suffix('*').map_or(pattern == name, |p| name.starts_with(p))
}

/// What the player's part of `theirs`, a data pack or a complete game, lacks for the game's `pack`. Nothing of it is read but its lists, so a
/// file that is damaged or was changed in secret isn't found here: [`check`] does that.
pub fn gap(pack: &Path, publisher: Option<PublisherKey>, theirs: &Path) -> Result<Vec<Lack>> {
    let (needs, sources) = Needs::with_sources(pack, publisher)?;
    let vfs = ParadoxVfs::mount(theirs, None, 8 << 20)?;
    let meta = vfs.quick_meta();
    let whose = if meta.kind == PackKind::Data { &meta.target_game } else { &meta.id };
    if *whose != needs.game {
        return Err(ParadoxError::InvalidPath(format!("this file is {whose}, not {}", needs.game)));
    }
    let has: std::collections::HashMap<&str, u64> = vfs.manifest().files.iter().map(|f| (f.path.as_str(), f.size)).collect();
    let known: Vec<Listed> = needs.contents.as_ref().filter(|c| has.get(c.path.as_str()).is_some_and(|n| *n <= 16 << 20))
        .and_then(|c| vfs.read_all(&c.path).ok()).and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
    Ok(needs.lacks(&has, &known.into_iter().map(|l| (l.path, l.blake3)).collect(), &sources))
}

/// Compares the data pack `data` with the list in the game's `pack`. Returns the hash it is known by from now on.
/// Reads every byte once, on up to four threads.
pub fn check(pack: &Path, publisher: Option<PublisherKey>, data: &Path, progress: Progress, cancel: &AtomicBool) -> Result<[u8; 32]> {
    let needs = Needs::of(pack, publisher)?;
    let refuse = |why: String| Err(ParadoxError::Untrusted(why));
    let root = pack_root(data)?;
    let vfs = ParadoxVfs::open_data(data, Some(root))?;
    let meta = vfs.quick_meta();
    if meta.kind != PackKind::Data || meta.target_game != needs.game {
        return refuse(format!("this file is not made for {}", needs.title));
    }
    let files = &vfs.manifest().files;
    let sizes: std::collections::HashMap<&str, u64> = files.iter().map(|f| (f.path.as_str(), f.size)).collect();
    let mut assets = std::collections::HashSet::new();
    for a in &needs.assets {
        if !sizes.get(a.index.as_str()).is_some_and(|n| *n <= 16 << 20) {
            return Err(ParadoxError::NotFound(format!("{} is missing", a.index)));
        }
        let named = a.files(&vfs.read_all(&a.index)?)?;
        let gone: Vec<&String> = named.iter().filter(|(p, n)| sizes.get(p.as_str()) != Some(n)).map(|(p, _)| p).collect();
        if let Some(first) = gone.first() {
            return Err(ParadoxError::NotFound(format!("{} of Minecraft's own files are missing, such as {first}", gone.len())));
        }
        if named.values().sum::<u64>() > a.most {
            return refuse(format!("{} names too much", a.index));
        }
        assets.insert(a.index.clone());
        assets.extend(named.into_keys());
    }
    if let Some(c) = &needs.contents {
        if !sizes.get(c.path.as_str()).is_some_and(|n| *n <= 16 << 20) {
            return Err(ParadoxError::NotFound(format!("{} is missing", c.path)));
        }
        let listed: Vec<Listed> = serde_json::from_slice(&vfs.read_all(&c.path)?)?;
        let known = |l: &Listed| c.under.iter().any(|u| l.path.starts_with(u.as_str())) && sizes.get(l.path.as_str()) == Some(&l.size);
        if let Some(l) = listed.iter().find(|l| !known(l)) {
            return refuse(format!("{} lists {}, which isn't there", c.path, l.path));
        }
        assets.insert(c.path.clone());
    }
    let (mut free, mut free_bytes) = (0, 0);
    let mut look: Vec<(&str, u64, &str)> = Vec::with_capacity(files.len());
    for f in files {
        if let Some(Need(hash, size)) = needs.files.get(&f.path) {
            if f.size != *size {
                return refuse(format!("{} is not the one {} needs", f.path, needs.title));
            }
            look.push((&f.path, f.size, hash));
        } else if assets.contains(&f.path) {
            // Pictures, sounds and words, all there and of the right size.
        } else if needs.free(&f.path).is_some_and(|r| f.size <= r.most) {
            free += 1;
            free_bytes += f.size;
        } else {
            return refuse(format!("{} does not belong to {}", f.path, needs.title));
        }
    }
    if free > FREE_FILES || free_bytes > FREE_BYTES {
        return refuse("there are too many settings in it".into());
    }
    let there: std::collections::HashSet<&str> = look.iter().map(|l| l.0).collect();
    let missing: Vec<&String> = needs.files.keys().filter(|k| !there.contains(k.as_str()) && !needs.may_miss(k)).collect();
    if let Some(first) = missing.first() {
        return Err(ParadoxError::NotFound(format!("{} of {} files are missing, such as {first}", missing.len(), needs.files.len())));
    }

    if let Some(path) = differing(&vfs, &look, progress, cancel)?.first() {
        return refuse(format!("{path} is not the one {} needs", needs.title));
    }
    Ok(root)
}

/// Reads every file of `look` (path, size, hash) once, on up to four threads. Gives back those that are others.
fn differing(vfs: &ParadoxVfs, look: &[(&str, u64, &str)], progress: Progress, cancel: &AtomicBool) -> Result<Vec<String>> {
    let (total, done, next) = (look.iter().map(|l| l.1).sum::<u64>(), AtomicU64::new(0), AtomicUsize::new(0));
    let (stop, other): (Mutex<Option<ParadoxError>>, Mutex<Vec<String>>) = Default::default();
    let threads = std::thread::available_parallelism().map_or(2, |n| n.get()).clamp(1, 4);
    std::thread::scope(|s| {
        for _ in 0..threads {
            s.spawn(|| {
                let mut buf = vec![0u8; 1 << 20];
                while stop.lock().unwrap().is_none() {
                    let Some(&(path, size, hash)) = look.get(next.fetch_add(1, Ordering::Relaxed)) else { break };
                    let mut one = || -> Result<()> {
                        let mut h = blake3::Hasher::new();
                        let handle = vfs.open_read(path)?;
                        let mut at = 0;
                        while at < size {
                            if cancel.load(Ordering::Relaxed) {
                                return Err(ParadoxError::InvalidPath("cancelled".into()));
                            }
                            let n = vfs.pread(handle, at, &mut buf)?;
                            if n == 0 {
                                break;
                            }
                            h.update(&buf[..n]);
                            at += n as u64;
                            progress(done.fetch_add(n as u64, Ordering::Relaxed) + n as u64, total);
                        }
                        vfs.close(handle)?;
                        if at != size || h.finalize().to_hex().as_str() != hash {
                            other.lock().unwrap().push(path.to_string());
                        }
                        Ok(())
                    };
                    if let Err(e) = one() {
                        stop.lock().unwrap().get_or_insert(e);
                    }
                }
            });
        }
    });
    match stop.into_inner().unwrap() {
        Some(e) => Err(e),
        None => Ok(other.into_inner().unwrap()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::packer::{pack_directory, PackOptions};
    use std::fs;

    fn write(dir: &Path, files: &[(&str, &[u8])]) {
        for (p, b) in files {
            fs::create_dir_all(dir.join(p).parent().unwrap()).unwrap();
            fs::write(dir.join(p), b).unwrap();
        }
    }

    fn data(work: &Path, name: &str, game: &str, files: &[(&str, &[u8])]) -> std::path::PathBuf {
        let dir = work.join(name);
        write(&dir, files);
        let out = work.join(format!("{name}.paradox"));
        let o = PackOptions { kind_override: Some(PackKind::Data), id_override: Some(format!("{game}.data")), target_game: Some(game.into()), ..Default::default() };
        pack_directory(&dir, &out, &o).unwrap();
        out
    }

    #[test]
    fn only_the_files_of_the_list_are_taken() {
        let work = tempfile::tempdir().unwrap();
        let jar = vec![7u8; 300_000];
        let need = |b: &[u8]| Need(blake3::hash(b).to_hex().to_string(), b.len() as u64);
        let needs = Needs {
            v: 1,
            game: "craft".into(),
            title: "Craft 1".into(),
            files: [("mods/a.jar".to_string(), need(&jar)), ("scripts/run.js".to_string(), need(b"go()")), ("extra/a.zip".to_string(), need(b"zz"))].into(),
            optional: vec!["extra/".into()],
            free: vec![Free { under: "config/".into(), kinds: vec!["toml".into(), "js".into()], most: 50, not: vec!["crash_*".into()] }],
            ..Default::default()
        };
        let game = work.path().join("game");
        write(&game, &[
            ("port.json", br#"{"id":"craft","title":"Craft","requires_copy":{"list":"needs.json","title":"Craft 1"}}"#),
            ("needs.json", &serde_json::to_vec(&needs).unwrap()),
        ]);
        let pack = work.path().join("craft.paradox");
        pack_directory(&game, &pack, &PackOptions::default()).unwrap();
        let no = AtomicBool::new(false);
        let seen = AtomicU64::new(0);
        let try_it = |d: &Path| check(&pack, None, d, &|n, _| { seen.fetch_max(n, Ordering::Relaxed); }, &no);
        let say = |r: Result<[u8; 32]>| r.unwrap_err().to_string();

        let good = data(work.path(), "good", "craft", &[("mods/a.jar", &jar), ("scripts/run.js", b"go()"), ("config/x/a.toml", b"fast=true")]);
        assert_eq!(try_it(&good).unwrap(), pack_root(&good).unwrap());
        assert_eq!(seen.load(Ordering::Relaxed), needs.bytes() - 2, "extra/ may be missing");
        assert!(say(try_it(&data(work.path(), "extra", "craft", &[("mods/a.jar", &jar), ("scripts/run.js", b"go()"), ("extra/a.zip", b"zy")]))).contains("extra/a.zip is not the one"));
        let mut changed = jar.clone();
        changed[200_000] = 8;
        assert!(say(try_it(&data(work.path(), "changed", "craft", &[("mods/a.jar", &changed), ("scripts/run.js", b"go()")]))).contains("mods/a.jar is not the one Craft 1 needs"));
        assert!(say(try_it(&data(work.path(), "more", "craft", &[("mods/a.jar", &jar), ("scripts/run.js", b"go()"), ("mods/b.jar", b"x")]))).contains("mods/b.jar does not belong"));
        // Something that runs is never free, whatever the list says, and settings are small.
        assert!(say(try_it(&data(work.path(), "runs", "craft", &[("mods/a.jar", &jar), ("scripts/run.js", b"go()"), ("config/x.js", b"x")]))).contains("config/x.js does not belong"));
        assert!(say(try_it(&data(work.path(), "large", "craft", &[("mods/a.jar", &jar), ("scripts/run.js", b"go()"), ("config/x.toml", &[b'x'; 51])]))).contains("does not belong"));
        assert!(say(try_it(&data(work.path(), "less", "craft", &[("scripts/run.js", b"go()")]))).contains("1 of 3 files are missing, such as mods/a.jar"));
        assert!(say(try_it(&data(work.path(), "other", "other", &[("mods/a.jar", &jar)]))).contains("not made for Craft 1"));
        assert!(needs.free("config/crash_assistant/a.toml").is_none() && needs.free("config/crash.toml").is_some());
        // Minecraft's own files follow the player's index: all of them, and no others.
        let sha = "ab".repeat(20);
        let with = Needs { assets: vec![Assets { index: "assets/i.json".into(), objects: "assets/o/".into(), most: 9 }], ..needs.clone() };
        fs::write(game.join("needs.json"), serde_json::to_vec(&with).unwrap()).unwrap();
        fs::remove_file(&pack).unwrap();
        pack_directory(&game, &pack, &PackOptions::default()).unwrap();
        let index = format!(r#"{{"objects":{{"lang/en.json":{{"hash":"{sha}","size":3}}}}}}"#);
        let both: [(&str, &[u8]); 3] = [("mods/a.jar", &jar), ("scripts/run.js", b"go()"), ("assets/i.json", index.as_bytes())];
        let one = format!("assets/o/ab/{sha}");
        let two = format!("assets/o/ab/{}", "ab".repeat(19) + "ac");
        assert!(try_it(&data(work.path(), "assets", "craft", &[&both[..], &[(&one, b"abc")]].concat())).is_ok());
        assert!(say(try_it(&data(work.path(), "gone", "craft", &both))).contains("1 of Minecraft's own files are missing"));
        assert!(say(try_it(&data(work.path(), "extra2", "craft", &[&both[..], &[(&one, b"abc"), (&two, b"abc")]].concat()))).contains("does not belong"));
        no.store(true, Ordering::Relaxed);
        assert!(say(try_it(&work.path().join("assets.paradox"))).contains("cancelled"));
    }
}
