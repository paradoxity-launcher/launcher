// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
#include "../include/aurora_port.h"
#include "../include/paradox_vfs.h"
#include "adrenotools_loader.h"
#include "driver_try.h"
#include "gpu_power.h"
#include "touch_queue.h"

#include <dlfcn.h>
#include <android/log.h>
#include <android/native_window_jni.h>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <algorithm>
#include <cstdlib>
#include <cstring>
#include <array>
#include <deque>
#include <limits>
#include <jni.h>
#include <map>
#include <mutex>
#include <pthread.h>
#include <set>
#include <string>
#include <utility>
#include <vector>

namespace aurora {
bool bind_vfs_posix_hooks(GpackVfs* vfs, const std::string& mount_prefix,
                          const std::string& cow_root, const std::string& exec_dir,
                          const std::string& archive_path);
void* load_port_library(const std::string& entry_path, std::string& error);
void enter_virtual_cwd();
GpackVfs* active_vfs_instance();
void unbind_vfs_posix_hooks();
}  // namespace aurora

static constexpr const char* kTag = "ParadoxPort";

static AuroraHostApi host_api{};
static std::mutex window_mutex;
static ANativeWindow* window = nullptr;
static std::atomic<uint64_t> presented_frames{0};
static constexpr int64_t no_exit_request = std::numeric_limits<int64_t>::min();
static std::atomic<int64_t> exit_request{no_exit_request};

// ---- Launch config (one JSON string from the launcher; SDK v3 get_setting / get_tweak) ----

static std::mutex config_mutex;
static std::string launch_config = "{}";
// Answers handed to the port. Nodes of a set never move, so the pointers stay valid until the next
// launch (the runner process ends with the port), and a port that asks every frame costs nothing more.
static std::set<std::string> answers;

// Port touch layouts (SDK v5): what the port last set ("" = none), and the
// overlay's size in dp, which the runner keeps current.
static std::mutex touch_mutex;
// The fingers themselves (SDK v8), for a port whose layout asks for them.
static aurora::TouchQueue open_touches;
static std::string touch_layout_json;
static std::string touch_viewport = "0 0 0 0 0 0";
static std::atomic<int64_t> touch_layout_version{0};

// The game's own settings that changed while it runs (SDK v6): what is in force now, and what the
// game has not picked up yet.
static std::map<std::string, std::string> live_tweaks;
static std::deque<std::pair<std::string, std::string>> fresh_tweaks;

static bool config_get(const std::string& key, std::string& out) {
    std::lock_guard lock(config_mutex);
    ptrdiff_t need = paradox_config_get(launch_config.c_str(), key.c_str(), nullptr, 0);
    if (need < 0) return false;
    out.assign(static_cast<size_t>(need) + 1, '\0');
    paradox_config_get(launch_config.c_str(), key.c_str(), out.data(), out.size());
    out.resize(static_cast<size_t>(need));
    return true;
}

static const char* remember_answer(const std::string& value) {
    std::lock_guard lock(config_mutex);
    return answers.insert(value).first->c_str();
}

static const char* layout_name(int32_t layout) {
    switch (layout) {
        case PARADOX_LAYOUT_PLAYSTATION: return "playstation";
        case PARADOX_LAYOUT_NINTENDO: return "nintendo";
        default: return "xbox";
    }
}

static constexpr const char* kTweaks = "tweaks.";

/** What a setting is right now: a game's own one may have changed since the start. */
static bool setting_now(const std::string& key, std::string& out) {
    if (key.rfind(kTweaks, 0) == 0) {
        std::lock_guard lock(config_mutex);
        auto it = live_tweaks.find(key.substr(std::strlen(kTweaks)));
        if (it != live_tweaks.end()) { out = it->second; return true; }
    }
    return config_get(key, out);
}

static int32_t touch_player = 0;   // whose touch buttons are on the screen, 0: none

static const char* sdk_get_setting(const char* key, const char* default_value) {
    if (!key) return default_value;
    std::string k = key;
    if (k == "launch_config") {
        std::string copy;
        {
            std::lock_guard lock(config_mutex);
            copy = launch_config;
        }
        return remember_answer(copy);
    }
    if (k == "button_layout") {
        return layout_name(__atomic_load_n(&host_api.button_layout, __ATOMIC_ACQUIRE));
    }
    if (k == "touch_viewport") {
        std::string copy;
        {
            std::lock_guard lock(touch_mutex);
            copy = touch_viewport;
        }
        return remember_answer(copy);
    }
    if (k == "touch_player") {
        static const char* const names[] = {"0", "1", "2", "3", "4"};
        return names[__atomic_load_n(&touch_player, __ATOMIC_ACQUIRE)];
    }
    if (k == "touch_in_use") {   // player 1's: their tips name them
        return __atomic_load_n(&touch_player, __ATOMIC_ACQUIRE) == 1 ? "1" : "0";
    }
    if (k == "confirm_swapped") {
        return __atomic_load_n(&host_api.confirm_swapped, __ATOMIC_ACQUIRE) ? "1" : "0";
    }
    std::string value;
    if (!setting_now(k, value)) return default_value;
    return remember_answer(value);
}

static const char* sdk_get_tweak(const char* key, const char* default_value) {
    if (!key) return default_value;
    return sdk_get_setting(("tweaks." + std::string(key)).c_str(), default_value);
}

// ---- Button layout (SDK v3), updated live by the runner ----

static std::mutex listener_mutex;
static ParadoxLayoutListener layout_listener = nullptr;
static void* layout_listener_user = nullptr;

static void sdk_set_layout_listener(ParadoxLayoutListener listener, void* user) {
    std::lock_guard lock(listener_mutex);
    layout_listener = listener;
    layout_listener_user = user;
}

static void set_button_layout(int32_t layout, int32_t confirm_swapped, bool notify) {
    int32_t old_layout = __atomic_exchange_n(&host_api.button_layout, layout, __ATOMIC_ACQ_REL);
    int32_t old_swap = __atomic_exchange_n(&host_api.confirm_swapped, confirm_swapped, __ATOMIC_ACQ_REL);
    if (!notify || (old_layout == layout && old_swap == confirm_swapped)) return;
    __android_log_print(ANDROID_LOG_INFO, kTag, "Button layout: %s%s", layout_name(layout),
                        confirm_swapped ? " (confirm on the right)" : "");
    ParadoxLayoutListener listener;
    void* user;
    {
        std::lock_guard lock(listener_mutex);
        listener = layout_listener;
        user = layout_listener_user;
    }
    if (listener) listener(layout, confirm_swapped, user);
}

// ---- Calls back into the launcher (achievement banners) ----

static JavaVM* java_vm = nullptr;
static jclass bridge_class = nullptr;          // global ref to whichever bridge class registered
static jmethodID on_achievement = nullptr;     // static void onAchievementUnlocked(String, String, int)
static jmethodID on_text_begin = nullptr;      // static void onTextBegin(int, int, String, String, String, String)
static jmethodID on_text_cancel = nullptr;     // static void onTextCancel()
static jmethodID on_setting = nullptr;         // static void onSettingReported(String, String)
static jmethodID on_button_icon = nullptr;     // static int[] onButtonIcon(int, int): the width, then ARGB
static jmethodID on_button_name = nullptr;     // static String onButtonName(int)
static jmethodID on_net_report = nullptr;      // static void onNetReport(String)
static jmethodID on_loading = nullptr;         // static void onLoading(boolean, int, String)

// Java's own UTF-8 is not the real one (emoji differ), so texts go over as UTF-16.
static jstring to_java(JNIEnv* env, const std::string& s) {
    std::u16string out;
    out.reserve(s.size());
    for (size_t i = 0; i < s.size();) {
        const auto lead = static_cast<unsigned char>(s[i]);
        const int extra = lead < 0x80 ? 0 : lead >> 5 == 6 ? 1 : lead >> 4 == 14 ? 2 : lead >> 3 == 30 ? 3 : -1;
        uint32_t c = extra <= 0 ? lead : lead & (0x3f >> extra);
        bool good = extra >= 0 && i + extra < s.size();
        for (int k = 1; good && k <= extra; ++k) {
            const auto next = static_cast<unsigned char>(s[i + k]);
            good = next >> 6 == 2;
            c = c << 6 | (next & 0x3f);
        }
        if (!good || c > 0x10ffff || (c >= 0xd800 && c < 0xe000)) { out += u'\ufffd'; ++i; continue; }
        if (c >= 0x10000) { out += static_cast<char16_t>(0xd7c0 + (c >> 10)); out += static_cast<char16_t>(0xdc00 | (c & 0x3ff)); }
        else out += static_cast<char16_t>(c);
        i += extra + 1;
    }
    return env->NewString(reinterpret_cast<const jchar*>(out.data()), static_cast<jsize>(out.size()));
}

static std::string from_java(JNIEnv* env, jstring s) {
    std::string out;
    if (!s) return out;
    const jsize n = env->GetStringLength(s);
    const jchar* p = env->GetStringChars(s, nullptr);
    if (!p) return out;
    for (jsize i = 0; i < n; ++i) {
        uint32_t c = p[i];
        if (c >= 0xd800 && c < 0xdc00 && i + 1 < n && p[i + 1] >= 0xdc00 && p[i + 1] < 0xe000) c = 0x10000 + ((c & 0x3ff) << 10) + (p[++i] & 0x3ff);
        else if (c >= 0xd800 && c < 0xe000) c = 0xfffd;
        if (c < 0x80) out += static_cast<char>(c);
        else if (c < 0x800) { out += static_cast<char>(0xc0 | c >> 6); out += static_cast<char>(0x80 | (c & 0x3f)); }
        else if (c < 0x10000) { out += static_cast<char>(0xe0 | c >> 12); out += static_cast<char>(0x80 | (c >> 6 & 0x3f)); out += static_cast<char>(0x80 | (c & 0x3f)); }
        else { out += static_cast<char>(0xf0 | c >> 18); out += static_cast<char>(0x80 | (c >> 12 & 0x3f)); out += static_cast<char>(0x80 | (c >> 6 & 0x3f)); out += static_cast<char>(0x80 | (c & 0x3f)); }
    }
    env->ReleaseStringChars(s, p);
    return out;
}

/** Runs [call] with this thread known to Java, whichever thread the game used. */
template <typename F>
static bool with_java(jmethodID method, F call) {
    if (!java_vm || !bridge_class || !method) return false;
    JNIEnv* env = nullptr;
    bool attached = false;
    if (java_vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_EDETACHED) {
        if (java_vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return false;
        attached = true;
    }
    bool ok = env->PushLocalFrame(16) == 0;
    if (ok) call(env);
    if (env->ExceptionCheck()) { env->ExceptionClear(); ok = false; }
    env->PopLocalFrame(nullptr);
    if (attached) java_vm->DetachCurrentThread();
    return ok;
}

/** Copies as much as fits, never half a letter. */
static void copy_text(const std::string& from, char* out, size_t cap) {
    if (!out || cap == 0) return;
    size_t n = std::min(from.size(), cap - 1);
    while (n < from.size() && n > 0 && (static_cast<unsigned char>(from[n]) >> 6) == 2) --n;
    std::memcpy(out, from.data(), n);
    out[n] = '\0';
}

static std::mutex unlocked_mutex;
static std::set<std::string> unlocked;   // of this session: games like to report the same one every frame

static void sdk_unlock_achievement(const char* id, const char* title, int32_t points) {
    if (!id || !*id) return;
    {
        std::lock_guard lock(unlocked_mutex);
        if (!unlocked.insert(id).second) return;
    }
    __android_log_print(ANDROID_LOG_INFO, kTag, "Achievement: %s (%s), %d points", title ? title : "", id, points);
    with_java(on_achievement, [&](JNIEnv* env) {
        env->CallStaticVoidMethod(bridge_class, on_achievement, to_java(env, id), to_java(env, title ? title : ""), static_cast<jint>(points));
    });
}

// ---- Text from the launcher's keyboard (SDK v6) ----

static std::mutex text_mutex;
static int32_t text_state = PARADOX_TEXT_IDLE;
static std::string text_result;

static int32_t sdk_text_begin(const ParadoxTextRequest* request) {
    if (!request || request->size < sizeof(ParadoxTextRequest) || !on_text_begin) return 0;
    {
        std::lock_guard lock(text_mutex);
        if (text_state == PARADOX_TEXT_OPEN) return 0;
        text_state = PARADOX_TEXT_OPEN;
        text_result.clear();
    }
    const ParadoxTextRequest r = *request;
    const bool ok = with_java(on_text_begin, [&](JNIEnv* env) {
        auto s = [&](const char* text) { return to_java(env, text ? text : ""); };
        env->CallStaticVoidMethod(bridge_class, on_text_begin, static_cast<jint>(r.kind), static_cast<jint>(r.max_length),
                                  s(r.title), s(r.text), s(r.hint), s(r.done));
    });
    if (ok) return 1;
    std::lock_guard lock(text_mutex);
    text_state = PARADOX_TEXT_IDLE;
    return 0;
}

static int32_t sdk_text_poll(char* out, size_t cap) {
    std::lock_guard lock(text_mutex);
    const int32_t state = text_state;
    if (state == PARADOX_TEXT_DONE) copy_text(text_result, out, cap);
    if (state != PARADOX_TEXT_OPEN) text_state = PARADOX_TEXT_IDLE;
    return state;
}

static void sdk_text_cancel() {
    {
        std::lock_guard lock(text_mutex);
        const bool open = text_state == PARADOX_TEXT_OPEN;
        text_state = PARADOX_TEXT_IDLE;
        if (!open) return;
    }
    with_java(on_text_cancel, [](JNIEnv* env) { env->CallStaticVoidMethod(bridge_class, on_text_cancel); });
}

// ---- Settings that change while the game runs (SDK v6) ----

static int32_t sdk_next_setting(char* key, size_t key_cap, char* value, size_t value_cap) {
    std::lock_guard lock(config_mutex);
    if (fresh_tweaks.empty()) return 0;
    copy_text(fresh_tweaks.front().first, key, key_cap);
    copy_text(fresh_tweaks.front().second, value, value_cap);
    fresh_tweaks.pop_front();
    return 1;
}

static void sdk_report_setting(const char* key, const char* value) {
    if (!key || !*key || !value) return;
    {
        std::lock_guard lock(config_mutex);
        auto [it, inserted] = live_tweaks.try_emplace(key, value);
        if (!inserted && it->second == value) return;
        it->second = value;
        // Older news about the same setting would undo what the player just did in the game.
        fresh_tweaks.erase(std::remove_if(fresh_tweaks.begin(), fresh_tweaks.end(), [&](auto& t) { return t.first == key; }), fresh_tweaks.end());
    }
    with_java(on_setting, [&](JNIEnv* env) {
        env->CallStaticVoidMethod(bridge_class, on_setting, to_java(env, key), to_java(env, value));
    });
}

// ---- Buttons as the player knows them (SDK v6) ----

static size_t sdk_button_icon(uint32_t button, int32_t height, uint8_t* rgba, size_t cap, int32_t* width) {
    if (width) *width = 0;
    if (height < 8 || height > 512) return 0;
    size_t need = 0;
    with_java(on_button_icon, [&](JNIEnv* env) {
        auto pixels = static_cast<jintArray>(env->CallStaticObjectMethod(bridge_class, on_button_icon, static_cast<jint>(button), static_cast<jint>(height)));
        if (env->ExceptionCheck() || !pixels) return;
        const jsize n = env->GetArrayLength(pixels) - 1;
        const jsize wide = n / height;
        if (wide < 1 || wide * height != n) return;
        need = static_cast<size_t>(n) * 4;
        if (width) *width = wide;
        if (!rgba || cap < need) return;
        jint* p = env->GetIntArrayElements(pixels, nullptr);
        if (!p) { need = 0; return; }
        for (jsize i = 0; i < n; ++i) {
            const auto c = static_cast<uint32_t>(p[i + 1]);
            const uint8_t one[4] = {static_cast<uint8_t>(c >> 16), static_cast<uint8_t>(c >> 8), static_cast<uint8_t>(c), static_cast<uint8_t>(c >> 24)};
            std::memcpy(rgba + static_cast<size_t>(i) * 4, one, 4);
        }
        env->ReleaseIntArrayElements(pixels, p, JNI_ABORT);
    });
    return need;
}

static const char* sdk_button_name(uint32_t button) {
    // Asked every frame by simple games: Java is only needed the first time for each kind of pad.
    static std::mutex mutex;
    static std::map<std::array<uint32_t, 3>, std::string> names;
    const std::array<uint32_t, 3> key{button, static_cast<uint32_t>(__atomic_load_n(&host_api.button_layout, __ATOMIC_ACQUIRE)),
                                      static_cast<uint32_t>(__atomic_load_n(&host_api.confirm_swapped, __ATOMIC_ACQUIRE))};
    std::lock_guard lock(mutex);
    if (auto it = names.find(key); it != names.end()) return it->second.c_str();
    std::string name;
    with_java(on_button_name, [&](JNIEnv* env) {
        auto s = static_cast<jstring>(env->CallStaticObjectMethod(bridge_class, on_button_name, static_cast<jint>(button)));
        if (!env->ExceptionCheck()) name = from_java(env, s);
    });
    return names.emplace(key, std::move(name)).first->second.c_str();
}

// ---- How long the game works on a frame (SDK v6) ----

static std::atomic<int64_t> work_sum{0};
static std::atomic<int64_t> work_count{0};

static void sdk_report_work(int64_t nanoseconds) {
    if (nanoseconds <= 0 || nanoseconds > 1'000'000'000) return;
    work_sum.fetch_add(nanoseconds, std::memory_order_relaxed);
    work_count.fetch_add(1, std::memory_order_relaxed);
}

// ---- The other player's device (SDK v7) ----
// The runner owns the connection (PlayLink.kt). Here are only the two queues between its threads and
// the game's. Everything belongs to one connection: with the next one both start empty.

static std::mutex net_mutex;
static std::condition_variable net_more;
static std::deque<std::vector<uint8_t>> net_out, net_in;
static size_t net_out_bytes = 0, net_in_bytes = 0;
static std::atomic<int64_t> net_listened{0};   // when the game last asked, in milliseconds
static constexpr size_t kNetMessage = 65535, kNetMost = 48u << 20;   // more than any moment of a game

static int64_t now_ms() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now().time_since_epoch()).count();
}

static void net_set_link(int32_t link) {
    std::lock_guard lock(net_mutex);
    net_out.clear(); net_in.clear();
    net_out_bytes = net_in_bytes = 0;
    __atomic_store_n(&host_api.net_link, link, __ATOMIC_RELEASE);
    net_more.notify_all();
}

static int32_t sdk_net_send(int32_t link, const uint8_t* data, size_t size) {
    if (!data || size == 0 || size > kNetMessage) return 0;
    std::lock_guard lock(net_mutex);
    if (link == 0 || link != host_api.net_link || net_out_bytes + size > kNetMost) return 0;
    net_out.emplace_back(data, data + size);
    net_out_bytes += size;
    net_more.notify_one();
    return 1;
}

static size_t sdk_net_waiting() {
    std::lock_guard lock(net_mutex);
    return net_out_bytes;
}

static size_t sdk_net_poll(int32_t link, uint8_t* out, size_t cap) {
    net_listened.store(now_ms(), std::memory_order_relaxed);
    std::lock_guard lock(net_mutex);
    if (!out || link == 0 || link != host_api.net_link || net_in.empty() || net_in.front().size() > cap) return 0;
    const size_t n = net_in.front().size();
    std::memcpy(out, net_in.front().data(), n);
    net_in_bytes -= n;
    net_in.pop_front();
    return n;
}

static void sdk_net_report(const char* json) {
    if (json) with_java(on_net_report, [&](JNIEnv* env) { env->CallStaticVoidMethod(bridge_class, on_net_report, to_java(env, json)); });
}

// ---- Long loads (SDK v9) ----

static std::mutex loading_mutex;
static bool loading_now = false;
static int32_t loading_part = -1;
static std::string loading_words;

static void sdk_report_loading(int32_t loading, int32_t part, const char* words) {
    const bool now = loading != 0;
    part = !now || part < 0 ? -1 : part > 1000 ? 1000 : part;
    std::string line = now && words ? words : "";
    {
        std::lock_guard lock(loading_mutex);
        if (now == loading_now && part == loading_part && line == loading_words) return;
        loading_now = now; loading_part = part; loading_words = line;
    }
    with_java(on_loading, [&](JNIEnv* env) {
        env->CallStaticVoidMethod(bridge_class, on_loading, static_cast<jboolean>(now), static_cast<jint>(part), to_java(env, line));
    });
}

// ---- Gamepads ----

// Each slot has one writer (Android UI thread). Readers retry during updates.
struct GamepadSlot {
    std::atomic<uint64_t> sequence{0};
    std::atomic<uint64_t> axes{0};
    std::atomic<uint64_t> controls{0};
    // Buttons pressed since the port last polled. A tap shorter than one game frame
    // (fast fingers, adb input, macro pads) would otherwise never be seen by a port
    // that samples once per frame; this keeps it down for at least one poll.
    std::atomic<uint32_t> latched{0};
};
static std::array<GamepadSlot, 4> gamepads;

static void set_gamepad(GamepadSlot& slot, uint64_t axes, uint64_t controls) {
    const uint32_t previous = static_cast<uint32_t>(slot.controls.load());
    slot.latched.fetch_or(static_cast<uint32_t>(controls) & ~previous);
    slot.sequence.fetch_add(1);
    slot.axes.store(axes);
    slot.controls.store(controls);
    slot.sequence.fetch_add(1);
}

static int32_t sdk_poll_gamepad(int32_t port, AuroraGamepadState* out) {
    if (!out || port < 0 || static_cast<size_t>(port) >= gamepads.size()) return -1;
    auto& slot = gamepads[port];
    for (;;) {
        auto before = slot.sequence.load();
        if (before & 1) continue;
        auto axes = slot.axes.load();
        auto controls = slot.controls.load();
        if (slot.sequence.load() != before) continue;
        *out = {};
        out->buttons = static_cast<uint32_t>(controls) | slot.latched.exchange(0);
        out->left_trigger = static_cast<uint8_t>(controls >> 32);
        out->right_trigger = static_cast<uint8_t>(controls >> 40);
        out->connected = static_cast<uint8_t>((controls >> 48) & 1);
        out->left_x = static_cast<int16_t>(axes);
        out->left_y = static_cast<int16_t>(axes >> 16);
        out->right_x = static_cast<int16_t>(axes >> 32);
        out->right_y = static_cast<int16_t>(axes >> 48);
        return 0;
    }
}

static void sdk_request_exit(int32_t code) {
    auto expected = no_exit_request;
    exit_request.compare_exchange_strong(expected, code);
}

static void set_window(ANativeWindow* replacement) {
    std::lock_guard lock(window_mutex);
    if (window) ANativeWindow_release(window);
    window = replacement;
}

static void* sdk_get_native_window() {
    std::lock_guard lock(window_mutex);
    if (window) ANativeWindow_acquire(window);
    return window;
}

static void sdk_report_frame() {
    presented_frames.fetch_add(1, std::memory_order_relaxed);
}

// ---- Port touch layouts (SDK v5) ----

static void sdk_set_touch_layout(const char* json) {
    std::string value = json ? json : "";
    std::lock_guard lock(touch_mutex);
    if (value == touch_layout_json) return;
    touch_layout_json = std::move(value);
    touch_layout_version.fetch_add(1, std::memory_order_release);
}

static int32_t sdk_next_touch(ParadoxTouch* out) {
    return out && open_touches.next(*out) ? 1 : 0;
}

/* The last thing the game logged as an error: why it gives up, when it does. It is written down at once, for a process that
 * is gone a moment later. */
static std::mutex last_words_mutex;
static std::string last_words;
static std::string last_words_file;
static int last_words_left = 0;

static void sdk_log(int32_t level, const char* message) {
    if (!message) return;
    __android_log_print(level, kTag, "%s", message);
    if (level < ANDROID_LOG_ERROR) return;
    std::lock_guard lock(last_words_mutex);
    last_words = std::string(message).substr(0, 500);
    if (last_words_file.empty() || last_words_left <= 0) return;
    last_words_left--;
    if (FILE* f = fopen(last_words_file.c_str(), "wb")) {
        fwrite(last_words.data(), 1, last_words.size(), f);
        fclose(f);
    }
}

struct PortEntry {
    int (*main)(int, char**);
    AuroraPortBindFn bind;
    int result = -1;
};

static void* run_port_entry(void* parameter) {
    auto& entry = *static_cast<PortEntry*>(parameter);
    if (entry.bind) {
        entry.bind(&host_api);
        __android_log_print(ANDROID_LOG_INFO, kTag, "Bound port host API (SDK v%u)", host_api.sdk_version);
    }
    char name[] = "game";
    char* argv[] = {name, nullptr};
    entry.result = entry.main(1, argv);
    return nullptr;
}

static std::string jstr_to_std(JNIEnv* env, jstring s) { return from_java(env, s); }

static std::string last_vfs_message() {
    ptrdiff_t need = paradox_last_error(nullptr, 0);
    if (need <= 0) return {};
    std::string out(static_cast<size_t>(need) + 1, '\0');
    paradox_last_error(out.data(), out.size());
    out.resize(static_cast<size_t>(need));
    return out;
}

static uint64_t sdk_vfs_open(const char* path, int32_t writable, int32_t truncate) {
    auto* vfs = aurora::active_vfs_instance();
    return vfs ? paradox_vfs_open(vfs, path, writable, truncate) : 0;
}
static ptrdiff_t sdk_vfs_pread(uint64_t h, uint64_t off, uint8_t* dst, size_t len) {
    auto* vfs = aurora::active_vfs_instance();
    return vfs ? paradox_vfs_pread(vfs, h, off, dst, len) : -1;
}
static ptrdiff_t sdk_vfs_read(uint64_t h, uint8_t* dst, size_t len) {
    auto* vfs = aurora::active_vfs_instance();
    return vfs ? paradox_vfs_read(vfs, h, dst, len) : -1;
}
static ptrdiff_t sdk_vfs_write(uint64_t h, const uint8_t* src, size_t len) {
    auto* vfs = aurora::active_vfs_instance();
    return vfs ? paradox_vfs_write(vfs, h, src, len) : -1;
}
static int64_t sdk_vfs_seek(uint64_t h, int64_t off, int32_t whence) {
    auto* vfs = aurora::active_vfs_instance();
    return vfs ? paradox_vfs_seek(vfs, h, off, whence) : -1;
}
static int32_t sdk_vfs_close(uint64_t h) {
    auto* vfs = aurora::active_vfs_instance();
    return vfs ? paradox_vfs_close(vfs, h) : -1;
}

static int32_t sdk_vfs_stat(const char* path, uint64_t* size, int32_t* is_dir) {
    auto* vfs = aurora::active_vfs_instance();
    ParadoxStatC stat{};
    if (!vfs || !size || !is_dir || paradox_vfs_stat(vfs, path, &stat) != 0) {
        return -1;
    }
    *size = stat.size;
    *is_dir = stat.is_dir;
    return 0;
}

static ptrdiff_t sdk_vfs_list_dir(const char* dir, char* buf, size_t cap) {
    auto* vfs = aurora::active_vfs_instance();
    return vfs ? paradox_vfs_list_dir(vfs, dir, buf, cap) : -1;
}

/**
 * Whose packs may run. The app sets this once per process, before anything is mounted; until
 * then nothing is accepted. Only debug builds of the launcher allow unsigned packs.
 */
enum class Trust { unset, publisher_only, anything };
static Trust trust = Trust::unset;
static std::string publisher_key;

/** Mounts each mod named in the launch config ("mods", highest priority first). */
static std::string mount_mod_layers(ParadoxVfs* vfs) {
    std::string count_text;
    if (!config_get("mods.#", count_text)) return "mods=0";
    int count = std::atoi(count_text.c_str());
    int mounted = 0;
    for (int i = 0; i < count; ++i) {
        std::string path;
        if (!config_get("mods." + std::to_string(i), path) || path.empty()) continue;
        if (paradox_vfs_add_layer(vfs, path.c_str()) == 0) {
            ++mounted;
            __android_log_print(ANDROID_LOG_INFO, kTag, "Mod layer %d: %s", i + 1, last_vfs_message().c_str());
        } else {
            __android_log_print(ANDROID_LOG_WARN, kTag, "Mod skipped: %s", last_vfs_message().c_str());
        }
    }
    return "mods=" + std::to_string(mounted) + "/" + std::to_string(count);
}

/** The game's disc data pack ("data_pack"), mounted last: below every mod. */
static std::string mount_data_pack(ParadoxVfs* vfs) {
    std::string path;
    if (!config_get("data_pack", path) || path.empty()) return "data=none";
    std::string root;
    config_get("data_pack_root", root);
    int32_t added = trust == Trust::anything ? paradox_vfs_add_layer(vfs, path.c_str())
                                             : paradox_vfs_add_pinned_data(vfs, path.c_str(), root.c_str());
    if (added == 0) {
        __android_log_print(ANDROID_LOG_INFO, kTag, "Data layer: %s", last_vfs_message().c_str());
        return "data=1";
    }
    __android_log_print(ANDROID_LOG_ERROR, kTag, "Data pack refused: %s", last_vfs_message().c_str());
    return "data=0";
}

// ---- JNI methods (registered in JNI_OnLoad, so the Kotlin class name does not matter) ----

static jboolean native_set_launch_config(JNIEnv* env, jobject, jstring j_json) {
    std::string json = jstr_to_std(env, j_json);
    // Reject a config that does not parse, so get_setting never sees garbage.
    if (json.empty() || paradox_config_get(json.c_str(), "", nullptr, 0) < 0) return JNI_FALSE;
    std::string layout_id, swapped;
    {
        std::lock_guard lock(config_mutex);
        launch_config = json;
        answers.clear();
        live_tweaks.clear();
        fresh_tweaks.clear();
    }
    int32_t layout = config_get("button_layout_id", layout_id) ? std::atoi(layout_id.c_str()) : 0;
    int32_t confirm = config_get("confirm_swapped", swapped) && swapped == "true" ? 1 : 0;
    set_button_layout(layout, confirm, false);
    return JNI_TRUE;
}

static void native_set_button_layout(JNIEnv*, jobject, jint layout, jboolean confirm_swapped) {
    set_button_layout(static_cast<int32_t>(layout), confirm_swapped == JNI_TRUE ? 1 : 0, true);
}

/** The player changed one of the game's own settings in the menu over it. */
static void native_set_tweak(JNIEnv* env, jobject, jstring j_key, jstring j_value) {
    const std::string key = from_java(env, j_key), value = from_java(env, j_value);
    std::string before;
    if (setting_now(kTweaks + key, before) && before == value) return;
    std::lock_guard lock(config_mutex);
    live_tweaks[key] = value;
    for (auto& waiting : fresh_tweaks) if (waiting.first == key) { waiting.second = value; return; }
    fresh_tweaks.emplace_back(key, value);
}

static void native_set_menu_open(JNIEnv*, jobject, jboolean open) {
    __atomic_store_n(&host_api.menu_open, open == JNI_TRUE ? 1 : 0, __ATOMIC_RELEASE);
}

/** The keyboard closed. null: cancelled. */
static void native_text_result(JNIEnv* env, jobject, jstring text) {
    std::string value = from_java(env, text);
    std::lock_guard lock(text_mutex);
    if (text_state != PARADOX_TEXT_OPEN) return;
    text_state = text ? PARADOX_TEXT_DONE : PARADOX_TEXT_CANCELLED;
    text_result = std::move(value);
}

/** Average nanoseconds per frame since the last call; 0 when the game does not say. */
static jlong native_work_time(JNIEnv*, jobject) {
    const int64_t n = work_count.exchange(0), sum = work_sum.exchange(0);
    return n > 0 ? static_cast<jlong>(sum / n) : 0;
}

/** 0 nobody, 1 host, 2 visitor. */
static void native_net_role(JNIEnv*, jobject, jint role) { __atomic_store_n(&host_api.net_role, role, __ATOMIC_RELEASE); }

/** A new connection stands, or with 0 none does. */
static void native_net_link(JNIEnv*, jobject, jint link) { net_set_link(link); }

/** True while the game asks for messages. */
static jboolean native_net_listens(JNIEnv*, jobject) { return now_ms() - net_listened.load(std::memory_order_relaxed) < 2000 ? JNI_TRUE : JNI_FALSE; }

/** Waits up to half a second for the game's next message. Its size, 0: none, -1: that connection is over. */
static jint native_net_take(JNIEnv* env, jobject, jint link, jbyteArray into) {
    std::vector<uint8_t> message;
    {
        std::unique_lock lock(net_mutex);
        net_more.wait_for(lock, std::chrono::milliseconds(500), [&] { return !net_out.empty() || host_api.net_link != link; });
        if (host_api.net_link != link) return -1;
        if (net_out.empty()) return 0;
        message = std::move(net_out.front());
        net_out.pop_front();
        net_out_bytes -= message.size();
    }
    if (env->GetArrayLength(into) < static_cast<jsize>(message.size())) return -1;
    env->SetByteArrayRegion(into, 0, static_cast<jsize>(message.size()), reinterpret_cast<const jbyte*>(message.data()));
    return static_cast<jint>(message.size());
}

/** The first [size] bytes came from the other device. False: that connection is over, or the game doesn't keep up. */
static jboolean native_net_heard(JNIEnv* env, jobject, jint link, jbyteArray from, jint size) {
    if (size <= 0 || static_cast<size_t>(size) > kNetMessage || size > env->GetArrayLength(from)) return JNI_FALSE;
    std::vector<uint8_t> message(static_cast<size_t>(size));
    env->GetByteArrayRegion(from, 0, size, reinterpret_cast<jbyte*>(message.data()));
    std::lock_guard lock(net_mutex);
    if (host_api.net_link != link || net_in_bytes + message.size() > kNetMost) return JNI_FALSE;
    net_in_bytes += message.size();
    net_in.push_back(std::move(message));
    return JNI_TRUE;
}

static jstring native_mount_and_prepare(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring j_archive_path,
    jstring j_game_id,
    jstring j_cow_save_dir,
    jstring j_exec_cache_dir,
    jstring j_driver_name,
    jstring j_driver_dir,
    jstring j_driver_lib,
    jstring j_hook_dir,
    jstring j_temp_dir,
    jstring j_shader_cache_dir,
    jstring j_present_mode,
    jlong cache_budget_bytes,
    jboolean gpu_turbo,
    jboolean hud_enabled
) {
    const auto archive_path = jstr_to_std(env, j_archive_path);
    const auto cow_save_dir = jstr_to_std(env, j_cow_save_dir);
    const auto exec_dir = jstr_to_std(env, j_exec_cache_dir);
    if (aurora::active_vfs_instance()) {
        return env->NewStringUTF("ERROR: Another port session is still mounted");
    }
    if (trust == Trust::unset) {
        return env->NewStringUTF("ERROR: The launcher did not say whose games may run");
    }

    // 1. Mount the pack with the copy-on-write saves folder and a bounded RAM chunk cache.
    const char* saves = cow_save_dir.empty() ? nullptr : cow_save_dir.c_str();
    const auto budget = static_cast<size_t>(cache_budget_bytes);
    ParadoxVfs* vfs = trust == Trust::anything
        ? paradox_vfs_mount(archive_path.c_str(), saves, budget)
        : paradox_vfs_mount_trusted(archive_path.c_str(), saves, budget, publisher_key.c_str());
    if (!vfs) {
        std::string message = "ERROR: Not started: " + last_vfs_message();
        return to_java(env, message);
    }

    // 2. Mods: read-only layers between the saves and the base pack.
    std::string mods_summary = mount_mod_layers(vfs);
    std::string data_summary = mount_data_pack(vfs);
    if (data_summary == "data=0" && trust != Trust::anything) {
        std::string message = "ERROR: Not started: " + last_vfs_message() + ". Remove the disc data and add your disc again.";
        paradox_vfs_unmount(vfs);
        return to_java(env, message);
    }
    mods_summary += " " + data_summary;

    // 3. Serve the port's own libc / stdio / C++ stream file calls on /game from the VFS.
    //    Saves and other writes go to the overlay directory.
    if (!aurora::bind_vfs_posix_hooks(vfs, "/game", cow_save_dir, exec_dir, archive_path)) {
        paradox_vfs_unmount(vfs);
        return env->NewStringUTF("ERROR: A save directory is required to run ports");
    }

    // 4. Extract executable .so binaries only (satisfies Android W^X SELinux rules).
    int extracted_bins = paradox_vfs_extract_executables(vfs, exec_dir.c_str());
    if (extracted_bins < 0) {
        aurora::unbind_vfs_posix_hooks();
        paradox_vfs_unmount(vfs);
        return env->NewStringUTF("ERROR: Not started: this game's code was changed or is damaged, or storage is full. Get the original from Updates");
    }

    // 5. Initialize custom Vulkan GPU driver via libadrenotools + isolated shader cache.
    aurora::DriverLaunchConfig drv_cfg;
    drv_cfg.driver_name = jstr_to_std(env, j_driver_name);
    drv_cfg.driver_dir = jstr_to_std(env, j_driver_dir);
    drv_cfg.driver_lib_name = jstr_to_std(env, j_driver_lib);
    drv_cfg.hook_lib_dir = jstr_to_std(env, j_hook_dir);
    drv_cfg.temp_dir = jstr_to_std(env, j_temp_dir);
    drv_cfg.shader_cache_dir = jstr_to_std(env, j_shader_cache_dir);
    drv_cfg.present_mode = jstr_to_std(env, j_present_mode);
    drv_cfg.enable_gpu_turbo = gpu_turbo == JNI_TRUE;
    drv_cfg.enable_hud_layer = hud_enabled == JNI_TRUE;

    auto drv_res = aurora::initialize_gpu_driver(drv_cfg);
    __android_log_print(drv_res.loaded_custom || drv_cfg.driver_dir.empty() ? ANDROID_LOG_INFO : ANDROID_LOG_WARN,
                        kTag, "GPU driver: %s", drv_res.status_message.c_str());

    // The port SDK table, handed to paradox_port_bind / aurora_port_bind once libgame.so loads.
    static std::string game_id, save_path, shader_path, driver;
    game_id = jstr_to_std(env, j_game_id);
    save_path = cow_save_dir;
    shader_path = drv_cfg.shader_cache_dir;
    driver = drv_res.loaded_custom ? drv_cfg.driver_name : "System Vulkan";
    host_api.sdk_version = AURORA_PORT_SDK_VERSION;
    host_api.game_id = game_id.c_str();
    host_api.vfs_root = "/game";
    host_api.cow_save_dir = save_path.c_str();
    host_api.shader_cache_dir = shader_path.c_str();
    host_api.active_driver = driver.c_str();
    host_api.vfs_open = sdk_vfs_open;
    host_api.vfs_pread = sdk_vfs_pread;
    host_api.vfs_read = sdk_vfs_read;
    host_api.vfs_write = sdk_vfs_write;
    host_api.vfs_seek = sdk_vfs_seek;
    host_api.vfs_close = sdk_vfs_close;
    host_api.get_tweak = sdk_get_tweak;
    host_api.unlock_achievement = sdk_unlock_achievement;
    host_api.vfs_stat = sdk_vfs_stat;
    host_api.vfs_list_dir = sdk_vfs_list_dir;
    host_api.get_native_window = sdk_get_native_window;
    host_api.poll_gamepad = sdk_poll_gamepad;
    host_api.log = sdk_log;
    host_api.report_frame = sdk_report_frame;
    host_api.request_exit = sdk_request_exit;
    host_api.set_layout_listener = sdk_set_layout_listener;
    host_api.get_setting = sdk_get_setting;
    // SDK v4: the driver the player picked, so Vulkan ports render with it.
    host_api.vk_get_instance_proc_addr =
        drv_res.vulkan_handle ? dlsym(drv_res.vulkan_handle, "vkGetInstanceProcAddr") : nullptr;
    // SDK v5: the port's own touch controls. A new launch starts without any.
    host_api.set_touch_layout = sdk_set_touch_layout;
    sdk_set_touch_layout(nullptr);
    // SDK v6: the keyboard, live settings, button pictures, the menu, work time.
    host_api.menu_open = 0;
    host_api.text_begin = sdk_text_begin;
    host_api.text_poll = sdk_text_poll;
    host_api.text_cancel = sdk_text_cancel;
    host_api.next_setting = sdk_next_setting;
    host_api.report_setting = sdk_report_setting;
    host_api.button_icon = sdk_button_icon;
    host_api.button_name = sdk_button_name;
    host_api.report_work = sdk_report_work;
    // SDK v7: a friend on another device. net_role is the runner's, set before this.
    host_api.net_send = sdk_net_send;
    host_api.net_waiting = sdk_net_waiting;
    host_api.net_poll = sdk_net_poll;
    host_api.net_report = sdk_net_report;
    // SDK v8: the fingers on the open screen.
    host_api.next_touch = sdk_next_touch;
    // SDK v9: the launcher's picture over long loads. A new launch has said nothing yet.
    host_api.report_loading = sdk_report_loading;
    {
        std::lock_guard lock(loading_mutex);
        loading_now = false; loading_part = -1; loading_words.clear();
    }
    open_touches.clear();
    {
        std::lock_guard lock(text_mutex);
        text_state = PARADOX_TEXT_IDLE;
    }
    {
        std::lock_guard lock(unlocked_mutex);
        unlocked.clear();
    }
    presented_frames.store(0, std::memory_order_relaxed);
    exit_request.store(no_exit_request);
    {
        std::lock_guard lock(last_words_mutex);
        last_words.clear();
        last_words_file = exec_dir + "/last_words.txt";
        last_words_left = 200;
        remove(last_words_file.c_str());
    }
    for (auto& slot : gamepads) { set_gamepad(slot, 0, 0); slot.latched.store(0); }

    std::string summary = "OK | bins=" + std::to_string(extracted_bins) + " | " + mods_summary + " | " +
                          drv_res.status_message;
    return to_java(env, summary);
}

static void native_set_surface(JNIEnv* env, jobject, jobject surface) {
    set_window(surface ? ANativeWindow_fromSurface(env, surface) : nullptr);
}

static jlong native_presented_frames(JNIEnv*, jobject) {
    return static_cast<jlong>(presented_frames.load(std::memory_order_relaxed));
}

static jboolean native_has_exit_request(JNIEnv*, jobject) {
    auto code = exit_request.exchange(no_exit_request);
    if (code == no_exit_request) return JNI_FALSE;
    __android_log_print(ANDROID_LOG_INFO, kTag, "Port requested exit (%d)", static_cast<int>(code));
    return JNI_TRUE;
}

static void native_set_gamepad(JNIEnv*, jobject, jint port, jlong axes, jlong controls) {
    if (port >= 0 && static_cast<size_t>(port) < gamepads.size()) {
        set_gamepad(gamepads[port], static_cast<uint64_t>(axes), static_cast<uint64_t>(controls));
    }
}

// The library a game starts with, out of the pack that is mounted, and only when the pack itself names it. Null: `why` says it.
static void* open_entry(const std::string& path, const std::string& virtual_path, const std::string& symbol, std::string& why) {
    auto* vfs = aurora::active_vfs_instance();
    ParadoxStatC stat{};
    if (!vfs || paradox_vfs_stat(vfs, virtual_path.c_str(), &stat) != 0 || !stat.executable ||
        stat.from_cow_overlay) {
        why = "Entry library is not an executable in the mounted archive";
        return nullptr;
    }
    if (trust != Trust::anything &&
        paradox_vfs_check_entry(vfs, host_api.game_id, virtual_path.c_str(), symbol.c_str()) != 0) {
        why = "Not started: " + last_vfs_message();
        return nullptr;
    }
    std::string load_error;
    void* lib = aurora::load_port_library(path, load_error);
    if (!lib) why = "Loading entry library: " + load_error;
    return lib;
}

static AuroraPortBindFn find_bind(void* lib) {
    auto bind = reinterpret_cast<AuroraPortBindFn>(dlsym(lib, "paradox_port_bind"));
    return bind ? bind : reinterpret_cast<AuroraPortBindFn>(dlsym(lib, "aurora_port_bind"));
}

struct SkinWork {
    ParadoxPortSkinFn make;
    AuroraPortBindFn bind;
    std::string folder;
    int32_t result = -1;
};
static void skin_percent(int32_t) {}   // nobody waits for it, so nobody is told

static void* run_skin_work(void* given) {
    auto* work = static_cast<SkinWork*>(given);
    if (work->bind) work->bind(&host_api);
    work->result = work->make(work->folder.c_str(), skin_percent);
    return nullptr;
}

// The game makes the look of its page out of the player's own copy (paradox_port_skin). The process ends afterwards.
static jstring native_make_skin(JNIEnv* env, jobject, jstring j_path, jstring j_virtual_path, jstring j_symbol, jstring j_folder) {
    std::string why;
    void* lib = open_entry(jstr_to_std(env, j_path), jstr_to_std(env, j_virtual_path), jstr_to_std(env, j_symbol), why);
    if (!lib) return to_java(env, why);
    SkinWork work{reinterpret_cast<ParadoxPortSkinFn>(dlsym(lib, "paradox_port_skin")), find_bind(lib), jstr_to_std(env, j_folder)};
    if (!work.make) return to_java(env, "the game has no paradox_port_skin");
    aurora::enter_virtual_cwd();
    pthread_t thread;
    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_setstacksize(&attr, 16 * 1024 * 1024);
    const int error = pthread_create(&thread, &attr, run_skin_work, &work);
    pthread_attr_destroy(&attr);
    if (error != 0) return to_java(env, "no thread for it: " + std::to_string(error));
    pthread_join(thread, nullptr);
    return work.result == 0 ? nullptr : to_java(env, "the game stopped at step " + std::to_string(work.result));
}

static jstring native_run_port(JNIEnv* env, jobject, jstring j_path, jstring j_virtual_path, jstring j_symbol) {
    auto fail = [env](const std::string& message) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "%s", message.c_str());
        return to_java(env, message);
    };
    auto symbol = jstr_to_std(env, j_symbol);
    std::string why;
    void* lib = open_entry(jstr_to_std(env, j_path), jstr_to_std(env, j_virtual_path), symbol, why);
    if (!lib) return fail(why);
    auto bind = find_bind(lib);
    PortEntry entry{
        reinterpret_cast<int (*)(int, char**)>(dlsym(lib, symbol.c_str())),
        bind,
    };
    if (!entry.main) {
        dlclose(lib);
        return fail("Missing entry symbol: " + symbol);
    }
    // Ports start in their game folder, so relative asset paths resolve like on the original.
    aurora::enter_virtual_cwd();
    pthread_t thread;
    pthread_attr_t attr;
    int error = pthread_attr_init(&attr);
    if (error == 0) {
        error = pthread_attr_setstacksize(&attr, 64 * 1024 * 1024);
        if (error == 0) error = pthread_create(&thread, &attr, run_port_entry, &entry);
        pthread_attr_destroy(&attr);
    }
    if (error != 0) {
        dlclose(lib);
        return fail("Creating native port thread failed: " + std::to_string(error));
    }
    pthread_join(thread, nullptr);
    __android_log_print(ANDROID_LOG_INFO, kTag, "%s returned %d", symbol.c_str(), entry.result);
    sdk_set_layout_listener(nullptr, nullptr);
    // The library stays: a thread of the game may still be in it, and a signal handler of it may still be known to the system.
    // Unloaded, either of them ends this process, and the page that says why the game did not start goes with it.
    // It gave up before its first picture: the player hears it as a failed start, not as "it closed".
    if (entry.result != 0 && presented_frames.load(std::memory_order_relaxed) == 0) {
        std::lock_guard lock(last_words_mutex);
        if (last_words.rfind("Not started:", 0) == 0) return fail(last_words);
        return fail("The game gave up with " + std::to_string(entry.result) + (last_words.empty() ? "" : ": " + last_words));
    }
    return nullptr;
}

static jlongArray native_poll_vfs_stats(JNIEnv* env, jobject) {
    jlongArray arr = env->NewLongArray(6);
    jlong vals[6] = {0, 0, 0, 0, 0, 0};
    auto* vfs = aurora::active_vfs_instance();
    if (vfs) {
        ParadoxVfsStatsC st{};
        if (paradox_vfs_stats(vfs, &st) == 0) {
            vals[0] = static_cast<jlong>(st.cache_hits);
            vals[1] = static_cast<jlong>(st.cache_misses);
            vals[2] = static_cast<jlong>(st.bytes_served);
            vals[3] = static_cast<jlong>(st.bytes_read_compressed);
            vals[4] = static_cast<jlong>(st.cached_bytes);
            vals[5] = static_cast<jlong>(st.cow_writes);
        }
    }
    env->SetLongArrayRegion(arr, 0, 6, vals);
    return arr;
}

static jlong native_touch_layout_version(JNIEnv*, jobject) {
    return static_cast<jlong>(touch_layout_version.load(std::memory_order_acquire));
}

static jstring native_touch_layout(JNIEnv* env, jobject) {
    std::string copy;
    {
        std::lock_guard lock(touch_mutex);
        copy = touch_layout_json;
    }
    return to_java(env, copy);
}

static void native_set_touch_viewport(JNIEnv* env, jobject, jstring viewport) {
    std::string value = jstr_to_std(env, viewport);
    std::lock_guard lock(touch_mutex);
    touch_viewport = value;
}

static void native_touch(JNIEnv*, jobject, jint finger, jint what, jfloat x, jfloat y, jlong time_ns) {
    if (finger < 0 || finger > 15 || what < PARADOX_TOUCH_DOWN || what > PARADOX_TOUCH_CANCELLED) return;
    open_touches.push({finger, what, x, y, time_ns});
}

static void native_set_touch_player(JNIEnv*, jobject, jint player) {
    __atomic_store_n(&touch_player, player >= 0 && player <= 4 ? player : 0, __ATOMIC_RELEASE);
}

static void native_set_gpu_turbo(JNIEnv*, jobject, jboolean turbo) {
    aurora::gpu_power_set_turbo(turbo == JNI_TRUE);
}

static void native_unmount(JNIEnv*, jobject) {
    aurora::gpu_power_release();
    set_window(nullptr);
    auto* vfs = aurora::active_vfs_instance();
    aurora::unbind_vfs_posix_hooks();
    if (vfs) {
        paradox_vfs_unmount(vfs);
    }
}

/** Once per process: a second call cannot loosen it. */
static void native_set_trust(JNIEnv* env, jobject, jstring key, jboolean allow_unsigned) {
    if (trust != Trust::unset) return;
    publisher_key = jstr_to_std(env, key);
    trust = allow_unsigned == JNI_TRUE ? Trust::anything : Trust::publisher_only;
}

/** null when the pack may run, else why not. */
static jstring native_pack_check(JNIEnv* env, jobject, jstring j_path) {
    if (trust == Trust::anything) return nullptr;
    std::string path = jstr_to_std(env, j_path);
    if (trust == Trust::publisher_only && paradox_pack_check(path.c_str(), publisher_key.c_str()) == 0) return nullptr;
    std::string why = trust == Trust::unset ? "the launcher has no publisher key" : last_vfs_message();
    return to_java(env, why);
}

/** What identifies a disc data pack built on this device, or null. */
static jstring native_pack_root(JNIEnv* env, jobject, jstring j_path) {
    std::string path = jstr_to_std(env, j_path);
    char buf[65];
    if (paradox_pack_root(path.c_str(), buf, sizeof buf) != 64) return nullptr;
    return to_java(env, buf);
}

/** Packs the first `size` bytes with Zstandard, or null when that makes nothing smaller. */
static jbyteArray native_squeeze(JNIEnv* env, jobject, jbyteArray j_data, jint size, jint level) {
    if (size <= 0 || size > env->GetArrayLength(j_data)) return nullptr;
    std::vector<uint8_t> in(static_cast<size_t>(size)), out(static_cast<size_t>(size));
    env->GetByteArrayRegion(j_data, 0, size, reinterpret_cast<jbyte*>(in.data()));
    const intptr_t n = paradox_bytes_pack(in.data(), in.size(), level, out.data(), out.size());
    if (n <= 0 || n >= size) return nullptr;
    jbyteArray made = env->NewByteArray(static_cast<jsize>(n));
    if (made) env->SetByteArrayRegion(made, 0, static_cast<jsize>(n), reinterpret_cast<const jbyte*>(out.data()));
    return made;
}

/** Unpacks what lies behind `from`, or null when it is damaged or longer than `most`. */
static jbyteArray native_expand(JNIEnv* env, jobject, jbyteArray j_data, jint from, jint most) {
    const jsize size = env->GetArrayLength(j_data);
    if (from < 0 || from >= size) return nullptr;
    std::vector<uint8_t> in(static_cast<size_t>(size - from));
    env->GetByteArrayRegion(j_data, from, size - from, reinterpret_cast<jbyte*>(in.data()));
    const intptr_t n = paradox_bytes_unpack(in.data(), in.size(), nullptr, 0);
    if (n < 0 || n > most) return nullptr;
    std::vector<uint8_t> out(static_cast<size_t>(n) + 1);
    if (paradox_bytes_unpack(in.data(), in.size(), out.data(), static_cast<size_t>(n)) != n) return nullptr;
    jbyteArray made = env->NewByteArray(static_cast<jsize>(n));
    if (made) env->SetByteArrayRegion(made, 0, static_cast<jsize>(n), reinterpret_cast<const jbyte*>(out.data()));
    return made;
}

/** Copies the look a pack brings into a folder. null when it is there, else why not. */
static jstring native_pack_look(JNIEnv* env, jobject, jstring j_path, jstring j_out) {
    if (trust == Trust::unset) return to_java(env, "the launcher has no publisher key");
    std::string path = jstr_to_std(env, j_path), out = jstr_to_std(env, j_out);
    const char* key = trust == Trust::anything ? nullptr : publisher_key.c_str();
    return paradox_pack_look(path.c_str(), key, out.c_str()) >= 0 ? nullptr : to_java(env, last_vfs_message());
}

/** Copies who made what a game is made of into a folder. [root]: of a data pack made on this side, empty for a signed one. */
/** Tries one graphics driver, see driver_try.h. Only in a process of its own. */
static jstring native_try_driver(JNIEnv* env, jobject, jstring j_dir, jstring j_lib, jstring j_hooks, jstring j_temp, jstring j_cache, jfloat seconds) {
    aurora::DriverLaunchConfig cfg;
    cfg.driver_name = "test";
    cfg.driver_dir = jstr_to_std(env, j_dir);
    cfg.driver_lib_name = jstr_to_std(env, j_lib);
    cfg.hook_lib_dir = jstr_to_std(env, j_hooks);
    cfg.temp_dir = jstr_to_std(env, j_temp);
    cfg.shader_cache_dir = jstr_to_std(env, j_cache);
    return env->NewStringUTF(aurora::try_driver(cfg, seconds).c_str());
}

static jstring native_pack_credits(JNIEnv* env, jobject, jstring j_path, jstring j_root, jstring j_out) {
    if (trust == Trust::unset) return to_java(env, "the launcher has no publisher key");
    std::string path = jstr_to_std(env, j_path), root = jstr_to_std(env, j_root), out = jstr_to_std(env, j_out);
    const char* key = trust == Trust::anything ? nullptr : publisher_key.c_str();
    return paradox_pack_credits(path.c_str(), key, root.empty() ? nullptr : root.c_str(), out.c_str()) >= 0 ? nullptr : to_java(env, last_vfs_message());
}

static jstring native_disc_probe(JNIEnv* env, jobject, jstring j_path) {
    std::string path = jstr_to_std(env, j_path);
    char buf[512];
    ptrdiff_t n = paradox_disc_probe(path.c_str(), buf, sizeof buf);
    if (n < 0 || static_cast<size_t>(n) >= sizeof buf) return nullptr;
    return to_java(env, buf);
}

/** null when the pack was built, else the error. */
static jstring native_disc_build(JNIEnv* env, jobject, jstring j_disc, jstring j_out, jstring j_spec) {
    std::string disc = jstr_to_std(env, j_disc), out = jstr_to_std(env, j_out), spec = jstr_to_std(env, j_spec);
    if (paradox_disc_build(disc.c_str(), out.c_str(), spec.c_str()) == 0) return nullptr;
    std::string message = last_vfs_message();
    return to_java(env, message.empty() ? "failed" : message);
}

/** null when this share of the pack is as it was made, else why not. Who made it is another question: a player's own copy is signed by nobody. */
static jstring native_pack_whole(JNIEnv* env, jobject, jstring j_path, jint part, jint parts) {
    std::string path = jstr_to_std(env, j_path);
    if (paradox_pack_whole(path.c_str(), nullptr, static_cast<uint32_t>(part), static_cast<uint32_t>(parts)) == 0) return nullptr;
    std::string message = last_vfs_message();
    return to_java(env, message.empty() ? "failed" : message);
}

/** "=" and the root when the player's copy fits the game, else why not. */
static jstring native_copy_check(JNIEnv* env, jobject, jstring j_pack, jstring j_data) {
    if (trust == Trust::unset) return to_java(env, "the launcher has no publisher key");
    std::string pack = jstr_to_std(env, j_pack), data = jstr_to_std(env, j_data);
    char root[66] = "=";
    if (paradox_copy_check(pack.c_str(), trust == Trust::anything ? nullptr : publisher_key.c_str(), data.c_str(), root + 1) == 0) return to_java(env, root);
    std::string message = last_vfs_message();
    return to_java(env, message.empty() ? "failed" : message);
}

/** "=" and a JSON list of what the player's file lacks for the game, else why that can't be said. */
static jstring native_copy_gap(JNIEnv* env, jobject, jstring j_pack, jstring j_theirs) {
    if (trust == Trust::unset) return to_java(env, "the launcher has no publisher key");
    std::string pack = jstr_to_std(env, j_pack), theirs = jstr_to_std(env, j_theirs);
    const char* key = trust == Trust::anything ? nullptr : publisher_key.c_str();
    std::vector<char> text(1 << 16);
    ptrdiff_t n = paradox_copy_gap(pack.c_str(), key, theirs.c_str(), text.data() + 1, text.size() - 1);
    if (n >= 0 && static_cast<size_t>(n) + 2 > text.size()) {
        text.resize(static_cast<size_t>(n) + 2);
        n = paradox_copy_gap(pack.c_str(), key, theirs.c_str(), text.data() + 1, text.size() - 1);
    }
    if (n < 0 || static_cast<size_t>(n) + 2 > text.size()) {
        std::string message = last_vfs_message();
        return to_java(env, message.empty() ? "failed" : message);
    }
    text[0] = '=';
    return to_java(env, std::string(text.data(), static_cast<size_t>(n) + 1));
}

static jlongArray native_disc_progress(JNIEnv* env, jobject) {
    uint64_t done = 0, total = 0;
    paradox_disc_progress(&done, &total);
    jlong values[2] = {static_cast<jlong>(done), static_cast<jlong>(total)};
    jlongArray out = env->NewLongArray(2);
    env->SetLongArrayRegion(out, 0, 2, values);
    return out;
}

static void native_disc_cancel(JNIEnv*, jobject) { paradox_disc_cancel(); }

static const JNINativeMethod kBridgeMethods[] = {
    {"nativeSetTrust", "(Ljava/lang/String;Z)V", reinterpret_cast<void*>(native_set_trust)},
    {"nativePackCheck", "(Ljava/lang/String;)Ljava/lang/String;", reinterpret_cast<void*>(native_pack_check)},
    {"nativePackRoot", "(Ljava/lang/String;)Ljava/lang/String;", reinterpret_cast<void*>(native_pack_root)},
    {"nativePackWhole", "(Ljava/lang/String;II)Ljava/lang/String;", reinterpret_cast<void*>(native_pack_whole)},
    {"nativeSqueeze", "([BII)[B", reinterpret_cast<void*>(native_squeeze)},
    {"nativeExpand", "([BII)[B", reinterpret_cast<void*>(native_expand)},
    {"nativePackLook", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", reinterpret_cast<void*>(native_pack_look)},
    {"nativeTryDriver", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;F)Ljava/lang/String;", reinterpret_cast<void*>(native_try_driver)},
    {"nativePackCredits", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", reinterpret_cast<void*>(native_pack_credits)},
    {"nativeDiscProbe", "(Ljava/lang/String;)Ljava/lang/String;", reinterpret_cast<void*>(native_disc_probe)},
    {"nativeDiscBuild", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", reinterpret_cast<void*>(native_disc_build)},
    {"nativeCopyCheck", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", reinterpret_cast<void*>(native_copy_check)},
    {"nativeCopyGap", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", reinterpret_cast<void*>(native_copy_gap)},
    {"nativeDiscProgress", "()[J", reinterpret_cast<void*>(native_disc_progress)},
    {"nativeDiscCancel", "()V", reinterpret_cast<void*>(native_disc_cancel)},
    {"nativeMountAndPrepare",
     "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;"
     "Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;"
     "Ljava/lang/String;JZZ)Ljava/lang/String;",
     reinterpret_cast<void*>(native_mount_and_prepare)},
    {"nativeMakeSkin", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
     reinterpret_cast<void*>(native_make_skin)},
    {"nativeRunPort", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
     reinterpret_cast<void*>(native_run_port)},
    {"nativeSetSurface", "(Landroid/view/Surface;)V", reinterpret_cast<void*>(native_set_surface)},
    {"nativePresentedFrames", "()J", reinterpret_cast<void*>(native_presented_frames)},
    {"nativeHasExitRequest", "()Z", reinterpret_cast<void*>(native_has_exit_request)},
    {"nativeSetGamepad", "(IJJ)V", reinterpret_cast<void*>(native_set_gamepad)},
    {"nativePollVfsStats", "()[J", reinterpret_cast<void*>(native_poll_vfs_stats)},
    {"nativeUnmount", "()V", reinterpret_cast<void*>(native_unmount)},
    {"nativeSetLaunchConfig", "(Ljava/lang/String;)Z", reinterpret_cast<void*>(native_set_launch_config)},
    {"nativeSetButtonLayout", "(IZ)V", reinterpret_cast<void*>(native_set_button_layout)},
    {"nativeSetGpuTurbo", "(Z)V", reinterpret_cast<void*>(native_set_gpu_turbo)},
    {"nativeTouchLayoutVersion", "()J", reinterpret_cast<void*>(native_touch_layout_version)},
    {"nativeTouchLayout", "()Ljava/lang/String;", reinterpret_cast<void*>(native_touch_layout)},
    {"nativeSetTouchViewport", "(Ljava/lang/String;)V", reinterpret_cast<void*>(native_set_touch_viewport)},
    {"nativeSetTouchPlayer", "(I)V", reinterpret_cast<void*>(native_set_touch_player)},
    {"nativeTouch", "(IIFFJ)V", reinterpret_cast<void*>(native_touch)},
    {"nativeSetTweak", "(Ljava/lang/String;Ljava/lang/String;)V", reinterpret_cast<void*>(native_set_tweak)},
    {"nativeSetMenuOpen", "(Z)V", reinterpret_cast<void*>(native_set_menu_open)},
    {"nativeTextResult", "(Ljava/lang/String;)V", reinterpret_cast<void*>(native_text_result)},
    {"nativeWorkTime", "()J", reinterpret_cast<void*>(native_work_time)},
    {"nativeNetRole", "(I)V", reinterpret_cast<void*>(native_net_role)},
    {"nativeNetLink", "(I)V", reinterpret_cast<void*>(native_net_link)},
    {"nativeNetListens", "()Z", reinterpret_cast<void*>(native_net_listens)},
    {"nativeNetTake", "(I[B)I", reinterpret_cast<void*>(native_net_take)},
    {"nativeNetHeard", "(I[BI)Z", reinterpret_cast<void*>(native_net_heard)},
};

// The bridge class may live under the new or the pre-rename package.
static const char* const kBridgeClasses[] = {
    "com/paradox/launcher/runner/NativePortBridge",
    "com/auroraport/launcher/runner/NativePortBridge",
};

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void*) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    java_vm = vm;
    int registered = 0;
    for (const char* name : kBridgeClasses) {
        jclass cls = env->FindClass(name);
        if (!cls) {
            env->ExceptionClear();
            continue;
        }
        if (env->RegisterNatives(cls, kBridgeMethods, sizeof(kBridgeMethods) / sizeof(kBridgeMethods[0])) != 0) {
            env->ExceptionClear();
            __android_log_print(ANDROID_LOG_ERROR, kTag, "RegisterNatives failed on %s", name);
            env->DeleteLocalRef(cls);
            continue;
        }
        ++registered;
        if (!bridge_class) {
            on_achievement = env->GetStaticMethodID(cls, "onAchievementUnlocked", "(Ljava/lang/String;Ljava/lang/String;I)V");
            if (on_achievement) {
                bridge_class = static_cast<jclass>(env->NewGlobalRef(cls));
                auto find = [&](const char* method, const char* signature) {
                    jmethodID id = env->GetStaticMethodID(cls, method, signature);
                    if (!id) env->ExceptionClear();
                    return id;
                };
                on_text_begin = find("onTextBegin", "(IILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V");
                on_text_cancel = find("onTextCancel", "()V");
                on_setting = find("onSettingReported", "(Ljava/lang/String;Ljava/lang/String;)V");
                on_button_icon = find("onButtonIcon", "(II)[I");
                on_button_name = find("onButtonName", "(I)Ljava/lang/String;");
                on_net_report = find("onNetReport", "(Ljava/lang/String;)V");
                on_loading = find("onLoading", "(ZILjava/lang/String;)V");
            } else {
                env->ExceptionClear();
            }
        }
        env->DeleteLocalRef(cls);
    }
    if (registered == 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "No NativePortBridge class found");
        return JNI_ERR;
    }
    return JNI_VERSION_1_6;
}
