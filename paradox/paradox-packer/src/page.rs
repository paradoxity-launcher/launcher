// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! Paradox Packer for players: a page in the browser, served by this program to this PC only.
//! Finding the copy, comparing, packing, and then sending the file to the phone in the same Wi-Fi.

use crate::gather::{folders, look, pack, Folders, Look};
use crate::renew;
use paradox_core::needs::Needs;
use serde_json::json;
use std::io::{BufRead, BufReader, Read, Seek, SeekFrom, Write};
use std::net::{Ipv4Addr, TcpListener, TcpStream, UdpSocket};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering::Relaxed};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

const PAGE: &str = include_str!("page.html");
const FONTS: [(&str, &[u8]); 2] = [("/regular.ttf", include_bytes!("../../../brand/fonts/Archivo-regular.ttf")), ("/semibold.ttf", include_bytes!("../../../brand/fonts/Archivo-semibold.ttf"))];

/// What the page shows.
#[derive(Clone, Default)]
enum Step {
    /// Whether there is a newer version of this program, and then its loading.
    #[default]
    Renewing,
    Looking,
    /// No copy of this game on the PC, as far as we know.
    Where { wrong: bool },
    /// Something is missing, or another file.
    Part { at: PathBuf, missing: Vec<String>, other: Vec<String> },
    Found { at: PathBuf, files: usize, own: usize, size: u64, room: u64 },
    Packing,
    Ready { file: PathBuf, size: u64 },
    Trouble { why: String },
}

pub struct Desk {
    needs: Needs,
    /// Where the finished file goes.
    out: PathBuf,
    step: Mutex<Step>,
    found: Mutex<Option<(Folders, Look)>>,
    part: (AtomicU64, AtomicU64),
    stop: AtomicBool,
    busy: AtomicBool,
    /// The address for the phone, and how much it has of the file.
    phone: Mutex<Option<String>>,
    sent: AtomicU64,
    seen: Mutex<Instant>,
}

/// Letters nobody can guess, for addresses.
fn secret(letters: usize) -> String {
    let mut b = vec![0u8; letters];
    getrandom::getrandom(&mut b).expect("this PC has no random numbers");
    b.iter().map(|b| b"abcdefghjkmnpqrstuvwxyz23456789"[*b as usize % 31] as char).collect()
}

fn free(at: &Path) -> u64 {
    fs4::available_space(at).unwrap_or(u64::MAX)
}

impl Desk {
    pub fn new(needs: Needs, folder: PathBuf) -> Arc<Self> {
        let out = folder.join(format!("{}.data.paradox", needs.game));
        Arc::new(Self { needs, out, step: Mutex::default(), found: Mutex::default(), part: Default::default(), stop: AtomicBool::new(false), busy: AtomicBool::new(false), phone: Mutex::default(), sent: AtomicU64::new(0), seen: Mutex::new(Instant::now()) })
    }

    fn show(&self, step: Step) { *self.step.lock().unwrap() = step; }

    /// Runs one long thing at a time.
    fn work(self: &Arc<Self>, step: Step, run: impl FnOnce(&Self) -> Step + Send + 'static) {
        if self.busy.swap(true, Relaxed) { return; }
        self.stop.store(false, Relaxed);
        self.part.0.store(0, Relaxed);
        self.part.1.store(0, Relaxed);
        self.show(step);
        let me = self.clone();
        std::thread::spawn(move || {
            let next = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| run(&me))).unwrap_or(Step::Trouble { why: "Something went wrong. Try again.".into() });
            me.show(next);
            me.busy.store(false, Relaxed);
        });
    }

    fn told(&self) -> impl Fn(u64, u64) + Sync + '_ {
        |done, all| { self.part.0.fetch_max(done, Relaxed); self.part.1.store(all, Relaxed); }
    }

    /// Looks for the copy, in the usual places or where the player says.
    pub fn search(self: &Arc<Self>, named: Option<PathBuf>) {
        self.work(Step::Looking, move |me| {
            let Some(places) = folders(&me.needs, named.as_deref()) else { return Step::Where { wrong: named.is_some() } };
            let at: PathBuf = places["instance"][0].components().collect();
            match look(&me.needs, &places, &me.told(), &me.stop) {
                Err(why) if me.stop.load(Relaxed) => { let _ = why; Step::Where { wrong: false } }
                Err(why) => Step::Trouble { why },
                Ok(l) if !l.complete() => Step::Part { at, missing: l.missing, other: l.other },
                Ok(l) => {
                    let step = Step::Found { at, files: l.there.len(), own: l.free.len(), size: l.bytes(), room: free(me.out.parent().unwrap_or(Path::new("."))) };
                    *me.found.lock().unwrap() = Some((places, l));
                    step
                }
            }
        });
    }

    pub fn pack(self: &Arc<Self>) {
        if self.found.lock().unwrap().is_none() { return; }
        self.work(Step::Packing, |me| {
            let found = me.found.lock().unwrap();
            let Some((_, l)) = found.as_ref() else { return Step::Where { wrong: false } };
            match pack(&me.needs, l, &me.out, &me.told(), &me.stop) {
                Ok(size) => Step::Ready { file: me.out.clone(), size },
                Err(_) if me.stop.load(Relaxed) => { drop(found); me.again() }
                Err(why) => Step::Trouble { why: format!("The file could not be written: {why}") },
            }
        });
    }

    fn again(&self) -> Step {
        let found = self.found.lock().unwrap();
        found.as_ref().map_or(Step::Where { wrong: false }, |(f, l)| Step::Found { at: f["instance"][0].components().collect(), files: l.there.len(), own: l.free.len(), size: l.bytes(), room: free(self.out.parent().unwrap_or(Path::new("."))) })
    }

    fn state(&self) -> String {
        let (done, all) = (self.part.0.load(Relaxed), self.part.1.load(Relaxed));
        let part = if all > 0 { (done as f64 / all as f64).min(1.0) } else { 0.0 };
        let mut v = match &*self.step.lock().unwrap() {
            Step::Renewing => json!({ "step": "renewing", "part": part }),
            Step::Looking => json!({ "step": "looking", "part": part }),
            Step::Where { wrong } => json!({ "step": "where", "wrong": wrong }),
            Step::Part { at, missing, other } => json!({ "step": "part", "at": at, "missing": missing.len(), "other": other.len(), "names": missing.iter().chain(other).take(12).collect::<Vec<_>>() }),
            Step::Found { at, files, own, size, room } => json!({ "step": "found", "at": at, "files": files, "own": own, "size": size, "room": room }),
            Step::Packing => json!({ "step": "packing", "part": part }),
            Step::Ready { file, size } => json!({ "step": "ready", "file": file, "size": size, "sent": self.sent.load(Relaxed) }),
            Step::Trouble { why } => json!({ "step": "trouble", "why": why }),
        };
        v["version"] = json!(renew::VERSION);
        v["title"] = json!(self.needs.title);
        v["phone"] = json!(*self.phone.lock().unwrap());
        v.to_string()
    }

    /// Offers the finished file to the phone, under an address that only this page knows.
    fn send(self: &Arc<Self>) -> Result<(), String> {
        let Step::Ready { file, .. } = self.step.lock().unwrap().clone() else { return Err("The file isn't ready yet.".into()) };
        let mut phone = self.phone.lock().unwrap();
        if phone.is_some() { return Ok(()); }
        // Which address this PC has at home. Nothing is sent by this.
        let me = UdpSocket::bind("0.0.0.0:0").and_then(|s| { s.connect("192.0.2.1:9")?; s.local_addr() }).map_err(|_| "This PC isn't in a network.")?.ip();
        let door = TcpListener::bind((Ipv4Addr::UNSPECIFIED, 0)).map_err(|e| e.to_string())?;
        let name = file.file_name().unwrap_or_default().to_string_lossy().to_string();
        let path = format!("/{}/{name}", secret(8));
        *phone = Some(format!("http://{me}:{}{path}", door.local_addr().map_err(|e| e.to_string())?.port()));
        let desk = self.clone();
        std::thread::spawn(move || serve(door, 6, move |to| desk.hand(to, &path, &file)));
        Ok(())
    }

    /// One request of the phone: the whole file, or the rest of it after a break.
    fn hand(&self, mut to: TcpStream, path: &str, file: &Path) -> std::io::Result<()> {
        let Some(ask) = Ask::read(&to)? else { return Ok(()) };
        if ask.path != path || ask.what != "GET" && ask.what != "HEAD" { return answer(&mut to, "404 Not Found", "text/plain", b""); }
        let mut f = std::fs::File::open(file)?;
        let size = f.metadata()?.len();
        let from = ask.range.unwrap_or(0);
        if from >= size && size > 0 { return write!(to, "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */{size}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"); }
        let range = if ask.range.is_some() { format!("Content-Range: bytes {from}-{}/{size}\r\n", size - 1) } else { String::new() };
        write!(to, "HTTP/1.1 {}\r\nContent-Type: application/octet-stream\r\nContent-Length: {}\r\nAccept-Ranges: bytes\r\n{range}Content-Disposition: attachment; filename=\"{}\"\r\nConnection: close\r\n\r\n",
            if ask.range.is_some() { "206 Partial Content" } else { "200 OK" }, size - from, path.rsplit('/').next().unwrap_or("game.paradox"))?;
        if ask.what == "HEAD" { return Ok(()); }
        f.seek(SeekFrom::Start(from))?;
        let (mut at, mut buf) = (from, vec![0u8; 1 << 18]);
        loop {
            let n = f.read(&mut buf)?;
            if n == 0 { return Ok(()); }
            to.write_all(&buf[..n])?;
            at += n as u64;
            self.sent.store(at, Relaxed);
            *self.seen.lock().unwrap() = Instant::now();
        }
    }

    /// One request of the page. `key` is the secret start of every address, `host` the only name this program answers to.
    fn talk(self: &Arc<Self>, mut to: TcpStream, key: &str, host: &str) -> std::io::Result<()> {
        let Some(ask) = Ask::read(&to)? else { return Ok(()) };
        let Some(path) = ask.path.strip_prefix(key).filter(|_| ask.host == host) else { return answer(&mut to, "404 Not Found", "text/plain", b"") };
        *self.seen.lock().unwrap() = Instant::now();
        if ask.what == "POST" {
            let said: serde_json::Value = serde_json::from_slice(&ask.body).unwrap_or_default();
            let mut why = String::new();
            match said["do"].as_str().unwrap_or_default() {
                "search" => self.search(None),
                "folder" => self.search(Some(PathBuf::from(said["path"].as_str().unwrap_or_default().trim().trim_matches('"')))),
                "choose" => { if let Some(p) = choose() { self.search(Some(p)) } }
                "pack" => self.pack(),
                "stop" => self.stop.store(true, Relaxed),
                "show" => show(&self.out),
                "send" => why = self.send().err().unwrap_or_default(),
                "back" => { let s = self.again(); self.show(s) }
                _ => {}
            }
            return answer(&mut to, "200 OK", "application/json", json!({ "why": why }).to_string().as_bytes());
        }
        match path {
            "/" => answer(&mut to, "200 OK", "text/html; charset=utf-8", PAGE.as_bytes()),
            "/state" => answer(&mut to, "200 OK", "application/json", self.state().as_bytes()),
            "/licences" => answer(&mut to, "200 OK", "text/plain; charset=utf-8", include_bytes!("../../paradox-cli/src/licences.txt")),
            "/code.svg" => {
                let svg = self.phone.lock().unwrap().as_ref().and_then(|p| qrcode::QrCode::new(p.as_bytes()).ok()).map(|c| c.render::<qrcode::render::svg::Color>().min_dimensions(240, 240).quiet_zone(true).build()).unwrap_or_default();
                answer(&mut to, "200 OK", "image/svg+xml", svg.as_bytes())
            }
            _ => match FONTS.iter().find(|f| f.0 == path) { Some(f) => answer(&mut to, "200 OK", "font/ttf", f.1), None => answer(&mut to, "404 Not Found", "text/plain", b"") },
        }
    }
}

/// One request, as far as we need it.
#[derive(Default)]
struct Ask { what: String, path: String, host: String, range: Option<u64>, body: Vec<u8> }

impl Ask {
    fn read(from: &TcpStream) -> std::io::Result<Option<Self>> {
        from.set_read_timeout(Some(Duration::from_secs(10)))?;
        from.set_write_timeout(Some(Duration::from_secs(60)))?;
        let mut r = BufReader::new(from.take(64 << 10));
        let (mut ask, mut line, mut length) = (Self::default(), String::new(), 0usize);
        if r.read_line(&mut line)? == 0 { return Ok(None); }
        let mut words = line.split_whitespace();
        ask.what = words.next().unwrap_or_default().into();
        ask.path = words.next().unwrap_or_default().into();
        loop {
            line.clear();
            if r.read_line(&mut line)? == 0 || line.trim().is_empty() { break; }
            let Some((name, value)) = line.split_once(':') else { continue };
            let value = value.trim();
            match name.to_ascii_lowercase().as_str() {
                "host" => ask.host = value.into(),
                "content-length" => length = value.parse().unwrap_or(0),
                "range" => ask.range = value.strip_prefix("bytes=").and_then(|v| v.split_once('-')).and_then(|v| v.0.parse().ok()),
                _ => {}
            }
        }
        ask.body = vec![0; length.min(16 << 10)];
        r.read_exact(&mut ask.body)?;
        Ok(Some(ask))
    }
}

fn answer(to: &mut TcpStream, how: &str, kind: &str, body: &[u8]) -> std::io::Result<()> {
    write!(to, "HTTP/1.1 {how}\r\nContent-Type: {kind}\r\nContent-Length: {}\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\nContent-Security-Policy: default-src 'self'; style-src 'self' 'unsafe-inline'; script-src 'self' 'unsafe-inline'; frame-ancestors 'none'\r\nConnection: close\r\n\r\n", body.len())?;
    to.write_all(body)
}

fn serve(door: TcpListener, most: usize, talk: impl Fn(TcpStream) -> std::io::Result<()> + Send + Sync + 'static) {
    let (talk, open) = (Arc::new(talk), Arc::new(AtomicUsize::new(0)));
    for to in door.incoming().flatten() {
        if open.fetch_add(1, Relaxed) >= most { open.fetch_sub(1, Relaxed); continue; }
        let (talk, open) = (talk.clone(), open.clone());
        std::thread::spawn(move || { let _ = talk(to); open.fetch_sub(1, Relaxed); });
    }
}

#[cfg(windows)]
fn choose() -> Option<PathBuf> { rfd::FileDialog::new().set_title("Choose the folder of the modpack").pick_folder() }
#[cfg(not(windows))]
fn choose() -> Option<PathBuf> { None }

/// Opens the folder with the file marked in it.
fn show(file: &Path) {
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        let _ = std::process::Command::new("explorer").raw_arg(format!("/select,\"{}\"", file.display())).spawn();
    }
    #[cfg(not(windows))]
    let _ = std::process::Command::new(if cfg!(target_os = "macos") { "open" } else { "xdg-open" }).arg(file.parent().unwrap_or(file)).spawn();
}

fn browse(address: &str) {
    let mut c = if cfg!(windows) { let mut c = std::process::Command::new("rundll32"); c.arg("url.dll,FileProtocolHandler"); c } else { std::process::Command::new(if cfg!(target_os = "macos") { "open" } else { "xdg-open" }) };
    let _ = c.arg(address).spawn();
}

/// The page of the version from before, which this one takes over: the browser never notices.
fn taken_over() -> Option<(TcpListener, String)> {
    let said = std::env::var("PARADOX_PACKER_PAGE").ok()?;
    let (port, key) = said.split_once('/')?;
    let port = port.parse().ok()?;
    // The old one needs a moment to leave.
    (0..60).find_map(|_| TcpListener::bind((Ipv4Addr::LOCALHOST, port)).inspect_err(|_| std::thread::sleep(Duration::from_millis(100))).ok()).map(|d| (d, format!("/{key}")))
}

/// Serves the page until nobody looks at it any more. `quiet`: only says the address.
pub fn run(needs: Needs, folder: PathBuf, quiet: bool) -> Result<(), String> {
    let desk = Desk::new(needs, folder);
    let before = taken_over();
    let first = before.is_none();
    let (door, key) = match before { Some(b) => b, None => (TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).map_err(|e| e.to_string())?, format!("/{}", secret(20))) };
    let at = door.local_addr().map_err(|e| e.to_string())?;
    let (host, page) = (at.to_string(), format!("{}{key}", at.port()));
    let address = format!("http://{host}{key}/");
    // Nobody may be listening any more, and that is no reason to stop.
    let _ = writeln!(std::io::stdout(), "{address}");
    if first && !quiet { browse(&address); }
    let me = desk.clone();
    std::thread::spawn(move || serve(door, 16, move |to| me.talk(to, &key, &host)));
    // Once only: a version that has just come doesn't look for the next one.
    if first {
        if let Some(new) = renew::look() {
            match renew::take(&new, &desk.told()).and_then(|me| std::process::Command::new(me).args(std::env::args_os().skip(1)).env("PARADOX_PACKER_PAGE", page).spawn().map_err(|e| e.to_string())) {
                Ok(_) => return Ok(()),
                Err(why) => { let _ = writeln!(std::io::stderr(), "Version {} can't be taken: {why}", new.version); }
            }
        }
    } else { renew::tidy(); }
    desk.search(None);
    // Browsers ask less often when the page is in the background, but they do ask.
    while desk.busy.load(Relaxed) || desk.seen.lock().unwrap().elapsed() < Duration::from_secs(300) {
        std::thread::sleep(Duration::from_secs(2));
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ask(host: &str, text: &str) -> (String, Vec<u8>) {
        let mut s = TcpStream::connect(host).unwrap();
        s.write_all(text.as_bytes()).unwrap();
        let mut all = Vec::new();
        s.read_to_end(&mut all).unwrap();
        let at = all.windows(4).position(|w| w == b"\r\n\r\n").map_or(all.len(), |p| p + 4);
        (String::from_utf8_lossy(&all[..at]).into(), all[at..].to_vec())
    }

    #[test]
    fn the_page_answers_only_to_itself_and_the_phone_gets_the_file() {
        let work = tempfile::tempdir().unwrap();
        let desk = Desk::new(Needs { v: 1, game: "craft".into(), title: "Craft 1".into(), ..Default::default() }, work.path().into());
        let door = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
        let host = door.local_addr().unwrap().to_string();
        let (me, name) = (desk.clone(), host.clone());
        std::thread::spawn(move || serve(door, 16, move |to| me.talk(to, "/key", &name)));
        assert!(ask(&host, &format!("GET /key/ HTTP/1.1\r\nHost: {host}\r\n\r\n")).0.starts_with("HTTP/1.1 200"));
        assert!(ask(&host, &format!("GET /state HTTP/1.1\r\nHost: {host}\r\n\r\n")).0.starts_with("HTTP/1.1 404"), "without the key");
        assert!(ask(&host, "GET /key/state HTTP/1.1\r\nHost: evil.example\r\n\r\n").0.starts_with("HTTP/1.1 404"), "another site's name for this PC");
        assert!(ask(&host, &format!("GET /key/state HTTP/1.1\r\nHost: {host}\r\n\r\n")).1.starts_with(b"{") && desk.state().contains(renew::VERSION));
        assert!(desk.send().is_err(), "nothing is ready");

        std::fs::write(&desk.out, b"0123456789").unwrap();
        desk.show(Step::Ready { file: desk.out.clone(), size: 10 });
        let body = r#"{"do":"send"}"#;
        ask(&host, &format!("POST /key/do HTTP/1.1\r\nHost: {host}\r\nContent-Length: {}\r\n\r\n{body}", body.len()));
        let phone = desk.phone.lock().unwrap().clone().unwrap();
        let (at, path) = phone.strip_prefix("http://").unwrap().split_once('/').unwrap();
        let at = format!("127.0.0.1:{}", at.split_once(':').unwrap().1);
        let (head, file) = ask(&at, &format!("GET /{path} HTTP/1.1\r\nHost: x\r\n\r\n"));
        assert!(head.contains("filename=\"craft.data.paradox\"") && file == b"0123456789");
        let (head, rest) = ask(&at, &format!("GET /{path} HTTP/1.1\r\nHost: x\r\nRange: bytes=7-\r\n\r\n"));
        assert!(head.starts_with("HTTP/1.1 206") && head.contains("bytes 7-9/10") && rest == b"789");
        assert!(ask(&at, "GET /else HTTP/1.1\r\nHost: x\r\n\r\n").0.starts_with("HTTP/1.1 404"));
        assert!(ask(&host, &format!("GET /key/code.svg HTTP/1.1\r\nHost: {host}\r\n\r\n")).1.starts_with(b"<?xml"));
        assert!(desk.state().contains("\"sent\":10"));
    }
}
