// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! `paradox` is part of the kit that makers of games get. Once a day it looks whether a newer kit is there, and says so.
//! It changes nothing: the kit lies in a private project and comes with `git pull`.

use std::io::Read;
use std::path::PathBuf;
use std::sync::Arc;
use std::time::{Duration, SystemTime};

use paradox_core::trust::{self, LISTS, LIST_KEY};

const HAVE: &str = env!("CARGO_PKG_VERSION");

/// Where it stands on which day it looked. Without such a place it never looks, or it would do so every time.
fn note() -> Option<PathBuf> {
    let at = std::env::var_os("LOCALAPPDATA").map(PathBuf::from).or_else(|| Some(PathBuf::from(std::env::var_os("HOME")?).join(".cache")))?.join("Paradox");
    std::fs::create_dir_all(&at).ok()?;
    Some(at.join("kit-looked.txt"))
}

fn list(url: &str) -> Option<Vec<u8>> {
    let tls = native_tls::TlsConnector::new().ok()?;
    let agent = ureq::AgentBuilder::new().tls_connector(Arc::new(tls)).https_only(!cfg!(debug_assertions)).timeout(Duration::from_secs(4)).user_agent("Paradox").build();
    let mut all = vec![];
    agent.get(url).call().ok()?.into_reader().take(8 << 20).read_to_end(&mut all).ok()?;
    Some(all)
}

/// After packing and checking. A few seconds at most, once a day, and silent without internet.
pub fn hint() {
    // A build of our own, out of its source, isn't a kit.
    let ours = std::env::current_exe().map_or(true, |me| me.components().any(|c| c.as_os_str() == "target"));
    if LIST_KEY.is_empty() || ours { return; }
    let day = SystemTime::now().duration_since(SystemTime::UNIX_EPOCH).map_or(0, |d| d.as_secs() / 86_400).to_string();
    let Some(note) = note() else { return };
    if std::fs::read_to_string(&note).is_ok_and(|d| d == day) || std::fs::write(&note, &day).is_err() { return; }
    let new = LISTS.split([',', ' ', ';']).filter(|u| trust::may_load(u)).find_map(list).and_then(|l| trust::newer(&l, LIST_KEY, "kit", HAVE));
    if let Some(new) = new {
        eprintln!("\nThere is a newer kit: {} (this one is {HAVE}). In its folder: git pull", new.version);
    }
}
