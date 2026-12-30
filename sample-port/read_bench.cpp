// SPDX-License-Identifier: MIT
// Copyright 2026 Paradoxity and contributors
// Measures a packed game the way a port sees it inside the launcher: plain fopen/fread and
// pread on /game, compared with the same files unpacked on the same storage.
//
// Pack the game files under data/ next to this library (see README), and copy the unpacked
// files to /sdcard/AuroraBench/raw. Results go to logcat under the tag ReadBench.

#include <android/log.h>
#include <dirent.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <string>
#include <vector>

namespace {

namespace fs = std::filesystem;

constexpr const char* kTag = "ReadBench";
constexpr const char* kGameRoot = "/game/data";
constexpr const char* kRawRoot = "/sdcard/AuroraBench/raw";
constexpr size_t kSequentialRead = 256 * 1024;
constexpr size_t kRandomRead = 16 * 1024;
constexpr int kRandomReads = 4000;

struct GameFile {
    std::string rel;
    uint64_t size;
};

template <typename... Args>
void bench_log(const char* format, Args... args) {
    __android_log_print(ANDROID_LOG_INFO, kTag, format, args...);
}

double now_seconds() {
    using namespace std::chrono;
    return duration<double>(steady_clock::now().time_since_epoch()).count();
}

uint64_t splitmix64(uint64_t& state) {
    uint64_t z = (state += 0x9E3779B97F4A7C15ull);
    z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9ull;
    z = (z ^ (z >> 27)) * 0x94D049BB133111EBull;
    return z ^ (z >> 31);
}

// Drops the page cache of the unpacked files and of the open archive, so the next pass reads
// from storage.
void drop_caches(const std::vector<GameFile>& files, bool have_raw) {
    if (have_raw) {
        for (const auto& f : files) {
            int fd = open((std::string(kRawRoot) + "/" + f.rel).c_str(), O_RDONLY | O_CLOEXEC);
            if (fd >= 0) {
                posix_fadvise(fd, 0, 0, POSIX_FADV_DONTNEED);
                close(fd);
            }
        }
    }
    if (DIR* dir = opendir("/proc/self/fd")) {
        while (dirent* e = readdir(dir)) {
            char target[512];
            std::string link = std::string("/proc/self/fd/") + e->d_name;
            ssize_t n = readlink(link.c_str(), target, sizeof(target) - 1);
            if (n <= 6) continue;
            target[n] = '\0';
            const bool pack = strcmp(target + n - 6, ".gpack") == 0 ||
                              (n > 8 && strcmp(target + n - 8, ".paradox") == 0);
            if (pack) {
                posix_fadvise(atoi(e->d_name), 0, 0, POSIX_FADV_DONTNEED);
            }
        }
        closedir(dir);
    }
}

// Seconds to read every file front to back, or a negative value if a file failed to open.
double sequential_pass(const std::string& root, const std::vector<GameFile>& files) {
    std::vector<char> buf(kSequentialRead);
    const double start = now_seconds();
    for (const auto& f : files) {
        FILE* file = fopen((root + "/" + f.rel).c_str(), "rb");
        if (!file) {
            __android_log_print(ANDROID_LOG_ERROR, kTag, "Cannot open %s/%s", root.c_str(), f.rel.c_str());
            return -1;
        }
        while (fread(buf.data(), 1, buf.size(), file) == buf.size()) {
        }
        fclose(file);
    }
    return now_seconds() - start;
}

// Random reads spread over all data by size, as a streaming engine does. Same sequence each time.
double random_pass(const std::string& root, const std::vector<GameFile>& files, uint64_t total) {
    std::vector<int> fds;
    fds.reserve(files.size());
    for (const auto& f : files) fds.push_back(open((root + "/" + f.rel).c_str(), O_RDONLY | O_CLOEXEC));
    std::vector<uint64_t> ends;
    uint64_t sum = 0;
    for (const auto& f : files) ends.push_back(sum += f.size);
    std::vector<char> buf(kRandomRead);
    uint64_t state = 7;
    const double start = now_seconds();
    for (int i = 0; i < kRandomReads; ++i) {
        uint64_t at = splitmix64(state) % total;
        size_t index = static_cast<size_t>(std::upper_bound(ends.begin(), ends.end(), at) - ends.begin());
        uint64_t offset = at - (ends[index] - files[index].size);
        if (fds[index] >= 0) pread(fds[index], buf.data(), buf.size(), static_cast<off_t>(offset));
    }
    const double secs = now_seconds() - start;
    for (int fd : fds) {
        if (fd >= 0) close(fd);
    }
    return secs;
}

// Number of files whose bytes differ between the archive and the unpacked copy.
size_t compare_all(const std::vector<GameFile>& files) {
    std::vector<char> a(1 << 20), b(1 << 20);
    size_t mismatches = 0;
    for (const auto& f : files) {
        FILE* packed = fopen((std::string(kGameRoot) + "/" + f.rel).c_str(), "rb");
        FILE* raw = fopen((std::string(kRawRoot) + "/" + f.rel).c_str(), "rb");
        bool same = packed && raw;
        while (same) {
            size_t na = fread(a.data(), 1, a.size(), packed);
            size_t nb = fread(b.data(), 1, b.size(), raw);
            if (na != nb || memcmp(a.data(), b.data(), na) != 0) same = false;
            if (na < a.size()) break;
        }
        if (packed) fclose(packed);
        if (raw) fclose(raw);
        if (!same) {
            ++mismatches;
            __android_log_print(ANDROID_LOG_ERROR, kTag, "Differs: %s", f.rel.c_str());
        }
    }
    return mismatches;
}

void report(const char* what, double raw_secs, double packed_secs, double mb) {
    if (raw_secs > 0) {
        bench_log("%-18s unpacked %8.1f MB/s | .gpack %8.1f MB/s | .gpack/unpacked %5.1f%%", what,
            mb / raw_secs, mb / packed_secs, 100.0 * raw_secs / packed_secs);
    } else {
        bench_log("%-18s .gpack %8.1f MB/s", what, mb / packed_secs);
    }
}

}  // namespace

extern "C" __attribute__((visibility("default"))) int aurora_main(int, char**) {
    std::vector<GameFile> files;
    uint64_t total = 0;
    std::error_code ec;
    for (auto it = fs::recursive_directory_iterator(kGameRoot, ec); !ec && it != fs::recursive_directory_iterator();
         it.increment(ec)) {
        if (!it->is_regular_file(ec)) continue;
        uint64_t size = it->file_size(ec);
        files.push_back({it->path().string().substr(strlen(kGameRoot) + 1), size});
        total += size;
    }
    if (files.empty() || total == 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "No files under %s", kGameRoot);
        return 1;
    }
    struct stat st {};
    const bool have_raw = stat(kRawRoot, &st) == 0 && S_ISDIR(st.st_mode);
    const double mb = total / 1e6;
    const double random_mb = kRandomReads * (kRandomRead / 1e6);
    bench_log("%zu files, %.2f GB%s", files.size(), total / 1e9, have_raw ? "" : " (no unpacked copy found)");

    double raw_cold = 0, raw_warm = 0, raw_random_cold = 0, raw_random_warm = 0;
    drop_caches(files, have_raw);
    const double packed_cold = sequential_pass(kGameRoot, files);
    if (have_raw) {
        drop_caches(files, have_raw);
        raw_cold = sequential_pass(kRawRoot, files);
    }
    if (packed_cold < 0 || raw_cold < 0) return 1;

    drop_caches(files, have_raw);
    const double packed_random_cold = random_pass(kGameRoot, files, total);
    const double packed_random_warm = random_pass(kGameRoot, files, total);
    if (have_raw) {
        drop_caches(files, have_raw);
        raw_random_cold = random_pass(kRawRoot, files, total);
        raw_random_warm = random_pass(kRawRoot, files, total);
    }

    // Warm: second of two passes, so the files come from memory where they fit.
    sequential_pass(kGameRoot, files);
    const double packed_warm = sequential_pass(kGameRoot, files);
    if (have_raw) {
        sequential_pass(kRawRoot, files);
        raw_warm = sequential_pass(kRawRoot, files);
    }

    report("sequential cold", raw_cold, packed_cold, mb);
    report("sequential warm", raw_warm, packed_warm, mb);
    report("random 16K cold", raw_random_cold, packed_random_cold, random_mb);
    report("random 16K warm", raw_random_warm, packed_random_warm, random_mb);
    if (have_raw) {
        const size_t mismatches = compare_all(files);
        bench_log("Bit-exact: %s (%zu of %zu files differ)", mismatches ? "FAIL" : "OK", mismatches, files.size());
        return mismatches ? 1 : 0;
    }
    return 0;
}
