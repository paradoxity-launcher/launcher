// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! Who made the mods of a modpack, out of the mods' own files: name, maker, version, page, licence and picture.
//!
//! The launcher shows them as a wall of cards (`credits` in the kit's docs/GAME.md). Nothing is made up: a mod that names
//! no maker is reported, so that a person looks it up and writes it into the list of [`Known`] ones.

use std::collections::BTreeMap;
use std::io::{Cursor, Read};
use std::path::{Path, PathBuf};

use image::imageops::FilterType;
use image::{DynamicImage, GenericImageView, ImageFormat, RgbaImage};
use rayon::prelude::*;
use serde::{Deserialize, Serialize};

/// Width and height of a picture in the list.
pub const SIDE: u32 = 128;
/// What a mod may bring at most. Whoever has more in there didn't mean a small picture.
const MOST_PICTURE: u64 = 24 << 20;

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Credit {
    pub id: String,
    pub name: String,
    /// Empty: it doesn't say.
    pub by: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub version: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub link: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub license: String,
    /// A file beside the list, or empty.
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub pic: String,
}

#[derive(Debug, Default, Serialize, Deserialize)]
pub struct List {
    pub v: u32,
    pub things: Vec<Credit>,
}

/// What a person looked up, by mod id. Only what is given replaces what the mod says.
pub type Known = BTreeMap<String, BTreeMap<String, String>>;

/// What CurseForge knows about the file of a mod (`minecraftinstance.json` in the player's folder).
#[derive(Debug, Clone, Default)]
pub struct Sold {
    pub name: String,
    pub by: String,
    pub link: String,
    pub thumb: String,
}

/// By file name.
pub type Shop = BTreeMap<String, Sold>;

pub fn shop(json: &[u8]) -> Result<Shop, String> {
    let d: serde_json::Value = serde_json::from_slice(json).map_err(|e| e.to_string())?;
    let text = |v: &serde_json::Value, k: &str| clean(v[k].as_str().unwrap_or_default());
    Ok(d["installedAddons"].as_array().into_iter().flatten().filter_map(|a| {
        let file = [&a["installedFile"]["fileName"], &a["fileNameOnDisk"]].iter().find_map(|f| f.as_str())?.to_string();
        let all = a["authors"].as_array().map(|l| l.iter().map(|p| text(p, "name")).filter(|n| !n.is_empty()).take(4).collect::<Vec<_>>().join(", ")).unwrap_or_default();
        let thumb = text(a, "thumbnailUrl");
        Some((file, Sold { name: text(a, "name"), by: if all.is_empty() { text(a, "primaryAuthor") } else { all }, link: page(&text(a, "webSiteURL")),
            thumb: if thumb.starts_with(PICTURES) { thumb } else { String::new() } }))
    }).collect())
}

/// Where CurseForge keeps the pictures of the mods.
pub const PICTURES: &str = "https://media.forgecdn.net/avatars/";

#[derive(Debug, Default)]
pub struct Made {
    pub list: Vec<Credit>,
    pub pictures: Vec<(String, Vec<u8>)>,
    /// Files that say nothing about themselves, and mods without a maker.
    pub unknown: Vec<String>,
    /// Mods without a picture of their own, and where CurseForge has one.
    pub elsewhere: Vec<(String, String)>,
}

impl Made {
    /// Gives a mod the picture that was fetched for it.
    pub fn picture(&mut self, id: &str, bytes: &[u8]) -> bool {
        let (Some(c), Some(pic)) = (self.list.iter_mut().find(|c| c.id == id), small(bytes)) else { return false };
        c.pic = format!("{id}.webp");
        self.pictures.push((c.pic.clone(), pic));
        true
    }
}

/// Reads all mods. A mod speaks for itself first, `shop` fills what it leaves out, and its page is the one there, where its
/// maker earns something. `leave`: ids or file names that are no work of somebody else, such as our own.
pub fn read(jars: &[PathBuf], shop: &Shop, known: &Known, leave: &[String]) -> Result<Made, String> {
    let mut read: Vec<(String, Option<(Credit, Option<Vec<u8>>)>)> = jars
        .par_iter()
        .map(|jar| {
            let file = jar.file_name().unwrap_or_default().to_string_lossy().into_owned();
            one(jar, known).map(|c| (file.clone(), c)).map_err(|e| format!("{file}: {e}"))
        })
        .collect::<Result<_, _>>()?;
    read.sort_by_key(|(file, c)| (c.as_ref().map(|c| c.0.name.to_lowercase()), file.clone()));
    let mut made = Made::default();
    for (file, credit) in read {
        let sold = shop.get(&file);
        let (mut c, picture) = match (credit, sold) {
            (Some(c), _) => c,
            (None, Some(s)) if !leave.contains(&file) => (Credit { id: s.link.rsplit('/').next().unwrap_or_default().to_string(), name: s.name.clone(), ..Default::default() }, None),
            _ => { if !leave.contains(&file) { made.unknown.push(file); } continue; }
        };
        if let Some(s) = sold {
            if c.by.is_empty() { c.by = s.by.clone(); }
            if c.name == c.id { c.name = s.name.clone(); }
            if !s.link.is_empty() { c.link = s.link.clone(); }
        }
        if leave.contains(&c.id) || leave.contains(&file) || made.list.iter().any(|l| l.id == c.id) { continue; }
        if c.by.is_empty() { made.unknown.push(format!("{} ({file})", c.id)); }
        if let Some(bytes) = picture {
            c.pic = format!("{}.webp", c.id);
            made.pictures.push((c.pic.clone(), bytes));
        } else if let Some(s) = sold.filter(|s| !s.thumb.is_empty()) {
            made.elsewhere.push((c.id.clone(), s.thumb.clone()));
        }
        made.list.push(c);
    }
    // "[Let's Do] API" stands under L.
    made.list.sort_by_key(|c| c.name.trim_start_matches(|x: char| !x.is_alphanumeric()).to_lowercase());
    Ok(made)
}

/// The list as the launcher reads it.
pub fn list_json(made: &Made) -> Vec<u8> {
    serde_json::to_vec(&List { v: 1, things: made.list.clone() }).expect("plain text")
}

pub fn write(made: &Made, folder: &Path) -> std::io::Result<()> {
    std::fs::create_dir_all(folder)?;
    std::fs::write(folder.join("list.json"), list_json(made))?;
    made.pictures.iter().try_for_each(|(name, bytes)| std::fs::write(folder.join(name), bytes))
}

type Jar = zip::ZipArchive<std::fs::File>;

fn one(path: &Path, known: &Known) -> Result<Option<(Credit, Option<Vec<u8>>)>, String> {
    let mut jar = zip::ZipArchive::new(std::fs::File::open(path).map_err(|e| e.to_string())?).map_err(|e| e.to_string())?;
    let Some(text) = ["META-INF/neoforge.mods.toml", "META-INF/mods.toml"].iter().find_map(|n| take(&mut jar, n, 1 << 20)) else {
        return Ok(None);
    };
    let about: toml::Table = String::from_utf8_lossy(&text).trim_start_matches('\u{feff}').parse().map_err(|e: toml::de::Error| e.message().to_string())?;
    let first = about.get("mods").and_then(|m| m.as_array()).and_then(|m| m.first()).and_then(|m| m.as_table()).cloned().unwrap_or_default();
    let say = |key: &str| {
        let v = first.get(key).or_else(|| about.get(key));
        clean(&match v {
            Some(toml::Value::String(s)) => s.clone(),
            Some(toml::Value::Array(a)) => a.iter().filter_map(|x| x.as_str()).collect::<Vec<_>>().join(", "),
            _ => String::new(),
        })
    };
    let id = say("modId");
    if id.is_empty() || !id.chars().all(|c| c.is_ascii_alphanumeric() || "_-.".contains(c)) { return Ok(None); }
    let mut c = Credit { name: say("displayName"), by: people(&say("authors")), link: page(&say("displayURL")), license: say("license"), ..Default::default() };
    c.version = match say("version") {
        v if v.contains("${") => made_version(&mut jar).unwrap_or_default(),
        v => v,
    };
    if c.name.is_empty() || c.name.contains("${") { c.name = id.clone(); }
    if let Some(k) = known.get(&id) {
        for (what, value) in k {
            match what.as_str() { "name" => c.name = value.clone(), "by" => c.by = value.clone(), "link" => c.link = value.clone(), "license" => c.license = value.clone(), _ => return Err(format!("unknown word {what}")) }
        }
    }
    let logo = say("logoFile");
    let picture = [logo.trim_start_matches('/').to_string(), format!("assets/{id}/{logo}"), format!("assets/{id}/icon.png"), "icon.png".into(), "logo.png".into(), "pack.png".into()]
        .iter().filter(|n| !n.is_empty() && !n.ends_with('/')).find_map(|n| take(&mut jar, n, MOST_PICTURE).and_then(|b| small(&b)));
    c.id = id;
    Ok(Some((c, picture)))
}

fn take(jar: &mut Jar, name: &str, most: u64) -> Option<Vec<u8>> {
    let mut f = jar.by_name(name).ok()?;
    if !f.is_file() || f.size() > most { return None; }
    let mut b = Vec::with_capacity(f.size() as usize);
    f.by_ref().take(most).read_to_end(&mut b).ok()?;
    Some(b)
}

/// `${file.jarVersion}` means the version in the jar's own description.
fn made_version(jar: &mut Jar) -> Option<String> {
    let text = String::from_utf8(take(jar, "META-INF/MANIFEST.MF", 1 << 20)?).ok()?;
    text.lines().find_map(|l| l.strip_prefix("Implementation-Version:")).map(clean)
}

/// One line, no colour codes of the game, no doubled spaces.
fn clean(text: &str) -> String {
    let mut out = String::new();
    let mut code = false;
    for c in text.chars() {
        if code { code = false; continue; }
        if c == '\u{a7}' { code = true; continue; }
        out.push(if c.is_control() { ' ' } else { c });
    }
    out.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// "By X" and "X, Y & Z" become a plain list. Placeholders of a template count as nobody.
fn people(text: &str) -> String {
    let t = text.trim_start_matches("By ").trim_start_matches("by ").trim_matches(|c| c == '[' || c == ']' || c == '"').trim();
    let nobody = ["", "unknown", "author", "authors", "me", "you", "your name", "example", "none"];
    if nobody.contains(&t.to_lowercase().as_str()) || t.contains("${") { String::new() } else { t.to_string() }
}

/// Only ordinary web pages.
fn page(text: &str) -> String {
    let ok = (text.starts_with("https://") || text.starts_with("http://")) && !text.contains(char::is_whitespace) && !text.contains("example.") && text.len() < 300;
    if ok { text.replacen("http://", "https://", 1) } else { String::new() }
}

/// The picture as a square. Pictures made of few dots keep their hard edges, a wide banner gives its middle.
fn small(bytes: &[u8]) -> Option<Vec<u8>> {
    let img = image::load_from_memory(bytes).ok()?;
    let (w, h) = img.dimensions();
    if w == 0 || h == 0 || w > 8192 || h > 8192 { return None; }
    let img = if w > h * 2 || h > w * 2 { let s = w.min(h); img.crop_imm((w - s) / 2, (h - s) / 2, s, s) } else { img };
    let (w, h) = img.dimensions();
    let long = w.max(h);
    let (nw, nh) = ((w * SIDE / long).max(1), (h * SIDE / long).max(1));
    let part = img.resize_exact(nw, nh, if long <= 64 { FilterType::Nearest } else { FilterType::Lanczos3 }).to_rgba8();
    let mut out = RgbaImage::new(SIDE, SIDE);
    image::imageops::overlay(&mut out, &part, ((SIDE - nw) / 2).into(), ((SIDE - nh) / 2).into());
    let mut webp = Cursor::new(Vec::new());
    DynamicImage::ImageRgba8(out).write_to(&mut webp, ImageFormat::WebP).ok()?;
    Some(webp.into_inner())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    fn jar(dir: &Path, name: &str, files: &[(&str, &[u8])]) -> PathBuf {
        let path = dir.join(name);
        let mut z = zip::ZipWriter::new(std::fs::File::create(&path).unwrap());
        for (n, b) in files {
            z.start_file(*n, zip::write::SimpleFileOptions::default()).unwrap();
            z.write_all(b).unwrap();
        }
        z.finish().unwrap();
        path
    }

    fn png(w: u32, h: u32) -> Vec<u8> {
        let mut b = Cursor::new(Vec::new());
        DynamicImage::ImageRgba8(RgbaImage::from_fn(w, h, |x, _| image::Rgba(if x % 2 == 0 { [255, 0, 0, 255] } else { [0, 0, 255, 255] }))).write_to(&mut b, ImageFormat::Png).unwrap();
        b.into_inner()
    }

    #[test]
    fn mods_say_who_made_them() {
        let dir = tempfile::tempdir().unwrap();
        let d = dir.path();
        let cogs = "license='MIT'\n[[mods]]\nmodId='cogs'\ndisplayName='\u{a7}6Cogs  and Wheels '\nversion='${file.jarVersion}'\nauthors='By Ada, Bob'\nlogoFile='cogs.png'\ndisplayURL='http://cogs.dev/page'".as_bytes();
        let jars = [
            jar(d, "b.jar", &[("META-INF/neoforge.mods.toml", cogs), ("META-INF/MANIFEST.MF", b"A: b\r\nImplementation-Version: 6.0.1\r\n"), ("cogs.png", &png(16, 16))]),
            jar(d, "a.jar", &[("META-INF/mods.toml", b"authors=['Cy','Di']\n[[mods]]\nmodId='ale'\nversion='2'\nauthors='${mod_authors}'")]),
            jar(d, "lib.jar", &[("x.txt", b"nothing")]),
            jar(d, "ours.jar", &[("META-INF/neoforge.mods.toml", b"[[mods]]\nmodId='ours'")]),
        ];
        let made = read(&jars, &Shop::new(), &Known::new(), &["ours".into()]).unwrap();
        assert_eq!(made.list.iter().map(|c| (c.id.as_str(), c.name.as_str(), c.by.as_str(), c.version.as_str())).collect::<Vec<_>>(),
            [("ale", "ale", "", "2"), ("cogs", "Cogs and Wheels", "Ada, Bob", "6.0.1")]);
        assert_eq!((made.list[1].link.as_str(), made.list[1].license.as_str(), made.list[1].pic.as_str()), ("https://cogs.dev/page", "MIT", "cogs.webp"));
        assert_eq!(made.unknown, ["lib.jar", "ale (a.jar)"]);
        // A picture of 16 dots stays sharp: two colours, nothing between them.
        let pic = image::load_from_memory(&made.pictures[0].1).unwrap().to_rgba8();
        assert_eq!(pic.dimensions(), (SIDE, SIDE));
        assert!(pic.pixels().all(|p| p.0 == [255, 0, 0, 255] || p.0 == [0, 0, 255, 255]));

        let known: Known = [("ale".to_string(), [("by".to_string(), "Eve".to_string())].into())].into();
        assert_eq!(read(&jars, &Shop::new(), &known, &[]).unwrap().list[0].by, "Eve");
        write(&made, &d.join("out")).unwrap();
        let back: List = serde_json::from_slice(&std::fs::read(d.join("out/list.json")).unwrap()).unwrap();
        assert_eq!((back.v, back.things), (1, made.list));
        assert!(d.join("out/cogs.webp").is_file());

        // CurseForge fills the holes, gives the page, and says where a missing picture is. Only its own server counts for that.
        let shop = shop(br#"{"installedAddons":[
            {"name":"Ale & Beer","authors":[{"name":"Di"},{"name":"Cy"}],"webSiteURL":"https://www.curseforge.com/minecraft/mc-mods/ale","thumbnailUrl":"https://media.forgecdn.net/avatars/1.png","installedFile":{"fileName":"a.jar"}},
            {"name":"A Library","primaryAuthor":"Flo","webSiteURL":"https://www.curseforge.com/minecraft/mc-mods/a-library","thumbnailUrl":"https://elsewhere.net/2.png","fileNameOnDisk":"lib.jar"},
            {"name":"Cogs (new)","primaryAuthor":"Ada","webSiteURL":"https://www.curseforge.com/minecraft/mc-mods/cogs","installedFile":{"fileName":"b.jar"}}]}"#).unwrap();
        let mut made = read(&jars, &shop, &Known::new(), &["ours".into()]).unwrap();
        assert_eq!(made.list.iter().map(|c| (c.id.as_str(), c.name.as_str(), c.by.as_str())).collect::<Vec<_>>(),
            [("a-library", "A Library", "Flo"), ("ale", "Ale & Beer", "Di, Cy"), ("cogs", "Cogs and Wheels", "Ada, Bob")]);
        assert_eq!(made.list[2].link, "https://www.curseforge.com/minecraft/mc-mods/cogs");
        assert_eq!(made.elsewhere, [("ale".to_string(), "https://media.forgecdn.net/avatars/1.png".to_string())]);
        assert!(made.unknown.is_empty() && made.picture("ale", &png(300, 200)) && !made.picture("ale", b"no picture"));
        assert_eq!(made.list[1].pic, "ale.webp");
    }
}
