// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! Small files from the internet, for what the player's own copy leaves out, and a look whether the makers of a game still offer theirs.

use std::io::Read;
use std::sync::Arc;
use std::time::Duration;

use rayon::prelude::*;

/// Enough for a picture.
pub const PICTURE: u64 = 4 << 20;

/// Fetches all of them, a few at a time. One that doesn't come is left out: the page then shows a letter.
pub fn all(what: &[(String, String)], most: u64, wait: Duration) -> Vec<(String, Vec<u8>)> {
    let Ok(tls) = native_tls::TlsConnector::new() else { return Vec::new() };
    let agent = ureq::AgentBuilder::new().tls_connector(Arc::new(tls)).timeout(wait).user_agent("paradox-packer").build();
    let Ok(few) = rayon::ThreadPoolBuilder::new().num_threads(6).build() else { return Vec::new() };
    few.install(|| what.par_iter().filter_map(|(id, url)| one(&agent, url, most).map(|b| (id.clone(), b))).collect())
}

fn one(agent: &ureq::Agent, url: &str, most: u64) -> Option<Vec<u8>> {
    let mut b = Vec::new();
    agent.get(url).call().ok()?.into_reader().take(most).read_to_end(&mut b).ok()?;
    Some(b)
}
