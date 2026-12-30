// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! Android APKs in update feeds: what `paradox feed publish-apk` reads from the launcher's APK
//! (package, versionCode, signer certificates), and where an APK is cut into pieces so an update
//! downloads only the zip entries that changed.
//!
//! The launcher reads APKs the same way (`update/ApkFile.kt`): the same zip checks give the same
//! cut points, and the same signer rule gives the same certificate list.

use std::fs::File;
use std::io::{self, Read, Seek, SeekFrom};
use std::path::Path;

use sha2::{Digest, Sha256};

const EOCD_SIG: u32 = 0x0605_4b50;
const CEN_SIG: u32 = 0x0201_4b50;
const LOC_SIG: u32 = 0x0403_4b50;
const EOCD_LEN: usize = 22;
const SIG_BLOCK_MAGIC: &[u8; 16] = b"APK Sig Block 42";
const SIG_V2: u32 = 0x7109_871a;
const SIG_V3: u32 = 0xf053_68c0;

const ATTR_VERSION_CODE: u32 = 0x0101_021b;
const ATTR_VERSION_NAME: u32 = 0x0101_021c;
const ATTR_VERSION_CODE_MAJOR: u32 = 0x0101_0576;

fn bad<T>(what: impl Into<String>) -> io::Result<T> {
    Err(io::Error::new(io::ErrorKind::InvalidData, what.into()))
}

fn u16le(b: &[u8], at: usize) -> u16 {
    u16::from_le_bytes([b[at], b[at + 1]])
}

fn u32le(b: &[u8], at: usize) -> u32 {
    u32::from_le_bytes(b[at..at + 4].try_into().unwrap())
}

fn u64le(b: &[u8], at: usize) -> u64 {
    u64::from_le_bytes(b[at..at + 8].try_into().unwrap())
}

fn read_at(f: &mut File, off: u64, buf: &mut [u8]) -> io::Result<()> {
    f.seek(SeekFrom::Start(off))?;
    f.read_exact(buf)
}

#[derive(Debug, Clone)]
pub struct ZipEntry {
    pub name: String,
    pub method: u16,
    pub comp_size: u64,
    pub size: u64,
    pub header_offset: u64,
    pub data_offset: u64,
}

#[derive(Debug)]
pub struct ZipDir {
    pub entries: Vec<ZipEntry>,
    pub cd_offset: u64,
    pub cd_size: u64,
    pub eocd_offset: u64,
}

/// The zip's central directory, with each entry's local header checked. Any inconsistency is an
/// error (no partial result), so the publisher and the launcher agree on what is a readable zip.
pub fn read_dir(f: &mut File, size: u64) -> io::Result<ZipDir> {
    if size < EOCD_LEN as u64 {
        return bad("too small for a zip");
    }
    // The end record: the last one whose comment runs exactly to the end of the file.
    let tail_len = size.min(EOCD_LEN as u64 + 0xffff) as usize;
    let tail_start = size - tail_len as u64;
    let mut tail = vec![0u8; tail_len];
    read_at(f, tail_start, &mut tail)?;
    let mut eocd = None;
    let mut i = tail_len - EOCD_LEN;
    loop {
        if u32le(&tail, i) == EOCD_SIG && i + EOCD_LEN + u16le(&tail, i + 20) as usize == tail_len {
            eocd = Some(i);
            break;
        }
        if i == 0 {
            break;
        }
        i -= 1;
    }
    let Some(e) = eocd else { return bad("no zip end record") };
    let cd_size = u32le(&tail, e + 12) as u64;
    let cd_offset = u32le(&tail, e + 16) as u64;
    let eocd_offset = tail_start + e as u64;
    // Also refuses zip64 (offsets of 0xffffffff): APKs are far smaller.
    if cd_offset + cd_size > eocd_offset {
        return bad("central directory outside the file");
    }
    let mut cd = vec![0u8; cd_size as usize];
    read_at(f, cd_offset, &mut cd)?;
    let mut entries = Vec::new();
    let mut p = 0usize;
    while p < cd.len() {
        if p + 46 > cd.len() || u32le(&cd, p) != CEN_SIG {
            return bad("broken central directory");
        }
        let n = u16le(&cd, p + 28) as usize;
        let x = u16le(&cd, p + 30) as usize;
        let c = u16le(&cd, p + 32) as usize;
        if p + 46 + n + x + c > cd.len() {
            return bad("broken central directory");
        }
        let header_offset = u32le(&cd, p + 42) as u64;
        let comp_size = u32le(&cd, p + 20) as u64;
        if header_offset + 30 > cd_offset {
            return bad("local header outside the file");
        }
        let mut loc = [0u8; 30];
        read_at(f, header_offset, &mut loc)?;
        if u32le(&loc, 0) != LOC_SIG {
            return bad("broken local header");
        }
        let data_offset = header_offset + 30 + u16le(&loc, 26) as u64 + u16le(&loc, 28) as u64;
        if data_offset + comp_size > cd_offset {
            return bad("entry data outside the file");
        }
        entries.push(ZipEntry {
            name: String::from_utf8_lossy(&cd[p + 46..p + 46 + n]).into_owned(),
            method: u16le(&cd, p + 10),
            comp_size,
            size: u32le(&cd, p + 24) as u64,
            header_offset,
            data_offset,
        });
        p += 46 + n + x + c;
    }
    Ok(ZipDir { entries, cd_offset, cd_size, eocd_offset })
}

/// Piece boundaries of a zip (APK): each entry's local header, each entry's data, the central
/// directory and the end record. An unchanged entry gives the same pieces wherever it moved to,
/// and the APK signing block (between the last entry and the central directory) is its own piece.
pub fn zip_regions(f: &mut File, size: u64) -> io::Result<Vec<(u64, u64)>> {
    let dir = read_dir(f, size)?;
    let mut regions = Vec::with_capacity(dir.entries.len() * 2 + 2);
    for e in &dir.entries {
        regions.push((e.header_offset, e.data_offset - e.header_offset));
        regions.push((e.data_offset, e.comp_size));
    }
    regions.push((dir.cd_offset, dir.cd_size));
    regions.push((dir.eocd_offset, size - dir.eocd_offset));
    Ok(regions)
}

/// An entry's bytes, inflated, at most `limit` of them.
pub fn read_entry(f: &mut File, e: &ZipEntry, limit: u64) -> io::Result<Vec<u8>> {
    let mut comp = vec![0u8; e.comp_size as usize];
    read_at(f, e.data_offset, &mut comp)?;
    match e.method {
        0 => {
            comp.truncate(limit.min(comp.len() as u64) as usize);
            Ok(comp)
        }
        8 => {
            let mut out = Vec::with_capacity(e.size.min(limit) as usize);
            flate2::read::DeflateDecoder::new(&comp[..]).take(limit).read_to_end(&mut out)?;
            Ok(out)
        }
        m => bad(format!("{}: compression method {m}", e.name)),
    }
}

// ---------------------------------------------------------------------------------------------
// AndroidManifest.xml (binary XML)

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Manifest {
    pub package: String,
    /// `versionCodeMajor << 32 | versionCode`, as `PackageInfo.getLongVersionCode()` gives it.
    pub version_code: u64,
    pub version_name: String,
}

/// The strings of a binary XML string pool chunk (UTF-8 or UTF-16).
pub fn string_pool(chunk: &[u8]) -> Result<Vec<String>, String> {
    let err = || "broken string pool".to_string();
    if chunk.len() < 28 {
        return Err(err());
    }
    let header = u16le(chunk, 2) as usize;
    let count = u32le(chunk, 8) as usize;
    let utf8 = u32le(chunk, 16) & 0x100 != 0;
    let start = u32le(chunk, 20) as usize;
    if header.checked_add(count.checked_mul(4).ok_or_else(err)?).ok_or_else(err)? > chunk.len() {
        return Err(err());
    }
    let mut out = Vec::with_capacity(count);
    for i in 0..count {
        let at = start.checked_add(u32le(chunk, header + i * 4) as usize).ok_or_else(err)?;
        let s = if utf8 {
            // Length in characters, then in bytes; each 1 byte, or 2 when the high bit is set.
            let mut p = at;
            let len = |p: &mut usize| -> Result<usize, String> {
                let b0 = *chunk.get(*p).ok_or_else(err)? as usize;
                *p += 1;
                if b0 & 0x80 == 0 {
                    return Ok(b0);
                }
                let b1 = *chunk.get(*p).ok_or_else(err)? as usize;
                *p += 1;
                Ok(((b0 & 0x7f) << 8) | b1)
            };
            len(&mut p)?;
            let n = len(&mut p)?;
            let bytes = chunk.get(p..p + n).ok_or_else(err)?;
            String::from_utf8_lossy(bytes).into_owned()
        } else {
            // Length in UTF-16 units: one u16, or two when the high bit is set.
            let mut p = at;
            if p + 2 > chunk.len() {
                return Err(err());
            }
            let mut n = u16le(chunk, p) as usize;
            p += 2;
            if n & 0x8000 != 0 {
                if p + 2 > chunk.len() {
                    return Err(err());
                }
                n = ((n & 0x7fff) << 16) | u16le(chunk, p) as usize;
                p += 2;
            }
            let bytes = chunk.get(p..p + 2 * n).ok_or_else(err)?;
            let units: Vec<u16> = bytes.chunks_exact(2).map(|c| u16::from_le_bytes([c[0], c[1]])).collect();
            String::from_utf16_lossy(&units)
        };
        out.push(s);
    }
    Ok(out)
}

/// Package, versionCode and versionName from a compiled AndroidManifest.xml.
pub fn parse_manifest(xml: &[u8]) -> Result<Manifest, String> {
    if xml.len() < 8 || u16le(xml, 0) != 0x0003 {
        return Err("AndroidManifest.xml is not binary XML".into());
    }
    let total = (u32le(xml, 4) as usize).min(xml.len());
    let mut strings: Vec<String> = Vec::new();
    let mut res_ids: Vec<u32> = Vec::new();
    let mut p = u16le(xml, 2) as usize;
    while p + 8 <= total {
        let ty = u16le(xml, p);
        let header = u16le(xml, p + 2) as usize;
        let size = u32le(xml, p + 4) as usize;
        if size < 8 || header > size || p + size > total {
            return Err("AndroidManifest.xml: broken chunk".into());
        }
        let chunk = &xml[p..p + size];
        match ty {
            0x0001 => strings = string_pool(chunk)?,
            0x0180 => res_ids = chunk[header..].chunks_exact(4).map(|c| u32le(c, 0)).collect(),
            0x0102 => return manifest_element(chunk, header, &strings, &res_ids),
            _ => {}
        }
        p += size;
    }
    Err("AndroidManifest.xml has no <manifest> element".into())
}

fn manifest_element(chunk: &[u8], header: usize, strings: &[String], res_ids: &[u32]) -> Result<Manifest, String> {
    let err = || "AndroidManifest.xml: broken <manifest> element".to_string();
    let ext = header;
    if ext + 20 > chunk.len() {
        return Err(err());
    }
    let name = strings.get(u32le(chunk, ext + 4) as usize).map(String::as_str);
    if name != Some("manifest") {
        return Err("AndroidManifest.xml does not start with <manifest>".into());
    }
    let attr_start = u16le(chunk, ext + 8) as usize;
    let attr_size = u16le(chunk, ext + 10) as usize;
    let count = u16le(chunk, ext + 12) as usize;
    if attr_size < 20 || ext + attr_start + count * attr_size > chunk.len() {
        return Err(err());
    }
    let string_at = |i: u32| strings.get(i as usize).cloned();
    let mut m = Manifest::default();
    let (mut code, mut major) = (0u64, 0u64);
    for k in 0..count {
        let a = ext + attr_start + k * attr_size;
        let name_idx = u32le(chunk, a + 4);
        let raw = u32le(chunk, a + 8);
        let data_type = chunk[a + 15];
        let data = u32le(chunk, a + 16);
        let string_value = || string_at(raw).or_else(|| if data_type == 0x03 { string_at(data) } else { None });
        let int_value = || match data_type {
            0x10 | 0x11 => Some(data as u64),
            0x03 => string_at(data).and_then(|s| s.trim().parse().ok()),
            _ => string_at(raw).and_then(|s| s.trim().parse().ok()),
        };
        match res_ids.get(name_idx as usize).copied() {
            Some(ATTR_VERSION_CODE) => code = int_value().ok_or("AndroidManifest.xml: unreadable versionCode")?,
            Some(ATTR_VERSION_CODE_MAJOR) => major = int_value().unwrap_or(0),
            Some(ATTR_VERSION_NAME) => m.version_name = string_value().unwrap_or_default(),
            _ if string_at(name_idx).as_deref() == Some("package") => m.package = string_value().unwrap_or_default(),
            _ => {}
        }
    }
    m.version_code = (major << 32) | (code & 0xffff_ffff);
    if m.package.is_empty() {
        return Err("AndroidManifest.xml has no package name".into());
    }
    Ok(m)
}

// ---------------------------------------------------------------------------------------------
// APK signing block (signature schemes v2 and v3)

/// One length-prefixed (u32 LE) field of `b` at `*p`.
fn lp<'a>(b: &'a [u8], p: &mut usize) -> io::Result<&'a [u8]> {
    if *p + 4 > b.len() {
        return bad("truncated signing block");
    }
    let n = u32le(b, *p) as usize;
    *p += 4;
    let Some(v) = b.get(*p..*p + n) else { return bad("truncated signing block") };
    *p += n;
    Ok(v)
}

/// The length-prefixed items making up `seq`.
fn lp_items(seq: &[u8]) -> io::Result<Vec<&[u8]>> {
    let mut out = Vec::new();
    let mut p = 0;
    while p < seq.len() {
        out.push(lp(seq, &mut p)?);
    }
    Ok(out)
}

/// SHA-256 (hex) of each signer's certificate, sorted: from the v3 scheme when the APK has it
/// (Android uses v3 when present), else v2. Empty when the APK has neither (v1-only or unsigned).
/// Not a signature check: Android does that when installing.
pub fn signers(f: &mut File, cd_offset: u64) -> io::Result<Vec<String>> {
    if cd_offset < 32 {
        return Ok(Vec::new());
    }
    let mut foot = [0u8; 24];
    read_at(f, cd_offset - 24, &mut foot)?;
    if &foot[8..] != SIG_BLOCK_MAGIC {
        return Ok(Vec::new());
    }
    let block_size = u64le(&foot, 0);
    if block_size < 32 || block_size > 64 << 20 || block_size + 8 > cd_offset {
        return bad("broken APK signing block");
    }
    let start = cd_offset - block_size - 8;
    let mut block = vec![0u8; block_size as usize + 8];
    read_at(f, start, &mut block)?;
    if u64le(&block, 0) != block_size {
        return bad("broken APK signing block");
    }
    let pairs = &block[8..block.len() - 24];
    let (mut v2, mut v3) = (None, None);
    let mut p = 0usize;
    while p < pairs.len() {
        if p + 12 > pairs.len() {
            return bad("broken APK signing block");
        }
        let len = u64le(pairs, p);
        if len < 4 || len > (pairs.len() - p - 8) as u64 {
            return bad("broken APK signing block");
        }
        let value = &pairs[p + 12..p + 8 + len as usize];
        match u32le(pairs, p + 8) {
            SIG_V2 => v2 = Some(value),
            SIG_V3 => v3 = Some(value),
            _ => {}
        }
        p += 8 + len as usize;
    }
    let Some(scheme) = v3.or(v2) else { return Ok(Vec::new()) };
    let mut out = Vec::new();
    let mut q = 0;
    for signer in lp_items(lp(scheme, &mut q)?)? {
        // signer: signed data, ...; signed data: digests, certificates, ...
        let mut s = 0;
        let signed = lp(signer, &mut s)?;
        let mut d = 0;
        lp(signed, &mut d)?;
        let certs = lp_items(lp(signed, &mut d)?)?;
        if let Some(cert) = certs.first() {
            out.push(crate::feed::hex(&Sha256::digest(cert)));
        }
    }
    out.sort();
    out.dedup();
    Ok(out)
}

#[derive(Debug, Clone)]
pub struct ApkInfo {
    pub manifest: Manifest,
    pub signers: Vec<String>,
}

pub fn read_apk(path: &Path) -> Result<ApkInfo, String> {
    let name = path.display();
    let mut f = File::open(path).map_err(|e| format!("{name}: {e}"))?;
    let size = f.metadata().map_err(|e| format!("{name}: {e}"))?.len();
    let dir = read_dir(&mut f, size).map_err(|e| format!("{name} is not an APK: {e}"))?;
    let entry = dir
        .entries
        .iter()
        .find(|e| e.name == "AndroidManifest.xml")
        .ok_or_else(|| format!("{name} is not an APK: no AndroidManifest.xml"))?;
    let xml = read_entry(&mut f, entry, 16 << 20).map_err(|e| format!("{name}: {e}"))?;
    let manifest = parse_manifest(&xml).map_err(|e| format!("{name}: {e}"))?;
    let signers = signers(&mut f, dir.cd_offset).map_err(|e| format!("{name}: {e}"))?;
    Ok(ApkInfo { manifest, signers })
}

/// True when the file starts like a zip (an APK).
pub fn looks_like_zip(path: &Path) -> bool {
    let mut magic = [0u8; 4];
    File::open(path).and_then(|mut f| f.read_exact(&mut magic)).is_ok() && magic == *b"PK\x03\x04"
}

// ---------------------------------------------------------------------------------------------
// Test APKs: a zip writer, a binary manifest writer and a (fake) v2 signing block.

#[cfg(test)]
pub mod testing {
    use super::*;

    fn lp_bytes(b: &[u8]) -> Vec<u8> {
        let mut v = (b.len() as u32).to_le_bytes().to_vec();
        v.extend_from_slice(b);
        v
    }

    fn pool_utf16(strings: &[&str]) -> Vec<u8> {
        let mut offsets = Vec::new();
        let mut data = Vec::new();
        for s in strings {
            offsets.extend_from_slice(&(data.len() as u32).to_le_bytes());
            let units: Vec<u16> = s.encode_utf16().collect();
            data.extend_from_slice(&(units.len() as u16).to_le_bytes());
            for u in units {
                data.extend_from_slice(&u.to_le_bytes());
            }
            data.extend_from_slice(&[0, 0]);
        }
        while data.len() % 4 != 0 {
            data.push(0);
        }
        let start = 28 + offsets.len();
        let mut c = Vec::new();
        c.extend_from_slice(&1u16.to_le_bytes());
        c.extend_from_slice(&28u16.to_le_bytes());
        c.extend_from_slice(&((start + data.len()) as u32).to_le_bytes());
        c.extend_from_slice(&(strings.len() as u32).to_le_bytes());
        c.extend_from_slice(&0u32.to_le_bytes()); // styles
        c.extend_from_slice(&0u32.to_le_bytes()); // flags: UTF-16
        c.extend_from_slice(&(start as u32).to_le_bytes());
        c.extend_from_slice(&0u32.to_le_bytes());
        c.extend_from_slice(&offsets);
        c.extend_from_slice(&data);
        c
    }

    /// A compiled manifest the way aapt2 lays it out (string pool, resource map, <manifest>).
    pub fn manifest_xml(package: &str, version_code: u32, version_name: &str) -> Vec<u8> {
        let android = "http://schemas.android.com/apk/res/android";
        let pool = pool_utf16(&["versionCode", "versionName", "package", "manifest", package, version_name, android]);
        let mut map = Vec::new();
        map.extend_from_slice(&0x0180u16.to_le_bytes());
        map.extend_from_slice(&8u16.to_le_bytes());
        map.extend_from_slice(&16u32.to_le_bytes());
        map.extend_from_slice(&ATTR_VERSION_CODE.to_le_bytes());
        map.extend_from_slice(&ATTR_VERSION_NAME.to_le_bytes());
        // (ns, name, raw, type, data)
        let attrs: [(u32, u32, u32, u8, u32); 3] = [
            (6, 0, u32::MAX, 0x10, version_code),
            (6, 1, 5, 0x03, 5),
            (u32::MAX, 2, 4, 0x03, 4),
        ];
        let mut el = Vec::new();
        el.extend_from_slice(&0x0102u16.to_le_bytes());
        el.extend_from_slice(&16u16.to_le_bytes());
        el.extend_from_slice(&((16 + 20 + 20 * attrs.len()) as u32).to_le_bytes());
        el.extend_from_slice(&1u32.to_le_bytes());
        el.extend_from_slice(&u32::MAX.to_le_bytes());
        el.extend_from_slice(&u32::MAX.to_le_bytes()); // ns
        el.extend_from_slice(&3u32.to_le_bytes()); // "manifest"
        for v in [20u16, 20, attrs.len() as u16, 0, 0, 0] {
            el.extend_from_slice(&v.to_le_bytes());
        }
        for (ns, name, raw, ty, data) in attrs {
            el.extend_from_slice(&ns.to_le_bytes());
            el.extend_from_slice(&name.to_le_bytes());
            el.extend_from_slice(&raw.to_le_bytes());
            el.extend_from_slice(&8u16.to_le_bytes());
            el.push(0);
            el.push(ty);
            el.extend_from_slice(&data.to_le_bytes());
        }
        let body_len = 8 + pool.len() + map.len() + el.len();
        let mut xml = Vec::new();
        xml.extend_from_slice(&3u16.to_le_bytes());
        xml.extend_from_slice(&8u16.to_le_bytes());
        xml.extend_from_slice(&(body_len as u32).to_le_bytes());
        xml.extend(pool);
        xml.extend(map);
        xml.extend(el);
        xml
    }

    /// Writes a zip of `entries` (name, bytes, deflate?). With `cert`, a v2 signing block naming
    /// that certificate goes between the entries and the central directory (no real signature).
    pub fn write_apk(path: &Path, entries: &[(&str, Vec<u8>, bool)], cert: Option<&[u8]>) {
        use std::io::Write;
        let mut out = Vec::new();
        let mut cd = Vec::new();
        for (name, data, deflate) in entries {
            let mut crc = flate2::Crc::new();
            crc.update(data);
            let stored = if *deflate {
                let mut e = flate2::write::DeflateEncoder::new(Vec::new(), flate2::Compression::best());
                e.write_all(data).unwrap();
                e.finish().unwrap()
            } else {
                data.clone()
            };
            let method: u16 = if *deflate { 8 } else { 0 };
            let offset = out.len() as u32;
            let mut common = Vec::new();
            common.extend_from_slice(&20u16.to_le_bytes()); // version needed
            common.extend_from_slice(&0u16.to_le_bytes()); // flags
            common.extend_from_slice(&method.to_le_bytes());
            common.extend_from_slice(&0u16.to_le_bytes()); // time
            common.extend_from_slice(&0x21u16.to_le_bytes()); // date: 1980-01-01
            common.extend_from_slice(&crc.sum().to_le_bytes());
            common.extend_from_slice(&(stored.len() as u32).to_le_bytes());
            common.extend_from_slice(&(data.len() as u32).to_le_bytes());
            common.extend_from_slice(&(name.len() as u16).to_le_bytes());
            common.extend_from_slice(&0u16.to_le_bytes()); // extra
            out.extend_from_slice(&LOC_SIG.to_le_bytes());
            out.extend_from_slice(&common);
            out.extend_from_slice(name.as_bytes());
            out.extend_from_slice(&stored);
            cd.extend_from_slice(&CEN_SIG.to_le_bytes());
            cd.extend_from_slice(&20u16.to_le_bytes()); // made by
            cd.extend_from_slice(&common);
            cd.extend_from_slice(&[0u8; 10]); // comment len, disk, internal and external attributes
            cd.extend_from_slice(&offset.to_le_bytes());
            cd.extend_from_slice(name.as_bytes());
        }
        if let Some(cert) = cert {
            let signed = [lp_bytes(&[]), lp_bytes(&lp_bytes(cert)), lp_bytes(&[])].concat();
            let signer = [lp_bytes(&signed), lp_bytes(&[]), lp_bytes(&[])].concat();
            let value = lp_bytes(&lp_bytes(&signer));
            let mut pair = ((value.len() + 4) as u64).to_le_bytes().to_vec();
            pair.extend_from_slice(&SIG_V2.to_le_bytes());
            pair.extend_from_slice(&value);
            let size = (pair.len() + 8 + 16) as u64;
            out.extend_from_slice(&size.to_le_bytes());
            out.extend_from_slice(&pair);
            out.extend_from_slice(&size.to_le_bytes());
            out.extend_from_slice(SIG_BLOCK_MAGIC);
        }
        let cd_offset = out.len() as u32;
        out.extend_from_slice(&cd);
        out.extend_from_slice(&EOCD_SIG.to_le_bytes());
        out.extend_from_slice(&[0u8; 4]);
        out.extend_from_slice(&(entries.len() as u16).to_le_bytes());
        out.extend_from_slice(&(entries.len() as u16).to_le_bytes());
        out.extend_from_slice(&(cd.len() as u32).to_le_bytes());
        out.extend_from_slice(&cd_offset.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        std::fs::write(path, out).unwrap();
    }
}

#[cfg(test)]
mod tests {
    use super::testing::*;
    use super::*;

    #[test]
    fn manifest_and_signers_are_read() {
        let dir = tempfile::tempdir().unwrap();
        let apk = dir.path().join("a.apk");
        let xml = manifest_xml("com.paradox.launcher", 7, "1.2-beta");
        write_apk(
            &apk,
            &[("AndroidManifest.xml", xml.clone(), true), ("classes.dex", vec![1; 5000], false)],
            Some(b"certificate A"),
        );
        let info = read_apk(&apk).unwrap();
        assert_eq!(info.manifest.package, "com.paradox.launcher");
        assert_eq!(info.manifest.version_code, 7);
        assert_eq!(info.manifest.version_name, "1.2-beta");
        assert_eq!(info.signers, vec![crate::feed::hex(&Sha256::digest(b"certificate A"))]);

        // Unsigned (or v1 only): no signers.
        write_apk(&apk, &[("AndroidManifest.xml", xml, false)], None);
        assert!(read_apk(&apk).unwrap().signers.is_empty());
        // Not a zip.
        std::fs::write(&apk, b"PARADOX\0 not a zip at all").unwrap();
        assert!(read_apk(&apk).is_err());
    }

    #[test]
    fn regions_cover_each_entry_header_and_data() {
        let dir = tempfile::tempdir().unwrap();
        let apk = dir.path().join("a.apk");
        write_apk(&apk, &[("a.bin", vec![7; 1000], false), ("b.bin", vec![9; 3000], true)], Some(b"c"));
        let mut f = File::open(&apk).unwrap();
        let size = f.metadata().unwrap().len();
        let d = read_dir(&mut f, size).unwrap();
        assert_eq!(d.entries.len(), 2);
        assert_eq!(d.entries[0].data_offset, 30 + 5);
        assert_eq!(read_entry(&mut f, &d.entries[1], u64::MAX).unwrap(), vec![9; 3000]);
        let r = zip_regions(&mut f, size).unwrap();
        assert_eq!(r[0], (0, 35));
        assert_eq!(r[1], (35, 1000));
        assert_eq!(r.last().unwrap().0 + r.last().unwrap().1, size);
    }
}
