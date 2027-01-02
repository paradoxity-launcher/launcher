// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! Update feeds (`paradox feed ...`): publish packs so the Paradoxity Launcher updates them by
//! downloading only what changed.
//!
//! A feed is a folder of static files. Any host that serves files with HTTP range requests can
//! serve it (object storage behind a CDN is the fast, cheap choice):
//!
//! ```text
//! feed.json                      the signed catalog: the only file that changes in place
//! games/<id>/<build>.paradox     the newest pack of each game (older ones are removed)
//! games/<id>/<build>.pidx        its piece index (kept for older builds too, they are small)
//! launcher/<package>/<build>.apk  the launcher itself (`feed publish-apk`), and its .pidx files
//! ```
//!
//! A game's files may also have a folder and an address of their own (`feed publish --home --at`): the signed list names
//! that address. So the list, the launcher and every game can be separate projects, and what happens to one touches no other.
//!
//! `feed.json` carries the catalog (base64) and an ECDSA P-256 / SHA-256 signature over it. The
//! launcher only trusts catalogs signed by the public key built into it, so mirrors and CDNs
//! never need to be trusted, and the key, not a name, is the publisher's identity. The catalog
//! holds game data only: ids, titles, versions, sizes, hashes, paths and release notes.
//!
//! An update: the launcher fetches the new build's piece index, copies every piece it already
//! has from the installed pack, and downloads only the missing byte ranges of the new pack.
//! Pack updates with `paradox pack --base <previous build>` so unchanged content gives
//! identical pieces. An APK is cut at its zip entries, so a launcher update downloads the entries
//! that changed (usually classes.dex) and copies the rest from the installed APK.

use std::collections::{BTreeMap, HashMap};
use std::fs::{self, File};
use std::io::Read;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use base64::engine::general_purpose::STANDARD as B64;
use base64::Engine;
use clap::Subcommand;
use p256::ecdsa::signature::{Signer, Verifier};
use p256::ecdsa::{Signature, SigningKey, VerifyingKey};
use p256::pkcs8::{DecodePrivateKey, DecodePublicKey, EncodePrivateKey, EncodePublicKey, LineEnding};
use paradox_core::{AssetClass, ParadoxVfs};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

use crate::apk;
use crate::pieces::{self, PieceIndex};

pub const FEED_FORMAT: &str = "paradox-feed-1";
pub const FEED_FILE: &str = "feed.json";
const CATALOG_FORMAT: u32 = 1;
/// Catalog kind of the launcher's own APK.
pub const LAUNCHER_KIND: &str = "launcher";

type R<T> = std::result::Result<T, String>;

#[derive(Subcommand)]
pub enum FeedCommand {
    /// Make a publisher key pair. The public key goes into the launcher build; keep the private
    /// key file safe and offline (a lost key means shipping a launcher with a new one)
    Keygen {
        /// Private key file to write (PKCS#8 PEM). The public key is written next to it as .pub
        #[arg(short, long)]
        output: PathBuf,
    },
    /// Create (or re-sign) an empty feed folder, and set its download mirrors
    Init {
        /// The local copy of the feed site (feed.json and games/); upload this folder
        #[arg(long)]
        site: PathBuf,
        /// Your private key file from `feed keygen`
        #[arg(long)]
        key: PathBuf,
        /// Extra base URL that serves the same files, feed.json included (repeat). The launcher spreads downloads
        /// over the feed's own address and these, and asks them for the list when the first doesn't answer
        #[arg(long = "mirror", value_name = "URL")]
        mirrors: Vec<String>,
    },
    /// Add a pack (game or mod) to the feed, or replace the build players have now
    Publish {
        /// The new .paradox build (pack it with --base <the build players have> for small updates)
        pack: PathBuf,
        /// The local copy of the feed site (feed.json and games/); upload this folder
        #[arg(long)]
        site: PathBuf,
        /// Your private key file from `feed keygen`
        #[arg(long)]
        key: PathBuf,
        /// Release notes shown in the launcher
        #[arg(long, default_value = "")]
        notes: String,
        /// Put this game's files into a folder of their own instead of the site's. The list stays in --site
        #[arg(long)]
        home: Option<PathBuf>,
        /// Where that folder is online (repeat for copies of it): https://.../. Needed the first time, kept afterwards.
        /// Files of a release on GitHub: https://github.com/NAME/GAME/releases/download/{version}/, needed every time
        #[arg(long, value_name = "URL", requires = "home")]
        at: Vec<String>,
        /// Older packs of this game to keep (players still downloading them can finish)
        #[arg(long, default_value_t = 1)]
        keep_packs: usize,
        /// Also refuse the pack if it contains this word (repeat): an alias, a real name, ...
        #[arg(long = "private", value_name = "WORD")]
        private_words: Vec<String>,
        /// Publish even if the privacy check finds your user name or home folder in the pack
        #[arg(long)]
        allow_identifying: bool,
        /// Replace a feed signed with another key
        #[arg(long)]
        force: bool,
    },
    /// Add a new build of the launcher (its signed APK). Launchers whose versionCode is lower
    /// offer it in Settings → Updates
    PublishApk {
        /// The signed APK (android-app\build_apk.ps1 -Release makes app-release.apk). Its
        /// versionCode must be higher than the one in the feed
        apk: PathBuf,
        /// The local copy of the feed site (feed.json, games/, launcher/); upload this folder
        #[arg(long)]
        site: PathBuf,
        /// Your private key file from `feed keygen`
        #[arg(long)]
        key: PathBuf,
        /// Release notes shown in the launcher
        #[arg(long, default_value = "")]
        notes: String,
        /// Name shown in the launcher
        #[arg(long, default_value = "Paradoxity Launcher")]
        title: String,
        /// Put the APK into a folder of its own instead of the site's, as with a game (`feed publish --home`)
        #[arg(long)]
        home: Option<PathBuf>,
        /// Where that folder is online, as with a game
        #[arg(long, value_name = "URL", requires = "home")]
        at: Vec<String>,
        /// Older APKs to keep (players still downloading them can finish)
        #[arg(long, default_value_t = 1)]
        keep_packs: usize,
        /// Also refuse the APK if it contains this word (repeat): an alias, a real name, ...
        #[arg(long = "private", value_name = "WORD")]
        private_words: Vec<String>,
        /// Publish even if the privacy check finds your user name or home folder in the APK
        #[arg(long)]
        allow_identifying: bool,
        /// Replace a feed signed with another key
        #[arg(long)]
        force: bool,
    },
    /// Set the notes of every version of a game or the launcher, for players who missed some.
    /// `publish` and `publish-apk` add theirs by themselves
    History {
        /// The game's or launcher's id in the feed
        id: String,
        /// The local copy of the feed site
        #[arg(long)]
        site: PathBuf,
        /// Your private key file from `feed keygen`
        #[arg(long)]
        key: PathBuf,
        /// JSON list, newest first: [{"build": "...", "version": "1.1", "version_code": 2, "notes": "..."}]
        file: PathBuf,
    },
    /// Set the links players see: the feed's own (Settings → Updates) or one game's (its hub)
    Links {
        /// The local copy of the feed site
        #[arg(long)]
        site: PathBuf,
        /// Your private key file from `feed keygen`
        #[arg(long)]
        key: PathBuf,
        /// A game id in the feed: set that game's links instead of the feed's
        #[arg(long)]
        game: Option<String>,
        /// "Title=https://..." (repeat, in order). Replaces the current links; none clears them
        #[arg(long = "link", value_name = "TITLE=URL")]
        links: Vec<String>,
    },
    /// Set the list of open graphics drivers (the launcher's assets/drivers.json), so that a new one needs no new launcher
    Drivers {
        /// The local copy of the feed site
        #[arg(long)]
        site: PathBuf,
        /// Your private key file from `feed keygen`
        #[arg(long)]
        key: PathBuf,
        /// drivers.json, checked by tools/drivers.py. Without it, launchers use the list they came with
        #[arg(long)]
        from: Option<PathBuf>,
    },
    /// Say which version of a tool is the newest: Paradox Packer, the kit, the server. They look here and renew themselves
    Thing {
        /// packer, kit or server
        id: String,
        /// The local copy of the feed site
        #[arg(long)]
        site: PathBuf,
        /// Your private key file from `feed keygen`
        #[arg(long)]
        key: PathBuf,
        /// Its version, like 1.2.0
        #[arg(long)]
        version: String,
        /// The file. Without one only the number is told, for something whose files aren't public
        #[arg(long, requires = "url")]
        file: Option<PathBuf>,
        /// Where that file will be online. "{version}" is filled in: https://.../packer-{version}/ParadoxPacker.exe
        #[arg(long, requires = "file")]
        url: Option<String>,
        /// What is new, in one sentence
        #[arg(long, default_value = "")]
        notes: String,
        /// Also refuse the file when this word is in it (repeat)
        #[arg(long = "private", value_name = "WORD")]
        private_words: Vec<String>,
    },
    /// Set where the Paradox network is. Without --address, friends close for everyone
    Network {
        /// The local copy of the feed site
        #[arg(long)]
        site: PathBuf,
        /// Your private key file from `feed keygen`
        #[arg(long)]
        key: PathBuf,
        /// host:port of the server
        #[arg(long, requires = "mark")]
        address: Option<String>,
        /// The MARK its setup printed
        #[arg(long)]
        mark: Option<String>,
    },
    /// Announce a game that isn't ready: launchers show it as "Coming soon". Without --title the announcement goes away
    Soon {
        /// A name of its own, like the id its pack will have: a-z, 0-9, _ and -
        id: String,
        /// The local copy of the feed site
        #[arg(long)]
        site: PathBuf,
        /// Your private key file from `feed keygen`
        #[arg(long)]
        key: PathBuf,
        /// What it is called
        #[arg(long)]
        title: Option<String>,
        /// One sentence about it
        #[arg(long, default_value = "", requires = "title")]
        notes: String,
        /// Its own colour, #RRGGBB: its page has light in it
        #[arg(long, default_value = "", requires = "title")]
        colour: String,
    },
    /// Take a game (or the launcher, by its package name) off the feed; its files are deleted
    Remove {
        /// Game id in the feed
        id: String,
        /// The local copy of the feed site (feed.json and games/); upload this folder
        #[arg(long)]
        site: PathBuf,
        /// Your private key file from `feed keygen`
        #[arg(long)]
        key: PathBuf,
        /// The folder of its own the game was published to. Without it, files there stay
        #[arg(long)]
        home: Option<PathBuf>,
    },
    /// Check a feed's signature and list it; for a URL, also check that the host serves ranges
    Show {
        /// Feed folder, or its URL (https://.../ or https://.../feed.json)
        source: String,
        /// Public key (base64, or a .pub file). Default: the key named by the feed (unchecked)
        #[arg(long)]
        pubkey: Option<String>,
    },
    /// How much a player with OLD downloads to update to NEW
    Diff {
        /// The build players have
        old: PathBuf,
        /// The build you are about to publish
        new: PathBuf,
    },
    /// Sign a pack (or mod) in place, so release launchers built with your public key run it.
    /// `publish` does this by itself; use it for packs you copy to a device yourself
    Sign {
        pack: PathBuf,
        /// Your private key file from `feed keygen`
        #[arg(long)]
        key: PathBuf,
    },
    /// Check that a pack is signed by this key and that nothing in it was changed
    CheckSign {
        pack: PathBuf,
        /// Base64, PEM, or a file holding either
        #[arg(long)]
        pubkey: String,
    },
    /// Look for your user name, home folder and computer name in a pack's (or an APK's) code,
    /// text and metadata
    Privacy {
        /// A .paradox pack or an .apk
        pack: PathBuf,
        /// Also look for this word (repeat): an alias, a real name, ...
        #[arg(long = "private", value_name = "WORD")]
        private_words: Vec<String>,
    },
    /// Update or download a game from a feed the way the launcher does (reference client)
    Update {
        /// Feed folder or URL
        source: String,
        #[arg(long)]
        pubkey: String,
        /// Game id in the feed
        #[arg(long)]
        game: String,
        /// The pack you have now (omit for a fresh download)
        #[arg(long)]
        installed: Option<PathBuf>,
        #[arg(short, long)]
        output: PathBuf,
        /// Parallel connections
        #[arg(long, default_value_t = 6)]
        connections: usize,
    },
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct SignedFeed {
    format: String,
    /// Publisher key id: first 8 bytes of SHA-256 over the public key (hex).
    key: String,
    /// The catalog JSON, base64.
    catalog: String,
    /// DER ECDSA P-256 signature over the catalog bytes, base64.
    sig: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct Catalog {
    pub format: u32,
    /// Raised by every publish. The launcher refuses a catalog older than one it has seen, so
    /// a stale mirror cannot roll players back.
    pub serial: u64,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub mirrors: Vec<String>,
    pub games: Vec<CatalogEntry>,
    /// The publisher's links (website, Discord, ...), shown in Settings → Updates.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub links: Vec<Link>,
    /// Where players meet: "host:port mark". Launchers connect only there, and only to the key the
    /// mark belongs to. Empty: friends stay closed.
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub network: String,
    /// A newer list of open graphics drivers than the one in the launcher, in the same words.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub drivers: Option<serde_json::Value>,
    /// The newest version of everything that isn't a game and renews itself.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub things: Vec<Thing>,
    /// Games that are only announced. Launchers show them as "Coming soon", with nothing to load. Publishing one takes it out of here.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub soon: Vec<Soon>,
}

/// A game that isn't there yet: its name, and one sentence about it.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Soon {
    pub id: String,
    pub title: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub notes: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub colour: String,
}

/// A tool, or the server. Whoever takes the file checks its hash, and never goes back to an older version.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Thing {
    pub id: String,
    pub version: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub url: String,
    #[serde(default, skip_serializing_if = "is_zero")]
    pub size: u64,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub sha256: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub notes: String,
}

/// A link the launcher shows players. Opened in the system browser, never fetched by the launcher.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Link {
    pub title: String,
    pub url: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct CatalogEntry {
    pub id: String,
    pub kind: String,
    pub title: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub version: String,
    /// The pack's content hash (games) or file SHA-256 (mods): what the launcher compares.
    pub build: String,
    pub size: u64,
    pub sha256: String,
    pub pack: String,
    /// Where this game's files are when they don't lie beside the list: base addresses that end in '/'.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub at: Vec<String>,
    pub index: String,
    pub index_size: u64,
    pub index_sha256: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub notes: String,
    /// What changed in each version, newest first, this build's included. A launcher shows a player
    /// everything after the build they have. Launchers from before this field ignore it.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub history: Vec<Release>,
    /// The disc its player brings (`requires_disc.id`): launchers find the game for a disc by it.
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub disc: String,
    /// What its player brings from a PC (`requires_copy.title`): launchers say so before the download.
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub copy: String,
    /// Earlier versions of that copy which a launcher renews by itself, and what it loads from the makers for that (`requires_copy.follows`).
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pub copy_from: BTreeMap<String, u64>,
    /// The game's own colour (`touch_accent`, `#RRGGBB`): its page has light in it while the launcher has no picture.
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub colour: String,
    /// For a mod: the game it is for.
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub target_game: String,
    /// Download size of the update from older builds (first 16 characters of their build).
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pub updates_from: BTreeMap<String, u64>,
    /// The launcher's APK: its Android versionCode. A launcher offers the APK when this is higher
    /// than its own.
    #[serde(default, skip_serializing_if = "is_zero")]
    pub version_code: u64,
    /// The launcher's APK: SHA-256 of each signer's certificate (hex, sorted). The launcher only
    /// installs an APK signed like itself; Android refuses anything else as an update anyway.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub signers: Vec<String>,
    /// This game's links (wiki, guide, community), shown in its hub.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub links: Vec<Link>,
    /// The pack's cover / fanart / trailer as separate files, so players see them before the
    /// game is installed. Slot name to file.
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pub art: BTreeMap<String, ArtFile>,
}

/// One version in a [`CatalogEntry::history`].
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Release {
    /// First 16 characters of the build.
    pub build: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub version: String,
    #[serde(default, skip_serializing_if = "is_zero")]
    pub version_code: u64,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub notes: String,
}

/// Nobody reads further back than this, and the catalog stays small.
const HISTORY_MAX: usize = 60;

/// The history after publishing `new`. A feed from before histories starts with its last notes.
/// Publishing the same build again only changes its notes.
fn history_with(previous: Option<&CatalogEntry>, new: Release) -> Vec<Release> {
    let mut out = vec![new];
    if let Some(p) = previous {
        if p.history.is_empty() {
            out.push(Release { build: short(&p.build).to_string(), version: p.version.clone(), version_code: p.version_code, notes: p.notes.clone() });
        } else {
            out.extend(p.history.iter().cloned());
        }
    }
    let newest = out[0].build.clone();
    let mut first = true;
    out.retain(|r| r.build != newest || std::mem::take(&mut first));
    out.truncate(HISTORY_MAX);
    out
}

fn set_history(site: &Path, key: &Path, id: &str, file: &Path) -> R<()> {
    let sk = load_signing_key(key)?;
    let mut cat = load_site_catalog(site, &sk, false)?;
    let text = fs::read_to_string(file).map_err(|e| format!("{}: {e}", file.display()))?;
    let list: Vec<Release> = serde_json::from_str(&text).map_err(|e| format!("{}: {e}", file.display()))?;
    let entry = cat.games.iter_mut().find(|g| g.id == id).ok_or_else(|| format!("{id} is not in the feed"))?;
    let newest = list.first().ok_or("the list is empty")?;
    if newest.build != short(&entry.build) {
        return Err(format!("the first entry must be the build in the feed now ({})", short(&entry.build)));
    }
    entry.notes = newest.notes.clone();
    entry.history = list.into_iter().take(HISTORY_MAX).collect();
    println!("{id}: {} versions with notes", entry.history.len());
    save_site_catalog(site, &mut cat, &sk)
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct ArtFile {
    pub path: String,
    pub size: u64,
    pub sha256: String,
}

/// Copies a pack's embedded cover, fanart and trailer into `dir_rel` (named by content hash).
fn place_art(site: &Path, dir_rel: &str, pack: &Path, meta: &paradox_core::QuickMeta) -> R<BTreeMap<String, ArtFile>> {
    use std::io::{Read, Seek, SeekFrom};
    let mut out = BTreeMap::new();
    let mut f = fs::File::open(pack).map_err(|e| e.to_string())?;
    for (slot, blob) in [("cover", &meta.art.cover), ("fanart", &meta.art.fanart), ("trailer", &meta.art.trailer), ("logo", &meta.art.logo)] {
        let Some(b) = blob else { continue };
        if b.len == 0 || b.len > 64 << 20 {
            continue;
        }
        let mut bytes = vec![0u8; b.len as usize];
        f.seek(SeekFrom::Start(b.offset)).and_then(|_| f.read_exact(&mut bytes)).map_err(|e| e.to_string())?;
        let sha = hex(&Sha256::digest(&bytes));
        let ext = match b.mime.as_str() { "image/png" => "png", "image/webp" => "webp", "video/mp4" => "mp4", _ => "jpg" };
        let rel = inside(dir_rel, &format!("{slot}-{}.{ext}", &sha[..16]));
        fs::write(site.join(&rel), &bytes).map_err(|e| e.to_string())?;
        out.insert(slot.to_string(), ArtFile { path: rel, size: b.len, sha256: sha });
    }
    Ok(out)
}

fn is_zero(v: &u64) -> bool {
    *v == 0
}

pub fn run(cmd: FeedCommand) -> R<()> {
    match cmd {
        FeedCommand::Keygen { output } => keygen(&output),
        FeedCommand::Init { site, key, mirrors } => init(&site, &key, mirrors),
        FeedCommand::Publish { pack, site, key, notes, home, at, keep_packs, private_words, allow_identifying, force } => {
            publish(&pack, &site, &key, &notes, home.as_deref().map(|h| (h, at.as_slice())), keep_packs, &private_words, allow_identifying, force)
        }
        FeedCommand::History { id, site, key, file } => set_history(&site, &key, &id, &file),
        FeedCommand::PublishApk { apk, site, key, notes, title, home, at, keep_packs, private_words, allow_identifying, force } => {
            publish_apk(&apk, &site, &key, &notes, &title, home.as_deref().map(|h| (h, at.as_slice())), keep_packs, &private_words, allow_identifying, force).map(|_| ())
        }
        FeedCommand::Remove { id, site, key, home } => remove(&id, &site, &key, home.as_deref()),
        FeedCommand::Links { site, key, game, links } => set_links(&site, &key, game.as_deref(), &links),
        FeedCommand::Drivers { site, key, from } => set_drivers(&site, &key, from.as_deref()),
        FeedCommand::Soon { id, site, key, title, notes, colour } => set_soon(&site, &key, &id, title.as_deref(), &notes, &colour),
        FeedCommand::Thing { id, site, key, version, file, url, notes, private_words } => {
            set_thing(&site, &key, &id, &version, file.as_deref().zip(url.as_deref()), &notes, &private_words)
        }
        FeedCommand::Network { site, key, address, mark } => {
            let network = match (address, mark) {
                (Some(a), Some(m)) => network_text(&a, &m)?,
                _ => String::new(),
            };
            let sk = load_signing_key(&key)?;
            let mut cat = load_site_catalog(&site, &sk, false)?;
            cat.network = network;
            save_site_catalog(&site, &mut cat, &sk)?;
            println!("Network: {}; catalog serial {}.", if cat.network.is_empty() { "closed" } else { "open" }, cat.serial);
            Ok(())
        }
        FeedCommand::Show { source, pubkey } => show(&source, pubkey.as_deref()),
        FeedCommand::Diff { old, new } => diff(&old, &new),
        FeedCommand::Sign { pack, key } => {
            let sk = load_signing_key(&key)?;
            paradox_core::sign_pack(&pack, &sk).map_err(|e| format!("{}: {e}", pack.display()))?;
            check_sign(&pack, sk.verifying_key())
        }
        FeedCommand::CheckSign { pack, pubkey } => check_sign(&pack, &parse_public_key(&pubkey)?),
        FeedCommand::Privacy { pack, private_words } => {
            let findings = if apk::looks_like_zip(&pack) {
                privacy_scan_apk(&pack, &private_words)?
            } else {
                privacy_scan(&pack, &private_words)?
            };
            print_findings(&findings);
            if findings.is_empty() {
                println!("No user name, home folder or computer name found in {}.", pack.display());
            }
            Ok(())
        }
        FeedCommand::Update { source, pubkey, game, installed, output, connections } => {
            update(&source, &pubkey, &game, installed.as_deref(), &output, connections.max(1)).map(|_| ())
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Keys and signatures

pub fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

fn key_id(vk: &VerifyingKey) -> String {
    let der = vk.to_public_key_der().expect("public key encodes");
    hex(&Sha256::digest(der.as_bytes())[..8])
}

/// Base64 SubjectPublicKeyInfo: what the launcher's `X509EncodedKeySpec` takes.
pub fn public_key_b64(vk: &VerifyingKey) -> String {
    B64.encode(vk.to_public_key_der().expect("public key encodes").as_bytes())
}

/// Reads every chunk too, which a launcher only does as the game asks for them.
fn check_sign(pack: &Path, key: &VerifyingKey) -> R<()> {
    let vfs = ParadoxVfs::mount_trusted(pack, None, 16 << 20, *key);
    let meta = match vfs {
        Ok(vfs) => vfs.verify_integrity().map(|_| vfs.quick_meta().clone()),
        // Mods are signed the same way but do not mount on their own.
        Err(_) => paradox_core::check_pack(pack, key).and_then(|meta| {
            ParadoxVfs::mount(pack, None, 16 << 20)?.verify_integrity()?;
            Ok(meta)
        }),
    }
    .map_err(|e| format!("{}: {e}", pack.display()))?;
    println!("OK: {} ({}) is signed by key {} and unchanged.", meta.title, meta.id, key_id(key));
    Ok(())
}

fn load_signing_key(path: &Path) -> R<SigningKey> {
    let pem = fs::read_to_string(path).map_err(|e| format!("{}: {e}", path.display()))?;
    SigningKey::from_pkcs8_pem(&pem).map_err(|e| format!("{}: not a P-256 private key ({e})", path.display()))
}

/// A public key given as base64 (SPKI DER), a PEM block, or a file holding either.
pub fn parse_public_key(arg: &str) -> R<VerifyingKey> {
    let text = if Path::new(arg).is_file() {
        fs::read_to_string(arg).map_err(|e| format!("{arg}: {e}"))?
    } else {
        arg.to_string()
    };
    let text = text.trim();
    if text.starts_with("-----BEGIN") {
        return VerifyingKey::from_public_key_pem(text).map_err(|e| format!("public key: {e}"));
    }
    let der = B64.decode(text).map_err(|_| "public key: expected base64".to_string())?;
    VerifyingKey::from_public_key_der(&der).map_err(|e| format!("public key: {e}"))
}

fn keygen(output: &Path) -> R<()> {
    if output.exists() {
        return Err(format!("{} exists; not overwriting a key", output.display()));
    }
    let sk = SigningKey::random(&mut rand_core::OsRng);
    let pem = sk.to_pkcs8_pem(LineEnding::LF).map_err(|e| e.to_string())?;
    if let Some(dir) = output.parent().filter(|d| !d.as_os_str().is_empty()) {
        fs::create_dir_all(dir).map_err(|e| e.to_string())?;
    }
    fs::write(output, pem.as_bytes()).map_err(|e| e.to_string())?;
    let vk = sk.verifying_key();
    let pub_path = output.with_extension("pub");
    fs::write(&pub_path, public_key_b64(vk) + "\n").map_err(|e| e.to_string())?;
    println!("Private key : {} (keep it secret and backed up, never upload it)", output.display());
    println!("Public key  : {}", pub_path.display());
    println!("Key id      : {}", key_id(vk));
    println!();
    println!("Put this line in android-app/local.properties, then rebuild the launcher:");
    println!("paradox.feed.key={}", public_key_b64(vk));
    Ok(())
}

fn sign_feed(catalog: &Catalog, sk: &SigningKey) -> R<Vec<u8>> {
    let bytes = serde_json::to_vec(catalog).map_err(|e| e.to_string())?;
    let sig: Signature = sk.sign(&bytes);
    let feed = SignedFeed {
        format: FEED_FORMAT.into(),
        key: key_id(sk.verifying_key()),
        catalog: B64.encode(&bytes),
        sig: B64.encode(sig.to_der().as_bytes()),
    };
    let mut out = serde_json::to_vec_pretty(&feed).map_err(|e| e.to_string())?;
    out.push(b'\n');
    Ok(out)
}

/// Checks the signature (when `vk` is given) and returns the catalog and the feed's key id.
fn open_feed(bytes: &[u8], vk: Option<&VerifyingKey>) -> R<(Catalog, String)> {
    let feed: SignedFeed = serde_json::from_slice(bytes).map_err(|e| format!("feed.json: {e}"))?;
    if feed.format != FEED_FORMAT {
        return Err(format!("feed.json: unknown format {}", feed.format));
    }
    let catalog = B64.decode(&feed.catalog).map_err(|_| "feed.json: bad catalog encoding".to_string())?;
    if let Some(vk) = vk {
        let der = B64.decode(&feed.sig).map_err(|_| "feed.json: bad signature encoding".to_string())?;
        let sig = Signature::from_der(&der).map_err(|_| "feed.json: bad signature".to_string())?;
        vk.verify(&catalog, &sig)
            .map_err(|_| format!("feed.json is not signed by key {} (it names key {})", key_id(vk), feed.key))?;
    }
    let cat: Catalog = serde_json::from_slice(&catalog).map_err(|e| format!("catalog: {e}"))?;
    if cat.format > CATALOG_FORMAT {
        return Err(format!("catalog format {} is newer than this tool", cat.format));
    }
    Ok((cat, feed.key))
}

// ---------------------------------------------------------------------------------------------
// Publishing

fn write_atomic(path: &Path, bytes: &[u8]) -> R<()> {
    let partial = path.with_extension("partial");
    fs::write(&partial, bytes).map_err(|e| format!("{}: {e}", partial.display()))?;
    fs::rename(&partial, path).map_err(|e| format!("{}: {e}", path.display()))
}

/// The site's catalog, checked against our key. A missing feed is an empty catalog.
fn load_site_catalog(site: &Path, sk: &SigningKey, force: bool) -> R<Catalog> {
    let path = site.join(FEED_FILE);
    let Ok(bytes) = fs::read(&path) else {
        return Ok(Catalog { format: CATALOG_FORMAT, ..Catalog::default() });
    };
    match open_feed(&bytes, Some(sk.verifying_key())) {
        Ok((cat, _)) => Ok(cat),
        Err(e) if force => {
            eprintln!("Warning: {e}. Replacing it (--force); launchers with the old key stop trusting this feed.");
            let (cat, _) = open_feed(&bytes, None)?;
            Ok(cat)
        }
        Err(e) => Err(format!("{e}. Use the key this feed was made with, or --force")),
    }
}

fn save_site_catalog(site: &Path, cat: &mut Catalog, sk: &SigningKey) -> R<()> {
    cat.format = CATALOG_FORMAT;
    cat.serial += 1;
    cat.games.sort_by(|a, b| a.id.cmp(&b.id));
    fs::create_dir_all(site).map_err(|e| e.to_string())?;
    write_atomic(&site.join(FEED_FILE), &sign_feed(cat, sk)?)
}

fn init(site: &Path, key: &Path, mirrors: Vec<String>) -> R<()> {
    let sk = load_signing_key(key)?;
    let mut cat = load_site_catalog(site, &sk, false)?;
    cat.mirrors = mirrors
        .into_iter()
        .map(|m| if m.ends_with('/') { m } else { m + "/" })
        .collect();
    save_site_catalog(site, &mut cat, &sk)?;
    println!(
        "Feed {} ready: {} game(s), {} mirror(s), serial {}, key {}.",
        site.display(),
        cat.games.len(),
        cat.mirrors.len(),
        cat.serial,
        key_id(sk.verifying_key())
    );
    Ok(())
}

fn safe_segment(id: &str) -> R<String> {
    let s: String = id
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || matches!(c, '_' | '-' | '.') { c.to_ascii_lowercase() } else { '_' })
        .collect();
    if s.is_empty() || s.starts_with('.') {
        return Err(format!("pack id '{id}' cannot name a folder"));
    }
    Ok(s)
}

/// A release on GitHub: its files lie side by side without folders, and every version has an address of its own.
/// There is no limit on what players load from it, and a file may have almost 2 GB.
fn is_release(at: &[String]) -> bool {
    at.iter().any(|a| a.contains("/releases/download/"))
}

fn inside(dir_rel: &str, name: &str) -> String {
    if dir_rel.is_empty() { name.to_string() } else { format!("{dir_rel}/{name}") }
}

/// The addresses of a game's own folder, checked and ending in '/'. "{version}" becomes the version of this build.
fn places(at: &[String], version: &str) -> R<Vec<String>> {
    if at.len() > 4 {
        return Err("at most 4 addresses for one game".into());
    }
    at.iter()
        .map(|a| {
            if a.contains("{version}") && (version.is_empty() || !version.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_'))) {
                return Err(format!("'{version}' can't name a release: give the build a version like 1.2"));
            }
            let a = &a.replace("{version}", version);
            let here = a.starts_with("http://127.0.0.1:");
            if (!a.starts_with("https://") && !here) || a.contains(|c: char| c.is_whitespace() || c == '?' || c == '#') || a.ends_with(".json") {
                return Err(format!("'{a}': write the address of the folder as https://.../"));
            }
            Ok(if a.ends_with('/') { a.clone() } else { format!("{a}/") })
        })
        .collect()
}

/// Where the files of a game go and what the list says about it. `home` is its own folder and that folder's addresses.
fn place_of<'a>(site: &'a Path, home: Option<(&'a Path, &[String])>, version: &str, previous: Option<&CatalogEntry>) -> R<(&'a Path, Vec<String>)> {
    let before = previous.map(|p| p.at.clone()).unwrap_or_default();
    match home {
        Some((folder, at)) if !at.is_empty() => Ok((folder, places(at, version)?)),
        Some(_) if is_release(&before) => Err(format!("every version has a release of its own (the last one: {}): name this one with --at", before[0])),
        Some((folder, _)) if !before.is_empty() => Ok((folder, before)),
        Some(_) => Err("say where that folder will be online: --at https://.../".into()),
        None if !before.is_empty() => Err(format!("this game's files have a folder of their own, online at {}: name the folder with --home", before[0])),
        None => Ok((site, Vec::new())),
    }
}

#[allow(clippy::too_many_arguments)]
fn publish(
    pack: &Path,
    site: &Path,
    key: &Path,
    notes: &str,
    home: Option<(&Path, &[String])>,
    keep_packs: usize,
    private_words: &[String],
    allow_identifying: bool,
    force: bool,
) -> R<()> {
    let start = Instant::now();
    let sk = load_signing_key(key)?;
    let mut cat = load_site_catalog(site, &sk, force)?;
    let (_, meta) = ParadoxVfs::read_quick_meta(pack).map_err(|e| format!("{}: {e}", pack.display()))?;
    // A data pack is the player's own disc, built on their device: it is never published.
    if meta.kind == paradox_core::PackKind::Data {
        return Err(format!("{} is a disc data pack: those are built from each player's own disc and are never hosted", pack.display()));
    }
    if meta.id.is_empty() {
        return Err("the pack has no id".into());
    }
    if cat.games.iter().any(|g| g.id == meta.id && g.kind == LAUNCHER_KIND) {
        return Err(format!("{} is the launcher's id in this feed; give the pack another id", meta.id));
    }

    let previous = cat.games.iter().find(|g| g.id == meta.id).cloned();
    let (files, at) = place_of(site, home, &meta.version, previous.as_ref())?;
    privacy_gate(&privacy_scan(pack, private_words)?, allow_identifying, "pack")?;

    let dir_rel = if is_release(&at) { String::new() } else { format!("games/{}", safe_segment(&meta.id)?) };
    let dir = files.join(&dir_rel);
    fs::create_dir_all(&dir).map_err(|e| e.to_string())?;

    // Sign and index a copy inside the site.
    let staging = dir.join("upload.partial");
    fs::copy(pack, &staging).map_err(|e| format!("{}: {e}", pack.display()))?;
    // Release launchers refuse packs without this. Your own file stays as it was.
    paradox_core::sign_pack(&staging, &sk).map_err(|e| format!("{}: {e}", pack.display()))?;
    let index = pieces::index_file(&staging).map_err(|e| format!("{}: {e}", staging.display()))?;
    let sha = hex(&index.file_sha256);
    let build = if meta.content_hash.is_empty() { sha.clone() } else { meta.content_hash.clone() };
    let tag = &build[..16.min(build.len())];
    let pack_rel = inside(&dir_rel, &format!("{tag}.paradox"));
    fs::rename(&staging, files.join(&pack_rel)).map_err(|e| e.to_string())?;
    let placed = place_index(files, &dir_rel, tag, "paradox", &index)?;

    let entry = CatalogEntry {
        id: meta.id.clone(),
        kind: meta.kind.label().to_string(),
        title: if meta.kind.is_layer() && !meta.name.is_empty() { meta.name.clone() } else { meta.title.clone() },
        version: meta.version.clone(),
        build: build.clone(),
        size: index.file_size,
        sha256: sha,
        pack: pack_rel.clone(),
        index: placed.index_rel,
        index_size: placed.index_bytes.len() as u64,
        index_sha256: hex(&Sha256::digest(&placed.index_bytes)),
        notes: notes.to_string(),
        history: history_with(previous.as_ref(), Release { build: tag.to_string(), version: meta.version.clone(), version_code: 0, notes: notes.to_string() }),
        target_game: meta.target_game.clone(),
        disc: meta.requires_disc.as_ref().and_then(|d| d["id"].as_str()).unwrap_or_default().to_string(),
        colour: meta.touch_accent.as_ref().and_then(|c| c.as_str()).filter(|c| is_colour(c)).unwrap_or_default().to_string(),
        copy: meta.requires_copy.as_ref().and_then(|c| c["title"].as_str()).unwrap_or_default().to_string(),
        copy_from: meta.requires_copy.as_ref().and_then(|c| serde_json::from_value(c["follows"].clone()).ok()).unwrap_or_default(),
        updates_from: placed.updates_from,
        // Links belong to the game, not the build: a new build keeps them.
        links: previous.as_ref().map(|p| p.links.clone()).unwrap_or_default(),
        art: place_art(files, &dir_rel, &files.join(&pack_rel), &meta)?,
        at,
        ..CatalogEntry::default()
    };
    cat.games.retain(|g| g.id != meta.id);
    // It has come.
    cat.soon.retain(|s| s.id != entry.id && !s.title.eq_ignore_ascii_case(&entry.title));
    cat.games.push(entry.clone());
    save_site_catalog(site, &mut cat, &sk)?;
    let removed = drop_older(placed.older, keep_packs);
    // Art of earlier builds that this one no longer uses.
    let keep: Vec<String> = entry.art.values().map(|a| a.path.rsplit('/').next().unwrap_or("").to_string()).collect();
    for f in fs::read_dir(files.join(&dir_rel)).into_iter().flatten().flatten() {
        let name = f.file_name().to_string_lossy().to_string();
        if ["cover-", "fanart-", "trailer-", "logo-"].iter().any(|p| name.starts_with(p)) && !keep.contains(&name) {
            let _ = fs::remove_file(f.path());
        }
    }

    println!("Published {} {} ({}) to {}", entry.title, entry.version, entry.id, files.display());
    println!("  Build      : {}", &build[..16.min(build.len())]);
    if let Some(first) = entry.at.first() {
        println!("  Online at  : {first} (upload {} before {})", files.display(), site.join(FEED_FILE).display());
        if let Some(old) = previous.as_ref().filter(|p| p.at.is_empty()) {
            println!("  It moved: its older files are still in {}. Delete them when nobody downloads them any more.", site.join(&old.pack).with_file_name("").display());
        }
    }
    println!("  Pack       : {} ({})", pack_rel, fmt_size(entry.size));
    report_publish(&entry, previous.as_ref(), index.lens.len(), removed, &cat, &sk, start);
    Ok(())
}

/// Adds a launcher APK to the feed. Returns its catalog entry.
#[allow(clippy::too_many_arguments)]
fn publish_apk(
    apk: &Path,
    site: &Path,
    key: &Path,
    notes: &str,
    title: &str,
    home: Option<(&Path, &[String])>,
    keep_packs: usize,
    private_words: &[String],
    allow_identifying: bool,
    force: bool,
) -> R<CatalogEntry> {
    let start = Instant::now();
    let sk = load_signing_key(key)?;
    let mut cat = load_site_catalog(site, &sk, force)?;
    let info = apk::read_apk(apk)?;
    let m = &info.manifest;
    if m.version_code == 0 {
        return Err(format!("{}: versionCode is 0; set versionCode in app/build.gradle.kts", apk.display()));
    }
    if info.signers.is_empty() {
        return Err(format!(
            "{}: not signed with APK Signature Scheme v2 or v3, which Android needs to install it. \
             Build it with android-app\\build_apk.ps1 -Release",
            apk.display()
        ));
    }
    if is_own_build(apk)? {
        return Err(format!(
            "{} is somebody's own build (build_apk.ps1 -Own): it also starts games that nobody signed, so players never get it. \
             Build the one for them without -Own",
            apk.display()
        ));
    }
    let index = pieces::index_file(apk).map_err(|e| format!("{}: {e}", apk.display()))?;
    let sha = hex(&index.file_sha256);

    let previous = cat.games.iter().find(|g| g.id == m.package).cloned();
    if let Some(prev) = &previous {
        if prev.kind != LAUNCHER_KIND {
            return Err(format!("{} is already in the feed as a {}", m.package, prev.kind));
        }
        if m.version_code < prev.version_code {
            return Err(format!(
                "versionCode {} is lower than the {} already in the feed (version {}). Players never go back; \
                 raise versionCode in app/build.gradle.kts and rebuild",
                m.version_code, prev.version_code, prev.version
            ));
        }
        if m.version_code == prev.version_code && sha != prev.sha256 {
            return Err(format!(
                "versionCode {} is already in the feed with another APK, so launchers would not see this one. \
                 Raise versionCode in app/build.gradle.kts and rebuild",
                m.version_code
            ));
        }
        if !prev.signers.is_empty() && prev.signers != info.signers {
            return Err(format!(
                "this APK is signed with another certificate ({}) than the launcher in the feed ({}). \
                 Android refuses it as an update, and so does the launcher. Sign it with the keystore \
                 the earlier builds used (debug builds: %USERPROFILE%\\.android\\debug.keystore)",
                short(&info.signers.join(",")),
                short(&prev.signers.join(","))
            ));
        }
    }

    privacy_gate(&privacy_scan_apk(apk, private_words)?, allow_identifying, "APK")?;

    let (files, at) = place_of(site, home, &m.version_name, previous.as_ref())?;
    let dir_rel = if is_release(&at) { String::new() } else { format!("launcher/{}", safe_segment(&m.package)?) };
    let dir = files.join(&dir_rel);
    fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    let tag = &sha[..16].to_string();
    let apk_rel = inside(&dir_rel, &format!("{tag}.apk"));
    let staging = dir.join("upload.partial");
    fs::copy(apk, &staging).map_err(|e| format!("{}: {e}", apk.display()))?;
    fs::rename(&staging, files.join(&apk_rel)).map_err(|e| e.to_string())?;
    let placed = place_index(files, &dir_rel, tag, "apk", &index)?;

    let entry = CatalogEntry {
        id: m.package.clone(),
        kind: LAUNCHER_KIND.to_string(),
        title: title.to_string(),
        version: m.version_name.clone(),
        build: sha.clone(),
        size: index.file_size,
        sha256: sha,
        pack: apk_rel.clone(),
        index: placed.index_rel,
        index_size: placed.index_bytes.len() as u64,
        index_sha256: hex(&Sha256::digest(&placed.index_bytes)),
        notes: notes.to_string(),
        history: history_with(previous.as_ref(), Release { build: tag.to_string(), version: m.version_name.clone(), version_code: m.version_code, notes: notes.to_string() }),
        updates_from: placed.updates_from,
        version_code: m.version_code,
        signers: info.signers.clone(),
        at,
        ..CatalogEntry::default()
    };
    cat.games.retain(|g| g.id != m.package);
    cat.games.push(entry.clone());
    save_site_catalog(site, &mut cat, &sk)?;
    let removed = drop_older(placed.older, keep_packs);

    println!("Published {} {} ({}) to {}", entry.title, entry.version, entry.id, files.display());
    if let Some(first) = entry.at.first() {
        println!("  Online at  : {first} (upload {} before {})", files.display(), site.join(FEED_FILE).display());
    }
    println!("  versionCode: {} (launchers below it offer this update)", entry.version_code);
    println!("  APK        : {} ({})", apk_rel, fmt_size(entry.size));
    println!("  Signed by  : certificate {}", short(&entry.signers.join(",")));
    report_publish(&entry, previous.as_ref(), index.lens.len(), removed, &cat, &sk, start);
    Ok(entry)
}

/// `build_apk.ps1 -Own` leaves this file in the app (android-app/app/src/own).
const OWN_BUILD: &str = "assets/own-build.txt";

fn is_own_build(apk: &Path) -> R<bool> {
    let mut f = File::open(apk).map_err(|e| format!("{}: {e}", apk.display()))?;
    let size = f.metadata().map_err(|e| e.to_string())?.len();
    let dir = apk::read_dir(&mut f, size).map_err(|e| format!("{} is not an APK: {e}", apk.display()))?;
    Ok(dir.entries.iter().any(|e| e.name == OWN_BUILD))
}

fn short(s: &str) -> &str {
    &s[..16.min(s.len())]
}

/// Prints the privacy findings and refuses to publish unless `allow` (--allow-identifying).
fn privacy_gate(findings: &[Finding], allow: bool, what: &str) -> R<()> {
    if findings.is_empty() {
        return Ok(());
    }
    print_findings(findings);
    if !allow {
        return Err(format!("not published: the {what} identifies you (see above). Rebuild it, or pass --allow-identifying"));
    }
    eprintln!("Publishing anyway (--allow-identifying).");
    Ok(())
}

/// The piece index of a file just placed at `<dir_rel>/<tag>.<ext>`, and what else is in its folder.
struct Placed {
    index_rel: String,
    index_bytes: Vec<u8>,
    /// Update size from each older build whose index is still in the folder.
    updates_from: BTreeMap<String, u64>,
    /// Older files of the same type, newest first.
    older: Vec<PathBuf>,
}

fn place_index(site: &Path, dir_rel: &str, tag: &str, ext: &str, index: &PieceIndex) -> R<Placed> {
    let dir = site.join(dir_rel);
    let index_rel = inside(dir_rel, &format!("{tag}.pidx"));
    let index_bytes = index.encode();
    write_atomic(&site.join(&index_rel), &index_bytes)?;

    let mut updates_from = BTreeMap::new();
    let mut older: Vec<(std::time::SystemTime, PathBuf)> = Vec::new();
    let suffix = format!(".{ext}");
    for entry in fs::read_dir(&dir).map_err(|e| e.to_string())?.flatten() {
        let p = entry.path();
        let name = p.file_name().and_then(|n| n.to_str()).unwrap_or_default().to_string();
        if let Some(old_tag) = name.strip_suffix(".pidx") {
            if old_tag == tag {
                continue;
            }
            if let Ok(old) = fs::read(&p).map_err(|e| e.to_string()).and_then(|b| PieceIndex::decode(&b)) {
                let plan = pieces::plan(index, &old.locations(), None);
                updates_from.insert(old_tag.to_string(), plan.fetch_bytes);
            }
        } else if let Some(old_tag) = name.strip_suffix(suffix.as_str()) {
            if old_tag != tag {
                let mtime = entry.metadata().and_then(|m| m.modified()).unwrap_or(std::time::UNIX_EPOCH);
                older.push((mtime, p));
            }
        }
    }
    older.sort_by(|a, b| b.0.cmp(&a.0));
    Ok(Placed { index_rel, index_bytes, updates_from, older: older.into_iter().map(|(_, p)| p).collect() })
}

/// Only once feed.json no longer names them: drops older files beyond the `keep` newest.
fn drop_older(older: Vec<PathBuf>, keep: usize) -> usize {
    older.into_iter().skip(keep).filter(|p| fs::remove_file(p).is_ok()).count()
}

fn report_publish(
    entry: &CatalogEntry,
    previous: Option<&CatalogEntry>,
    pieces: usize,
    removed: usize,
    cat: &Catalog,
    sk: &SigningKey,
    start: Instant,
) {
    println!("  Pieces     : {} (index {})", pieces, fmt_size(entry.index_size));
    match previous {
        Some(prev) if prev.build == entry.build => println!("  Same build as before: players have nothing to download."),
        Some(prev) => {
            let key: String = prev.build.chars().take(16).collect();
            match entry.updates_from.get(&key) {
                Some(bytes) => println!(
                    "  Update     : {} for players on {} ({:.1}% of a full download)",
                    fmt_size(*bytes),
                    if prev.version.is_empty() { key.clone() } else { prev.version.clone() },
                    100.0 * *bytes as f64 / entry.size.max(1) as f64
                ),
                None => println!("  Update     : full download (no index of the previous build)"),
            }
        }
        None => println!("  New in this feed."),
    }
    if removed > 0 {
        println!("  Removed {removed} older file(s) from the folder.");
    }
    println!("  Catalog    : serial {}, signed by key {}", cat.serial, key_id(sk.verifying_key()));
    println!("  Took {:.1} s. Upload the folder: new files first, feed.json last.", start.elapsed().as_secs_f64());
}

/// "host:port mark", exactly as the launcher takes it.
fn network_text(address: &str, mark: &str) -> R<String> {
    let ok = address.rsplit_once(':').is_some_and(|(h, p)| {
        (1..=200).contains(&h.len()) && h.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'.' || b == b'-') && p.parse::<u16>().is_ok_and(|p| p > 0)
    });
    if !ok {
        return Err(format!("'{address}': write it as host:port"));
    }
    if mark.len() != 64 || !mark.bytes().all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b)) {
        return Err("the mark is 64 characters, 0-9 and a-f".into());
    }
    Ok(format!("{address} {mark}"))
}

/// What has to be right before a list of drivers is signed: every one is an exact file behind https.
fn check_drivers(list: &serde_json::Value) -> R<usize> {
    if list["of"].as_u64().unwrap_or(0) == 0 {
        return Err("the list has no number (\"of\"): run tools/drivers.py".into());
    }
    let all = list["drivers"].as_array().filter(|a| !a.is_empty()).ok_or("the list has no drivers")?;
    for d in all {
        let id = d["id"].as_str().unwrap_or("?");
        let hash = d["sha256"].as_str().unwrap_or("");
        if !d["url"].as_str().unwrap_or("").starts_with("https://") || hash.len() != 64 || !hash.bytes().all(|b| b.is_ascii_hexdigit()) || d["size"].as_u64().unwrap_or(0) < 100_000 {
            return Err(format!("{id} is not pinned to one file: run tools/drivers.py"));
        }
    }
    Ok(all.len())
}

fn set_drivers(site: &Path, key: &Path, from: Option<&Path>) -> R<()> {
    let list = match from {
        Some(p) => {
            let text = fs::read_to_string(p).map_err(|e| format!("{}: {e}", p.display()))?;
            let list: serde_json::Value = serde_json::from_str(&text).map_err(|e| format!("{}: {e}", p.display()))?;
            println!("{} driver(s).", check_drivers(&list)?);
            Some(list)
        }
        None => None,
    };
    let sk = load_signing_key(key)?;
    let mut cat = load_site_catalog(site, &sk, false)?;
    cat.drivers = list;
    save_site_catalog(site, &mut cat, &sk)?;
    println!("Catalog serial {}.", cat.serial);
    Ok(())
}

/// 1.2.0 as three numbers, so that 1.10.0 comes after 1.9.0.
fn three(version: &str) -> Option<[u32; 3]> {
    let n: Vec<u32> = version.split('.').map(|p| p.parse().ok()).collect::<Option<_>>()?;
    n.try_into().ok()
}

fn set_thing(site: &Path, key: &Path, id: &str, version: &str, file: Option<(&Path, &str)>, notes: &str, private_words: &[String]) -> R<()> {
    if !(2..=30).contains(&id.len()) || !id.bytes().all(|b| b.is_ascii_lowercase() || b == b'-') {
        return Err(format!("'{id}': a short name in small letters, like packer"));
    }
    let number = three(version).ok_or_else(|| format!("'{version}': three numbers, like 1.2.0"))?;
    let mut new = Thing { id: id.into(), version: version.into(), notes: notes.into(), ..Thing::default() };
    if let Some((file, url)) = file {
        new.url = url.replace("{version}", version);
        // This PC itself: only for tools/publish_test.py. No launcher and no server takes a file from there.
        if !(new.url.starts_with("https://") || new.url.starts_with("http://127.0.0.1:")) || !new.url.bytes().all(|b| b.is_ascii_alphanumeric() || b"/:._-".contains(&b)) {
            return Err(format!("'{}': write the address of the file as https://...", new.url));
        }
        let bytes = fs::read(file).map_err(|e| format!("{}: {e}", file.display()))?;
        let mut found = Vec::new();
        for (what, n) in identity_needles(private_words) {
            let wide: Vec<u8> = n.iter().flat_map(|&b| [b, 0]).collect();
            for (n, binary) in [(&n, true), (&wide, false)] {
                let (count, context) = find_needle(&bytes, n, binary);
                if count > 0 {
                    found.push(Finding { place: file.display().to_string(), what: what.clone(), context, count });
                }
            }
        }
        privacy_gate(&found, false, "file")?;
        new.size = bytes.len() as u64;
        new.sha256 = hex(&Sha256::digest(&bytes));
    }
    let sk = load_signing_key(key)?;
    let mut cat = load_site_catalog(site, &sk, false)?;
    if let Some(old) = cat.things.iter().find(|t| t.id == id) {
        let before = three(&old.version).unwrap_or_default();
        if number < before {
            return Err(format!("{id} {} is in the list already. Nobody goes back: give the older one a higher number", old.version));
        }
        if number == before && old.sha256 != new.sha256 {
            return Err(format!("{id} {version} is in the list already, with another file. Whoever has it would not see this one: raise the number"));
        }
    }
    cat.things.retain(|t| t.id != id);
    cat.things.push(new.clone());
    cat.things.sort_by(|a, b| a.id.cmp(&b.id));
    save_site_catalog(site, &mut cat, &sk)?;
    println!("{id} {version}{}; catalog serial {}.", if new.url.is_empty() { String::new() } else { format!(" ({}) at {}", fmt_size(new.size), new.url) }, cat.serial);
    Ok(())
}

/// At most this many announced games, as many as a launcher takes.
const MAX_SOON: usize = 8;

/// `#RRGGBB`, the way launchers read it.
fn is_colour(text: &str) -> bool {
    text.len() == 7 && text.starts_with('#') && text.bytes().skip(1).all(|b| b.is_ascii_hexdigit())
}

fn set_soon(site: &Path, key: &Path, id: &str, title: Option<&str>, notes: &str, colour: &str) -> R<()> {
    if id.is_empty() || id.len() > 64 || !id.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'_' || b == b'-') {
        return Err(format!("'{id}': an id is a-z, 0-9, _ and -"));
    }
    let (title, notes) = (title.map(str::trim), notes.trim());
    if title.is_some_and(|t| t.is_empty() || t.chars().count() > 60) {
        return Err("the title must be 1-60 characters".into());
    }
    if notes.chars().count() > 160 {
        return Err("one sentence is enough: at most 160 characters".into());
    }
    if !colour.is_empty() && !is_colour(colour) {
        return Err(format!("'{colour}': write the colour as #RRGGBB"));
    }
    let sk = load_signing_key(key)?;
    let mut cat = load_site_catalog(site, &sk, false)?;
    if title.is_some() && cat.games.iter().any(|g| g.id == id) {
        return Err(format!("{id} is in the feed already, so it isn't coming soon"));
    }
    let before = cat.soon.len();
    cat.soon.retain(|s| s.id != id);
    match title {
        Some(t) => cat.soon.push(Soon { id: id.into(), title: t.into(), notes: notes.into(), colour: colour.into() }),
        None if cat.soon.len() == before => return Err(format!("{id} isn't announced")),
        None => {}
    }
    if cat.soon.len() > MAX_SOON {
        return Err(format!("at most {MAX_SOON} announced games"));
    }
    save_site_catalog(site, &mut cat, &sk)?;
    println!("{} announced game(s); catalog serial {}.", cat.soon.len(), cat.serial);
    Ok(())
}

fn set_links(site: &Path, key: &Path, game: Option<&str>, raw: &[String]) -> R<()> {
    let mut links = Vec::new();
    for r in raw {
        let (title, url) = r.split_once('=').ok_or_else(|| format!("'{r}': write it as Title=https://..."))?;
        let (title, url) = (title.trim(), url.trim());
        if title.is_empty() || title.chars().count() > 40 {
            return Err(format!("'{r}': the title must be 1-40 characters"));
        }
        if !url.starts_with("https://") || url.contains(char::is_whitespace) {
            return Err(format!("'{url}': links must be https:// addresses"));
        }
        links.push(Link { title: title.to_string(), url: url.to_string() });
    }
    if links.len() > 8 {
        return Err("at most 8 links".into());
    }
    let sk = load_signing_key(key)?;
    let mut cat = load_site_catalog(site, &sk, false)?;
    match game {
        Some(id) => cat.games.iter_mut().find(|g| g.id == id).ok_or_else(|| format!("{id} is not in the feed"))?.links = links.clone(),
        None => cat.links = links.clone(),
    }
    save_site_catalog(site, &mut cat, &sk)?;
    println!("{} link(s) set for {}; catalog serial {}.", links.len(), game.unwrap_or("the feed"), cat.serial);
    Ok(())
}

fn remove(id: &str, site: &Path, key: &Path, home: Option<&Path>) -> R<()> {
    let sk = load_signing_key(key)?;
    let mut cat = load_site_catalog(site, &sk, false)?;
    let Some(gone) = cat.games.iter().find(|g| g.id == id).cloned() else {
        return Err(format!("{id} is not in the feed"));
    };
    cat.games.retain(|g| g.id != id);
    save_site_catalog(site, &mut cat, &sk)?;
    // The folder holding its files: games/<id> or launcher/<package>.
    let files = home.unwrap_or(site);
    match gone.pack.rsplit_once('/') {
        Some((d, _)) if (d.starts_with("games/") || d.starts_with("launcher/")) && !d.contains("..") => {
            let _ = fs::remove_dir_all(files.join(d));
        }
        // Files of a release: a folder without folders, and other things may lie beside them.
        None if home.is_some() => {
            for name in [&gone.pack, &gone.index].into_iter().chain(gone.art.values().map(|a| &a.path)).filter(|n| !n.contains(['/', '\\'])) {
                let _ = fs::remove_file(files.join(name));
            }
        }
        _ => {}
    }
    if let (Some(at), None) = (gone.at.first(), home) {
        println!("Its files are still online at {at}: take them down there.");
    }
    println!("Removed {id}; catalog serial {}.", cat.serial);
    Ok(())
}

// ---------------------------------------------------------------------------------------------
// Reading feeds: folder or HTTP(S)

enum Source {
    Dir(PathBuf),
    Http { base: String, feed_name: String, agent: ureq::Agent },
}

fn http_agent() -> R<ureq::Agent> {
    let tls = native_tls::TlsConnector::new().map_err(|e| format!("TLS: {e}"))?;
    Ok(ureq::AgentBuilder::new()
        .tls_connector(Arc::new(tls))
        // Nothing that identifies the player or the device.
        .user_agent("Paradox")
        .timeout_connect(Duration::from_secs(10))
        .timeout_read(Duration::from_secs(30))
        .build())
}

impl Source {
    fn open(s: &str) -> R<Self> {
        if s.starts_with("http://") || s.starts_with("https://") {
            let (base, feed_name) = if s.ends_with(".json") {
                let cut = s.rfind('/').unwrap() + 1;
                (s[..cut].to_string(), s[cut..].to_string())
            } else if s.ends_with('/') {
                (s.to_string(), FEED_FILE.to_string())
            } else {
                (format!("{s}/"), FEED_FILE.to_string())
            };
            Ok(Self::Http { base, feed_name, agent: http_agent()? })
        } else {
            let p = PathBuf::from(s);
            if p.is_file() {
                Ok(Self::Dir(p.parent().map(Path::to_path_buf).unwrap_or_default()))
            } else {
                Ok(Self::Dir(p))
            }
        }
    }

    fn feed(&self) -> R<Vec<u8>> {
        match self {
            Self::Dir(d) => fs::read(d.join(FEED_FILE)).map_err(|e| format!("{}: {e}", d.join(FEED_FILE).display())),
            Self::Http { base, feed_name, agent } => http_get(agent, &format!("{base}{feed_name}")),
        }
    }

    fn get(&self, base: &str, rel: &str) -> R<Vec<u8>> {
        match self {
            Self::Dir(d) if base.is_empty() => fs::read(d.join(rel)).map_err(|e| format!("{rel}: {e}")),
            Self::Dir(_) => http_get(&http_agent()?, &format!("{base}{rel}")),
            Self::Http { agent, .. } => http_get(agent, &format!("{base}{rel}")),
        }
    }

    /// Base URLs to spread range requests over: the game's own, or the feed's address and its mirrors.
    fn bases(&self, cat: &Catalog, entry: &CatalogEntry) -> Vec<String> {
        match self {
            _ if !entry.at.is_empty() => entry.at.clone(),
            Self::Dir(_) => vec![String::new()],
            Self::Http { base, .. } => std::iter::once(base.clone()).chain(cat.mirrors.iter().cloned()).collect(),
        }
    }

    fn get_range(&self, base: &str, rel: &str, offset: u64, len: u64) -> R<Vec<u8>> {
        match self {
            Self::Dir(_) if !base.is_empty() => http_range(&http_agent()?, &format!("{base}{rel}"), offset, len),
            Self::Dir(d) => {
                let f = File::open(d.join(rel)).map_err(|e| format!("{rel}: {e}"))?;
                let mut buf = vec![0u8; len as usize];
                read_exact_at(&f, &mut buf, offset).map_err(|e| format!("{rel}: {e}"))?;
                Ok(buf)
            }
            Self::Http { agent, .. } => http_range(agent, &format!("{base}{rel}"), offset, len),
        }
    }
}

fn http_get(agent: &ureq::Agent, url: &str) -> R<Vec<u8>> {
    let resp = agent.get(url).call().map_err(|e| format!("{url}: {e}"))?;
    let mut buf = Vec::new();
    resp.into_reader()
        .take(512 << 20)
        .read_to_end(&mut buf)
        .map_err(|e| format!("{url}: {e}"))?;
    Ok(buf)
}

fn http_range(agent: &ureq::Agent, url: &str, offset: u64, len: u64) -> R<Vec<u8>> {
    let resp = agent
        .get(url)
        .set("Range", &format!("bytes={}-{}", offset, offset + len - 1))
        .call()
        .map_err(|e| format!("{url}: {e}"))?;
    match resp.status() {
        206 => {}
        200 if offset == 0 => {} // the host ignored the range; the first `len` bytes are still right
        s => return Err(format!("{url}: HTTP {s} to a range request (the host must serve byte ranges)")),
    }
    let mut buf = Vec::with_capacity(len as usize);
    resp.into_reader()
        .take(len)
        .read_to_end(&mut buf)
        .map_err(|e| format!("{url}: {e}"))?;
    if buf.len() as u64 != len {
        return Err(format!("{url}: got {} of {len} bytes", buf.len()));
    }
    Ok(buf)
}

#[cfg(windows)]
fn read_exact_at(f: &File, mut buf: &mut [u8], mut off: u64) -> std::io::Result<()> {
    use std::os::windows::fs::FileExt;
    while !buf.is_empty() {
        let n = f.seek_read(buf, off)?;
        if n == 0 {
            return Err(std::io::ErrorKind::UnexpectedEof.into());
        }
        buf = &mut buf[n..];
        off += n as u64;
    }
    Ok(())
}

#[cfg(unix)]
fn read_exact_at(f: &File, buf: &mut [u8], off: u64) -> std::io::Result<()> {
    std::os::unix::fs::FileExt::read_exact_at(f, buf, off)
}

#[cfg(windows)]
fn write_all_at(f: &File, mut buf: &[u8], mut off: u64) -> std::io::Result<()> {
    use std::os::windows::fs::FileExt;
    while !buf.is_empty() {
        let n = f.seek_write(buf, off)?;
        buf = &buf[n..];
        off += n as u64;
    }
    Ok(())
}

#[cfg(unix)]
fn write_all_at(f: &File, buf: &[u8], off: u64) -> std::io::Result<()> {
    std::os::unix::fs::FileExt::write_all_at(f, buf, off)
}

fn show(source: &str, pubkey: Option<&str>) -> R<()> {
    let src = Source::open(source)?;
    let bytes = src.feed()?;
    let vk = pubkey.map(parse_public_key).transpose()?;
    let (cat, key) = open_feed(&bytes, vk.as_ref())?;
    match &vk {
        Some(_) => println!("Signature OK (key {key}), serial {}.", cat.serial),
        None => println!("Signature NOT checked (no --pubkey); the feed names key {key}. Serial {}.", cat.serial),
    }
    for m in &cat.mirrors {
        println!("Mirror: {m}");
    }
    for t in &cat.things {
        println!("Tool: {} {}{}", t.id, t.version, if t.url.is_empty() { String::new() } else { format!(" ({}) at {}", fmt_size(t.size), t.url) });
    }
    for s in &cat.soon {
        println!("Coming soon: {} ({}){}", s.title, s.id, if s.notes.is_empty() { String::new() } else { format!(": {}", s.notes) });
    }
    for g in &cat.games {
        println!(
            "\n{} {} [{}] ({})\n  {} | build {} | {}",
            g.title,
            g.version,
            g.kind,
            g.id,
            fmt_size(g.size),
            &g.build[..16.min(g.build.len())],
            g.pack
        );
        if g.kind == LAUNCHER_KIND {
            println!("  versionCode {} | signed by certificate {}", g.version_code, short(&g.signers.join(",")));
        }
        for (from, bytes) in &g.updates_from {
            println!("  update from {from}: {}", fmt_size(*bytes));
        }
        if !g.notes.is_empty() {
            println!("  notes: {}", g.notes);
        }
        if !g.at.is_empty() || matches!(src, Source::Http { .. }) {
            for base in src.bases(&cat, g) {
                match src.get_range(&base, &g.pack, 0, 8) {
                    Ok(b) if b == *b"PARADOX\0" || b == *b"GPACK01\0" || b.starts_with(b"PK\x03\x04") => {
                        println!("  ranges OK at {base}")
                    }
                    Ok(_) => println!("  WARNING {base}{}: not a pack or APK", g.pack),
                    Err(e) => println!("  WARNING {e}"),
                }
            }
        }
    }
    Ok(())
}

fn diff(old: &Path, new: &Path) -> R<()> {
    let a = pieces::index_file(old).map_err(|e| format!("{}: {e}", old.display()))?;
    let b = pieces::index_file(new).map_err(|e| format!("{}: {e}", new.display()))?;
    let plan = pieces::plan(&b, &a.locations(), None);
    println!("New build   : {} in {} pieces", fmt_size(b.file_size), b.lens.len());
    println!("Reused      : {} ({} pieces copied from the old pack)", fmt_size(plan.copy_bytes), plan.copies.len());
    println!(
        "Download    : {} in {} range request(s) ({:.1}% of a full download)",
        fmt_size(plan.fetch_bytes),
        plan.fetches.len(),
        100.0 * plan.fetch_bytes as f64 / b.file_size.max(1) as f64
    );
    if plan.fetch_bytes * 2 > b.file_size {
        println!("Hint        : most of the pack changed. Pack the new build with --base <old pack> to reuse its chunks.");
    }
    Ok(())
}

/// Downloads `game` from the feed, reusing `installed`. Returns the bytes downloaded.
pub fn update(source: &str, pubkey: &str, game: &str, installed: Option<&Path>, output: &Path, connections: usize) -> R<u64> {
    let start = Instant::now();
    let src = Source::open(source)?;
    let vk = parse_public_key(pubkey)?;
    let (cat, _) = open_feed(&src.feed()?, Some(&vk))?;
    let entry = cat
        .games
        .iter()
        .find(|g| g.id == game)
        .ok_or_else(|| format!("{game} is not in the feed"))?;
    let bases = src.bases(&cat, entry);
    let mut index_bytes = Err(String::from("no address"));
    for base in &bases {
        index_bytes = src.get(base, &entry.index);
        if index_bytes.is_ok() {
            break;
        }
    }
    let index_bytes = index_bytes?;
    if index_bytes.len() as u64 != entry.index_size || hex(&Sha256::digest(&index_bytes)) != entry.index_sha256 {
        return Err("piece index does not match the signed catalog".into());
    }
    let index = PieceIndex::decode(&index_bytes)?;
    if index.file_size != entry.size {
        return Err("piece index does not match the signed catalog".into());
    }

    let (local_file, local) = match installed {
        Some(p) => {
            let idx = pieces::index_file(p).map_err(|e| format!("{}: {e}", p.display()))?;
            if hex(&idx.file_sha256) == entry.sha256 {
                println!("{} is already this build.", p.display());
            }
            (Some(File::open(p).map_err(|e| e.to_string())?), idx.locations())
        }
        None => (None, HashMap::new()),
    };
    let plan = pieces::plan(&index, &local, None);
    let offsets = index.offsets();

    let partial = output.with_extension("paradox.partial");
    let out = File::create(&partial).map_err(|e| format!("{}: {e}", partial.display()))?;
    out.set_len(index.file_size).map_err(|e| e.to_string())?;

    // Pieces we have: copy, checking each one, and download the ones that fail the check.
    let mut refetch = Vec::new();
    if let Some(lf) = &local_file {
        for &(i, src_off) in &plan.copies {
            let mut buf = vec![0u8; index.lens[i] as usize];
            if read_exact_at(lf, &mut buf, src_off).is_ok() && pieces::piece_hash(&buf) == index.hashes[i] {
                write_all_at(&out, &buf, offsets[i]).map_err(|e| e.to_string())?;
            } else {
                refetch.push(pieces::FetchRange { offset: offsets[i], len: index.lens[i] as u64, first: i, end: i + 1 });
            }
        }
    }
    let mut ranges = plan.fetches.clone();
    ranges.extend(refetch);
    let total_fetch: u64 = ranges.iter().map(|r| r.len).sum();

    let queue = Mutex::new(ranges.into_iter().enumerate().collect::<Vec<_>>());
    let downloaded = std::sync::atomic::AtomicU64::new(0);
    let failure: Mutex<Option<String>> = Mutex::new(None);
    std::thread::scope(|s| {
        for _ in 0..connections {
            s.spawn(|| loop {
                let Some((n, r)) = queue.lock().unwrap().pop() else { break };
                if failure.lock().unwrap().is_some() {
                    break;
                }
                let mut last_err = String::new();
                let mut ok = false;
                for attempt in 0..(3 * bases.len()) {
                    let base = &bases[(n + attempt) % bases.len()];
                    match src.get_range(base, &entry.pack, r.offset, r.len) {
                        Ok(bytes) => {
                            let mut at = 0usize;
                            let mut good = true;
                            for i in r.first..r.end {
                                let piece = &bytes[at..at + index.lens[i] as usize];
                                if pieces::piece_hash(piece) != index.hashes[i] {
                                    good = false;
                                    break;
                                }
                                at += piece.len();
                            }
                            if !good {
                                last_err = format!("{base}{}: bytes do not match the signed index", entry.pack);
                                continue;
                            }
                            if let Err(e) = write_all_at(&out, &bytes, r.offset) {
                                last_err = e.to_string();
                                break;
                            }
                            downloaded.fetch_add(r.len, std::sync::atomic::Ordering::Relaxed);
                            ok = true;
                            break;
                        }
                        Err(e) => last_err = e,
                    }
                }
                if !ok {
                    *failure.lock().unwrap() = Some(last_err);
                    break;
                }
            });
        }
    });
    if let Some(e) = failure.into_inner().unwrap() {
        return Err(e);
    }
    out.sync_all().map_err(|e| e.to_string())?;
    drop(out);
    drop(local_file);

    // Whole-file check: the reference client is also the test of the publisher's output.
    let check = pieces::index_file(&partial).map_err(|e| e.to_string())?;
    if hex(&check.file_sha256) != entry.sha256 {
        return Err("the assembled pack does not match the signed catalog".into());
    }
    fs::rename(&partial, output).map_err(|e| format!("{}: {e}", output.display()))?;
    let secs = start.elapsed().as_secs_f64();
    let got = downloaded.into_inner();
    println!(
        "{} {} -> {}: downloaded {} of {} ({:.1}%), reused {}, {:.1} s ({}/s)",
        entry.title,
        entry.version,
        output.display(),
        fmt_size(got),
        fmt_size(entry.size),
        100.0 * got as f64 / entry.size.max(1) as f64,
        fmt_size(entry.size - total_fetch),
        secs,
        fmt_size((got as f64 / secs.max(0.001)) as u64)
    );
    Ok(got)
}

// ---------------------------------------------------------------------------------------------
// Privacy check

#[derive(Debug)]
pub struct Finding {
    pub place: String,
    pub what: String,
    pub context: String,
    pub count: usize,
}

/// Things that would tie a pack to its builder: the user name, home folder and computer name
/// of this PC, plus any `extra` words. Lowercase byte patterns with a label.
fn identity_needles(extra: &[String]) -> Vec<(String, Vec<u8>)> {
    let mut out: Vec<(String, Vec<u8>)> = Vec::new();
    let mut add = |label: &str, value: &str| {
        let v = value.trim().to_ascii_lowercase();
        if v.len() >= 3 && !out.iter().any(|(_, n)| n == v.as_bytes()) {
            out.push((label.to_string(), v.into_bytes()));
        }
    };
    for home_var in ["USERPROFILE", "HOME"] {
        if let Ok(home) = std::env::var(home_var) {
            add("home folder", &home);
            add("home folder", &home.replace('\\', "/"));
            add("home folder", &home.replace('\\', "\\\\"));
        }
    }
    for user_var in ["USERNAME", "USER"] {
        if let Ok(u) = std::env::var(user_var) {
            add("user name", &u);
        }
    }
    for host_var in ["COMPUTERNAME", "HOSTNAME"] {
        if let Ok(h) = std::env::var(host_var) {
            add("computer name", &h);
        }
    }
    for w in extra {
        add("private word", w);
    }
    out
}

/// Matches of `needle` (lowercase) in `hay`. In binary data a match only counts inside a run of
/// printable text, which rules out chance hits in compressed bytes. Returns (count, a context).
fn find_needle(hay: &[u8], needle: &[u8], binary: bool) -> (usize, String) {
    let printable = |b: u8| (0x20..0x7f).contains(&b);
    let mut count = 0;
    let mut context = String::new();
    if needle.is_empty() || hay.len() < needle.len() {
        return (0, context);
    }
    let first = needle[0];
    let mut i = 0;
    while i + needle.len() <= hay.len() {
        if hay[i].to_ascii_lowercase() == first
            && hay[i..i + needle.len()].iter().zip(needle).all(|(a, b)| a.to_ascii_lowercase() == *b)
        {
            let mut s = i;
            while s > 0 && printable(hay[s - 1]) && i - s < 200 {
                s -= 1;
            }
            let mut e = i + needle.len();
            while e < hay.len() && printable(hay[e]) && e - i < 200 {
                e += 1;
            }
            if !binary || e - s >= needle.len() + 4 {
                count += 1;
                if context.is_empty() {
                    context = String::from_utf8_lossy(&hay[s..e]).chars().take(140).collect();
                }
            }
            i += needle.len();
        } else {
            i += 1;
        }
    }
    (count, context)
}

/// Looks for identifying strings in a pack's metadata, file names, native code and text files.
/// Game data (textures, audio, levels) is not searched: short names turn up there by chance.
pub fn privacy_scan(pack: &Path, extra: &[String]) -> R<Vec<Finding>> {
    let needles = identity_needles(extra);
    let vfs = ParadoxVfs::mount(pack, None, 32 << 20).map_err(|e| format!("{}: {e}", pack.display()))?;
    let mut findings = Vec::new();
    let mut check = |place: &str, hay: &[u8], binary: bool| {
        for (label, n) in &needles {
            let (count, context) = find_needle(hay, n, binary);
            if count > 0 {
                findings.push(Finding { place: place.to_string(), what: label.clone(), context, count });
            }
        }
    };
    let meta = serde_json::to_vec(vfs.quick_meta()).unwrap_or_default();
    check("pack metadata", &meta, false);
    let port = serde_json::to_vec(&vfs.manifest().port).unwrap_or_default();
    check("port.json", &port, false);
    let names: Vec<u8> = vfs.manifest().files.iter().flat_map(|f| f.path.bytes().chain([b'\n'])).collect();
    check("file names", &names, false);
    for f in &vfs.manifest().files {
        let class = AssetClass::classify(&f.path);
        let code = f.executable || class == AssetClass::Executable;
        if !(code || class == AssetClass::ScriptOrText) || f.size > 256 << 20 {
            continue;
        }
        let bytes = vfs.read_all(&f.path).map_err(|e| format!("{}: {e}", f.path))?;
        check(&f.path, &bytes, code);
    }
    Ok(findings)
}

/// The same check for an APK: entry names, the manifest and resources, dex code, native
/// libraries and text files. Images, fonts and audio are skipped. Text in UTF-16 (binary XML)
/// is searched too.
pub fn privacy_scan_apk(apk: &Path, extra: &[String]) -> R<Vec<Finding>> {
    let needles = identity_needles(extra);
    let wide: Vec<(String, Vec<u8>)> =
        needles.iter().map(|(l, n)| (l.clone(), n.iter().flat_map(|&b| [b, 0]).collect())).collect();
    let mut f = File::open(apk).map_err(|e| format!("{}: {e}", apk.display()))?;
    let size = f.metadata().map_err(|e| e.to_string())?.len();
    let dir = apk::read_dir(&mut f, size).map_err(|e| format!("{} is not an APK: {e}", apk.display()))?;
    let mut findings = Vec::new();
    let mut check = |place: &str, hay: &[u8], binary: bool| {
        for (label, n) in &needles {
            let (count, context) = find_needle(hay, n, binary);
            if count > 0 {
                findings.push(Finding { place: place.to_string(), what: label.clone(), context, count });
            }
        }
        // UTF-16 text has a zero byte between letters, so any match of the wide form counts.
        for (label, n) in &wide {
            let (count, _) = find_needle(hay, n, false);
            if count > 0 {
                findings.push(Finding { place: place.to_string(), what: format!("{label} (UTF-16)"), context: String::new(), count });
            }
        }
    };
    let names: Vec<u8> = dir.entries.iter().flat_map(|e| e.name.bytes().chain([b'\n'])).collect();
    check("file names", &names, false);
    const MEDIA: [&str; 12] = [".png", ".webp", ".jpg", ".jpeg", ".gif", ".ttf", ".otf", ".ogg", ".mp3", ".wav", ".bik", ".mp4"];
    for e in &dir.entries {
        let lower = e.name.to_ascii_lowercase();
        if MEDIA.iter().any(|m| lower.ends_with(m)) || e.size > 256 << 20 {
            continue;
        }
        let bytes = apk::read_entry(&mut f, e, 256 << 20).map_err(|err| format!("{}: {err}", e.name))?;
        let text = [".txt", ".json", ".properties", ".version", ".md", ".mf", ".html"].iter().any(|t| lower.ends_with(t));
        check(&e.name, &bytes, !text);
    }
    Ok(findings)
}

fn print_findings(findings: &[Finding]) {
    if findings.is_empty() {
        return;
    }
    eprintln!("Privacy check: found things that point to you:");
    for f in findings {
        eprintln!("  {} — {} ({}x): {}", f.place, f.what, f.count, f.context);
    }
    eprintln!("Fixes: build native code with -ffile-prefix-map=<your home>=. (clang/NDK) and strip it");
    eprintln!("(llvm-strip --strip-debug); MSVC: /PDBALTPATH:%_PDB%; Rust: --remap-path-prefix.");
    eprintln!("Check port.json fields (developer, author) and file names. APKs: AGP strips native libraries in");
    eprintln!("release builds; paths in them come from __FILE__ (assert, logging): use -ffile-prefix-map.");
}

pub fn fmt_size(b: u64) -> String {
    const K: f64 = 1024.0;
    let f = b as f64;
    if f >= K * K * K {
        format!("{:.2} GB", f / (K * K * K))
    } else if f >= K * K {
        format!("{:.1} MB", f / (K * K))
    } else if f >= K {
        format!("{:.1} KB", f / K)
    } else {
        format!("{b} B")
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use paradox_core::{pack_directory, PackOptions};

    fn noise(seed: u64, len: usize) -> Vec<u8> {
        let mut x = seed.wrapping_mul(0x9E37_79B9_7F4A_7C15) | 1;
        (0..len)
            .map(|_| {
                x ^= x << 13;
                x ^= x >> 7;
                x ^= x << 17;
                x as u8
            })
            .collect()
    }

    fn write_game(dir: &Path, lib_seed: u64, version: &str) {
        fs::create_dir_all(dir.join("lib/arm64-v8a")).unwrap();
        fs::create_dir_all(dir.join("data")).unwrap();
        fs::write(
            dir.join("port.json"),
            format!(r#"{{"id":"demo_game","title":"Demo","version":"{version}","entry_lib":"lib/arm64-v8a/libgame.so","requires_disc":{{"id":"RDEMO1"}},"requires_copy":{{"title":"Demo 1 for PC","follows":{{"Demo 0":77}}}}}}"#),
        )
        .unwrap();
        for i in 0..6u64 {
            fs::write(dir.join(format!("data/level{i}.bin")), noise(i + 100, 300_000)).unwrap();
        }
        let mut lib = b"\x7fELF".to_vec();
        lib.extend(noise(lib_seed, 150_000));
        fs::write(dir.join("lib/arm64-v8a/libgame.so"), lib).unwrap();
    }

    #[test]
    fn history_keeps_every_version_once() {
        let rel = |b: &str, n: &str| Release { build: b.into(), notes: n.into(), ..Release::default() };
        // A feed from before histories: its last notes are the start.
        let old = CatalogEntry { build: "a".repeat(64), notes: "first".into(), ..CatalogEntry::default() };
        let h = history_with(Some(&old), rel("b", "second"));
        assert_eq!(h.iter().map(|r| r.notes.as_str()).collect::<Vec<_>>(), ["second", "first"]);
        assert_eq!(h[1].build, "a".repeat(16));
        // The same build again changes its notes and adds nothing.
        let now = CatalogEntry { build: "b".into(), history: h, ..CatalogEntry::default() };
        let h = history_with(Some(&now), rel("b", "second, spelled right"));
        assert_eq!(h.iter().map(|r| r.notes.as_str()).collect::<Vec<_>>(), ["second, spelled right", "first"]);
        // Never grows without end.
        let long = CatalogEntry { history: (0..200).map(|i| rel(&format!("x{i}"), "")).collect(), ..CatalogEntry::default() };
        assert_eq!(history_with(Some(&long), rel("n", "")).len(), HISTORY_MAX);
        // Nothing published yet.
        assert_eq!(history_with(None, rel("a", "x")).len(), 1);
    }

    #[test]
    fn publish_then_update_downloads_only_the_changed_code() {
        let work = tempfile::tempdir().unwrap();
        let w = work.path();
        let key = w.join("keys/pub.key");
        keygen(&key).unwrap();
        let pubkey = fs::read_to_string(key.with_extension("pub")).unwrap();
        let site = w.join("site");
        let opts = PackOptions { chunk_size: 64 * 1024, ..PackOptions::default() };

        // Announced first. Another one is announced, thought better of, and nothing wrong gets in.
        set_soon(&site, &key, "demo_game", Some("Demo"), "Almost there.", "#6BD43A").unwrap();
        set_soon(&site, &key, "other", Some("Other"), "", "").unwrap();
        assert!(set_soon(&site, &key, "Other Game", Some("Other"), "", "").is_err());
        assert!(set_soon(&site, &key, "third", Some("Third"), "", "green").is_err());
        assert!(set_soon(&site, &key, "third", Some(" "), "", "").is_err());
        assert!(set_soon(&site, &key, "third", None, "", "").is_err());
        let (cat, _) = open_feed(&fs::read(site.join(FEED_FILE)).unwrap(), None).unwrap();
        assert_eq!(cat.soon.iter().map(|s| s.title.as_str()).collect::<Vec<_>>(), ["Demo", "Other"]);

        let src = w.join("src");
        write_game(&src, 1, "1.0");
        let v1 = w.join("v1.paradox");
        pack_directory(&src, &v1, &opts).unwrap();
        publish(&v1, &site, &key, "first", None, 1, &[], true, false).unwrap();
        // The list says what a player has to bring, so launchers can tell them before the download.
        let (cat, _) = open_feed(&fs::read(site.join(FEED_FILE)).unwrap(), None).unwrap();
        assert_eq!(cat.soon.iter().map(|s| s.id.as_str()).collect::<Vec<_>>(), ["other"], "a game that has come isn't announced any more");
        assert!(set_soon(&site, &key, "demo_game", Some("Demo"), "", "").is_err());
        set_soon(&site, &key, "other", None, "", "").unwrap();
        let e = serde_json::to_value(&cat).unwrap()["games"][0].clone();
        assert_eq!((e["disc"].as_str(), e["copy"].as_str()), (Some("RDEMO1"), Some("Demo 1 for PC")));
        assert_eq!(e["copy_from"], serde_json::json!({ "Demo 0": 77 }));

        // Fresh download.
        let player = w.join("player.paradox");
        let got = update(site.to_str().unwrap(), &pubkey, "demo_game", None, &player, 3).unwrap();
        // Players get the pack plus the publisher's signature; the original stays untouched.
        let (original, received) = (fs::read(&v1).unwrap(), fs::read(&player).unwrap());
        assert!(received.starts_with(&original) && received.len() > original.len());
        assert_eq!(got, received.len() as u64);
        let vk = parse_public_key(&pubkey).unwrap();
        check_sign(&player, &vk).unwrap();
        assert!(check_sign(&v1, &vk).is_err());

        // Code-only update, packed against the build players have.
        write_game(&src, 2, "1.1");
        let v2 = w.join("v2.paradox");
        pack_directory(&src, &v2, &PackOptions { base_pack: Some(v1.clone()), ..opts.clone() }).unwrap();
        publish(&v2, &site, &key, "new code", None, 1, &[], true, false).unwrap();
        let (cat, _) = open_feed(&fs::read(site.join(FEED_FILE)).unwrap(), Some(&parse_public_key(&pubkey).unwrap())).unwrap();
        assert_eq!(cat.serial, 5, "two announced, one published, one taken back, one published");
        let entry = &cat.games[0];
        assert_eq!(entry.version, "1.1");
        let delta = *entry.updates_from.values().next().unwrap();

        let updated = w.join("player2.paradox");
        let got = update(site.to_str().unwrap(), &pubkey, "demo_game", Some(&player), &updated, 4).unwrap();
        assert!(fs::read(&updated).unwrap().starts_with(&fs::read(&v2).unwrap()));
        check_sign(&updated, &vk).unwrap();
        assert_eq!(got, delta);
        let full = fs::metadata(&v2).unwrap().len();
        assert!(got * 5 < full, "update downloaded {got} of {full}");

        // A feed signed by another key is refused.
        let other = w.join("keys/other.key");
        keygen(&other).unwrap();
        let other_pub = fs::read_to_string(other.with_extension("pub")).unwrap();
        assert!(update(site.to_str().unwrap(), &other_pub, "demo_game", None, &w.join("x.paradox"), 1).is_err());
        // And publishing with it needs --force.
        assert!(publish(&v2, &site, &other, "", None, 1, &[], true, false).is_err());
    }

    /// A little web server for one folder, ranges included. Returns its address.
    fn serve(folder: PathBuf) -> String {
        use std::io::{BufRead, BufReader, Write};
        let ear = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let address = format!("http://{}/", ear.local_addr().unwrap());
        std::thread::spawn(move || {
            for call in ear.incoming().flatten() {
                let folder = folder.clone();
                std::thread::spawn(move || {
                    let mut lines = BufReader::new(call.try_clone().unwrap()).lines().map_while(Result::ok);
                    let path = lines.next().unwrap_or_default().split(' ').nth(1).unwrap_or("/").trim_start_matches('/').to_string();
                    let range = lines.take_while(|l| !l.is_empty()).find_map(|l| l.to_ascii_lowercase().strip_prefix("range: bytes=").map(str::to_string));
                    let (state, body) = match (fs::read(folder.join(path)), range.as_deref().and_then(|r| r.split_once('-'))) {
                        (Err(_), _) => ("404 Not Found", Vec::new()),
                        (Ok(all), None) => ("200 OK", all),
                        (Ok(all), Some((a, b))) => ("206 Partial Content", all[a.parse().unwrap()..=b.parse::<usize>().unwrap()].to_vec()),
                    };
                    let mut call = call;
                    let _ = write!(call, "HTTP/1.1 {state}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", body.len());
                    let _ = call.write_all(&body);
                });
            }
        });
        address
    }

    #[test]
    fn a_game_can_have_a_place_of_its_own() {
        let work = tempfile::tempdir().unwrap();
        let w = work.path();
        let key = w.join("keys/pub.key");
        keygen(&key).unwrap();
        let pubkey = fs::read_to_string(key.with_extension("pub")).unwrap();
        let (site, home) = (w.join("site"), w.join("home"));
        write_game(&w.join("src"), 1, "1.0");
        let v1 = w.join("v1.paradox");
        pack_directory(&w.join("src"), &v1, &PackOptions { chunk_size: 64 * 1024, ..PackOptions::default() }).unwrap();

        // Without an address nobody would find the files, and an address has to be one.
        assert!(publish(&v1, &site, &key, "", Some((&home, &[])), 1, &[], true, false).is_err());
        assert!(publish(&v1, &site, &key, "", Some((&home, &["ftp://x/".to_string()])), 1, &[], true, false).is_err());
        assert!(!home.exists() && !site.exists(), "nothing is written before everything is right");

        fs::create_dir_all(&home).unwrap();
        let at = [serve(home.clone())];
        publish(&v1, &site, &key, "", Some((&home, &at)), 1, &[], true, false).unwrap();
        assert!(!site.join("games").exists() && home.join("games/demo_game").is_dir());
        let listed = || open_feed(&fs::read(site.join(FEED_FILE)).unwrap(), None).unwrap().0.games[0].clone();
        assert_eq!(listed().at, at);
        // The list lies in one place, the game comes from the other.
        let player = w.join("player.paradox");
        update(site.to_str().unwrap(), &pubkey, "demo_game", None, &player, 3).unwrap();
        assert!(fs::read(&player).unwrap().starts_with(&fs::read(&v1).unwrap()));
        // The next build keeps the address, and can't end up in the wrong folder.
        assert!(publish(&v1, &site, &key, "", None, 1, &[], true, false).unwrap_err().contains("--home"));
        publish(&v1, &site, &key, "again", Some((&home, &[])), 1, &[], true, false).unwrap();
        assert_eq!(listed().at, at);
        remove("demo_game", &site, &key, Some(&home)).unwrap();
        assert!(!home.join("games/demo_game").exists());
    }

    #[test]
    fn a_game_can_come_from_the_releases_of_its_project() {
        let work = tempfile::tempdir().unwrap();
        let w = work.path();
        let key = w.join("keys/pub.key");
        keygen(&key).unwrap();
        let pubkey = fs::read_to_string(key.with_extension("pub")).unwrap();
        // `files` stays on the publisher's PC. `online` is what the release pages have: one folder for each version, nothing in folders.
        let (site, files, online) = (w.join("site"), w.join("files"), w.join("online"));
        fs::create_dir_all(&online).unwrap();
        let at = [format!("{}me/demo/releases/download/{{version}}/", serve(online.clone()))];
        let listed = || open_feed(&fs::read(site.join(FEED_FILE)).unwrap(), None).unwrap().0.games[0].clone();
        let upload = |e: &CatalogEntry| {
            let there = online.join("me/demo/releases/download").join(&e.version);
            fs::create_dir_all(&there).unwrap();
            for name in [&e.pack, &e.index] {
                assert!(!name.contains('/'), "{name}: a release has no folders");
                fs::copy(files.join(name), there.join(name)).unwrap();
            }
        };
        let build = |n: u64, version: &str| {
            let src = w.join("src");
            write_game(&src, n, version);
            let out = w.join(format!("v{n}.paradox"));
            pack_directory(&src, &out, &PackOptions { chunk_size: 64 * 1024, ..PackOptions::default() }).unwrap();
            out
        };
        let v1 = build(1, "1.0");
        publish(&v1, &site, &key, "", Some((&files, &at)), 1, &[], true, false).unwrap();
        assert!(listed().at[0].ends_with("/me/demo/releases/download/1.0/"));
        upload(&listed());
        let player = w.join("player.paradox");
        update(site.to_str().unwrap(), &pubkey, "demo_game", None, &player, 3).unwrap();
        assert!(fs::read(&player).unwrap().starts_with(&fs::read(&v1).unwrap()));

        // The next version is another release, so its address has to be named again. The size of the update is known.
        let v2 = build(2, "1.1");
        assert!(publish(&v2, &site, &key, "", Some((&files, &[])), 1, &[], true, false).unwrap_err().contains("--at"));
        publish(&v2, &site, &key, "", Some((&files, &at)), 1, &[], true, false).unwrap();
        let e = listed();
        assert!(e.at[0].ends_with("/1.1/") && e.updates_from.len() == 1);
        upload(&e);
        update(site.to_str().unwrap(), &pubkey, "demo_game", Some(&player), &w.join("next.paradox"), 3).unwrap();
        assert!(fs::read(w.join("next.paradox")).unwrap().starts_with(&fs::read(&v2).unwrap()));

        // A version that can't be part of an address names no release.
        let odd = build(3, "1.2 beta");
        assert!(publish(&odd, &site, &key, "", Some((&files, &at)), 1, &[], true, false).unwrap_err().contains("1.2 beta"));
        remove("demo_game", &site, &key, Some(&files)).unwrap();
        assert!(!files.join(&e.pack).exists() && !files.join(&e.index).exists());
    }

    const LAUNCHER_ID: &str = "com.paradox.launcher";

    /// A launcher APK: new code (`dex_seed`) changes classes.dex, and its size, so every entry
    /// after it moves; the native library and the assets stay the same.
    fn write_launcher(path: &Path, version_code: u32, dex_seed: u64, cert: Option<&[u8]>, lib_note: &str) {
        use crate::apk::testing::{manifest_xml, write_apk};
        let mut lib = b"\x7fELF".to_vec();
        lib.extend(noise(42, 600_000));
        lib.extend_from_slice(lib_note.as_bytes());
        write_apk(
            path,
            &[
                ("AndroidManifest.xml", manifest_xml(LAUNCHER_ID, version_code, &format!("1.{version_code}")), true),
                ("classes.dex", noise(dex_seed, 90_000 + 7_000 * dex_seed as usize), false),
                ("lib/arm64-v8a/libhost.so", lib, true),
                ("assets/licenses/OFL.txt", b"Licensed under the SIL Open Font License.\n".repeat(300), true),
            ],
            cert,
        );
    }

    #[test]
    fn launcher_apk_update_downloads_only_the_changed_entries() {
        let work = tempfile::tempdir().unwrap();
        let w = work.path();
        let key = w.join("keys/pub.key");
        keygen(&key).unwrap();
        let pubkey = fs::read_to_string(key.with_extension("pub")).unwrap();
        let site = w.join("site");

        let v1 = w.join("v1.apk");
        write_launcher(&v1, 1, 1, Some(b"cert A"), "");
        let e1 = publish_apk(&v1, &site, &key, "", "Paradoxity Launcher", None, 1, &[], false, false).unwrap();
        assert_eq!(e1.kind, LAUNCHER_KIND);
        assert_eq!((e1.version_code, e1.version.as_str()), (1, "1.1"));
        assert_eq!(e1.pack, format!("launcher/{LAUNCHER_ID}/{}.apk", &e1.sha256[..16]));
        assert_eq!(e1.signers, vec![hex(&Sha256::digest(b"cert A"))]);
        assert_eq!(fs::read(site.join(&e1.pack)).unwrap(), fs::read(&v1).unwrap());

        let v2 = w.join("v2.apk");
        write_launcher(&v2, 2, 2, Some(b"cert A"), "");
        let e2 = publish_apk(&v2, &site, &key, "Faster start", "Paradoxity Launcher", None, 1, &[], false, false).unwrap();
        let (cat, _) = open_feed(&fs::read(site.join(FEED_FILE)).unwrap(), Some(&parse_public_key(&pubkey).unwrap())).unwrap();
        assert_eq!(cat.serial, 2);
        let listed = cat.games.iter().find(|g| g.id == LAUNCHER_ID).unwrap();
        assert_eq!((listed.version_code, listed.notes.as_str()), (2, "Faster start"));
        let delta = e2.updates_from[&e1.sha256[..16]];

        // The player's launcher has v1: only the new dex, the manifest and the zip tables download.
        let got_apk = w.join("got.apk");
        let got = update(site.to_str().unwrap(), &pubkey, LAUNCHER_ID, Some(&v1), &got_apk, 3).unwrap();
        assert_eq!(fs::read(&got_apk).unwrap(), fs::read(&v2).unwrap());
        assert_eq!(got, delta);
        assert!(got * 4 < e2.size, "update downloaded {got} of {}", e2.size);

        // What publish-apk refuses: going back, reusing a versionCode, another signer, no v2/v3.
        assert!(publish_apk(&v1, &site, &key, "", "Paradoxity Launcher", None, 1, &[], false, false).is_err());
        let same_code = w.join("v2b.apk");
        write_launcher(&same_code, 2, 3, Some(b"cert A"), "");
        assert!(publish_apk(&same_code, &site, &key, "", "Paradoxity Launcher", None, 1, &[], false, false).is_err());
        let other_signer = w.join("v3.apk");
        write_launcher(&other_signer, 3, 3, Some(b"cert B"), "");
        assert!(publish_apk(&other_signer, &site, &key, "", "Paradoxity Launcher", None, 1, &[], false, false).is_err());
        let unsigned = w.join("v4.apk");
        write_launcher(&unsigned, 4, 4, None, "");
        assert!(publish_apk(&unsigned, &site, &key, "", "Paradoxity Launcher", None, 1, &[], false, false).is_err());
        // Somebody's own build starts games nobody signed: never for players, whatever else is right about it.
        let own = w.join("v5.apk");
        let manifest = crate::apk::testing::manifest_xml(LAUNCHER_ID, 5, "5.0");
        crate::apk::testing::write_apk(&own, &[("AndroidManifest.xml", manifest, true), (OWN_BUILD, b"own".to_vec(), true)], Some(b"cert A"));
        assert!(publish_apk(&own, &site, &key, "", "Paradoxity Launcher", None, 1, &[], true, true).unwrap_err().contains("own build"));
        // Publishing the same APK again changes nothing for players.
        let again = publish_apk(&v2, &site, &key, "Faster start", "Paradoxity Launcher", None, 1, &[], false, false).unwrap();
        assert_eq!(again.sha256, e2.sha256);

        // `feed remove` takes the launcher off, files included.
        remove(LAUNCHER_ID, &site, &key, None).unwrap();
        assert!(!site.join("launcher").join(LAUNCHER_ID).exists());
    }

    #[test]
    fn apk_privacy_check_finds_builder_names_in_code_and_utf16_text() {
        let work = tempfile::tempdir().unwrap();
        let w = work.path();
        let key = w.join("k.key");
        keygen(&key).unwrap();
        let words = vec!["Zebracorn".to_string()];

        let clean = w.join("clean.apk");
        write_launcher(&clean, 1, 1, Some(b"cert A"), "");
        assert!(privacy_scan_apk(&clean, &words).unwrap().is_empty());

        let leaky = w.join("leaky.apk");
        write_launcher(&leaky, 1, 1, Some(b"cert A"), "\0/home/zebracorn/src/host.cpp\0");
        let found = privacy_scan_apk(&leaky, &words).unwrap();
        assert!(found.iter().any(|f| f.place == "lib/arm64-v8a/libhost.so" && f.context.contains("/home/zebracorn/")), "{found:?}");
        assert!(publish_apk(&leaky, &w.join("site"), &key, "", "Paradoxity Launcher", None, 1, &words, false, false).is_err());

        // Binary XML keeps its strings in UTF-16.
        let wide = w.join("wide.apk");
        let label: Vec<u8> = "Zebracorn's launcher".encode_utf16().flat_map(|u| u.to_le_bytes()).collect();
        crate::apk::testing::write_apk(&wide, &[("res/values.xml", label, true)], Some(b"cert A"));
        assert!(privacy_scan_apk(&wide, &words).unwrap().iter().any(|f| f.what.contains("UTF-16")));
    }

    #[test]
    fn the_launchers_own_list_of_drivers_can_be_signed() {
        // The tools also live without the launcher beside them.
        let Ok(text) = fs::read_to_string(concat!(env!("CARGO_MANIFEST_DIR"), "/../../android-app/app/src/main/assets/drivers.json")) else { return };
        let mut list: serde_json::Value = serde_json::from_str(&text).unwrap();
        assert!(check_drivers(&list).unwrap() >= 14);
        list["drivers"][0]["url"] = "http://example.org/x.zip".into();
        assert!(check_drivers(&list).is_err());
        list["drivers"] = serde_json::json!([]);
        assert!(check_drivers(&list).is_err());
    }

    #[test]
    fn a_tool_goes_only_forward() {
        let dir = tempfile::tempdir().unwrap();
        let (site, key, exe) = (dir.path().join("site"), dir.path().join("feed.pem"), dir.path().join("ParadoxPacker.exe"));
        keygen(&key).unwrap();
        fs::write(&exe, b"MZ first").unwrap();
        let at = "https://example.org/packer-{version}/ParadoxPacker.exe";
        let put = |v: &str, f: Option<(&Path, &str)>| set_thing(&site, &key, "packer", v, f, "", &[]);
        put("0.9.0", Some((&exe, at))).unwrap();
        put("0.9.0", Some((&exe, at))).unwrap();
        fs::write(&exe, b"MZ second").unwrap();
        assert!(put("0.9.0", Some((&exe, at))).unwrap_err().contains("raise the number"));
        put("0.10.0", Some((&exe, at))).unwrap();
        assert!(put("0.9.9", Some((&exe, at))).unwrap_err().contains("Nobody goes back"));
        for bad in ["1.0", "1.0.0.1.2", "one", "1.0.0-beta"] {
            assert!(put(bad, None).is_err(), "{bad}");
        }
        assert!(put("1.0.0", Some((&exe, "http://example.org/x"))).is_err() && put("1.0.0", Some((&exe, "https://example.org/$(x)"))).is_err());
        set_thing(&site, &key, "kit", "0.3.0", None, "", &[]).unwrap();
        // The owner's words, plain and as Windows writes them.
        for text in [b"path C:/somebody/secretword/x".to_vec(), "a secretword in here".encode_utf16().flat_map(u16::to_le_bytes).collect()] {
            fs::write(&exe, text).unwrap();
            assert!(set_thing(&site, &key, "packer", "2.0.0", Some((&exe, at)), "", &["secretword".into()]).is_err());
        }
        let sk = load_signing_key(&key).unwrap();
        let cat = load_site_catalog(&site, &sk, false).unwrap();
        assert_eq!(cat.things.iter().map(|t| (t.id.as_str(), t.version.as_str(), t.url.as_str(), t.size)).collect::<Vec<_>>(),
            [("kit", "0.3.0", "", 0), ("packer", "0.10.0", "https://example.org/packer-0.10.0/ParadoxPacker.exe", 9)]);
    }

    #[test]
    fn tampered_catalog_fails_the_signature() {
        let work = tempfile::tempdir().unwrap();
        let key = work.path().join("k.key");
        keygen(&key).unwrap();
        let sk = load_signing_key(&key).unwrap();
        let cat = Catalog { format: 1, serial: 5, ..Catalog::default() };
        let signed = sign_feed(&cat, &sk).unwrap();
        assert!(open_feed(&signed, Some(sk.verifying_key())).is_ok());
        let mut feed: SignedFeed = serde_json::from_slice(&signed).unwrap();
        feed.catalog = B64.encode(br#"{"format":1,"serial":6,"games":[]}"#);
        let forged = serde_json::to_vec(&feed).unwrap();
        assert!(open_feed(&forged, Some(sk.verifying_key())).is_err());
    }

    #[test]
    fn needles_count_only_inside_text_in_binaries() {
        let mut bin = noise(3, 4096);
        bin[100..104].copy_from_slice(b"\x01ab\x02");
        bin.extend_from_slice(b"\0C:\\Users\\Someone\\src\\main.cpp\0");
        assert_eq!(find_needle(&bin, b"someone", true).0, 1);
        assert_eq!(find_needle(b"xx\x01ab\x02yy", b"ab", true).0, 0);
        assert_eq!(find_needle(b"Author: SOMEONE", b"someone", false), (1, "Author: SOMEONE".to_string()));
    }
}
