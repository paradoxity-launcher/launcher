// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
#include "gpu_power.h"

#include <cerrno>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <thread>

#if defined(__ANDROID__) || defined(__linux__)
#include <fcntl.h>
#include <sys/ioctl.h>
#include <unistd.h>
#define AURORA_HAS_KGSL 1
#endif

#ifdef __ANDROID__
#include <android/log.h>
#define GPU_LOG(prio, ...) __android_log_print(prio, "ParadoxGpuPower", __VA_ARGS__)
#else
#define GPU_LOG(prio, ...) ((void)0)
#endif

namespace aurora {
namespace {

#ifdef AURORA_HAS_KGSL
// From the msm_kgsl.h UAPI (same layout as libadrenotools' copy).
struct KgslSetProperty {
    unsigned int type;
    void* value;
    size_t sizebytes;
};
constexpr unsigned int kKgslPropPwrctrl = 0xE;
constexpr unsigned long kIoctlKgslSetProperty = _IOW(0x09, 0x32, KgslSetProperty);

/** KGSL_PROP_PWRCTRL: 1 = governor (DCVS) on, 0 = DCVS off at the top level. */
bool set_pwrctrl(uint32_t enable) {
    int fd = open("/dev/kgsl-3d0", O_RDWR | O_CLOEXEC);
    if (fd < 0) return false;  // not an Adreno device
    KgslSetProperty prop{kKgslPropPwrctrl, &enable, sizeof(enable)};
    int rc = ioctl(fd, kIoctlKgslSetProperty, &prop);
    int err = errno;
    close(fd);
    if (rc != 0) {
        GPU_LOG(ANDROID_LOG_WARN, "KGSL PWRCTRL=%u failed: %s", enable, strerror(err));
        return false;
    }
    return true;
}
#else
bool set_pwrctrl(uint32_t) { return false; }
#endif

std::mutex control;               // serializes callers; guards `keeper`
std::mutex mu;                    // guards `turbo_on` for the keeper thread
std::condition_variable cv;
bool turbo_on = false;
// Never destroyed: a joinable std::thread destroyed at exit() would call std::terminate.
std::thread* keeper = nullptr;

// KGSL drops to default_pwrlevel after a slumber (loading screens, pauses) while DCVS is off,
// so the keeper repeats the turbo request. One ioctl a second is negligible.
constexpr auto kKeeperPeriod = std::chrono::milliseconds(1000);

void keeper_loop() {
    std::unique_lock<std::mutex> lock(mu);
    while (!cv.wait_for(lock, kKeeperPeriod, [] { return !turbo_on; })) {
        set_pwrctrl(0);
    }
}

void stop_keeper() {
    {
        std::lock_guard<std::mutex> lock(mu);
        turbo_on = false;
    }
    cv.notify_all();
    if (keeper) {
        keeper->join();
        delete keeper;
        keeper = nullptr;
    }
}

}  // namespace

void gpu_power_set_turbo(bool turbo) {
    std::lock_guard<std::mutex> guard(control);
    if (turbo) {
        if (keeper) return;  // already on
        if (!set_pwrctrl(0)) {
            GPU_LOG(ANDROID_LOG_INFO, "GPU turbo unavailable (no KGSL device)");
            return;
        }
        {
            std::lock_guard<std::mutex> lock(mu);
            turbo_on = true;
        }
        keeper = new std::thread(keeper_loop);
        GPU_LOG(ANDROID_LOG_INFO, "GPU turbo on (DCVS off at the top clock, re-asserted every %lld ms)",
                static_cast<long long>(kKeeperPeriod.count()));
    } else {
        stop_keeper();
        // Always issued, even if this process never enabled turbo: the setting is device-wide
        // and outlives the process (or app) that set it.
        if (set_pwrctrl(1)) GPU_LOG(ANDROID_LOG_INFO, "GPU clocks follow the kernel governor (DCVS on)");
    }
}

}  // namespace aurora
