// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! Puts the lists of all games (`lists/*.json`) into the program.
fn main() {
    println!("cargo:rerun-if-changed=lists");
    let mut lists: Vec<_> = std::fs::read_dir("lists").into_iter().flatten().flatten().map(|e| e.path()).filter(|p| p.extension().is_some_and(|x| x == "json")).collect();
    lists.sort();
    let code: String = lists.iter().map(|p| format!("include_bytes!({:?}), ", std::fs::canonicalize(p).unwrap())).collect();
    std::fs::write(std::path::Path::new(&std::env::var("OUT_DIR").unwrap()).join("lists.rs"), format!("static LISTS: &[&[u8]] = &[{code}];")).unwrap();

    // tools/renew_test.py needs a newer version than this one. Only a developer build can be told so.
    println!("cargo:rerun-if-env-changed=PARADOX_PACKER_VERSION_TEST");
    let test = std::env::var("PARADOX_PACKER_VERSION_TEST").ok().filter(|_| std::env::var("PROFILE").as_deref() == Ok("debug"));
    println!("cargo:rustc-env=PARADOX_PACKER_VERSION={}", test.unwrap_or_else(|| std::env::var("CARGO_PKG_VERSION").unwrap()));
}
