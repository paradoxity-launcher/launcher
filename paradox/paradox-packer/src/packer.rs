// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! What players start: Paradox Packer. The commands for people who make ports are in main.rs.
#![cfg_attr(all(windows, not(debug_assertions)), windows_subsystem = "windows")]

use paradox_core::needs::Needs;
use std::path::PathBuf;

// The lists of the games this version knows (`lists/<game>.json`, made by `paradox-packer make`).
include!(concat!(env!("OUT_DIR"), "/lists.rs"));

fn main() {
    let words: Vec<String> = std::env::args().skip(1).collect();
    let after = |w: &str| words.iter().position(|x| x == w).and_then(|i| words.get(i + 1)).map(PathBuf::from);
    let list = after("--list").and_then(|p| std::fs::read(p).ok()).or_else(|| LISTS.first().map(|l| l.to_vec()));
    let home = std::env::var_os(if cfg!(windows) { "USERPROFILE" } else { "HOME" }).map(PathBuf::from).unwrap_or_default();
    let folder = after("--into").unwrap_or_else(|| Some(home.join("Downloads")).filter(|d| d.is_dir()).unwrap_or(home));
    let Some(needs) = list.and_then(|l| Needs::parse(&l).ok()) else { eprintln!("This version of Paradox Packer knows no game."); std::process::exit(1) };
    if let Err(why) = paradox_packer::page::run(needs, folder, words.iter().any(|w| w == "--quiet")) {
        eprintln!("{why}");
        std::process::exit(1);
    }
}
