// SPDX-License-Identifier: MIT
// Copyright 2026 Paradoxity and contributors
// A port that knows nothing about the AuroraPort SDK: it reads its game data with plain libc,
// stdio, C++ streams and std::filesystem, the way an unmodified PC port does, and writes a save.
// Every byte it reads is compared with the bytes the data generator wrote (the generator is
// repeated below and in make_posix_io_test.ps1), so a PASS means the archive served the files
// unchanged through each of these APIs.

#include <android/log.h>
#include <dirent.h>
#include <fcntl.h>
#include <limits.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <chrono>
#include <cerrno>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iterator>
#include <set>
#include <string>
#include <vector>

namespace {

constexpr const char* kTag = "PosixIoTest";
constexpr size_t kNoiseSize = 3'000'000;
constexpr unsigned kScriptLines = 60'000;

int g_passed = 0;
int g_failed = 0;

void check(bool ok, const char* what) {
    if (ok) {
        ++g_passed;
        __android_log_print(ANDROID_LOG_INFO, kTag, "PASS %s", what);
    } else {
        ++g_failed;
        __android_log_print(ANDROID_LOG_ERROR, kTag, "FAIL %s (errno %d: %s)", what, errno,
                            strerror(errno));
    }
}

uint64_t splitmix64(uint64_t& state) {
    uint64_t z = (state += 0x9E3779B97F4A7C15ull);
    z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9ull;
    z = (z ^ (z >> 27)) * 0x94D049BB133111EBull;
    return z ^ (z >> 31);
}

std::vector<uint8_t> expected_noise() {
    std::vector<uint8_t> out(kNoiseSize);
    uint64_t state = 1;
    for (size_t i = 0; i < out.size(); i += 8) {
        uint64_t v = splitmix64(state);
        for (size_t b = 0; b < 8 && i + b < out.size(); ++b) out[i + b] = static_cast<uint8_t>(v >> (8 * b));
    }
    return out;
}

std::string expected_script() {
    std::string out;
    uint64_t state = 2;
    char line[64];
    for (unsigned i = 0; i < kScriptLines; ++i) {
        unsigned value = static_cast<unsigned>(splitmix64(state) % 100000);
        int n = snprintf(line, sizeof(line), "entry %06u = %u\n", i, value);
        out.append(line, static_cast<size_t>(n));
    }
    return out;
}

bool same(const void* a, const void* b, size_t n) {
    return memcmp(a, b, n) == 0;
}

// Calls through a stored function pointer: the address of fopen sits in a data relocation, not
// in the PLT, and must be redirected too.
using FopenFn = FILE* (*)(const char*, const char*);
FopenFn volatile g_fopen_pointer = &fopen;

double seconds_since(std::chrono::steady_clock::time_point start) {
    return std::chrono::duration<double>(std::chrono::steady_clock::now() - start).count();
}

void test_stdio(const std::vector<uint8_t>& noise) {
    auto start = std::chrono::steady_clock::now();
    FILE* f = fopen("/game/data/noise.bin", "rb");
    check(f != nullptr, "fopen archive file");
    if (!f) return;
    std::vector<uint8_t> got;
    std::vector<uint8_t> buf(64 * 1024);
    size_t n;
    while ((n = fread(buf.data(), 1, buf.size(), f)) > 0) got.insert(got.end(), buf.begin(), buf.begin() + n);
    const double secs = seconds_since(start);
    check(got.size() == noise.size() && same(got.data(), noise.data(), noise.size()),
          "fread returns the exact file bytes");
    check(fseek(f, 0, SEEK_END) == 0 && ftell(f) == static_cast<long>(noise.size()), "fseek/ftell");
    check(fseek(f, 1'234'567, SEEK_SET) == 0 && fread(buf.data(), 1, 1000, f) == 1000 &&
              same(buf.data(), noise.data() + 1'234'567, 1000),
          "fread after fseek");
    struct stat st {};
    check(fstat(fileno(f), &st) == 0 && st.st_size == static_cast<off_t>(noise.size()),
          "fstat(fileno(stream))");
    fclose(f);
    __android_log_print(ANDROID_LOG_INFO, kTag, "stdio read %.1f MB in %.1f ms (%.0f MB/s)",
                        noise.size() / 1e6, secs * 1e3, noise.size() / 1e6 / secs);
}

void test_posix_relative(const std::string& script) {
    char cwd[256] = {};
    check(getcwd(cwd, sizeof(cwd)) && strcmp(cwd, "/game") == 0, "port starts in /game");
    int fd = open("data/text/script.txt", O_RDONLY | O_CLOEXEC);
    check(fd >= 0, "open relative path");
    if (fd < 0) return;
    std::string got;
    char buf[7919];  // odd size, so reads straddle chunk boundaries
    ssize_t n;
    while ((n = read(fd, buf, sizeof(buf))) > 0) got.append(buf, static_cast<size_t>(n));
    check(got == script, "read returns the exact file bytes");
    check(lseek(fd, 0, SEEK_END) == static_cast<off_t>(script.size()), "lseek SEEK_END");
    check(lseek(fd, 100, SEEK_SET) == 100 && read(fd, buf, 50) == 50 && same(buf, script.data() + 100, 50),
          "read after lseek");
    int copy = dup(fd);
    check(copy >= 0 && lseek(copy, 0, SEEK_CUR) == 150, "dup shares the file offset");
    if (copy >= 0) close(copy);
    int copy2 = fcntl(fd, F_DUPFD_CLOEXEC, 0);
    check(copy2 >= 0 && pread(copy2, buf, 20, 0) == 20 && same(buf, script.data(), 20), "fcntl(F_DUPFD)");
    if (copy2 >= 0) close(copy2);

    void* map = mmap(nullptr, script.size(), PROT_READ, MAP_PRIVATE, fd, 0);
    check(map != MAP_FAILED && same(map, script.data(), script.size()), "mmap shows the exact bytes");
    if (map != MAP_FAILED) munmap(map, script.size());
    close(fd);
}

void test_pread(const std::vector<uint8_t>& noise) {
    int fd = open("/game/data/noise.bin", O_RDONLY);
    check(fd >= 0, "open absolute path");
    if (fd < 0) return;
    uint64_t state = 99;
    std::vector<uint8_t> buf(64 * 1024);
    bool ok = true;
    auto start = std::chrono::steady_clock::now();
    size_t total = 0;
    for (int i = 0; i < 400 && ok; ++i) {
        size_t len = 1 + splitmix64(state) % buf.size();
        size_t off = splitmix64(state) % noise.size();
        size_t want = std::min(len, noise.size() - off);
        ssize_t got = pread(fd, buf.data(), len, static_cast<off_t>(off));
        ok = got == static_cast<ssize_t>(want) && same(buf.data(), noise.data() + off, want);
        total += want;
    }
    const double secs = seconds_since(start);
    check(ok, "400 random preads return the exact bytes");
    check(pread(fd, buf.data(), 10, static_cast<off_t>(noise.size())) == 0, "pread at end of file");
    __android_log_print(ANDROID_LOG_INFO, kTag, "random pread %.1f MB in %.1f ms", total / 1e6, secs * 1e3);
    close(fd);
}

void test_metadata(const std::vector<uint8_t>& noise) {
    struct stat st {};
    check(stat("/game/data/noise.bin", &st) == 0 && S_ISREG(st.st_mode) &&
              st.st_size == static_cast<off_t>(noise.size()),
          "stat file");
    check(stat("/game/data", &st) == 0 && S_ISDIR(st.st_mode), "stat directory");
    errno = 0;
    check(stat("/game/data/missing.bin", &st) != 0 && errno == ENOENT, "stat missing file is ENOENT");
    check(access("/game/data/sub/a.cfg", R_OK) == 0, "access");
    char resolved[PATH_MAX];
    check(realpath("data/../data/noise.bin", resolved) && strcmp(resolved, "/game/data/noise.bin") == 0,
          "realpath");

    std::set<std::string> names;
    if (DIR* dir = opendir("/game/data")) {
        while (dirent* e = readdir(dir)) names.insert(e->d_name);
        closedir(dir);
    }
    check(names.count("noise.bin") && names.count("text") && names.count("sub"), "opendir/readdir");
}

void test_cpp_streams() {
    std::ifstream in("/game/data/sub/a.cfg", std::ios::binary);
    std::string text((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
    check(in.good() || in.eof(), "std::ifstream opens archive file");
    check(text == "alpha=1\n", "std::ifstream reads the exact bytes");

    std::error_code ec;
    auto size = std::filesystem::file_size("/game/data/noise.bin", ec);
    check(!ec && size == kNoiseSize, "std::filesystem::file_size");
    std::set<std::string> names;
    for (auto& entry : std::filesystem::directory_iterator("/game/data/sub", ec)) {
        names.insert(entry.path().filename().string());
    }
    check(!ec && names.count("a.cfg") && names.count("deeper"), "std::filesystem::directory_iterator");

    FILE* f = g_fopen_pointer("/game/data/sub/deeper/b.cfg", "rb");
    char buf[32] = {};
    size_t n = f ? fread(buf, 1, sizeof(buf) - 1, f) : 0;
    if (f) fclose(f);
    check(n > 0 && (strcmp(buf, "beta=2\n") == 0 || strcmp(buf, "BETA=2\n") == 0),
          "fopen through a function pointer");
}

void test_saves() {
    // A save file that only exists in the overlay.
    int runs = 0;
    if (FILE* f = fopen("/game/saves/runs.txt", "r")) {
        if (fscanf(f, "%d", &runs) != 1) runs = 0;
        fclose(f);
    }
    ++runs;
    FILE* out = fopen("/game/saves/runs.txt", "w");
    check(out != nullptr, "create save file");
    if (out) {
        fprintf(out, "%d\n", runs);
        fclose(out);
    }
    int again = 0;
    if (FILE* f = fopen("saves/runs.txt", "r")) {
        if (fscanf(f, "%d", &again) != 1) again = 0;
        fclose(f);
    }
    check(again == runs, "read the save back");
    __android_log_print(ANDROID_LOG_INFO, kTag, "launch number %d", runs);

    // Changing a file that ships in the archive copies it to the overlay first.
    FILE* f = fopen("/game/data/sub/deeper/b.cfg", "r+");
    check(f != nullptr, "open archive file for update");
    if (f) {
        fwrite("BETA", 1, 4, f);
        fclose(f);
    }
    char buf[32] = {};
    if (FILE* r = fopen("/game/data/sub/deeper/b.cfg", "rb")) {
        fread(buf, 1, sizeof(buf) - 1, r);
        fclose(r);
    }
    check(strcmp(buf, "BETA=2\n") == 0, "update keeps the rest of the archive file");
}

void test_real_paths() {
    // Paths outside /game still reach the real filesystem.
    FILE* f = fopen("/proc/self/status", "r");
    char line[128] = {};
    check(f && fgets(line, sizeof(line), f) && strncmp(line, "Name:", 5) == 0, "real files still work");
    if (f) fclose(f);
}

}  // namespace

extern "C" __attribute__((visibility("default"))) int aurora_main(int, char**) {
    __android_log_print(ANDROID_LOG_INFO, kTag, "start");
    const auto noise = expected_noise();
    const auto script = expected_script();
    test_stdio(noise);
    test_posix_relative(script);
    test_pread(noise);
    test_metadata(noise);
    test_cpp_streams();
    test_saves();
    test_real_paths();
    __android_log_print(g_failed ? ANDROID_LOG_ERROR : ANDROID_LOG_INFO, kTag,
                        "POSIX_IO_TEST RESULT: %s (%d passed, %d failed)", g_failed ? "FAIL" : "PASS",
                        g_passed, g_failed);
    return g_failed ? 1 : 0;
}
