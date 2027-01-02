// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! For whoever makes a port: splits a finished game folder into what is ours and the list of everything else (the kit's docs/GAME.md).

use crate::gather::{folders, Folders};
use paradox_core::needs::{Assets, Contents, Edit, Free, Listed, Need, Needs, Place, Source, SOURCES};
use serde::Deserialize;
use std::collections::BTreeMap;
use std::path::{Path, PathBuf};

/// `recipes/<game>.json`.
#[derive(Deserialize)]
pub struct Recipe {
    pub game: String,
    pub title: String,
    /// Where players get Paradox Packer.
    #[serde(default)]
    pub page: String,
    /// What we made or may hand out: paths, `folder/`, or a start with `*` at the end. Only this gets into our pack.
    pub ours: Vec<String>,
    /// Made while playing. Nobody needs it.
    #[serde(default)]
    pub leave: Vec<String>,
    pub from: Vec<Place>,
    #[serde(default)]
    pub assets: Vec<Assets>,
    #[serde(default)]
    pub contents: Option<Contents>,
    #[serde(default)]
    pub optional: Vec<String>,
    #[serde(default)]
    pub free: Vec<Free>,
    #[serde(default)]
    pub edits: Vec<Edit>,
    /// Where the makers of these files offer them themselves, always the very version on the list. What a player's copy lacks comes from there.
    #[serde(default)]
    pub sources: Vec<Source>,
    /// The lists (`needs.json`) of earlier versions, beside the recipe. A player with one of those gets the rest from [`Self::sources`],
    /// if all of it is offered there, and isn't asked for another copy.
    #[serde(default)]
    pub older: Vec<PathBuf>,
    /// What the launcher has to know about this game beside its own `port.json`.
    #[serde(default)]
    pub port: serde_json::Map<String, serde_json::Value>,
    /// The entry `credits` of `port.json`. It is only written when there is a list of the names.
    #[serde(default)]
    pub credits: Option<serde_json::Value>,
}

fn named(list: &[String], path: &str) -> bool {
    list.iter().any(|l| match l.strip_suffix('*') { Some(start) => path.starts_with(start), None => path == l || l.ends_with('/') && path.starts_with(l.as_str()) })
}

pub struct Made { pub ours: usize, pub listed: usize, pub free: usize, pub left: usize, pub bytes: u64, pub follows: BTreeMap<String, u64> }

/// Which earlier versions a launcher can renew by itself, by their titles, and how much it loads from the makers for that.
fn follows(needs: &Needs, older: &[Needs], sources: &[Source]) -> BTreeMap<String, u64> {
    older.iter().filter(|o| o.title != needs.title && o.assets == needs.assets).filter_map(|o| {
        let has = o.files.iter().map(|(p, n)| (p.as_str(), n.1)).collect();
        let lacks = needs.lacks(&has, &o.files.iter().map(|(p, n)| (p.clone(), n.0.clone())).collect(), sources);
        lacks.iter().all(|l| l.at.is_some() || !l.must).then(|| (o.title.clone(), lacks.iter().filter(|l| l.at.is_some()).map(|l| l.size).sum()))
    }).collect()
}

/// Writes our part of `stage` to the new folder `out`, with `needs.json` in it. A file nobody can place stops it:
/// what belongs to others must never get into our pack by mistake. `credits` is another folder with `list.json`, the names of the
/// mods and their makers, than the one in `stage`.
pub fn make(recipe: &Recipe, older: &[Needs], stage: &Path, copy: &Path, credits: Option<&Path>, out: &Path) -> Result<Made, String> {
    let say = |p: &Path| { let p = p.display().to_string(); move |e: std::io::Error| format!("{p}: {e}") };
    if out.exists() {
        return Err(format!("{} is there already", out.display()));
    }
    let mut needs = Needs { v: 1, game: recipe.game.clone(), title: recipe.title.clone(), from: recipe.from.clone(), free: recipe.free.clone(), edits: recipe.edits.clone(), optional: recipe.optional.clone(), assets: recipe.assets.clone(), ..Default::default() };
    let mut all: Vec<(String, PathBuf)> = walkdir::WalkDir::new(stage).sort_by_file_name().into_iter().flatten().filter(|e| e.file_type().is_file())
        .map(|e| (e.path().strip_prefix(stage).unwrap_or(e.path()).to_string_lossy().replace('\\', "/"), e.into_path())).collect();
    // The names of the mods are enough to find the copy.
    needs.files = all.iter().filter(|(p, _)| p.starts_with("instance/mods/") && !named(&recipe.ours, p)).map(|(p, _)| (p.clone(), Need(String::new(), 0))).collect();
    let places: Folders = folders(&needs, Some(copy)).ok_or("this folder is not a copy of that game")?;
    needs.files.clear();
    let (mut ours, mut free, mut left, mut bytes, mut lost) = (Vec::new(), 0, 0, 0u64, Vec::new());
    for (path, file) in all.drain(..) {
        if named(&recipe.ours, &path) { ours.push((path, file)); continue; }
        if named(&recipe.leave, &path) { left += 1; continue; }
        if needs.free(&path).is_some() { free += 1; continue; }
        if recipe.assets.iter().any(|a| path == a.index || path.starts_with(&a.objects)) { bytes += file.metadata().map_or(0, |m| m.len()); continue; }
        let mine = std::fs::read(&file).map_err(say(&file))?;
        let place = recipe.from.iter().find(|p| path.starts_with(&p.to));
        let same = place.into_iter().flat_map(|p| places.get(&p.folder).into_iter().flatten().map(|f| f.join(format!("{}{}", p.at, &path[p.to.len()..])))).any(|f| std::fs::read(f).is_ok_and(|b| b == mine));
        if same { bytes += mine.len() as u64; needs.files.insert(path, Need(blake3::hash(&mine).to_hex().to_string(), mine.len() as u64)); } else { lost.push(path); }
    }
    if !lost.is_empty() {
        return Err(format!("{} files are neither ours nor in the copy, such as:\n  {}", lost.len(), lost.iter().take(30).cloned().collect::<Vec<_>>().join("\n  ")));
    }
    needs.contents = recipe.contents.clone();
    let mut own = Vec::new();
    if let Some(c) = &needs.contents {
        ours.retain(|(p, _)| *p != c.path && *p != c.own);
        for (path, file) in ours.iter().filter(|(p, _)| c.under.iter().any(|u| p.starts_with(u.as_str()))) {
            let b = std::fs::read(file).map_err(say(file))?;
            own.push(Listed { path: path.clone(), size: b.len() as u64, blake3: blake3::hash(&b).to_hex().to_string() });
        }
        if c.own.is_empty() && !own.is_empty() {
            return Err("\"contents\" in the recipe doesn't say where the list of our own files goes (\"own\")".into());
        }
    }
    for (path, file) in &ours {
        let to = out.join(path);
        std::fs::create_dir_all(to.parent().unwrap_or(out)).map_err(say(&to))?;
        std::fs::copy(file, &to).map_err(say(file))?;
    }
    // Not in needs.json: that one stays the same as long as the game does, and with it every copy that players have made.
    if let Some(c) = needs.contents.as_ref().filter(|c| !c.own.is_empty()) {
        let to = out.join(&c.own);
        std::fs::create_dir_all(to.parent().unwrap_or(out)).map_err(say(&to))?;
        std::fs::write(&to, serde_json::to_vec(&own).map_err(|e| e.to_string())?).map_err(say(&to))?;
    }
    let list = serde_json::to_vec(&needs).map_err(|e| e.to_string())?;
    std::fs::write(out.join("needs.json"), &list).map_err(say(out))?;
    let about = out.join("port.json");
    let mut port: serde_json::Value = serde_json::from_slice(&std::fs::read(&about).map_err(say(&about))?).map_err(|e| format!("port.json: {e}"))?;
    if port["id"] != recipe.game.as_str() {
        return Err(format!("port.json is of {}, the recipe of {}", port["id"], recipe.game));
    }
    port["requires_copy"] = serde_json::json!({ "list": "needs.json", "of": blake3::hash(&list).to_hex().to_string(), "title": recipe.title, "bytes": bytes, "page": recipe.page });
    let follows = follows(&needs, older, &recipe.sources);
    if !recipe.sources.is_empty() {
        std::fs::write(out.join(SOURCES), serde_json::to_vec(&recipe.sources).map_err(|e| e.to_string())?).map_err(say(out))?;
        if !follows.is_empty() { port["requires_copy"]["follows"] = serde_json::json!(follows); }
    }
    for (name, value) in &recipe.port { port[name.as_str()] = value.clone(); }
    // Only the names. The pictures belong to the makers of the mods and come out of the player's own copy.
    let names = credits.unwrap_or(&stage.join("credits")).join("list.json");
    if names.is_file() {
        if let Some(c) = &recipe.credits { port["credits"] = c.clone(); }
        let to = out.join("credits");
        std::fs::create_dir_all(&to).map_err(say(&to))?;
        std::fs::copy(&names, to.join("list.json")).map_err(say(&names))?;
    } else if credits.is_some() {
        return Err(format!("{} is not there", names.display()));
    }
    std::fs::write(&about, serde_json::to_vec_pretty(&port).map_err(|e| e.to_string())?).map_err(say(&about))?;
    Ok(Made { ours: ours.len(), listed: needs.files.len(), free, left, bytes, follows })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nothing_of_others_gets_into_our_part() {
        let work = tempfile::tempdir().unwrap();
        let write = |p: &str, b: &[u8]| { let p = work.path().join(p); std::fs::create_dir_all(p.parent().unwrap()).unwrap(); std::fs::write(p, b).unwrap() };
        for (p, b) in [("port.json", &br#"{"id":"craft","title":"Craft"}"#[..]), ("lib/game.so", b"ours"), ("instance/mods/a.jar", b"aaa"), ("instance/mods/b.jar", b"bbb"), ("credits/list.json", b"[]"), ("credits/a.webp", b"their picture")] {
            write(&format!("stage/{p}"), b);
        }
        for (p, b) in [("a", b"aaa"), ("b", b"bbb")] { write(&format!("copy/Instances/Craft/mods/{p}.jar"), b); }
        let recipe = |leave: &str| serde_json::from_str::<Recipe>(&format!(r#"{{"game":"craft","title":"Craft 1","ours":["port.json","lib/"],"leave":[{leave}],
            "from":[{{"to":"instance/","folder":"instance","at":""}}],"credits":{{"folder":"credits"}}}}"#)).unwrap();
        let (stage, copy, out) = (work.path().join("stage"), work.path().join("copy"), work.path().join("out"));
        // A file nobody can place stops it.
        assert!(make(&recipe(""), &[], &stage, &copy, None, &out).err().is_some_and(|e| e.contains("credits/a.webp")) && !out.exists());
        let made = make(&recipe(r#""credits/""#), &[], &stage, &copy, None, &out).unwrap();
        assert_eq!((made.ours, made.listed, made.left), (2, 2, 2));
        let mut all: Vec<String> = walkdir::WalkDir::new(&out).into_iter().flatten().filter(|e| e.file_type().is_file()).map(|e| e.path().strip_prefix(&out).unwrap().to_string_lossy().replace('\\', "/")).collect();
        all.sort();
        assert_eq!(all, ["credits/list.json", "lib/game.so", "needs.json", "port.json"]);
        assert!(std::fs::read_to_string(out.join("port.json")).unwrap().contains("credits"));
    }

    /// Whoever has an earlier version is only asked for a new copy when nobody offers what is new.
    #[test]
    fn earlier_versions_can_follow() {
        let needs = |title: &str, files: &[(&str, &str, u64)]| Needs { title: title.into(), files: files.iter().map(|f| (f.0.to_string(), Need(f.1.into(), f.2))).collect(), optional: vec!["art/".into()], ..Default::default() };
        let new = needs("Craft 3", &[("a", "1", 10), ("b", "new", 20), ("c", "3", 30), ("art/x", "4", 5), ("art/y", "5", 7)]);
        let older = [needs("Craft 2", &[("a", "1", 10), ("b", "old", 20), ("c", "3", 30)]), needs("Craft 1", &[("a", "1", 10), ("b", "new", 20), ("c", "other", 30)]), needs("Craft 3", &[])];
        let source = |to: &str| Source { to: to.into(), at: format!("https://maker.example/{to}") };
        assert_eq!(follows(&new, &older, &[source("b"), source("art/x")]), [("Craft 2".to_string(), 25)].into());
        assert!(follows(&new, &older, &[]).is_empty());
    }

    /// A new version of our part leaves the list alone, and with it every copy that players have made.
    #[test]
    fn our_own_files_stand_in_a_list_of_their_own() {
        let work = tempfile::tempdir().unwrap();
        let write = |p: &str, b: &[u8]| { let p = work.path().join(p); std::fs::create_dir_all(p.parent().unwrap()).unwrap(); std::fs::write(p, b).unwrap() };
        for (p, b) in [("stage/port.json", &br#"{"id":"craft","title":"Craft"}"#[..]), ("stage/instance/mods/a.jar", b"aaa"), ("stage/port/all.json", b"[]"), ("copy/Instances/Craft/mods/a.jar", b"aaa")] { write(p, b); }
        let recipe: Recipe = serde_json::from_str(r#"{"game":"craft","title":"Craft 1","ours":["port.json","port/","instance/mods/ours.jar"],
            "from":[{"to":"instance/","folder":"instance","at":""}],"contents":{"path":"port/all.json","own":"port/ours.json","under":["instance/"]},
            "sources":[{"to":"instance/mods/a.jar","at":"https://maker.example/a.jar"}]}"#).unwrap();
        let once = |text: &[u8], name: &str| {
            write("stage/instance/mods/ours.jar", text);
            let out = work.path().join(name);
            make(&recipe, &[], &work.path().join("stage"), &work.path().join("copy"), None, &out).unwrap();
            let own: Vec<Listed> = serde_json::from_slice(&std::fs::read(out.join("port/ours.json")).unwrap()).unwrap();
            assert!(!out.join("port/all.json").exists(), "that one is made from the player's copy");
            assert!(out.join(SOURCES).is_file() && !std::fs::read_to_string(out.join("port.json")).unwrap().contains("sources"), "older launchers see no difference");
            (std::fs::read(out.join("needs.json")).unwrap(), own)
        };
        let (one, two) = (once(b"one", "1"), once(b"newer", "2"));
        assert_eq!(one.0, two.0);
        assert_eq!((one.1.len(), one.1[0].path.as_str(), one.1[0].size, two.1[0].size), (1, "instance/mods/ours.jar", 3, 5));
    }
}
