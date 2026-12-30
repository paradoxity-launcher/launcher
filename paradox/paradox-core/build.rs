// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! Where the signed list lies and which key it is signed with: the two lines the launcher is built with.
//! Everything else in this file is secret and is not looked at.
fn main() {
    let own = "../../android-app/local.properties";
    println!("cargo:rerun-if-changed={own}");
    println!("cargo:rerun-if-changed=build.rs");
    let text = std::fs::read_to_string(own).unwrap_or_default();
    for (line, name) in [("paradox.feed.url=", "PARADOX_LIST"), ("paradox.feed.key=", "PARADOX_LIST_KEY")] {
        // tools/renew_test.py has a list of its own on this PC. Only a developer build listens to that.
        println!("cargo:rerun-if-env-changed={name}_TEST");
        let test = std::env::var(format!("{name}_TEST")).ok().filter(|_| std::env::var("PROFILE").as_deref() == Ok("debug"));
        let said = test.unwrap_or_else(|| text.lines().find_map(|l| l.trim().strip_prefix(line)).unwrap_or_default().replace("\\:", ":").replace("\\=", "=").trim().to_string());
        // An address like https://name.example/updates/ means the feed.json in it, as in the launcher (FeedConfig in Feed.kt).
        let said = if name == "PARADOX_LIST" {
            said.split([',', ' ', ';']).filter(|u| !u.is_empty())
                .map(|u| if u.ends_with(".json") { u.to_string() } else { format!("{}/feed.json", u.trim_end_matches('/')) }).collect::<Vec<_>>().join(" ")
        } else { said };
        println!("cargo:rustc-env={name}={said}");
    }
}
