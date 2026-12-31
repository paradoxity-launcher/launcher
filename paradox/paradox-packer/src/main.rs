// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! paradox-packer: see lib.rs.
//!
//! - `credits <folder of the game> <out> [--only <folder of mods>] [--fetch]`  who made its mods, for the page in the launcher
//! - `make <recipe> <finished game folder> <copy> <out>`  splits a port into what is ours and a list of the rest
//! - `check <game.paradox> <data.paradox>`  what the launcher does before it takes a copy
//! - `list <game.paradox>`  whether Paradox Packer knows the list in this pack (publish.ps1 asks before either of them goes out)
//! - `pack <needs.json> <copy> <out>`  a player's copy as one file for the phone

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
        ["list", pack] => same_list(Path::new(pack)),
        ["pack", list, copy, out] => pack(Path::new(list), Path::new(copy), Path::new(out)),
        _ => Err("credits <folder of the game> <out> [--only <folder of mods>] [--fetch]\nmake <recipe> <finished game folder> <a player's copy> <out> [--credits <folder>]\npack <needs.json> <a player's copy> <out.data.paradox>".into()),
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
        for (id, bytes) in fetch::all(&made.elsewhere.clone()) { made.picture(&id, &bytes); }
    }
    credits::write(&made, out).map_err(|e| e.to_string())?;
    println!("{} mods, {own} with a picture of their own, {} fetched, {} KB", made.list.len(), made.pictures.len() - own, made.pictures.iter().map(|p| p.1.len()).sum::<usize>() / 1024);
    for u in &made.unknown { println!("nobody named: {u}"); }
    Ok(())
}

/// A port: what is ours, and the list of everything else.
fn split(recipe: &Path, stage: &Path, copy: &Path, out: &Path, credits: Option<&Path>) -> Result<(), String> {
    let r: make::Recipe = serde_json::from_slice(&std::fs::read(recipe).map_err(|e| e.to_string())?).map_err(|e| format!("{}: {e}", recipe.display()))?;
    let m = make::make(&r, stage, copy, credits, out)?;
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
