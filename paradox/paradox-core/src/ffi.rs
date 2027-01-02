// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
//! C ABI for the native host (`paradox_vfs.h`).
//!
//! Every `paradox_vfs_*` function also exists under its pre-rename `gpack_vfs_*` name, so hosts
//! and ports built against `gpack_vfs.h` keep linking. New entry points are only added, never
//! changed.

use std::cell::RefCell;
use std::ffi::CStr;
use std::io::SeekFrom;
use std::os::raw::{c_char, c_int};
use std::path::Path;
use std::slice;

use crate::trust;
use crate::vfs::ParadoxVfs;

#[repr(C)]
pub struct ParadoxVfsStatsC {
    pub cache_hits: u64,
    pub cache_misses: u64,
    pub bytes_served: u64,
    pub bytes_read_compressed: u64,
    pub cached_chunks: u64,
    pub cached_bytes: u64,
    pub cow_reads: u64,
    pub cow_writes: u64,
}

#[repr(C)]
pub struct ParadoxStatC {
    pub size: u64,
    pub is_dir: c_int,
    pub from_cow_overlay: c_int,
    pub executable: c_int,
}

pub type GpackVfsStatsC = ParadoxVfsStatsC;
pub type GpackStatC = ParadoxStatC;

thread_local! {
    /// Why the last failing call on this thread failed (see [`paradox_last_error`]).
    static LAST_ERROR: RefCell<String> = const { RefCell::new(String::new()) };
}

fn set_error(message: impl Into<String>) {
    LAST_ERROR.with(|e| *e.borrow_mut() = message.into());
}

/// Copies `text` into `buf` under the list-dir buffer contract: returns the byte length; copies
/// (plus a NUL when there is room) only when `cap` is at least that length.
unsafe fn copy_out(text: &str, buf: *mut c_char, cap: usize) -> isize {
    let len = text.len();
    if !buf.is_null() && len <= cap {
        let out = buf.cast::<u8>();
        std::ptr::copy_nonoverlapping(text.as_ptr(), out, len);
        if len < cap {
            *out.add(len) = 0;
        }
    }
    len as isize
}

unsafe fn c_str<'a>(ptr: *const c_char) -> Option<&'a str> {
    if ptr.is_null() {
        None
    } else {
        CStr::from_ptr(ptr).to_str().ok()
    }
}

/// Mounts a pack with a copy-on-write saves folder and a bounded chunk cache.
/// Returns an opaque `ParadoxVfs*`, or null (see [`paradox_last_error`]).
#[no_mangle]
pub unsafe extern "C" fn paradox_vfs_mount(
    archive_path: *const c_char,
    cow_save_dir: *const c_char,
    cache_budget_bytes: usize,
) -> *mut ParadoxVfs {
    let Some(archive_str) = c_str(archive_path) else {
        set_error("archive path is null or not UTF-8");
        return std::ptr::null_mut();
    };
    let cow_path = c_str(cow_save_dir).map(Path::new);
    match ParadoxVfs::mount(Path::new(archive_str), cow_path, cache_budget_bytes) {
        Ok(vfs) => Box::into_raw(Box::new(vfs)),
        Err(e) => {
            set_error(format!("{archive_str}: {e}"));
            std::ptr::null_mut()
        }
    }
}

/// Like [`paradox_vfs_mount`], but only for a pack signed by `publisher_key` (base64 SPKI). Mods
/// added later must be signed too. Null when the pack is refused (see [`paradox_last_error`]).
#[no_mangle]
pub unsafe extern "C" fn paradox_vfs_mount_trusted(
    archive_path: *const c_char,
    cow_save_dir: *const c_char,
    cache_budget_bytes: usize,
    publisher_key: *const c_char,
) -> *mut ParadoxVfs {
    let (Some(archive), Some(key)) = (c_str(archive_path), c_str(publisher_key)) else {
        set_error("archive path or publisher key is null or not UTF-8");
        return std::ptr::null_mut();
    };
    let cow = c_str(cow_save_dir).map(Path::new);
    let mounted = trust::parse_publisher_key(key)
        .and_then(|key| ParadoxVfs::mount_trusted(Path::new(archive), cow, cache_budget_bytes, key));
    match mounted {
        Ok(vfs) => Box::into_raw(Box::new(vfs)),
        Err(e) => {
            set_error(e.to_string());
            std::ptr::null_mut()
        }
    }
}

/// 0 when the mounted pack really is game `id` and names this entry library and symbol. The
/// launcher read those earlier, from a file that could have been swapped since. Else -1.
#[no_mangle]
pub unsafe extern "C" fn paradox_vfs_check_entry(
    vfs: *const ParadoxVfs,
    id: *const c_char,
    entry_lib: *const c_char,
    entry_symbol: *const c_char,
) -> c_int {
    let (Some(vfs), Some(id), Some(lib), Some(symbol)) =
        (vfs.as_ref(), c_str(id), c_str(entry_lib), c_str(entry_symbol))
    else {
        set_error("null argument");
        return -1;
    };
    let meta = vfs.quick_meta();
    if meta.id == id && meta.entry_lib == lib && meta.entry_symbol == symbol {
        0
    } else {
        set_error("the pack was replaced while the game was starting");
        -1
    }
}

/// 0 when the pack is signed by `publisher_key` and unchanged, else -1 (see
/// [`paradox_last_error`]). Quick: file contents are checked when they are read.
#[no_mangle]
pub unsafe extern "C" fn paradox_pack_check(path: *const c_char, publisher_key: *const c_char) -> c_int {
    let (Some(path), Some(key)) = (c_str(path), c_str(publisher_key)) else {
        set_error("null path or key");
        return -1;
    };
    match trust::parse_publisher_key(key).and_then(|k| trust::check_pack(Path::new(path), &k)) {
        Ok(_) => 0,
        Err(e) => {
            set_error(e.to_string());
            -1
        }
    }
}

/// Copies the look a pack brings for the launcher's menu into the folder `out`. With a
/// `publisher_key` only what that key signed, null takes any pack. Returns the number of files or
/// -1 (see [`paradox_last_error`]).
#[no_mangle]
pub unsafe extern "C" fn paradox_pack_look(path: *const c_char, publisher_key: *const c_char, out: *const c_char) -> c_int {
    let (Some(path), Some(out)) = (c_str(path), c_str(out)) else {
        set_error("null path");
        return -1;
    };
    let key = match c_str(publisher_key).map(trust::parse_publisher_key).transpose() {
        Ok(key) => key,
        Err(e) => {
            set_error(e.to_string());
            return -1;
        }
    };
    match ParadoxVfs::take_look(Path::new(path), key.as_ref(), Path::new(out)) {
        Ok(files) => files as c_int,
        Err(e) => {
            set_error(e.to_string());
            -1
        }
    }
}

/// Copies who made what a game is made of (`credits` of its description) into the folder `out`. `root_hex` is the
/// [`paradox_pack_root`] of a data pack made on this side, or null for a pack the publisher signed. Else as above.
#[no_mangle]
pub unsafe extern "C" fn paradox_pack_credits(path: *const c_char, publisher_key: *const c_char, root_hex: *const c_char, out: *const c_char) -> c_int {
    let (Some(path), Some(out)) = (c_str(path), c_str(out)) else {
        set_error("null path");
        return -1;
    };
    let root = match c_str(root_hex).map(blake3::Hash::from_hex).transpose() {
        Ok(root) => root.map(|h| *h.as_bytes()),
        Err(_) => {
            set_error("not a pack root");
            return -1;
        }
    };
    let taken = c_str(publisher_key)
        .map(trust::parse_publisher_key)
        .transpose()
        .and_then(|key| ParadoxVfs::take_credits(Path::new(path), key.as_ref(), root, Path::new(out)));
    match taken {
        Ok(files) => files as c_int,
        Err(e) => {
            set_error(e.to_string());
            -1
        }
    }
}

/// The 64 hex digits that identify a pack built on this device, for
/// [`paradox_vfs_add_pinned_data`]. Same buffer contract as `paradox_vfs_list_dir`; -1 on error.
#[no_mangle]
pub unsafe extern "C" fn paradox_pack_root(path: *const c_char, buf: *mut c_char, cap: usize) -> isize {
    let Some(path) = c_str(path) else {
        set_error("null path");
        return -1;
    };
    match trust::pack_root(Path::new(path)) {
        Ok(root) => copy_out(blake3::Hash::from(root).to_hex().as_str(), buf, cap),
        Err(e) => {
            set_error(e.to_string());
            -1
        }
    }
}

/// Mounts the disc data pack this device built, but only if it still has the recorded
/// [`paradox_pack_root`]. Returns 0 or -1 (see [`paradox_last_error`]).
#[no_mangle]
pub unsafe extern "C" fn paradox_vfs_add_pinned_data(
    vfs: *const ParadoxVfs,
    path: *const c_char,
    root_hex: *const c_char,
) -> c_int {
    let (Some(vfs), Some(path), Some(root)) = (vfs.as_ref(), c_str(path), c_str(root_hex)) else {
        set_error("null argument");
        return -1;
    };
    let Ok(root) = blake3::Hash::from_hex(root) else {
        set_error("this disc data was not built on this device");
        return -1;
    };
    match vfs.add_pinned_data(Path::new(path), *root.as_bytes()) {
        Ok(info) => {
            set_error(format!("{}: {} files", info.id, info.files));
            0
        }
        Err(e) => {
            set_error(e.to_string());
            -1
        }
    }
}

/// Unmounts and frees a mounted `ParadoxVfs*`.
#[no_mangle]
pub unsafe extern "C" fn paradox_vfs_unmount(vfs: *mut ParadoxVfs) {
    if !vfs.is_null() {
        drop(Box::from_raw(vfs));
    }
}

/// Stacks a mod (a `.paradox` mod pack or a loose folder) over the base pack, below the mods
/// added before it: add them highest priority first, before the game starts. Returns 0, or -1
/// when the mod is refused or unreadable (see [`paradox_last_error`]); the mount stays usable.
#[no_mangle]
pub unsafe extern "C" fn paradox_vfs_add_layer(vfs: *const ParadoxVfs, path: *const c_char) -> c_int {
    let (Some(vfs), Some(path)) = (vfs.as_ref(), c_str(path)) else {
        set_error("null vfs or path");
        return -1;
    };
    match vfs.add_layer(Path::new(path)) {
        Ok(info) => {
            let mut note = format!("{}: {} files, {} removed", info.id, info.files, info.removes);
            if !info.skipped_native.is_empty() {
                note += &format!(", {} native libraries ignored", info.skipped_native.len());
            }
            if info.base_matches == Some(false) {
                note += ", made for another build of the game";
            }
            set_error(note);
            0
        }
        Err(e) => {
            set_error(format!("{path}: {e}"));
            -1
        }
    }
}

/// The message of the last failing call on this thread (after `paradox_vfs_add_layer`
/// succeeds: a one-line summary of the layer). Same buffer contract as `paradox_vfs_list_dir`.
#[no_mangle]
pub unsafe extern "C" fn paradox_last_error(buf: *mut c_char, cap: usize) -> isize {
    if buf.is_null() && cap != 0 {
        return -1;
    }
    LAST_ERROR.with(|e| copy_out(&e.borrow(), buf, cap))
}

/// Packs `len` bytes with Zstandard into one frame that knows its own length. Returns how long it is, or -1 when it fails
/// or doesn't fit into `cap` bytes.
#[no_mangle]
pub unsafe extern "C" fn paradox_bytes_pack(data: *const u8, len: usize, level: c_int, out: *mut u8, cap: usize) -> isize {
    if data.is_null() || out.is_null() {
        return -1;
    }
    let (from, to) = (slice::from_raw_parts(data, len), slice::from_raw_parts_mut(out, cap));
    zstd::bulk::compress_to_buffer(from, to, level).map_or(-1, |n| n as isize)
}

/// The other way round. Returns how long it is, or -1 when it is damaged or longer than `cap`. Without `out`: how long it
/// says it is.
#[no_mangle]
pub unsafe extern "C" fn paradox_bytes_unpack(data: *const u8, len: usize, out: *mut u8, cap: usize) -> isize {
    if data.is_null() {
        return -1;
    }
    let from = slice::from_raw_parts(data, len);
    if out.is_null() {
        return zstd::zstd_safe::get_frame_content_size(from).ok().flatten().and_then(|n| isize::try_from(n).ok()).unwrap_or(-1);
    }
    zstd::bulk::decompress_to_buffer(from, slice::from_raw_parts_mut(out, cap)).map_or(-1, |n| n as isize)
}

/// Looks up `key` in a JSON document (the launch config): a dotted path such as `fps_cap`,
/// `tweaks.r_fov` or `mods.0`; `mods.#` gives an array's length. Strings come back as-is,
/// other values as JSON text. Returns the value's byte length (buffer contract as
/// `paradox_vfs_list_dir`), or -1 when the document does not parse or the key is missing.
#[no_mangle]
pub unsafe extern "C" fn paradox_config_get(
    json: *const c_char,
    key: *const c_char,
    buf: *mut c_char,
    cap: usize,
) -> isize {
    let (Some(json), Some(key)) = (c_str(json), c_str(key)) else {
        return -1;
    };
    if buf.is_null() && cap != 0 {
        return -1;
    }
    match config_lookup(json, key) {
        Some(value) => copy_out(&value, buf, cap),
        None => -1,
    }
}

/// See [`paradox_config_get`].
pub fn config_lookup(json: &str, key: &str) -> Option<String> {
    let root: serde_json::Value = serde_json::from_str(json).ok()?;
    let mut node = &root;
    let parts: Vec<&str> = if key.is_empty() { Vec::new() } else { key.split('.').collect() };
    for (i, part) in parts.iter().enumerate() {
        if *part == "#" && i + 1 == parts.len() {
            return match node {
                serde_json::Value::Array(a) => Some(a.len().to_string()),
                serde_json::Value::Object(o) => Some(o.len().to_string()),
                _ => None,
            };
        }
        node = match node {
            serde_json::Value::Object(o) => o.get(*part)?,
            serde_json::Value::Array(a) => a.get(part.parse::<usize>().ok()?)?,
            _ => return None,
        };
    }
    Some(match node {
        serde_json::Value::String(s) => s.clone(),
        serde_json::Value::Null => return None,
        other => other.to_string(),
    })
}

/// Opens a virtual path (`writable = 0` for read-only, `writable = 1` for copy-on-write
/// writing, `truncate = 1` to truncate). Returns a handle (>0), or 0 on error.
#[no_mangle]
pub unsafe extern "C" fn paradox_vfs_open(
    vfs: *const ParadoxVfs,
    virtual_path: *const c_char,
    writable: c_int,
    truncate: c_int,
) -> u64 {
    let (Some(vfs), Some(path_str)) = (vfs.as_ref(), c_str(virtual_path)) else {
        return 0;
    };
    let res = if writable != 0 {
        vfs.open_write(path_str, truncate != 0)
    } else {
        vfs.open_read(path_str)
    };
    res.unwrap_or(0)
}

/// Random-access read from a handle into `buf`. Returns bytes read, or -1 on error.
#[no_mangle]
pub unsafe extern "C" fn paradox_vfs_pread(
    vfs: *const ParadoxVfs,
    handle: u64,
    offset: u64,
    buf: *mut u8,
    len: usize,
) -> isize {
    let Some(vfs) = vfs.as_ref() else { return -1 };
    if buf.is_null() {
        return -1;
    }
    let out = slice::from_raw_parts_mut(buf, len);
    vfs.pread(handle, offset, out).map_or(-1, |n| n as isize)
}

/// Sequential read from a handle into `buf`. Returns bytes read, or -1 on error.
#[no_mangle]
pub unsafe extern "C" fn paradox_vfs_read(
    vfs: *const ParadoxVfs,
    handle: u64,
    buf: *mut u8,
    len: usize,
) -> isize {
    let Some(vfs) = vfs.as_ref() else { return -1 };
    if buf.is_null() {
        return -1;
    }
    let out = slice::from_raw_parts_mut(buf, len);
    vfs.read(handle, out).map_or(-1, |n| n as isize)
}

/// Writes to a writable handle. Returns bytes written, or -1 on error.
#[no_mangle]
pub unsafe extern "C" fn paradox_vfs_write(
    vfs: *const ParadoxVfs,
    handle: u64,
    buf: *const u8,
    len: usize,
) -> isize {
    let Some(vfs) = vfs.as_ref() else { return -1 };
    if buf.is_null() {
        return -1;
    }
    let data = slice::from_raw_parts(buf, len);
    vfs.write(handle, data).map_or(-1, |n| n as isize)
}

/// Seeks a handle (`whence`: 0=SET, 1=CUR, 2=END). Returns the new offset, or -1 on error.
#[no_mangle]
pub unsafe extern "C" fn paradox_vfs_seek(
    vfs: *const ParadoxVfs,
    handle: u64,
    offset: i64,
    whence: c_int,
) -> i64 {
    let Some(vfs) = vfs.as_ref() else { return -1 };
    let pos = match whence {
        0 if offset >= 0 => SeekFrom::Start(offset as u64),
        1 => SeekFrom::Current(offset),
        2 => SeekFrom::End(offset),
        _ => return -1,
    };
    vfs.seek(handle, pos).map_or(-1, |p| p as i64)
}

/// Closes a handle. Returns 0 on success, -1 on error.
#[no_mangle]
pub unsafe extern "C" fn paradox_vfs_close(vfs: *const ParadoxVfs, handle: u64) -> c_int {
    match vfs.as_ref() {
        Some(vfs) if vfs.close(handle).is_ok() => 0,
        _ => -1,
    }
}

/// Stats a virtual path. Returns 0 on success, -1 if not found.
#[no_mangle]
pub unsafe extern "C" fn paradox_vfs_stat(
    vfs: *const ParadoxVfs,
    virtual_path: *const c_char,
    out_stat: *mut ParadoxStatC,
) -> c_int {
    let (Some(vfs), Some(path_str)) = (vfs.as_ref(), c_str(virtual_path)) else {
        return -1;
    };
    if out_stat.is_null() {
        return -1;
    }
    match vfs.stat(path_str) {
        Ok(st) => {
            *out_stat = ParadoxStatC {
                size: st.size,
                is_dir: c_int::from(st.is_dir),
                from_cow_overlay: c_int::from(st.from_cow_overlay),
                executable: c_int::from(st.executable),
            };
            0
        }
        Err(_) => -1,
    }
}

/// Lists the immediate children of a virtual directory (`""` is the root) as `\n`-separated
/// UTF-8 names.
///
/// Returns the byte length of the whole list. When `cap` is at least that length the list is
/// copied into `buf` (followed by a NUL if there is room for one); otherwise nothing is written
/// and the caller retries with a bigger buffer. `buf` may be null when `cap` is 0.
/// Returns -1 if the path is invalid or is not a directory.
#[no_mangle]
pub unsafe extern "C" fn paradox_vfs_list_dir(
    vfs: *const ParadoxVfs,
    virtual_dir: *const c_char,
    buf: *mut c_char,
    cap: usize,
) -> isize {
    let (Some(vfs), Some(dir_str)) = (vfs.as_ref(), c_str(virtual_dir)) else {
        return -1;
    };
    if buf.is_null() && cap != 0 {
        return -1;
    }
    if !vfs.stat(dir_str).is_ok_and(|st| st.is_dir) {
        return -1;
    }
    let Ok(names) = vfs.list_dir(dir_str) else {
        return -1;
    };
    copy_out(&names.join("\n"), buf, cap)
}

/// Deletes a virtual file: removes its saved copy, and when a mod or the base pack also has the
/// file, hides it (remembered across launches). Returns 0 on success, -1 on error.
#[no_mangle]
pub unsafe extern "C" fn paradox_vfs_remove(vfs: *const ParadoxVfs, virtual_path: *const c_char) -> c_int {
    let (Some(vfs), Some(path_str)) = (vfs.as_ref(), c_str(virtual_path)) else {
        return -1;
    };
    match vfs.delete_file(path_str) {
        Ok(()) => 0,
        Err(_) => -1,
    }
}

/// Extracts the base pack's executable `.so` libraries into `exec_dir`. Returns count or -1.
#[no_mangle]
pub unsafe extern "C" fn paradox_vfs_extract_executables(
    vfs: *const ParadoxVfs,
    exec_dir: *const c_char,
) -> c_int {
    let (Some(vfs), Some(dir_str)) = (vfs.as_ref(), c_str(exec_dir)) else {
        return -1;
    };
    match vfs.extract_executables(Path::new(dir_str)) {
        Ok(paths) => paths.len() as c_int,
        Err(e) => {
            set_error(e.to_string());
            -1
        }
    }
}

/// Copies live counters into `out_stats`.
#[no_mangle]
pub unsafe extern "C" fn paradox_vfs_stats(
    vfs: *const ParadoxVfs,
    out_stats: *mut ParadoxVfsStatsC,
) -> c_int {
    let Some(vfs) = vfs.as_ref() else { return -1 };
    if out_stats.is_null() {
        return -1;
    }
    let s = vfs.stats();
    *out_stats = ParadoxVfsStatsC {
        cache_hits: s.cache_hits,
        cache_misses: s.cache_misses,
        bytes_served: s.bytes_served,
        bytes_read_compressed: s.bytes_read_compressed,
        cached_chunks: s.cached_chunks as u64,
        cached_bytes: s.cached_bytes as u64,
        cow_reads: s.cow_reads,
        cow_writes: s.cow_writes,
    };
    0
}

// ---- Pre-rename names (gpack_vfs.h). Kept so older hosts and ports keep linking. ----

#[no_mangle]
pub unsafe extern "C" fn gpack_vfs_mount(
    archive_path: *const c_char,
    cow_save_dir: *const c_char,
    cache_budget_bytes: usize,
) -> *mut ParadoxVfs {
    paradox_vfs_mount(archive_path, cow_save_dir, cache_budget_bytes)
}

#[no_mangle]
pub unsafe extern "C" fn gpack_vfs_unmount(vfs: *mut ParadoxVfs) {
    paradox_vfs_unmount(vfs)
}

#[no_mangle]
pub unsafe extern "C" fn gpack_vfs_open(
    vfs: *const ParadoxVfs,
    virtual_path: *const c_char,
    writable: c_int,
    truncate: c_int,
) -> u64 {
    paradox_vfs_open(vfs, virtual_path, writable, truncate)
}

#[no_mangle]
pub unsafe extern "C" fn gpack_vfs_pread(
    vfs: *const ParadoxVfs,
    handle: u64,
    offset: u64,
    buf: *mut u8,
    len: usize,
) -> isize {
    paradox_vfs_pread(vfs, handle, offset, buf, len)
}

#[no_mangle]
pub unsafe extern "C" fn gpack_vfs_read(vfs: *const ParadoxVfs, handle: u64, buf: *mut u8, len: usize) -> isize {
    paradox_vfs_read(vfs, handle, buf, len)
}

#[no_mangle]
pub unsafe extern "C" fn gpack_vfs_write(vfs: *const ParadoxVfs, handle: u64, buf: *const u8, len: usize) -> isize {
    paradox_vfs_write(vfs, handle, buf, len)
}

#[no_mangle]
pub unsafe extern "C" fn gpack_vfs_seek(vfs: *const ParadoxVfs, handle: u64, offset: i64, whence: c_int) -> i64 {
    paradox_vfs_seek(vfs, handle, offset, whence)
}

#[no_mangle]
pub unsafe extern "C" fn gpack_vfs_close(vfs: *const ParadoxVfs, handle: u64) -> c_int {
    paradox_vfs_close(vfs, handle)
}

#[no_mangle]
pub unsafe extern "C" fn gpack_vfs_stat(
    vfs: *const ParadoxVfs,
    virtual_path: *const c_char,
    out_stat: *mut ParadoxStatC,
) -> c_int {
    paradox_vfs_stat(vfs, virtual_path, out_stat)
}

#[no_mangle]
pub unsafe extern "C" fn gpack_vfs_list_dir(
    vfs: *const ParadoxVfs,
    virtual_dir: *const c_char,
    buf: *mut c_char,
    cap: usize,
) -> isize {
    paradox_vfs_list_dir(vfs, virtual_dir, buf, cap)
}

#[no_mangle]
pub unsafe extern "C" fn gpack_vfs_remove(vfs: *const ParadoxVfs, virtual_path: *const c_char) -> c_int {
    paradox_vfs_remove(vfs, virtual_path)
}

#[no_mangle]
pub unsafe extern "C" fn gpack_vfs_extract_executables(vfs: *const ParadoxVfs, exec_dir: *const c_char) -> c_int {
    paradox_vfs_extract_executables(vfs, exec_dir)
}

#[no_mangle]
pub unsafe extern "C" fn gpack_vfs_stats(vfs: *const ParadoxVfs, out_stats: *mut ParadoxVfsStatsC) -> c_int {
    paradox_vfs_stats(vfs, out_stats)
}

// ---- Disc data packs (see crate::disc) ---------------------------------------------------

#[cfg(feature = "disc")]
mod disc_ffi {
    use super::*;
    use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};

    static DONE: AtomicU64 = AtomicU64::new(0);
    static TOTAL: AtomicU64 = AtomicU64::new(0);
    static CANCEL: AtomicBool = AtomicBool::new(false);

    /// `{"game_id":"ABCDE1","title":"...","revision":0}` for a disc image (header only).
    /// Buffer contract as `paradox_vfs_list_dir`; -1 when it is not a disc image.
    #[no_mangle]
    pub unsafe extern "C" fn paradox_disc_probe(path: *const c_char, buf: *mut c_char, cap: usize) -> isize {
        let Some(path) = c_str(path) else { return -1 };
        match crate::disc::probe(Path::new(path)) {
            Ok(p) => copy_out(
                &serde_json::json!({ "game_id": p.game_id, "title": p.title, "revision": p.revision, "disc": p.disc_num }).to_string(),
                buf,
                cap,
            ),
            Err(e) => {
                set_error(e.to_string());
                -1
            }
        }
    }

    /// Builds a data pack (blocking). `spec` is port.json's `requires_disc` plus `game` and
    /// `title`. With `spec.repack` = the root of a data pack this device built, `disc` is that
    /// pack and is packed again. With `spec.whole`, `disc` is a complete game and only the player's part stays in it
    /// ([`crate::part::keep_data`]); `spec.pack` is then the game's new pack when it is made of a player's copy, and `spec.brought` a folder with what
    /// that copy lacks ([`paradox_copy_gap`]), each file named by its hash. `out` isn't used. Returns 0, or -1 (see `paradox_last_error`). Progress: `paradox_disc_progress`.
    #[no_mangle]
    pub unsafe extern "C" fn paradox_disc_build(disc: *const c_char, out: *const c_char, spec: *const c_char) -> c_int {
        let (Some(disc), Some(out), Some(spec)) = (c_str(disc), c_str(out), c_str(spec)) else {
            set_error("null argument");
            return -1;
        };
        let v: serde_json::Value = match serde_json::from_str(spec) {
            Ok(v) => v,
            Err(e) => {
                set_error(format!("spec: {e}"));
                return -1;
            }
        };
        let s = |k: &str| v.get(k).and_then(|x| x.as_str()).unwrap_or("").to_string();
        let spec = crate::disc::DataPackSpec {
            game: s("game"),
            title: s("title"),
            disc_id: s("id"),
            dol_sha256: s("dol_sha256"),
            prefix: if s("prefix").is_empty() { "data".into() } else { s("prefix") },
        };
        DONE.store(0, Ordering::Relaxed);
        TOTAL.store(0, Ordering::Relaxed);
        CANCEL.store(false, Ordering::Relaxed);
        let progress = |d: u64, t: u64| {
            DONE.store(d, Ordering::Relaxed);
            TOTAL.store(t, Ordering::Relaxed);
        };
        let old = s("repack");
        let result = if v.get("whole").and_then(|w| w.as_bool()).unwrap_or(false) {
            use crate::part::{keep_data, Wants};
            let (pack, brought) = (s("pack"), s("brought"));
            let brought = (!brought.is_empty()).then(|| Path::new(&brought));
            let kept = if pack.is_empty() {
                keep_data(Path::new(disc), &Wants::Disc(&spec), &progress, &CANCEL)
            } else {
                Wants::of_copy(Path::new(&pack)).and_then(|(needs, ours)| keep_data(Path::new(disc), &Wants::Copy(&needs, &ours, brought), &progress, &CANCEL))
            };
            return match kept { Ok(()) => 0, Err(e) => { set_error(e.to_string()); -1 } };
        } else if old.is_empty() {
            crate::disc::build_data_pack(Path::new(disc), Path::new(out), &spec, &progress, &CANCEL)
        } else {
            let mut root = [0u8; 32];
            let good = old.len() == 64
                && old.is_ascii()
                && root.iter_mut().enumerate().all(|(i, b)| u8::from_str_radix(&old[i * 2..i * 2 + 2], 16).map(|v| *b = v).is_ok());
            if !good {
                set_error("the disc data has no record on this device");
                return -1;
            }
            crate::disc::repack_data_pack(Path::new(disc), Some(root), Path::new(out), &spec, &progress, &CANCEL)
        };
        match result {
            Ok(_) => 0,
            Err(e) => {
                set_error(e.to_string());
                -1
            }
        }
    }

    /// Reads one of `parts` shares of the pack at `path` and compares it with what went in ([`ParadoxVfs::verify_part`], blocking). A
    /// signature says who made a pack. Only this says that nothing in the middle of it is missing. Returns 0, or -1 (see `paradox_last_error`).
    #[no_mangle]
    pub unsafe extern "C" fn paradox_pack_whole(path: *const c_char, publisher_key: *const c_char, part: u32, parts: u32) -> c_int {
        let Some(path) = c_str(path) else {
            set_error("null argument");
            return -1;
        };
        let read = c_str(publisher_key)
            .map(crate::trust::parse_publisher_key)
            .transpose()
            .and_then(|key| match key {
                Some(key) => ParadoxVfs::mount_trusted(Path::new(path), None, 0, key),
                None => ParadoxVfs::mount(Path::new(path), None, 0),
            })
            .and_then(|vfs| vfs.verify_part(part, parts));
        match read {
            Ok(()) => 0,
            Err(e) => {
                set_error(e.to_string());
                -1
            }
        }
    }

    /// Compares `data`, made of a player's own copy, with the list in the game's `pack` ([`crate::needs::check`], blocking).
    /// Writes the root it is known by from now on (hex) into `root`, 65 bytes. Returns 0, or -1 (see `paradox_last_error`).
    /// Progress and cancelling as for a disc.
    #[no_mangle]
    pub unsafe extern "C" fn paradox_copy_check(pack: *const c_char, publisher_key: *const c_char, data: *const c_char, root: *mut c_char) -> c_int {
        let (Some(pack), Some(data), false) = (c_str(pack), c_str(data), root.is_null()) else {
            set_error("null argument");
            return -1;
        };
        DONE.store(0, Ordering::Relaxed);
        TOTAL.store(0, Ordering::Relaxed);
        CANCEL.store(false, Ordering::Relaxed);
        let progress = |d: u64, t: u64| {
            DONE.fetch_max(d, Ordering::Relaxed);
            TOTAL.store(t, Ordering::Relaxed);
        };
        let checked = c_str(publisher_key)
            .map(crate::trust::parse_publisher_key)
            .transpose()
            .and_then(|key| crate::needs::check(Path::new(pack), key, Path::new(data), &progress, &CANCEL));
        match checked {
            Ok(hash) => {
                let hex = blake3::Hash::from_bytes(hash).to_hex();
                std::ptr::copy_nonoverlapping(hex.as_bytes().as_ptr(), root as *mut u8, 64);
                *root.add(64) = 0;
                0
            }
            Err(e) => {
                set_error(e.to_string());
                -1
            }
        }
    }

    /// What the player's file `theirs` lacks for the game's `pack`, as JSON: `[{"path","size","blake3","at","must"}]` ([`crate::needs::gap`]).
    /// Buffer contract as `paradox_vfs_list_dir`; -1 on error.
    #[no_mangle]
    pub unsafe extern "C" fn paradox_copy_gap(pack: *const c_char, publisher_key: *const c_char, theirs: *const c_char, buf: *mut c_char, cap: usize) -> isize {
        let (Some(pack), Some(theirs)) = (c_str(pack), c_str(theirs)) else {
            set_error("null argument");
            return -1;
        };
        let found = c_str(publisher_key).map(crate::trust::parse_publisher_key).transpose()
            .and_then(|key| crate::needs::gap(Path::new(pack), key, Path::new(theirs))).and_then(|l| Ok(serde_json::to_string(&l)?));
        match found {
            Ok(json) => copy_out(&json, buf, cap),
            Err(e) => {
                set_error(e.to_string());
                -1
            }
        }
    }

    #[no_mangle]
    pub unsafe extern "C" fn paradox_disc_progress(done: *mut u64, total: *mut u64) {
        if !done.is_null() {
            *done = DONE.load(Ordering::Relaxed);
        }
        if !total.is_null() {
            *total = TOTAL.load(Ordering::Relaxed);
        }
    }

    #[no_mangle]
    pub extern "C" fn paradox_disc_cancel() {
        CANCEL.store(true, Ordering::Relaxed);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bytes_come_back_as_they_were() {
        let data: Vec<u8> = (0..200_000u32).flat_map(|i| [(i / 700) as u8, 0, b'a' + (i % 3) as u8]).collect();
        let mut packed = vec![0u8; data.len()];
        let mut back = vec![1u8; data.len()];
        unsafe {
            for level in [1, 9, 19] {
                let n = paradox_bytes_pack(data.as_ptr(), data.len(), level, packed.as_mut_ptr(), packed.len());
                assert!(n > 0 && (n as usize) < data.len() / 100, "{n}");
                assert_eq!(paradox_bytes_unpack(packed.as_ptr(), n as usize, std::ptr::null_mut(), 0), data.len() as isize);
                assert_eq!(paradox_bytes_unpack(packed.as_ptr(), n as usize, back.as_mut_ptr(), back.len()), data.len() as isize);
                assert_eq!(back, data);
                // Half of it, or too little room: said, not written past the end.
                assert_eq!(paradox_bytes_unpack(packed.as_ptr(), n as usize / 2, back.as_mut_ptr(), back.len()), -1);
                assert_eq!(paradox_bytes_unpack(packed.as_ptr(), n as usize, back.as_mut_ptr(), back.len() - 1), -1);
            }
            assert_eq!(paradox_bytes_pack(data.as_ptr(), data.len(), 19, packed.as_mut_ptr(), 40), -1);
            assert_eq!(paradox_bytes_unpack(data.as_ptr(), data.len(), std::ptr::null_mut(), 0), -1);
        }
    }
}
