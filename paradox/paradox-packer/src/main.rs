// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! paradox-packer: see lib.rs.
//!
//! - `credits <folder of the game> <out> [--only <folder of mods>] [--fetch]`  who made its mods, for the page in the launcher
//! - `make <recipe> <finished game folder> <copy> <out>`  splits a port into what is ours and a list of the rest
//! - `check <game.paradox> <data.paradox>`  what the launcher does before it takes a copy
//! - `list <game.paradox>`  whether Paradox Packer knows the list in this pack (publish.ps1 asks before either of them goes out)
//! - `pack <needs.json> <copy> <out>`  a player's copy as one file for the phone
//! - `reach <game pack>`                do the makers of its files offer them where the pack says so?

use std::path::{Path, PathBuf};
use std::process::ExitCode;

use paradox_packer::{credits, fetch, gather, make};

// The same lists as in the program for players (build.rs).
include!(concat!(env!("OUT_DIR"), "/lists.rs"));

fn main() -> ExitCode {
    let a: Vec<String> = std::env::args().skip(1).collect();
    let words: Vec<&str> = a.iter().map(String::as_str).collect();
    let done = match words.as_slice() {
        ["credits", game, out, rest @ ..] => {
            let only = rest.iter().position(|w| *w == "--only").and_then(|i| rest.get(i + 1)).map(|p| Path::new(*p));
            make_credits(Path::new(game), Path::new(out), only, rest.contains(&"--fetch"))
        }
        ["make", recipe, stage, copy, out, rest @ ..] => split(Path::new(recipe), Path::new(stage), Path::new(copy), Path::new(out), rest.iter().position(|w| *w == "--credits").and_then(|i| rest.get(i + 1)).map(|p| Path::new(*p))),
        ["check", pack, data] => check(Path::new(pack), Path::new(data)),
        ["part", whole, pack] => part(Path::new(whole), Path::new(pack)),
        ["list", pack] => same_list(Path::new(pack)),
        ["reach", pack] => reach(Path::new(pack)),
        ["pack", list, copy, out] => pack(Path::new(list), Path::new(copy), Path::new(out)),
        _ => Err("credits <folder of the game> <out> [--only <folder of mods>] [--fetch]\nmake <recipe> <finished game folder> <a player's copy> <out> [--credits <folder>]\npack <needs.json> <a player's copy> <out.data.paradox>\nreach <game pack>".into()),
    };
    match done {
        Ok(()) => ExitCode::SUCCESS,
        Err(why) => { eprintln!("{why}"); ExitCode::FAILURE }
    }
}

/// The folder is one of CurseForge, or has only a folder `mods`.
fn make_credits(game: &Path, out: &Path, only: Option<&Path>, pictures: bool) -> Result<(), String> {
    let mut jars: Vec<PathBuf> = std::fs::read_dir(game.join("mods")).map_err(|e| format!("{}: {e}", game.display()))?.flatten().map(|e| e.path()).filter(|p| p.extension().is_some_and(|x| x == "jar"))
        .filter(|p| only.is_none_or(|o| o.join(p.file_name().unwrap_or_default()).is_file())).collect();
    jars.sort();
    let shop = match std::fs::read(game.join("minecraftinstance.json")) { Ok(b) => credits::shop(&b)?, Err(_) => credits::Shop::new() };
    let mut made = credits::read(&jars, &shop, &credits::Known::new(), &[])?;
    let own = made.pictures.len();
    if pictures {
        for (id, bytes) in fetch::all(&made.elsewhere.clone(), fetch::PICTURE, std::time::Duration::from_secs(15)) { made.picture(&id, &bytes); }
    }
    credits::write(&made, out).map_err(|e| e.to_string())?;
    println!("{} mods, {own} with a picture of their own, {} fetched, {} KB", made.list.len(), made.pictures.len() - own, made.pictures.iter().map(|p| p.1.len()).sum::<usize>() / 1024);
    for u in &made.unknown { println!("nobody named: {u}"); }
    Ok(())
}

/// A port: what is ours, and the list of everything else.
fn split(recipe: &Path, stage: &Path, copy: &Path, out: &Path, credits: Option<&Path>) -> Result<(), String> {
    let r: make::Recipe = serde_json::from_slice(&std::fs::read(recipe).map_err(|e| e.to_string())?).map_err(|e| format!("{}: {e}", recipe.display()))?;
    let older = r.older.iter().map(|o| { let o = recipe.parent().unwrap_or(Path::new(".")).join(o); std::fs::read(&o).map_err(|e| e.to_string()).and_then(|b| paradox_core::needs::Needs::parse(&b).map_err(|e| e.to_string())).map_err(|e| format!("{}: {e}", o.display())) }).collect::<Result<Vec<_>, _>>()?;
    let m = make::make(&r, &older, stage, copy, credits, out)?;
    for (title, bytes) in &m.follows { println!("players with {title} get {} MB from the makers and bring nothing", bytes.div_ceil(1 << 20)); }
    println!("{} files are ours, {} are on the list ({} MB), {} are settings of the player, {} left out", m.ours, m.listed, m.bytes >> 20, m.free, m.left);
    Ok(())
}

fn pack(list: &Path, copy: &Path, out: &Path) -> Result<(), String> {
    let needs = paradox_core::needs::Needs::parse(&std::fs::read(list).map_err(|e| e.to_string())?).map_err(|e| e.to_string())?;
    let folders = gather::folders(&needs, Some(copy)).ok_or_else(|| format!("{} is not a copy of {}", copy.display(), needs.title))?;
    let (no, start) = (std::sync::atomic::AtomicBool::new(false), std::time::Instant::now());
    let look = gather::look(&needs, &folders, &|_, _| {}, &no)?;
    println!("looked in {:.1} s: {} files, {} settings, {} missing, {} different", start.elapsed().as_secs_f32(), look.there.len(), look.free.len(), look.missing.len(), look.other.len());
    if !look.complete() {
        return Err(look.missing.iter().map(|m| format!("missing: {m}")).chain(look.other.iter().map(|o| format!("different: {o}"))).take(40).collect::<Vec<_>>().join("\n"));
    }
    let size = gather::pack(&needs, &look, out, &|_, _| {}, &no)?;
    println!("packed {} MB into {} MB, {:.0} s in all", look.bytes() >> 20, size >> 20, start.elapsed().as_secs_f32());
    Ok(())
}

/// What a launcher does when a complete game or an older copy is renewed: only the player's part stays in the file, and what it lacks comes from
/// the makers. For trying it on a COPY of one.
fn part(whole: &Path, game: &Path) -> Result<(), String> {
    let start = std::time::Instant::now();
    let no = std::sync::atomic::AtomicBool::new(false);
    let (_, meta) = paradox_core::ParadoxVfs::read_quick_meta(game).map_err(|e| e.to_string())?;
    if let Some(d) = &meta.requires_disc {
        let s = |k: &str| d[k].as_str().unwrap_or_default().to_string();
        let spec = paradox_core::disc::DataPackSpec { game: meta.id.clone(), title: meta.title.clone(), disc_id: s("id"), dol_sha256: s("dol_sha256"), prefix: s("prefix") };
        paradox_core::part::keep_data(whole, &paradox_core::part::Wants::Disc(&spec), &|_, _| {}, &no).map_err(|e| e.to_string())?;
        println!("only what is on the disc is left, {:.1} s", start.elapsed().as_secs_f32());
        return Ok(());
    }
    let lacks = paradox_core::needs::gap(game, None, whole).map_err(|e| e.to_string())?;
    let what: Vec<(String, String)> = lacks.iter().filter_map(|l| Some((l.blake3.clone(), l.at.clone()?))).collect();
    let brought = whole.with_extension("brought");
    std::fs::create_dir_all(&brought).map_err(|e| e.to_string())?;
    let most = lacks.iter().map(|l| l.size + 1).max().unwrap_or(0);
    for (hash, bytes) in fetch::all(&what, most, std::time::Duration::from_secs(300)) { std::fs::write(brought.join(hash), bytes).map_err(|e| e.to_string())?; }
    println!("{} files are missing or others, the makers offer {} of them, {} came, {:.1} s", lacks.len(), what.len(), std::fs::read_dir(&brought).map_or(0, |d| d.count()), start.elapsed().as_secs_f32());
    let (needs, ours) = paradox_core::part::Wants::of_copy(game).map_err(|e| e.to_string())?;
    let kept = paradox_core::part::keep_data(whole, &paradox_core::part::Wants::Copy(&needs, &ours, Some(&brought)), &|_, _| {}, &no);
    std::fs::remove_dir_all(&brought).map_err(|e| e.to_string())?;
    kept.map_err(|e| e.to_string())?;
    println!("only the player's part is left, {:.1} s", start.elapsed().as_secs_f32());
    check(game, whole)
}

/// Loads everything the makers are said to offer for this game, and compares it with the list. Before a pack goes out.
fn reach(pack: &Path) -> Result<(), String> {
    let (needs, sources) = paradox_core::needs::Needs::with_sources(pack, None).map_err(|e| e.to_string())?;
    let all: Vec<_> = needs.lacks(&Default::default(), &Default::default(), &sources).into_iter().filter_map(|l| l.at.clone().map(|at| (l, at))).collect();
    if sources.is_empty() { println!("it names no places"); return Ok(()); }
    let what: Vec<(String, String)> = all.iter().map(|(l, at)| (l.path.clone(), at.clone())).collect();
    let most = all.iter().map(|(l, _)| l.size + 1).max().unwrap_or(0);
    let came: std::collections::HashMap<String, Vec<u8>> = fetch::all(&what, most, std::time::Duration::from_secs(300)).into_iter().collect();
    let bad: Vec<&str> = all.iter().filter(|(l, _)| came.get(&l.path).is_none_or(|b| blake3::hash(b).to_hex().as_str() != l.blake3)).map(|(l, _)| l.path.as_str()).collect();
    let unused: Vec<&str> = sources.iter().filter(|s| !all.iter().any(|(_, at)| at.starts_with(&s.at))).map(|s| s.to.as_str()).collect();
    if !bad.is_empty() || !unused.is_empty() { return Err(format!("not there or others: {}\naddresses for nothing on the list: {}", bad.join(", "), unused.join(", "))); }
    println!("all {} files are there and right, {} KB", all.len(), all.iter().map(|(l, _)| l.size).sum::<u64>() >> 10);
    Ok(())
}

fn check(pack: &Path, data: &Path) -> Result<(), String> {
    let start = std::time::Instant::now();
    let root = paradox_core::needs::check(pack, None, data, &|_, _| {}, &std::sync::atomic::AtomicBool::new(false)).map_err(|e| e.to_string())?;
    println!("it fits, checked in {:.1} s, {}", start.elapsed().as_secs_f32(), root.iter().map(|b| format!("{b:02x}")).collect::<String>());
    same_list(pack)
}

/// The player's file is made by Paradox Packer, not by us. With another list in it the pack would refuse that file, or miss something in it.
fn same_list(pack: &Path) -> Result<(), String> {
    use paradox_core::{format::PackKind, needs::Needs, vfs::ParadoxVfs};
    let meta = ParadoxVfs::mount(pack, None, 8 << 20).map_err(|e| e.to_string())?.quick_meta().clone();
    if meta.kind != PackKind::Game || meta.requires_copy.is_none() {
        println!("no player's copy, so no list");
        return Ok(());
    }
    let list = Needs::of(pack, None).map_err(|e| e.to_string())?;
    if !LISTS.iter().any(|l| Needs::parse(l).is_ok_and(|n| n == list)) {
        return Err(format!("Paradox Packer has another list for {}. Copy needs.json to paradox-packer/lists/<game>.json and build it again.", list.title));
    }
    println!("Paradox Packer has the same list");
    Ok(())
}
