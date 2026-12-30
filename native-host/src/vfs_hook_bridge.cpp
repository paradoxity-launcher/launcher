// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
// Transparent `.paradox` file access for ports that use plain libc / stdio / C++ streams.
//
// The port's own libraries (everything loaded from the executable cache) have their imports of
// the file functions below redirected to this file, by rewriting their GOT entries after they
// are loaded. Calls on paths under the mount prefix ("/game", or relative paths while the
// current directory is inside it) are then served from the mounted archive; everything else
// goes straight to libc. No third-party hooking library is needed.
//
// Layout seen by the port:
//   /game/<path>      read: the save overlay copy if one exists, else the archive copy
//                     write: always the save overlay (copied up from the archive first)
// Reads of archive files use placeholder descriptors (a real /dev/null descriptor, so the
// number is valid and unique) mapped to VFS handles. Writes and overlay files use real
// descriptors and run at native speed.
//
// Limits: constructors of port libraries run before their imports are redirected, and
// MAP_SHARED writable mappings of archive files are refused (archive files are read-only).

#include "../include/paradox_vfs.h"

#include <android/dlext.h>
#include <android/log.h>
#include <dirent.h>
#include <dlfcn.h>
#include <elf.h>
#include <fcntl.h>
#include <limits.h>
#include <link.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/uio.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <cerrno>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <string_view>
#include <unordered_map>
#include <unordered_set>
#include <vector>

namespace aurora {
namespace {

constexpr const char* kTag = "ParadoxVfs";

// ---------------------------------------------------------------------------------------------
// State

struct State {
    GpackVfs* vfs = nullptr;
    std::string prefix = "/game";
    std::string cow_root;
    std::vector<std::string> exec_dirs;  // as given and canonical
    std::vector<std::string> lib_dirs;   // directories holding port libraries
    timespec archive_time{};
    std::mutex cwd_mutex;
    bool cwd_virtual = false;
    std::string cwd_rel;
};
State g;

// A virtual file or directory opened by the port.
struct VNode {
    std::string vpath;
    bool is_dir = false;
    bool executable = false;
    uint64_t size = 0;
    uint64_t handle = 0;
    ~VNode() {
        if (handle && g.vfs) gpack_vfs_close(g.vfs, handle);
    }
};

// One byte per descriptor below kFastFds, so calls on real descriptors skip the lock.
constexpr int kFastFds = 1 << 16;
std::atomic<uint8_t> g_fd_virtual[kFastFds];
std::atomic<bool> g_high_fds{false};
std::mutex g_fd_mutex;
std::unordered_map<int, std::shared_ptr<VNode>> g_fds;

std::mutex g_file_mutex;
std::unordered_map<FILE*, int> g_files;  // streams over virtual descriptors

std::shared_ptr<VNode> find_node(int fd) {
    if (fd < 0) return nullptr;
    if (fd < kFastFds ? !g_fd_virtual[fd].load(std::memory_order_acquire)
                      : !g_high_fds.load(std::memory_order_acquire)) {
        return nullptr;
    }
    std::lock_guard lock(g_fd_mutex);
    auto it = g_fds.find(fd);
    return it == g_fds.end() ? nullptr : it->second;
}

void attach_node(int fd, std::shared_ptr<VNode> node) {
    std::lock_guard lock(g_fd_mutex);
    g_fds[fd] = std::move(node);
    if (fd < kFastFds) {
        g_fd_virtual[fd].store(1, std::memory_order_release);
    } else {
        g_high_fds.store(true, std::memory_order_release);
    }
}

std::shared_ptr<VNode> forget_node(int fd) {
    if (fd < 0) return nullptr;
    std::lock_guard lock(g_fd_mutex);
    auto it = g_fds.find(fd);
    if (it == g_fds.end()) return nullptr;
    auto node = std::move(it->second);
    g_fds.erase(it);
    if (fd < kFastFds) g_fd_virtual[fd].store(0, std::memory_order_release);
    return node;
}

int register_node(std::shared_ptr<VNode> node) {
    // The placeholder keeps the descriptor number reserved and valid for the kernel.
    int fd = ::open("/dev/null", O_RDONLY | O_CLOEXEC);
    if (fd < 0) return -1;
    attach_node(fd, std::move(node));
    return fd;
}

// ---------------------------------------------------------------------------------------------
// Paths

// Appends the components of `path` to `parts`, resolving "." and "..". ".." stops at the root.
void push_components(std::vector<std::string_view>& parts, std::string_view path) {
    size_t start = 0;
    while (start <= path.size()) {
        size_t end = path.find('/', start);
        if (end == std::string_view::npos) end = path.size();
        std::string_view part = path.substr(start, end - start);
        if (part == "..") {
            if (!parts.empty()) parts.pop_back();
        } else if (!part.empty() && part != ".") {
            parts.push_back(part);
        }
        start = end + 1;
    }
}

std::string join_virtual(std::string_view base, std::string_view rel) {
    std::vector<std::string_view> parts;
    push_components(parts, base);
    push_components(parts, rel);
    std::string out;
    for (auto part : parts) {
        if (!out.empty()) out += '/';
        out += part;
    }
    return out;
}

// Maps `path` (relative to `dirfd`) into the virtual tree. False when it is a real path.
bool to_virtual(int dirfd, const char* path, std::string& out) {
    if (!g.vfs || !path) return false;
    if (path[0] == '/') {
        const auto& prefix = g.prefix;
        if (strncmp(path, prefix.c_str(), prefix.size()) != 0) return false;
        char next = path[prefix.size()];
        if (next != '\0' && next != '/') return false;
        out = join_virtual("", path + prefix.size());
        return true;
    }
    if (dirfd == AT_FDCWD) {
        std::lock_guard lock(g.cwd_mutex);
        if (!g.cwd_virtual) return false;
        out = join_virtual(g.cwd_rel, path);
        return true;
    }
    auto node = find_node(dirfd);
    if (!node || !node->is_dir) return false;
    out = join_virtual(node->vpath, path);
    return true;
}

std::string overlay_path(const std::string& vpath) {
    return vpath.empty() ? g.cow_root : g.cow_root + "/" + vpath;
}

std::string mount_path(const std::string& vpath) {
    return vpath.empty() ? g.prefix : g.prefix + "/" + vpath;
}

void make_dirs(const std::string& dir) {
    for (size_t at = 1; at <= dir.size(); ++at) {
        if (at == dir.size() || dir[at] == '/') {
            ::mkdir(dir.substr(0, at).c_str(), 0700);
        }
    }
}

void make_parent_dirs(const std::string& file) {
    auto slash = file.rfind('/');
    if (slash != std::string::npos && slash > 0) make_dirs(file.substr(0, slash));
}

struct Lookup {
    bool exists = false;
    bool in_overlay = false;
    bool is_dir = false;
    bool executable = false;
    uint64_t size = 0;
};

Lookup lookup(const std::string& vpath) {
    Lookup r;
    GpackStatC gs{};
    if (gpack_vfs_stat(g.vfs, vpath.c_str(), &gs) == 0) {
        r.exists = true;
        r.in_overlay = gs.from_cow_overlay != 0;
        r.is_dir = gs.is_dir != 0;
        r.executable = gs.executable != 0;
        r.size = gs.size;
        return r;
    }
    // Overlay entries the VFS hides (re-created after a delete in this session) are still real.
    struct stat st {};
    if (::lstat(overlay_path(vpath).c_str(), &st) == 0) {
        r.exists = true;
        r.in_overlay = true;
        r.is_dir = S_ISDIR(st.st_mode);
        r.size = static_cast<uint64_t>(st.st_size);
    }
    return r;
}

// Copies an archive file into the overlay so it can be modified.
void copy_up(const std::string& vpath) {
    uint64_t h = gpack_vfs_open(g.vfs, vpath.c_str(), 1, 0);
    if (h) gpack_vfs_close(g.vfs, h);
}

void fill_stat(struct stat* st, const std::string& vpath, bool is_dir, bool executable,
               uint64_t size) {
    memset(st, 0, sizeof(*st));
    st->st_dev = 0x47504b;  // "GPK"
    st->st_ino = (std::hash<std::string>{}(vpath) | 1);
    st->st_mode = is_dir ? (S_IFDIR | 0755) : (S_IFREG | (executable ? 0755 : 0644));
    st->st_nlink = is_dir ? 2 : 1;
    st->st_uid = getuid();
    st->st_gid = getgid();
    st->st_size = static_cast<off_t>(is_dir ? 4096 : size);
    st->st_blksize = 4096;
    st->st_blocks = static_cast<blkcnt_t>((st->st_size + 511) / 512);
    st->st_atim = st->st_mtim = st->st_ctim = g.archive_time;
}

std::vector<std::string> list_virtual_dir(const std::string& vpath) {
    std::vector<std::string> names;
    std::string buf;
    ptrdiff_t need = gpack_vfs_list_dir(g.vfs, vpath.c_str(), nullptr, 0);
    for (int attempt = 0; attempt < 3 && need >= 0; ++attempt) {
        buf.assign(static_cast<size_t>(need) + 1, '\0');
        ptrdiff_t got = gpack_vfs_list_dir(g.vfs, vpath.c_str(), buf.data(), buf.size());
        if (got < 0) return names;
        if (static_cast<size_t>(got) < buf.size()) {
            buf.resize(static_cast<size_t>(got));
            size_t start = 0;
            while (start < buf.size()) {
                size_t end = buf.find('\n', start);
                if (end == std::string::npos) end = buf.size();
                if (end > start) names.emplace_back(buf.substr(start, end - start));
                start = end + 1;
            }
            return names;
        }
        need = got;  // the directory grew between calls
    }
    return names;
}

// ---------------------------------------------------------------------------------------------
// Descriptor-level operations

int vfs_openat(int dirfd, const char* path, int flags, mode_t mode, bool* handled) {
    std::string vpath;
    if (!to_virtual(dirfd, path, vpath)) {
        *handled = false;
        return -1;
    }
    *handled = true;
    const bool writes = (flags & O_ACCMODE) != O_RDONLY || (flags & (O_CREAT | O_TRUNC)) != 0;
    const std::string real = overlay_path(vpath);
    const Lookup found = lookup(vpath);

    if (found.is_dir) {
        if (writes) {
            errno = EISDIR;
            return -1;
        }
        auto node = std::make_shared<VNode>();
        node->vpath = vpath;
        node->is_dir = true;
        return register_node(std::move(node));
    }
    if (flags & O_DIRECTORY) {
        errno = found.exists ? ENOTDIR : ENOENT;
        return -1;
    }
    if (writes) {
        if (found.exists && (flags & O_CREAT) && (flags & O_EXCL)) {
            errno = EEXIST;
            return -1;
        }
        make_parent_dirs(real);
        if (found.exists && !found.in_overlay) {
            if (flags & O_TRUNC) {
                // Nothing to keep: start the overlay copy empty.
                flags |= O_CREAT;
                if (mode == 0) mode = 0644;
            } else {
                copy_up(vpath);
            }
        }
        return ::openat(AT_FDCWD, real.c_str(), flags, mode);
    }
    if (!found.exists) {
        errno = ENOENT;
        return -1;
    }
    if (found.in_overlay) return ::openat(AT_FDCWD, real.c_str(), flags, mode);

    uint64_t handle = gpack_vfs_open(g.vfs, vpath.c_str(), 0, 0);
    if (!handle) {
        errno = ENOENT;
        return -1;
    }
    auto node = std::make_shared<VNode>();
    node->vpath = vpath;
    node->size = found.size;
    node->executable = found.executable;
    node->handle = handle;
    return register_node(std::move(node));
}

ssize_t node_read(const VNode& node, void* buf, size_t count) {
    if (node.is_dir) {
        errno = EISDIR;
        return -1;
    }
    ptrdiff_t n = gpack_vfs_read(g.vfs, node.handle, static_cast<uint8_t*>(buf), count);
    if (n < 0) {
        errno = EIO;
        return -1;
    }
    return n;
}

ssize_t node_pread(const VNode& node, void* buf, size_t count, off64_t offset) {
    if (node.is_dir) {
        errno = EISDIR;
        return -1;
    }
    if (offset < 0) {
        errno = EINVAL;
        return -1;
    }
    ptrdiff_t n = gpack_vfs_pread(g.vfs, node.handle, static_cast<uint64_t>(offset),
                                  static_cast<uint8_t*>(buf), count);
    if (n < 0) {
        errno = EIO;
        return -1;
    }
    return n;
}

off64_t node_seek(const VNode& node, off64_t offset, int whence) {
    if (node.is_dir) {
        if (whence == SEEK_SET && offset == 0) return 0;
        errno = EINVAL;
        return -1;
    }
    if (whence != SEEK_SET && whence != SEEK_CUR && whence != SEEK_END) {
        errno = EINVAL;
        return -1;
    }
    int64_t pos = gpack_vfs_seek(g.vfs, node.handle, offset, whence);
    if (pos < 0) {
        errno = EINVAL;
        return -1;
    }
    return pos;
}

void* node_mmap(const VNode& node, void* addr, size_t len, int prot, int flags, off64_t offset) {
    if (node.is_dir) {
        errno = ENODEV;
        return MAP_FAILED;
    }
    if (((flags & MAP_SHARED) && (prot & PROT_WRITE)) || offset < 0) {
        errno = EACCES;
        return MAP_FAILED;
    }
    // A private copy filled from the archive. Archive files never change, so a shared
    // read-only mapping behaves the same.
    int anon = MAP_PRIVATE | MAP_ANONYMOUS | (flags & MAP_FIXED);
#ifdef MAP_FIXED_NOREPLACE
    anon |= flags & MAP_FIXED_NOREPLACE;
#endif
    void* p = ::mmap(addr, len, PROT_READ | PROT_WRITE, anon, -1, 0);
    if (p == MAP_FAILED) return p;
    if (static_cast<uint64_t>(offset) < node.size) {
        size_t want = static_cast<size_t>(
            std::min<uint64_t>(len, node.size - static_cast<uint64_t>(offset)));
        if (node_pread(node, p, want, offset) < 0) {
            ::munmap(p, len);
            errno = EIO;
            return MAP_FAILED;
        }
    }
    if (prot != (PROT_READ | PROT_WRITE)) ::mprotect(p, len, prot);
    return p;
}

int close_fd(int fd) {
    if (auto node = forget_node(fd)) {
        node.reset();
        return ::close(fd);
    }
    return ::close(fd);
}

// ---------------------------------------------------------------------------------------------
// stdio streams over virtual descriptors

int stream_read(void* cookie, char* buf, int count) {
    auto node = find_node(static_cast<int>(reinterpret_cast<intptr_t>(cookie)));
    if (!node) {
        errno = EBADF;
        return -1;
    }
    return static_cast<int>(node_read(*node, buf, static_cast<size_t>(std::max(count, 0))));
}

fpos64_t stream_seek(void* cookie, fpos64_t offset, int whence) {
    auto node = find_node(static_cast<int>(reinterpret_cast<intptr_t>(cookie)));
    if (!node) {
        errno = EBADF;
        return -1;
    }
    return node_seek(*node, offset, whence);
}

int stream_close(void* cookie) {
    int fd = static_cast<int>(reinterpret_cast<intptr_t>(cookie));
    {
        std::lock_guard lock(g_file_mutex);
        for (auto it = g_files.begin(); it != g_files.end(); ++it) {
            if (it->second == fd) {
                g_files.erase(it);
                break;
            }
        }
    }
    return close_fd(fd);
}

FILE* stream_for_fd(int fd) {
    FILE* file = funopen64(reinterpret_cast<void*>(static_cast<intptr_t>(fd)), stream_read,
                           nullptr, stream_seek, stream_close);
    if (!file) return nullptr;
    setvbuf(file, nullptr, _IOFBF, 64 * 1024);
    std::lock_guard lock(g_file_mutex);
    g_files[file] = fd;
    return file;
}

// ---------------------------------------------------------------------------------------------
// Directory streams over virtual directories

struct FakeDir {
    static constexpr uint32_t kMagic = 0x47504b44;  // "GPKD"
    uint32_t magic = kMagic;
    int fd = -1;
    std::vector<std::pair<std::string, unsigned char>> entries;
    size_t pos = 0;
    dirent entry{};
};
std::mutex g_dir_mutex;
std::unordered_set<void*> g_dirs;

FakeDir* as_fake_dir(DIR* dir) {
    std::lock_guard lock(g_dir_mutex);
    return g_dirs.count(dir) ? reinterpret_cast<FakeDir*>(dir) : nullptr;
}

DIR* open_fake_dir(const std::shared_ptr<VNode>& node, int fd) {
    auto* dir = new FakeDir;
    dir->entries.emplace_back(".", DT_DIR);
    dir->entries.emplace_back("..", DT_DIR);
    for (auto& name : list_virtual_dir(node->vpath)) {
        Lookup child = lookup(join_virtual(node->vpath, name));
        dir->entries.emplace_back(name, child.is_dir ? DT_DIR : DT_REG);
    }
    dir->fd = fd >= 0 ? fd : register_node(node);
    std::lock_guard lock(g_dir_mutex);
    g_dirs.insert(dir);
    return reinterpret_cast<DIR*>(dir);
}

// ---------------------------------------------------------------------------------------------
// Hooks. Each one passes real paths and descriptors straight to libc.

bool open_needs_mode(int flags) {
#ifdef O_TMPFILE
    if ((flags & O_TMPFILE) == O_TMPFILE) return true;
#endif
    return (flags & O_CREAT) != 0;
}

int hook_open(const char* path, int flags, ...) {
    mode_t mode = 0;
    if (open_needs_mode(flags)) {
        va_list ap;
        va_start(ap, flags);
        mode = static_cast<mode_t>(va_arg(ap, int));
        va_end(ap);
    }
    bool handled = false;
    int fd = vfs_openat(AT_FDCWD, path, flags, mode, &handled);
    return handled ? fd : ::open(path, flags, mode);
}

int hook_open_2(const char* path, int flags) {
    bool handled = false;
    int fd = vfs_openat(AT_FDCWD, path, flags, 0, &handled);
    return handled ? fd : ::__open_2(path, flags);
}

int hook_openat(int dirfd, const char* path, int flags, ...) {
    mode_t mode = 0;
    if (open_needs_mode(flags)) {
        va_list ap;
        va_start(ap, flags);
        mode = static_cast<mode_t>(va_arg(ap, int));
        va_end(ap);
    }
    bool handled = false;
    int fd = vfs_openat(dirfd, path, flags, mode, &handled);
    return handled ? fd : ::openat(dirfd, path, flags, mode);
}

int hook_openat_2(int dirfd, const char* path, int flags) {
    bool handled = false;
    int fd = vfs_openat(dirfd, path, flags, 0, &handled);
    return handled ? fd : ::__openat_2(dirfd, path, flags);
}

int hook_creat(const char* path, mode_t mode) {
    return hook_open(path, O_CREAT | O_WRONLY | O_TRUNC, mode);
}

ssize_t hook_read(int fd, void* buf, size_t count) {
    if (auto node = find_node(fd)) return node_read(*node, buf, count);
    return ::read(fd, buf, count);
}

ssize_t hook_read_chk(int fd, void* buf, size_t count, size_t buf_size) {
    auto node = find_node(fd);
    if (!node || count > buf_size) return ::__read_chk(fd, buf, count, buf_size);
    return node_read(*node, buf, count);
}

ssize_t hook_pread(int fd, void* buf, size_t count, off_t offset) {
    if (auto node = find_node(fd)) return node_pread(*node, buf, count, offset);
    return ::pread(fd, buf, count, offset);
}

ssize_t hook_pread64(int fd, void* buf, size_t count, off64_t offset) {
    if (auto node = find_node(fd)) return node_pread(*node, buf, count, offset);
    return ::pread64(fd, buf, count, offset);
}

ssize_t hook_pread_chk(int fd, void* buf, size_t count, off_t offset, size_t buf_size) {
    auto node = find_node(fd);
    if (!node || count > buf_size) return ::__pread_chk(fd, buf, count, offset, buf_size);
    return node_pread(*node, buf, count, offset);
}

ssize_t hook_pread64_chk(int fd, void* buf, size_t count, off64_t offset, size_t buf_size) {
    auto node = find_node(fd);
    if (!node || count > buf_size) return ::__pread64_chk(fd, buf, count, offset, buf_size);
    return node_pread(*node, buf, count, offset);
}

ssize_t hook_readv(int fd, const iovec* iov, int count) {
    auto node = find_node(fd);
    if (!node) return ::readv(fd, iov, count);
    ssize_t total = 0;
    for (int i = 0; i < count; ++i) {
        ssize_t n = node_read(*node, iov[i].iov_base, iov[i].iov_len);
        if (n < 0) return total > 0 ? total : -1;
        total += n;
        if (static_cast<size_t>(n) < iov[i].iov_len) break;
    }
    return total;
}

off_t hook_lseek(int fd, off_t offset, int whence) {
    if (auto node = find_node(fd)) return static_cast<off_t>(node_seek(*node, offset, whence));
    return ::lseek(fd, offset, whence);
}

off64_t hook_lseek64(int fd, off64_t offset, int whence) {
    if (auto node = find_node(fd)) return node_seek(*node, offset, whence);
    return ::lseek64(fd, offset, whence);
}

int hook_close(int fd) {
    return close_fd(fd);
}

int hook_fstat(int fd, struct stat* st) {
    if (auto node = find_node(fd)) {
        fill_stat(st, node->vpath, node->is_dir, node->executable, node->size);
        return 0;
    }
    return ::fstat(fd, st);
}

static_assert(sizeof(struct stat) == sizeof(struct stat64), "stat64 must match stat on LP64");

int hook_fstat64(int fd, struct stat64* st) {
    return hook_fstat(fd, reinterpret_cast<struct stat*>(st));
}

int vfs_fstatat(int dirfd, const char* path, struct stat* st, int flags, bool* handled) {
    *handled = false;
    if ((flags & AT_EMPTY_PATH) && path && path[0] == '\0') {
        if (auto node = find_node(dirfd)) {
            *handled = true;
            fill_stat(st, node->vpath, node->is_dir, node->executable, node->size);
            return 0;
        }
        return -1;
    }
    std::string vpath;
    if (!to_virtual(dirfd, path, vpath)) return -1;
    *handled = true;
    Lookup found = lookup(vpath);
    if (!found.exists) {
        errno = ENOENT;
        return -1;
    }
    if (found.in_overlay && !found.is_dir) {
        return ::fstatat(AT_FDCWD, overlay_path(vpath).c_str(), st, flags & AT_SYMLINK_NOFOLLOW);
    }
    fill_stat(st, vpath, found.is_dir, found.executable, found.size);
    return 0;
}

int hook_fstatat(int dirfd, const char* path, struct stat* st, int flags) {
    bool handled = false;
    int r = vfs_fstatat(dirfd, path, st, flags, &handled);
    return handled ? r : ::fstatat(dirfd, path, st, flags);
}

int hook_fstatat64(int dirfd, const char* path, struct stat64* st, int flags) {
    return hook_fstatat(dirfd, path, reinterpret_cast<struct stat*>(st), flags);
}

int hook_stat(const char* path, struct stat* st) {
    bool handled = false;
    int r = vfs_fstatat(AT_FDCWD, path, st, 0, &handled);
    return handled ? r : ::stat(path, st);
}

int hook_stat64(const char* path, struct stat64* st) {
    return hook_stat(path, reinterpret_cast<struct stat*>(st));
}

int hook_lstat(const char* path, struct stat* st) {
    bool handled = false;
    int r = vfs_fstatat(AT_FDCWD, path, st, AT_SYMLINK_NOFOLLOW, &handled);
    return handled ? r : ::lstat(path, st);
}

int hook_lstat64(const char* path, struct stat64* st) {
    return hook_lstat(path, reinterpret_cast<struct stat*>(st));
}

int hook_faccessat(int dirfd, const char* path, int mode, int flags) {
    std::string vpath;
    if (!to_virtual(dirfd, path, vpath)) return ::faccessat(dirfd, path, mode, flags);
    if (!lookup(vpath).exists) {
        errno = ENOENT;
        return -1;
    }
    return 0;  // Readable, and writable through the save overlay.
}

int hook_access(const char* path, int mode) {
    return hook_faccessat(AT_FDCWD, path, mode, 0);
}

void* hook_mmap(void* addr, size_t len, int prot, int flags, int fd, off_t offset) {
    if (auto node = find_node(fd)) return node_mmap(*node, addr, len, prot, flags, offset);
    return ::mmap(addr, len, prot, flags, fd, offset);
}

void* hook_mmap64(void* addr, size_t len, int prot, int flags, int fd, off64_t offset) {
    if (auto node = find_node(fd)) return node_mmap(*node, addr, len, prot, flags, offset);
    return ::mmap64(addr, len, prot, flags, fd, offset);
}

int hook_dup(int fd) {
    auto node = find_node(fd);
    if (!node) return ::dup(fd);
    int copy = ::fcntl(fd, F_DUPFD_CLOEXEC, 0);
    if (copy >= 0) attach_node(copy, std::move(node));  // shares the handle and its offset
    return copy;
}

int hook_fcntl(int fd, int cmd, ...) {
    // Like bionic's own fcntl: the optional argument is read as a pointer-sized value.
    va_list ap;
    va_start(ap, cmd);
    void* arg = va_arg(ap, void*);
    va_end(ap);
    int r = ::fcntl(fd, cmd, arg);
    if (r >= 0 && (cmd == F_DUPFD || cmd == F_DUPFD_CLOEXEC)) {
        if (auto node = find_node(fd)) attach_node(r, std::move(node));
    }
    return r;
}

int hook_dup3(int fd, int target, int flags) {
    if (fd == target) {
        errno = EINVAL;
        return -1;
    }
    auto node = find_node(fd);
    forget_node(target);
    int r = ::dup3(fd, target, flags);
    if (r >= 0 && node) attach_node(r, std::move(node));
    return r;
}

int hook_dup2(int fd, int target) {
    if (fd == target) return ::dup2(fd, target);
    auto node = find_node(fd);
    forget_node(target);
    int r = ::dup2(fd, target);
    if (r >= 0 && node) attach_node(r, std::move(node));
    return r;
}

FILE* hook_fopen(const char* path, const char* mode) {
    std::string vpath;
    if (!mode || !to_virtual(AT_FDCWD, path, vpath)) return ::fopen(path, mode);
    const bool plus = strchr(mode, '+') != nullptr;
    const char kind = mode[0];
    const std::string real = overlay_path(vpath);
    const Lookup found = lookup(vpath);
    if (found.is_dir) {
        errno = EISDIR;
        return nullptr;
    }
    if (kind == 'r' && !plus) {
        if (!found.exists) {
            errno = ENOENT;
            return nullptr;
        }
        if (found.in_overlay) return ::fopen(real.c_str(), mode);
        bool handled = false;
        int fd = vfs_openat(AT_FDCWD, path, O_RDONLY | O_CLOEXEC, 0, &handled);
        if (fd < 0) return nullptr;
        FILE* file = stream_for_fd(fd);
        if (!file) close_fd(fd);
        return file;
    }
    if (kind == 'r' && !found.exists) {
        errno = ENOENT;
        return nullptr;
    }
    if (strchr(mode, 'x') && found.exists) {
        errno = EEXIST;
        return nullptr;
    }
    make_parent_dirs(real);
    if ((kind == 'a' || kind == 'r') && found.exists && !found.in_overlay) copy_up(vpath);
    return ::fopen(real.c_str(), mode);
}

FILE* hook_fdopen(int fd, const char* mode) {
    auto node = find_node(fd);
    if (!node) return ::fdopen(fd, mode);
    if (node->is_dir) {
        errno = EISDIR;
        return nullptr;
    }
    if (!mode || mode[0] != 'r' || strchr(mode, '+')) {
        errno = EBADF;  // archive files are read-only
        return nullptr;
    }
    return stream_for_fd(fd);
}

int hook_fileno(FILE* file) {
    {
        std::lock_guard lock(g_file_mutex);
        auto it = g_files.find(file);
        if (it != g_files.end()) return it->second;
    }
    return ::fileno(file);
}

DIR* hook_opendir(const char* path) {
    std::string vpath;
    if (!to_virtual(AT_FDCWD, path, vpath)) return ::opendir(path);
    Lookup found = lookup(vpath);
    if (!found.exists || !found.is_dir) {
        errno = found.exists ? ENOTDIR : ENOENT;
        return nullptr;
    }
    auto node = std::make_shared<VNode>();
    node->vpath = vpath;
    node->is_dir = true;
    return open_fake_dir(node, -1);
}

DIR* hook_fdopendir(int fd) {
    auto node = find_node(fd);
    if (!node) return ::fdopendir(fd);
    if (!node->is_dir) {
        errno = ENOTDIR;
        return nullptr;
    }
    return open_fake_dir(node, fd);
}

dirent* hook_readdir(DIR* dir) {
    FakeDir* fake = as_fake_dir(dir);
    if (!fake) return ::readdir(dir);
    if (fake->pos >= fake->entries.size()) return nullptr;
    const auto& [name, type] = fake->entries[fake->pos++];
    fake->entry = {};
    fake->entry.d_ino = std::hash<std::string>{}(name) | 1;
    fake->entry.d_off = static_cast<off64_t>(fake->pos);
    fake->entry.d_reclen = sizeof(dirent);
    fake->entry.d_type = type;
    strlcpy(fake->entry.d_name, name.c_str(), sizeof(fake->entry.d_name));
    return &fake->entry;
}

static_assert(sizeof(dirent) == sizeof(dirent64), "dirent64 must match dirent on Android");

dirent64* hook_readdir64(DIR* dir) {
    if (!as_fake_dir(dir)) return ::readdir64(dir);
    return reinterpret_cast<dirent64*>(hook_readdir(dir));
}

int hook_closedir(DIR* dir) {
    FakeDir* fake = as_fake_dir(dir);
    if (!fake) return ::closedir(dir);
    {
        std::lock_guard lock(g_dir_mutex);
        g_dirs.erase(dir);
    }
    int fd = fake->fd;
    delete fake;
    return close_fd(fd);
}

void hook_rewinddir(DIR* dir) {
    if (FakeDir* fake = as_fake_dir(dir)) {
        fake->pos = 0;
        return;
    }
    ::rewinddir(dir);
}

int hook_dirfd(DIR* dir) {
    if (FakeDir* fake = as_fake_dir(dir)) return fake->fd;
    return ::dirfd(dir);
}

int hook_mkdir(const char* path, mode_t mode) {
    std::string vpath;
    if (!to_virtual(AT_FDCWD, path, vpath)) return ::mkdir(path, mode);
    if (vpath.empty() || lookup(vpath).exists) {
        errno = EEXIST;
        return -1;
    }
    const std::string real = overlay_path(vpath);
    make_parent_dirs(real);
    return ::mkdir(real.c_str(), mode);
}

int remove_virtual(const std::string& vpath, bool allow_dir) {
    Lookup found = lookup(vpath);
    if (!found.exists) {
        errno = ENOENT;
        return -1;
    }
    if (found.is_dir) {
        if (!allow_dir) {
            errno = EISDIR;
            return -1;
        }
        return ::rmdir(overlay_path(vpath).c_str());
    }
    ::unlink(overlay_path(vpath).c_str());
    gpack_vfs_remove(g.vfs, vpath.c_str());  // hides the archive copy, if any
    return 0;
}

int hook_unlink(const char* path) {
    std::string vpath;
    if (!to_virtual(AT_FDCWD, path, vpath)) return ::unlink(path);
    return remove_virtual(vpath, false);
}

int hook_remove(const char* path) {
    std::string vpath;
    if (!to_virtual(AT_FDCWD, path, vpath)) return ::remove(path);
    return remove_virtual(vpath, true);
}

int hook_rename(const char* from, const char* to) {
    std::string vfrom, vto;
    const bool from_virtual = to_virtual(AT_FDCWD, from, vfrom);
    const bool to_is_virtual = to_virtual(AT_FDCWD, to, vto);
    if (!from_virtual && !to_is_virtual) return ::rename(from, to);
    if (from_virtual != to_is_virtual) {
        errno = EXDEV;
        return -1;
    }
    Lookup found = lookup(vfrom);
    if (!found.exists) {
        errno = ENOENT;
        return -1;
    }
    if (found.is_dir && !found.in_overlay) {
        errno = EXDEV;  // directories that come from the archive cannot move
        return -1;
    }
    if (!found.in_overlay) copy_up(vfrom);
    const std::string target = overlay_path(vto);
    make_parent_dirs(target);
    if (::rename(overlay_path(vfrom).c_str(), target.c_str()) != 0) return -1;
    if (!found.is_dir) gpack_vfs_remove(g.vfs, vfrom.c_str());
    return 0;
}

int hook_chdir(const char* path) {
    std::string vpath;
    if (!to_virtual(AT_FDCWD, path, vpath)) {
        int r = ::chdir(path);
        if (r == 0) {
            std::lock_guard lock(g.cwd_mutex);
            g.cwd_virtual = false;
        }
        return r;
    }
    Lookup found = lookup(vpath);
    if (!found.exists || !found.is_dir) {
        errno = found.exists ? ENOTDIR : ENOENT;
        return -1;
    }
    const std::string real = overlay_path(vpath);
    make_dirs(real);
    if (::chdir(real.c_str()) != 0) return -1;
    std::lock_guard lock(g.cwd_mutex);
    g.cwd_virtual = true;
    g.cwd_rel = vpath;
    return 0;
}

int hook_fchdir(int fd) {
    auto node = find_node(fd);
    if (!node) {
        int r = ::fchdir(fd);
        if (r == 0) {
            std::lock_guard lock(g.cwd_mutex);
            g.cwd_virtual = false;
        }
        return r;
    }
    if (!node->is_dir) {
        errno = ENOTDIR;
        return -1;
    }
    return hook_chdir(mount_path(node->vpath).c_str());
}

// Returns nullptr with *handled false when the current directory is a real one.
char* virtual_getcwd(char* buf, size_t size, bool* handled) {
    std::string cwd;
    {
        std::lock_guard lock(g.cwd_mutex);
        *handled = g.cwd_virtual;
        if (!g.cwd_virtual) return nullptr;
        cwd = mount_path(g.cwd_rel);
    }
    if (!buf) {
        buf = static_cast<char*>(malloc(std::max(size, cwd.size() + 1)));
        if (!buf) {
            errno = ENOMEM;
            return nullptr;
        }
    } else if (size < cwd.size() + 1) {
        errno = ERANGE;
        return nullptr;
    }
    memcpy(buf, cwd.c_str(), cwd.size() + 1);
    return buf;
}

char* hook_getcwd(char* buf, size_t size) {
    bool handled = false;
    char* r = virtual_getcwd(buf, size, &handled);
    return handled ? r : ::getcwd(buf, size);
}

char* hook_getcwd_chk(char* buf, size_t size, size_t buf_size) {
    if (buf && size > buf_size) return ::__getcwd_chk(buf, size, buf_size);
    bool handled = false;
    char* r = virtual_getcwd(buf, size, &handled);
    return handled ? r : ::__getcwd_chk(buf, size, buf_size);
}

char* hook_realpath(const char* path, char* resolved) {
    std::string vpath;
    if (!to_virtual(AT_FDCWD, path, vpath)) return ::realpath(path, resolved);
    if (!lookup(vpath).exists) {
        errno = ENOENT;
        return nullptr;
    }
    const std::string full = mount_path(vpath);
    if (full.size() >= PATH_MAX) {
        errno = ENAMETOOLONG;
        return nullptr;
    }
    if (!resolved) return strdup(full.c_str());
    memcpy(resolved, full.c_str(), full.size() + 1);
    return resolved;
}

void patch_port_libraries();

// Port libraries live in the executable cache, not in a linker search path: map bare names
// and /game paths of libraries to their cached copies.
std::string resolve_port_library(const char* name) {
    if (!name) return {};
    std::string vpath;
    if (name[0] == '/' && to_virtual(AT_FDCWD, name, vpath)) {
        for (const auto& dir : g.exec_dirs) {
            std::string candidate = dir + "/" + vpath;
            if (::access(candidate.c_str(), R_OK) == 0) return candidate;
        }
        return {};
    }
    if (strchr(name, '/')) return {};
    for (const auto& dir : g.lib_dirs) {
        std::string candidate = dir + "/" + name;
        if (::access(candidate.c_str(), R_OK) == 0) return candidate;
    }
    return {};
}

void* hook_dlopen(const char* name, int flags) {
    std::string resolved = resolve_port_library(name);
    void* handle = ::dlopen(resolved.empty() ? name : resolved.c_str(), flags);
    if (handle) patch_port_libraries();
    return handle;
}

void* hook_android_dlopen_ext(const char* name, int flags, const android_dlextinfo* info) {
    std::string resolved = resolve_port_library(name);
    void* handle = ::android_dlopen_ext(resolved.empty() ? name : resolved.c_str(), flags, info);
    if (handle) patch_port_libraries();
    return handle;
}

// ---------------------------------------------------------------------------------------------
// GOT patching

struct HookEntry {
    const char* name;
    void* replacement;
};

const std::unordered_map<std::string_view, void*>& hook_table() {
    static const auto* table = [] {
        const HookEntry entries[] = {
            {"open", reinterpret_cast<void*>(hook_open)},
            {"open64", reinterpret_cast<void*>(hook_open)},
            {"__open_2", reinterpret_cast<void*>(hook_open_2)},
            {"openat", reinterpret_cast<void*>(hook_openat)},
            {"openat64", reinterpret_cast<void*>(hook_openat)},
            {"__openat_2", reinterpret_cast<void*>(hook_openat_2)},
            {"creat", reinterpret_cast<void*>(hook_creat)},
            {"creat64", reinterpret_cast<void*>(hook_creat)},
            {"read", reinterpret_cast<void*>(hook_read)},
            {"__read_chk", reinterpret_cast<void*>(hook_read_chk)},
            {"pread", reinterpret_cast<void*>(hook_pread)},
            {"pread64", reinterpret_cast<void*>(hook_pread64)},
            {"__pread_chk", reinterpret_cast<void*>(hook_pread_chk)},
            {"__pread64_chk", reinterpret_cast<void*>(hook_pread64_chk)},
            {"readv", reinterpret_cast<void*>(hook_readv)},
            {"lseek", reinterpret_cast<void*>(hook_lseek)},
            {"lseek64", reinterpret_cast<void*>(hook_lseek64)},
            {"close", reinterpret_cast<void*>(hook_close)},
            {"fstat", reinterpret_cast<void*>(hook_fstat)},
            {"fstat64", reinterpret_cast<void*>(hook_fstat64)},
            {"fstatat", reinterpret_cast<void*>(hook_fstatat)},
            {"fstatat64", reinterpret_cast<void*>(hook_fstatat64)},
            {"stat", reinterpret_cast<void*>(hook_stat)},
            {"stat64", reinterpret_cast<void*>(hook_stat64)},
            {"lstat", reinterpret_cast<void*>(hook_lstat)},
            {"lstat64", reinterpret_cast<void*>(hook_lstat64)},
            {"access", reinterpret_cast<void*>(hook_access)},
            {"faccessat", reinterpret_cast<void*>(hook_faccessat)},
            {"mmap", reinterpret_cast<void*>(hook_mmap)},
            {"mmap64", reinterpret_cast<void*>(hook_mmap64)},
            {"dup", reinterpret_cast<void*>(hook_dup)},
            {"dup2", reinterpret_cast<void*>(hook_dup2)},
            {"dup3", reinterpret_cast<void*>(hook_dup3)},
            {"fcntl", reinterpret_cast<void*>(hook_fcntl)},
            {"fopen", reinterpret_cast<void*>(hook_fopen)},
            {"fopen64", reinterpret_cast<void*>(hook_fopen)},
            {"fdopen", reinterpret_cast<void*>(hook_fdopen)},
            {"fileno", reinterpret_cast<void*>(hook_fileno)},
            {"fileno_unlocked", reinterpret_cast<void*>(hook_fileno)},
            {"opendir", reinterpret_cast<void*>(hook_opendir)},
            {"fdopendir", reinterpret_cast<void*>(hook_fdopendir)},
            {"readdir", reinterpret_cast<void*>(hook_readdir)},
            {"readdir64", reinterpret_cast<void*>(hook_readdir64)},
            {"closedir", reinterpret_cast<void*>(hook_closedir)},
            {"rewinddir", reinterpret_cast<void*>(hook_rewinddir)},
            {"dirfd", reinterpret_cast<void*>(hook_dirfd)},
            {"mkdir", reinterpret_cast<void*>(hook_mkdir)},
            {"unlink", reinterpret_cast<void*>(hook_unlink)},
            {"remove", reinterpret_cast<void*>(hook_remove)},
            {"rename", reinterpret_cast<void*>(hook_rename)},
            {"chdir", reinterpret_cast<void*>(hook_chdir)},
            {"fchdir", reinterpret_cast<void*>(hook_fchdir)},
            {"getcwd", reinterpret_cast<void*>(hook_getcwd)},
            {"__getcwd_chk", reinterpret_cast<void*>(hook_getcwd_chk)},
            {"realpath", reinterpret_cast<void*>(hook_realpath)},
            {"dlopen", reinterpret_cast<void*>(hook_dlopen)},
            {"android_dlopen_ext", reinterpret_cast<void*>(hook_android_dlopen_ext)},
        };
        auto* map = new std::unordered_map<std::string_view, void*>;
        for (const auto& e : entries) map->emplace(e.name, e.replacement);
        return map;
    }();
    return *table;
}

#if defined(__aarch64__)
constexpr uint32_t kRelJumpSlot = R_AARCH64_JUMP_SLOT;
constexpr uint32_t kRelGlobDat = R_AARCH64_GLOB_DAT;
constexpr uint32_t kRelAbs64 = R_AARCH64_ABS64;
#elif defined(__x86_64__)
constexpr uint32_t kRelJumpSlot = R_X86_64_JUMP_SLOT;
constexpr uint32_t kRelGlobDat = R_X86_64_GLOB_DAT;
constexpr uint32_t kRelAbs64 = R_X86_64_64;
#else
#error "Port hooks support 64-bit ARM and x86 only"
#endif

struct LoadedObject {
    uintptr_t bias = 0;
    const ElfW(Sym)* symtab = nullptr;
    const char* strtab = nullptr;
    uintptr_t relro_start = 0;
    uintptr_t relro_end = 0;
};

uintptr_t page_down(uintptr_t a) {
    return a & ~(static_cast<uintptr_t>(getpagesize()) - 1);
}

uintptr_t page_up(uintptr_t a) {
    return page_down(a + static_cast<uintptr_t>(getpagesize()) - 1);
}

bool write_slot(const LoadedObject& obj, uintptr_t slot, void* value) {
    void** target = reinterpret_cast<void**>(slot);
    if (*target == value) return true;
    const uintptr_t page = page_down(slot);
    const size_t len = page_up(slot + sizeof(void*)) - page;
    if (::mprotect(reinterpret_cast<void*>(page), len, PROT_READ | PROT_WRITE) != 0) return false;
    __atomic_store_n(target, value, __ATOMIC_RELEASE);
    // The linker made RELRO pages read-only after relocating; put that back.
    if (page < obj.relro_end && page + len > obj.relro_start) {
        ::mprotect(reinterpret_cast<void*>(page), len, PROT_READ);
    }
    return true;
}

int apply_relocation(const LoadedObject& obj, const ElfW(Rela)& rel) {
    const auto type = static_cast<uint32_t>(ELF64_R_TYPE(rel.r_info));
    const auto sym = static_cast<uint32_t>(ELF64_R_SYM(rel.r_info));
    if (sym == 0) return 0;
    if (type != kRelJumpSlot && type != kRelGlobDat && !(type == kRelAbs64 && rel.r_addend == 0)) {
        return 0;
    }
    const ElfW(Sym)& symbol = obj.symtab[sym];
    if (symbol.st_shndx != SHN_UNDEF) return 0;  // the library defines it itself
    const auto& table = hook_table();
    auto it = table.find(std::string_view(obj.strtab + symbol.st_name));
    if (it == table.end()) return 0;
    return write_slot(obj, obj.bias + rel.r_offset, it->second) ? 1 : 0;
}

// Android packed relocations ("APS2", DT_ANDROID_RELA), as written by
// `-Wl,--pack-dyn-relocs=android`.
class Sleb128Reader {
public:
    Sleb128Reader(const uint8_t* p, const uint8_t* end) : p_(p), end_(end) {}
    int64_t next() {
        int64_t value = 0;
        unsigned shift = 0;
        uint8_t byte = 0;
        do {
            if (p_ >= end_) {
                ok_ = false;
                return 0;
            }
            byte = *p_++;
            if (shift < 64) value |= static_cast<int64_t>(byte & 0x7f) << shift;
            shift += 7;
        } while (byte & 0x80);
        if (shift < 64 && (byte & 0x40)) value |= -(static_cast<int64_t>(1) << shift);
        return value;
    }
    bool ok() const { return ok_; }

private:
    const uint8_t* p_;
    const uint8_t* end_;
    bool ok_ = true;
};

int apply_packed_relocations(const LoadedObject& obj, const uint8_t* data, size_t size) {
    constexpr uint64_t kGroupedByInfo = 1;
    constexpr uint64_t kGroupedByOffsetDelta = 2;
    constexpr uint64_t kGroupedByAddend = 4;
    constexpr uint64_t kGroupHasAddend = 8;
    if (size < 4 || memcmp(data, "APS2", 4) != 0) return 0;
    Sleb128Reader in(data + 4, data + size);
    const auto count = static_cast<uint64_t>(in.next());
    ElfW(Rela) rel{};
    rel.r_offset = static_cast<ElfW(Addr)>(in.next());
    uint64_t group_size = 0, group_index = 0, flags = 0;
    int64_t group_offset_delta = 0;
    int patched = 0;
    for (uint64_t i = 0; i < count && in.ok(); ++i) {
        if (group_index == group_size) {
            group_size = static_cast<uint64_t>(in.next());
            flags = static_cast<uint64_t>(in.next());
            group_index = 0;
            if (flags & kGroupedByOffsetDelta) group_offset_delta = in.next();
            if (flags & kGroupedByInfo) rel.r_info = static_cast<ElfW(Xword)>(in.next());
            if (flags & kGroupHasAddend) {
                if (flags & kGroupedByAddend) rel.r_addend += in.next();
            } else {
                rel.r_addend = 0;
            }
        }
        rel.r_offset += static_cast<ElfW(Addr)>(
            (flags & kGroupedByOffsetDelta) ? group_offset_delta : in.next());
        if (!(flags & kGroupedByInfo)) rel.r_info = static_cast<ElfW(Xword)>(in.next());
        if ((flags & kGroupHasAddend) && !(flags & kGroupedByAddend)) rel.r_addend += in.next();
        ++group_index;
        if (in.ok()) patched += apply_relocation(obj, rel);
    }
    return patched;
}

int patch_object(const dl_phdr_info* info) {
    LoadedObject obj;
    obj.bias = info->dlpi_addr;
    const ElfW(Dyn)* dynamic = nullptr;
    for (int i = 0; i < info->dlpi_phnum; ++i) {
        const ElfW(Phdr)& ph = info->dlpi_phdr[i];
        if (ph.p_type == PT_DYNAMIC) {
            dynamic = reinterpret_cast<const ElfW(Dyn)*>(obj.bias + ph.p_vaddr);
        } else if (ph.p_type == PT_GNU_RELRO) {
            obj.relro_start = page_down(obj.bias + ph.p_vaddr);
            obj.relro_end = page_up(obj.bias + ph.p_vaddr + ph.p_memsz);
        }
    }
    if (!dynamic) return 0;
    uintptr_t jmprel = 0, rela = 0, packed = 0;
    size_t jmprel_size = 0, rela_size = 0, packed_size = 0;
    for (const ElfW(Dyn)* d = dynamic; d->d_tag != DT_NULL; ++d) {
        switch (d->d_tag) {
            case DT_SYMTAB: obj.symtab = reinterpret_cast<const ElfW(Sym)*>(obj.bias + d->d_un.d_ptr); break;
            case DT_STRTAB: obj.strtab = reinterpret_cast<const char*>(obj.bias + d->d_un.d_ptr); break;
            case DT_JMPREL: jmprel = obj.bias + d->d_un.d_ptr; break;
            case DT_PLTRELSZ: jmprel_size = d->d_un.d_val; break;
            case DT_RELA: rela = obj.bias + d->d_un.d_ptr; break;
            case DT_RELASZ: rela_size = d->d_un.d_val; break;
            case DT_ANDROID_RELA: packed = obj.bias + d->d_un.d_ptr; break;
            case DT_ANDROID_RELASZ: packed_size = d->d_un.d_val; break;
            default: break;
        }
    }
    if (!obj.symtab || !obj.strtab) return 0;
    int patched = 0;
    auto each = [&](uintptr_t start, size_t size) {
        const auto* rel = reinterpret_cast<const ElfW(Rela)*>(start);
        for (size_t i = 0; i < size / sizeof(ElfW(Rela)); ++i) patched += apply_relocation(obj, rel[i]);
    };
    if (jmprel) each(jmprel, jmprel_size);
    if (rela) each(rela, rela_size);
    if (packed) patched += apply_packed_relocations(obj, reinterpret_cast<const uint8_t*>(packed), packed_size);
    return patched;
}

std::mutex g_patch_mutex;
std::unordered_set<uintptr_t> g_patched;

bool in_exec_dir(const char* path) {
    if (!path) return false;
    for (const auto& dir : g.exec_dirs) {
        if (strncmp(path, dir.c_str(), dir.size()) == 0 && path[dir.size()] == '/') return true;
    }
    return false;
}

void patch_port_libraries() {
    std::lock_guard lock(g_patch_mutex);
    dl_iterate_phdr(
        [](dl_phdr_info* info, size_t, void*) -> int {
            if (!in_exec_dir(info->dlpi_name) || !g_patched.insert(info->dlpi_addr).second) return 0;
            int patched = patch_object(info);
            const char* name = strrchr(info->dlpi_name, '/');
            __android_log_print(ANDROID_LOG_INFO, kTag, "Redirected %d file calls in %s", patched,
                                name ? name + 1 : info->dlpi_name);
            return 0;
        },
        nullptr);
}

// DT_NEEDED names of an ELF file on disk.
std::vector<std::string> needed_libraries(const std::string& path) {
    std::vector<std::string> out;
    int fd = ::open(path.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0) return out;
    struct stat st {};
    if (::fstat(fd, &st) != 0 || st.st_size < static_cast<off_t>(sizeof(ElfW(Ehdr)))) {
        ::close(fd);
        return out;
    }
    const size_t size = static_cast<size_t>(st.st_size);
    void* map = ::mmap(nullptr, size, PROT_READ, MAP_PRIVATE, fd, 0);
    ::close(fd);
    if (map == MAP_FAILED) return out;
    const auto* base = static_cast<const uint8_t*>(map);
    const auto* eh = reinterpret_cast<const ElfW(Ehdr)*>(base);
    const bool valid = memcmp(eh->e_ident, ELFMAG, SELFMAG) == 0 &&
                       eh->e_phoff + static_cast<size_t>(eh->e_phnum) * sizeof(ElfW(Phdr)) <= size;
    if (valid) {
        const auto* ph = reinterpret_cast<const ElfW(Phdr)*>(base + eh->e_phoff);
        auto to_offset = [&](uint64_t vaddr) -> uint64_t {
            for (int i = 0; i < eh->e_phnum; ++i) {
                if (ph[i].p_type == PT_LOAD && vaddr >= ph[i].p_vaddr &&
                    vaddr < ph[i].p_vaddr + ph[i].p_filesz) {
                    return ph[i].p_offset + (vaddr - ph[i].p_vaddr);
                }
            }
            return UINT64_MAX;
        };
        for (int i = 0; i < eh->e_phnum; ++i) {
            if (ph[i].p_type != PT_DYNAMIC || ph[i].p_offset + ph[i].p_filesz > size) continue;
            const auto* dyn = reinterpret_cast<const ElfW(Dyn)*>(base + ph[i].p_offset);
            const size_t count = ph[i].p_filesz / sizeof(ElfW(Dyn));
            uint64_t strtab = UINT64_MAX, strsz = 0;
            for (size_t j = 0; j < count && dyn[j].d_tag != DT_NULL; ++j) {
                if (dyn[j].d_tag == DT_STRTAB) strtab = to_offset(dyn[j].d_un.d_ptr);
                if (dyn[j].d_tag == DT_STRSZ) strsz = dyn[j].d_un.d_val;
            }
            if (strtab == UINT64_MAX || strtab + strsz > size) break;
            for (size_t j = 0; j < count && dyn[j].d_tag != DT_NULL; ++j) {
                if (dyn[j].d_tag == DT_NEEDED && dyn[j].d_un.d_val < strsz) {
                    const char* name = reinterpret_cast<const char*>(base + strtab + dyn[j].d_un.d_val);
                    out.emplace_back(name, strnlen(name, strsz - dyn[j].d_un.d_val));
                }
            }
            break;
        }
    }
    ::munmap(map, size);
    return out;
}

// Loads the port libraries `path` needs (depth first) from its own directory, then `path`.
void* load_with_dependencies(const std::string& path, const std::string& dir, bool is_entry,
                             std::unordered_set<std::string>& seen) {
    if (!seen.insert(path).second) return nullptr;
    for (const auto& needed : needed_libraries(path)) {
        std::string candidate = dir + "/" + needed;
        if (::access(candidate.c_str(), R_OK) == 0) {
            load_with_dependencies(candidate, dir, false, seen);
        }
    }
    void* handle = ::dlopen(path.c_str(), RTLD_NOW | (is_entry ? RTLD_LOCAL : RTLD_GLOBAL));
    if (!handle) {
        const char* why = dlerror();
        __android_log_print(is_entry ? ANDROID_LOG_ERROR : ANDROID_LOG_WARN, kTag,
                            "Loading %s: %s", path.c_str(), why ? why : "unknown error");
        return nullptr;
    }
    // Redirect each dependency right away, so the constructors of the libraries loaded after
    // it already see the archive through it.
    patch_port_libraries();
    return handle;
}

void add_exec_dir(const std::string& dir) {
    if (std::find(g.exec_dirs.begin(), g.exec_dirs.end(), dir) == g.exec_dirs.end()) {
        g.exec_dirs.push_back(dir);
    }
}

}  // namespace

bool bind_vfs_posix_hooks(GpackVfs* vfs, const std::string& mount_prefix,
                          const std::string& cow_root, const std::string& exec_dir,
                          const std::string& archive_path) {
    if (!vfs || cow_root.empty() || cow_root[0] != '/' || exec_dir.empty()) {
        __android_log_print(ANDROID_LOG_ERROR, kTag,
                            "File redirection needs an absolute save directory and a library "
                            "directory");
        return false;
    }
    g.prefix = mount_prefix.empty() ? "/game" : mount_prefix;
    while (g.prefix.size() > 1 && g.prefix.back() == '/') g.prefix.pop_back();
    g.cow_root = cow_root;
    while (g.cow_root.size() > 1 && g.cow_root.back() == '/') g.cow_root.pop_back();
    make_dirs(g.cow_root);
    g.exec_dirs = {exec_dir};
    g.lib_dirs.clear();
    {
        std::lock_guard lock(g_patch_mutex);
        g_patched.clear();
    }
    struct stat st {};
    g.archive_time = ::stat(archive_path.c_str(), &st) == 0 ? st.st_mtim : timespec{};
    {
        std::lock_guard lock(g.cwd_mutex);
        g.cwd_virtual = false;
        g.cwd_rel.clear();
    }
    g.vfs = vfs;
    return true;
}

void* load_port_library(const std::string& entry_path, std::string& error) {
    // The linker reports libraries by canonical path (/data/user/0 is a link to /data/data),
    // and the directory only exists once the executables were extracted.
    const std::vector<std::string> given = g.exec_dirs;
    for (const auto& dir : given) {
        if (char* canonical = ::realpath(dir.c_str(), nullptr)) {
            add_exec_dir(canonical);
            free(canonical);
        }
    }
    const auto slash = entry_path.rfind('/');
    const std::string dir = slash == std::string::npos ? "." : entry_path.substr(0, slash);
    if (std::find(g.lib_dirs.begin(), g.lib_dirs.end(), dir) == g.lib_dirs.end()) {
        g.lib_dirs.push_back(dir);
    }
    std::unordered_set<std::string> seen;
    void* handle = load_with_dependencies(entry_path, dir, true, seen);
    if (!handle) {
        const char* why = dlerror();
        error = why ? why : "dlopen failed";
        return nullptr;
    }
    patch_port_libraries();
    return handle;
}

void enter_virtual_cwd() {
    make_dirs(g.cow_root);
    if (::chdir(g.cow_root.c_str()) != 0) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "chdir(%s) failed: %s", g.cow_root.c_str(),
                            strerror(errno));
        return;
    }
    std::lock_guard lock(g.cwd_mutex);
    g.cwd_virtual = true;
    g.cwd_rel.clear();
}

GpackVfs* active_vfs_instance() {
    return g.vfs;
}

void unbind_vfs_posix_hooks() {
    {
        std::lock_guard lock(g_dir_mutex);
        for (void* dir : g_dirs) delete reinterpret_cast<FakeDir*>(dir);
        g_dirs.clear();
    }
    {
        std::lock_guard lock(g_file_mutex);
        g_files.clear();
    }
    std::unordered_map<int, std::shared_ptr<VNode>> nodes;
    {
        std::lock_guard lock(g_fd_mutex);
        nodes.swap(g_fds);
        for (auto& flag : g_fd_virtual) flag.store(0, std::memory_order_relaxed);
        g_high_fds.store(false);
    }
    for (auto& [fd, node] : nodes) ::close(fd);
    nodes.clear();  // closes the VFS handles while the archive is still mounted
    {
        std::lock_guard lock(g.cwd_mutex);
        g.cwd_virtual = false;
    }
    ::chdir("/");
    g.vfs = nullptr;
}

}  // namespace aurora
