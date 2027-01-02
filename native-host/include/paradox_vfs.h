// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Paradoxity. This file may go into any game for the launcher, whatever its licence is.

#pragma once

/* The launcher's reader of packs, as C functions.
 * Every paradox_vfs_* function is also exported under its pre-rename gpack_vfs_* name. */

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct ParadoxVfs ParadoxVfs;

typedef struct ParadoxVfsStatsC {
    uint64_t cache_hits;
    uint64_t cache_misses;
    uint64_t bytes_served;
    uint64_t bytes_read_compressed;
    uint64_t cached_chunks;
    uint64_t cached_bytes;
    uint64_t cow_reads;
    uint64_t cow_writes;
} ParadoxVfsStatsC;

typedef struct ParadoxStatC {
    uint64_t size;
    int32_t is_dir;
    int32_t from_cow_overlay;
    int32_t executable;
} ParadoxStatC;

/* Pre-rename type names. */
typedef ParadoxVfs GpackVfs;
typedef ParadoxVfsStatsC GpackVfsStatsC;
typedef ParadoxStatC GpackStatC;

/* Mounts a .paradox (or legacy .gpack) pack with a copy-on-write saves folder.
 * Returns NULL on error (see paradox_last_error). */
ParadoxVfs* paradox_vfs_mount(const char* archive_path, const char* cow_save_dir, size_t cache_budget_bytes);

/* Packs `len` bytes with Zstandard. Returns how long the result is, or -1 when it fails or doesn't fit into `cap` bytes. */
intptr_t paradox_bytes_pack(const uint8_t* data, size_t len, int level, uint8_t* out, size_t cap);
/* The other way round. Without `out`: how long it says it is. -1: damaged, or longer than `cap`. */
intptr_t paradox_bytes_unpack(const uint8_t* data, size_t len, uint8_t* out, size_t cap);
void paradox_vfs_unmount(ParadoxVfs* vfs);

/* Publisher signatures (paradox-core/src/trust.rs). publisher_key is the base64 public key.
 * mount_trusted: as mount, but only for a pack signed with that key; mods must be signed too.
 * check_entry: 0 when the mounted pack is game `id` with this entry library and symbol.
 * pack_check: 0 when a pack is signed and unchanged. pack_root: hex id of a pack built on this
 * device (buffer contract as list_dir), which add_pinned_data then insists on.
 * Failures: NULL / -1, with the reason in paradox_last_error. */
ParadoxVfs* paradox_vfs_mount_trusted(const char* archive_path, const char* cow_save_dir, size_t cache_budget_bytes,
                                      const char* publisher_key);
int32_t paradox_vfs_check_entry(const ParadoxVfs* vfs, const char* id, const char* entry_lib, const char* entry_symbol);
int32_t paradox_pack_check(const char* path, const char* publisher_key);
ptrdiff_t paradox_pack_root(const char* path, char* buf, size_t cap);
/* Copies the look a pack brings for the launcher's menu into the folder `out`: the number of files, or -1. A NULL key takes any pack. */
int32_t paradox_pack_look(const char* path, const char* publisher_key, const char* out);

/* Copies who made what a game is made of (`credits` of its description) into the folder `out`. `root_hex` is the root of a data
 * pack made on this side, or null for a pack the publisher signed. Returns the number of files or -1. */
int32_t paradox_pack_credits(const char* path, const char* publisher_key, const char* root_hex, const char* out);
/** Reads one of `parts` shares of a pack and compares it with what went in. 0 when nothing in it is missing or damaged. */
int32_t paradox_pack_whole(const char* path, const char* publisher_key, uint32_t part, uint32_t parts);
/** Compares data made of a player's own copy with the list in the signed pack. [root]: 65 bytes. 0 when it fits. */
int32_t paradox_copy_check(const char* pack, const char* publisher_key, const char* data, char* root);
/** What the player's file (their data, or a complete game) lacks for the signed pack, as JSON. The length of it, or -1. */
ptrdiff_t paradox_copy_gap(const char* pack, const char* publisher_key, const char* theirs, char* buf, size_t cap);
int32_t paradox_vfs_add_pinned_data(const ParadoxVfs* vfs, const char* path, const char* root_hex);

/* Stacks a mod (a kind:"mod"/"glyphs" pack, or a loose folder) over the base pack, BELOW the
 * mods added before it: add them highest priority first, before the game starts.
 * Returns 0, or -1 when the mod is refused (see paradox_last_error); the mount stays usable. */
int32_t paradox_vfs_add_layer(const ParadoxVfs* vfs, const char* path);

/* Disc data packs: a game's disc files packed on the device from the player's own image.
 * probe: JSON {game_id,title,revision,disc} (buffer contract as list_dir), -1 if not a disc.
 * build: blocking; spec = port.json requires_disc + game + title. 0 or -1 (paradox_last_error).
 * progress / cancel may be called from any thread while build runs. */
ptrdiff_t paradox_disc_probe(const char* path, char* buf, size_t cap);
int32_t paradox_disc_build(const char* disc, const char* out, const char* spec_json);
void paradox_disc_progress(uint64_t* done, uint64_t* total);
void paradox_disc_cancel(void);

/* The message of the last failing call on this thread (after a successful add_layer: a
 * one-line summary). Buffer contract as paradox_vfs_list_dir. */
ptrdiff_t paradox_last_error(char* buf, size_t cap);

/* Looks up a dotted key ("fps_cap", "tweaks.r_fov", "mods.0", "mods.#") in a JSON document.
 * Strings come back as-is, other values as JSON text. Buffer contract as
 * paradox_vfs_list_dir; -1 when the key is missing or the JSON does not parse. */
ptrdiff_t paradox_config_get(const char* json, const char* key, char* buf, size_t cap);

uint64_t paradox_vfs_open(const ParadoxVfs* vfs, const char* virtual_path, int32_t writable, int32_t truncate);
ptrdiff_t paradox_vfs_pread(const ParadoxVfs* vfs, uint64_t handle, uint64_t offset, uint8_t* buf, size_t len);
ptrdiff_t paradox_vfs_read(const ParadoxVfs* vfs, uint64_t handle, uint8_t* buf, size_t len);
ptrdiff_t paradox_vfs_write(const ParadoxVfs* vfs, uint64_t handle, const uint8_t* buf, size_t len);
int64_t paradox_vfs_seek(const ParadoxVfs* vfs, uint64_t handle, int64_t offset, int32_t whence);
int32_t paradox_vfs_close(const ParadoxVfs* vfs, uint64_t handle);
int32_t paradox_vfs_stat(const ParadoxVfs* vfs, const char* virtual_path, ParadoxStatC* out_stat);

/* Lists immediate children as newline-separated UTF-8 names. Use "" for the root.
 * Returns the required byte length, excluding the optional NUL, or -1 on error.
 * An undersized buffer is untouched. A null buffer is allowed when cap is zero. */
ptrdiff_t paradox_vfs_list_dir(const ParadoxVfs* vfs, const char* virtual_dir, char* buf, size_t cap);

/* Deletes a virtual file (its saved copy; a mod or base copy is hidden, across launches). */
int32_t paradox_vfs_remove(const ParadoxVfs* vfs, const char* virtual_path);
int32_t paradox_vfs_extract_executables(const ParadoxVfs* vfs, const char* exec_dir);
int32_t paradox_vfs_stats(const ParadoxVfs* vfs, ParadoxVfsStatsC* out_stats);

/* Pre-rename function names (same behaviour). */
GpackVfs* gpack_vfs_mount(const char* archive_path, const char* cow_save_dir, size_t cache_budget_bytes);
void gpack_vfs_unmount(GpackVfs* vfs);
uint64_t gpack_vfs_open(const GpackVfs* vfs, const char* virtual_path, int32_t writable, int32_t truncate);
ptrdiff_t gpack_vfs_pread(const GpackVfs* vfs, uint64_t handle, uint64_t offset, uint8_t* buf, size_t len);
ptrdiff_t gpack_vfs_read(const GpackVfs* vfs, uint64_t handle, uint8_t* buf, size_t len);
ptrdiff_t gpack_vfs_write(const GpackVfs* vfs, uint64_t handle, const uint8_t* buf, size_t len);
int64_t gpack_vfs_seek(const GpackVfs* vfs, uint64_t handle, int64_t offset, int32_t whence);
int32_t gpack_vfs_close(const GpackVfs* vfs, uint64_t handle);
int32_t gpack_vfs_stat(const GpackVfs* vfs, const char* virtual_path, GpackStatC* out_stat);
ptrdiff_t gpack_vfs_list_dir(const GpackVfs* vfs, const char* virtual_dir, char* buf, size_t cap);
int32_t gpack_vfs_remove(const GpackVfs* vfs, const char* virtual_path);
int32_t gpack_vfs_extract_executables(const GpackVfs* vfs, const char* exec_dir);
int32_t gpack_vfs_stats(const GpackVfs* vfs, GpackVfsStatsC* out_stats);

#ifdef __cplusplus
}
#endif
