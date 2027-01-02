// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Paradoxity. This file may go into any game for the launcher, whatever its licence is.

#pragma once

/**
 * aurora_port.h — Optional Single-Header C/C++ Port Integration SDK
 * (Paradoxity Launcher; include paradox_port.h for the Paradox* names)
 *
 * Drop this header into any C++ PC game decomp compiled for Android ARM64.
 * Your port works WITHOUT this header (via transparent POSIX/libc VFS hooking),
 * or can #include it to unlock:
 *   - Direct zero-overhead VFS reads (base pack + mods + saves)
 *   - Per-game settings and tweaks from the launcher
 *   - Achievement popups in the launcher overlay
 *   - The player's controller layout (Xbox / PlayStation / Nintendo), live
 *   - The launcher's keyboard, button pictures, and settings that change while the game runs
 *
 * The table only ever grows at the end (SDK v1 -> v2 -> ... -> v9), so a port built against an
 * older header keeps working. Check `sdk_version` before reading a newer field.
 */

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define AURORA_PORT_SDK_VERSION 9

/* Bits of AuroraGamepadState.buttons: the XInput layout, by POSITION. A is the bottom face
 * button on every pad (it is printed "B" on Nintendo pads and "Cross" on PlayStation ones),
 * B the right one, X the left one, Y the top one. See `button_layout` for what is printed. */
#define PARADOX_BTN_DPAD_UP    0x0001u
#define PARADOX_BTN_DPAD_DOWN  0x0002u
#define PARADOX_BTN_DPAD_LEFT  0x0004u
#define PARADOX_BTN_DPAD_RIGHT 0x0008u
#define PARADOX_BTN_START      0x0010u
#define PARADOX_BTN_BACK       0x0020u
#define PARADOX_BTN_LTHUMB     0x0040u
#define PARADOX_BTN_RTHUMB     0x0080u
#define PARADOX_BTN_LB         0x0100u
#define PARADOX_BTN_RB         0x0200u
#define PARADOX_BTN_GUIDE      0x0400u /* reserved: the launcher keeps Home for its guide */
#define PARADOX_BTN_A          0x1000u
#define PARADOX_BTN_B          0x2000u
#define PARADOX_BTN_X          0x4000u
#define PARADOX_BTN_Y          0x8000u

/* Values of AuroraHostApi.button_layout: whose labels are printed on the player's pad. */
#define PARADOX_LAYOUT_XBOX        0
#define PARADOX_LAYOUT_PLAYSTATION 1
#define PARADOX_LAYOUT_NINTENDO    2

/* For button_icon and button_name (SDK v6): the triggers, which are no bits of `buttons`. */
#define PARADOX_BTN_LT         0x10000u
#define PARADOX_BTN_RT         0x20000u

/* What the player may type (ParadoxTextRequest.kind). */
#define PARADOX_TEXT_ANY    0
#define PARADOX_TEXT_NAME   1 /* a-z, A-Z, 0-9 and _ */
#define PARADOX_TEXT_NUMBER 2 /* 0-9 */

/* What text_poll returns. */
#define PARADOX_TEXT_IDLE      0
#define PARADOX_TEXT_OPEN      1
#define PARADOX_TEXT_DONE      2
#define PARADOX_TEXT_CANCELLED 3

/* One line of text the game needs from the player. All strings are UTF-8; NULL is "nothing". */
typedef struct ParadoxTextRequest {
    uint32_t size;       /* sizeof(ParadoxTextRequest) */
    int32_t kind;        /* PARADOX_TEXT_* */
    int32_t max_length;  /* in letters; 0 = 32 */
    const char* title;   /* what it is for: "Hero's name" */
    const char* text;    /* what is there already */
    const char* hint;    /* shown while nothing is typed */
    const char* done;    /* the word on the last key; NULL = "Done" */
} ParadoxTextRequest;

typedef void (*AuroraAchievementCallback)(
    const char* achievement_id,
    const char* title,
    int32_t gamerscore
);

/* Button flags use the XInput layout. Positive stick Y points up. */
typedef struct AuroraGamepadState {
    uint32_t buttons;
    uint8_t left_trigger;
    uint8_t right_trigger;
    int16_t left_x;
    int16_t left_y;
    int16_t right_x;
    int16_t right_y;
    uint8_t connected;
} AuroraGamepadState;

/* Called (on a launcher thread) when the player switches to a pad with other labels, or
 * changes the confirm button. Redraw button prompts; do not block. */
typedef void (*ParadoxLayoutListener)(int32_t button_layout, int32_t confirm_swapped, void* user);

/* What a finger did (ParadoxTouch.what). */
#define PARADOX_TOUCH_DOWN      1
#define PARADOX_TOUCH_MOVED     2
#define PARADOX_TOUCH_UP        3
#define PARADOX_TOUCH_CANCELLED 4   /* taken away: end what it did, but don't count it as a tap */

/* One finger on the part of the screen where none of the port's controls lies (SDK v8). */
typedef struct ParadoxTouch {
    int32_t finger;    /* 0 to 15, its own from DOWN to UP or CANCELLED; the lowest free number */
    int32_t what;      /* PARADOX_TOUCH_* */
    float x, y;        /* dp in the touch viewport, like the numbers of set_touch_layout */
    int64_t time_ns;   /* when the screen saw it, CLOCK_MONOTONIC */
} ParadoxTouch;

typedef struct AuroraHostApi {
    uint32_t sdk_version;
    const char* game_id;
    const char* vfs_root;          /* Virtual mount prefix, e.g. "/game" */
    const char* cow_save_dir;      /* Writable Copy-on-Write save folder */
    const char* shader_cache_dir;  /* Driver-isolated Vulkan shader cache */
    const char* active_driver;     /* e.g. "Turnip 25.1.0" or "System Vulkan" */

    /* Direct Play-From-Archive VFS fast-path (no PLT hook overhead) */
    uint64_t (*vfs_open)(const char* virtual_path, int32_t writable, int32_t truncate);
    ptrdiff_t (*vfs_pread)(uint64_t handle, uint64_t offset, uint8_t* dst, size_t len);
    ptrdiff_t (*vfs_read)(uint64_t handle, uint8_t* dst, size_t len);
    ptrdiff_t (*vfs_write)(uint64_t handle, const uint8_t* src, size_t len);
    int64_t (*vfs_seek)(uint64_t handle, int64_t offset, int32_t whence);
    int32_t (*vfs_close)(uint64_t handle);

    /* A per-game port tweak set in the launcher (Settings -> Launch -> Port tweaks), or
     * `default_value`. The returned string stays valid until the port exits. */
    const char* (*get_tweak)(const char* key, const char* default_value);

    /* Shows an achievement banner in the launcher. */
    void (*unlock_achievement)(const char* id, const char* title, int32_t points);

    /* Directory listing uses the same buffer contract as paradox_vfs_list_dir. */
    int32_t (*vfs_stat)(const char* path, uint64_t* size, int32_t* is_dir);
    ptrdiff_t (*vfs_list_dir)(const char* dir, char* buf, size_t cap);
    /* Returns an acquired Android ANativeWindow. Release it with ANativeWindow_release. */
    void* (*get_native_window)(void);
    int32_t (*poll_gamepad)(int32_t port, AuroraGamepadState* out);
    /* Android's levels, 6 is an error. When the game can't start: log why as an error, then return something other than 0
     * from its entry before the first picture. The player reads "could not start" instead of "closed too early", and the
     * last error is in their report. Begin it with "Not started: " and they read the sentence itself. What follows on a
     * second line is the exact cause, shown small below it. */
    void (*log)(int32_t level, const char* msg);
    void (*report_frame)(void);
    void (*request_exit)(int32_t code);

    /* ---- SDK v3 (Paradoxity Launcher). Only present when sdk_version >= 3. ---- */

    /* PARADOX_LAYOUT_*: the labels printed on the pad the player last used. Updated live. */
    volatile int32_t button_layout;
    /* 1 when the player chose "Confirm: Right (Switch style)": the launcher then swaps A/B and
     * X/Y before your port sees them, so PARADOX_BTN_A is the right button. Updated live. */
    volatile int32_t confirm_swapped;
    /* Registers one listener for layout changes (NULL removes it). */
    void (*set_layout_listener)(ParadoxLayoutListener listener, void* user);
    /* Any launch setting by key, or `default_value`: "button_layout" (xbox / playstation /
     * nintendo), "touch_in_use" ("1" while player 1's touch buttons are on the screen: name those
     * in your tips, not the pad's), "touch_player" (whose touch buttons are on the screen, "0": none.
     * Keep health bars clear of them), "fps_cap", "locale", "display_fit", "tweaks.<key>", "env.<NAME>", "mods.#",
     * "launch_config" (the whole JSON). New settings arrive here without changing this table.
     * The returned string stays valid until the port exits. */
    const char* (*get_setting)(const char* key, const char* default_value);

    /* ---- SDK v4. Only present when sdk_version >= 4. ---- */

    /* PFN_vkGetInstanceProcAddr of the Vulkan driver the player picked for this game (stock,
     * Turnip or another custom driver), or NULL if no Vulkan driver could be opened. Load every
     * Vulkan entry point through it (vkGetInstanceProcAddr(NULL, "vkCreateInstance"), ...).
     * A port that links or dlopens libvulkan.so itself always gets the stock driver, so the
     * driver choice in the launcher would have no effect on it. */
    void* vk_get_instance_proc_addr;

    /* ---- SDK v5. Only present when sdk_version >= 5. ---- */

    /* The port's own on-screen controls for the screen the game shows now. The launcher has none
     * of its own, so without them (NULL or "") there are none. The launcher copies the string,
     * so call it whenever the screen changes (repeating the same string is cheap).
     * Positions are dp in the touch viewport, which get_setting("touch_viewport") reports as
     * "width height top left bottom right" (dp; the last four are the safe-area insets):
     *
     *   { "controls": [ { "x": 700, "y": 380, "w": 88, "h": 64, "bits": 4096,
     *                     "picture": "confirm", "label": "Confirm" }, ...
     *                   { ..., "guide": true } ],             // opens the Paradox guide
     *     "stick": { "x": 32, "y": 300, "w": 112, "h": 112, "knob": 46 },   // optional
     *     "cue":   { "x": 300, "y": 400, "w": 240, "h": 36, "text": "Use Special" },   // optional
     *     "touch": true,                                        // optional, see next_touch (v8)
     *     "own": true }                                         // optional, launcher 0.2 and newer
     *
     * "own": the game draws and moves its buttons itself. The launcher draws nothing for the
     * controls of this layout, it only takes the touch where they are, and uses no places of its
     * own. "Move the touch buttons" in its menu then comes as the setting "touch.edit" with the
     * value "1" (next_setting). Say "0" with report_setting when the player is done.
     *
     * `bits` are PARADOX_BTN_* (as the port will receive them), plus 0x10000 / 0x20000 for a
     * fully pulled left / right trigger. `picture` names a picture of the pack's touch skin;
     * without one the launcher draws a plain button with `label`. The overlay still hides
     * while a real pad is in use and comes back on a touch. */
    void (*set_touch_layout)(const char* json);

    /* ---- SDK v6. Only present when sdk_version >= 6. Every call works from any thread and
     * returns at once, so it can sit in the game's loop. ---- */

    /* 1 while the Paradox menu lies over the game, else 0. Updated live. The game gets no buttons
     * then; pause it if it can be paused. */
    volatile int32_t menu_open;

    /* The launcher's keyboard for one line of text, for controller, touch and real keyboards.
     *
     *   text_begin(&request)     opens it. 0 when it can't: one is open already.
     *   text_poll(buf, sizeof)   once per frame. PARADOX_TEXT_OPEN while the player types, then once
     *                            PARADOX_TEXT_DONE (the text is in buf) or PARADOX_TEXT_CANCELLED
     *                            (keep the old text), then PARADOX_TEXT_IDLE.
     *   text_cancel()            closes it, when the game no longer needs the text.
     *
     * The game gets no buttons while the keyboard is open, nor the press that closed it. */
    int32_t (*text_begin)(const ParadoxTextRequest* request);
    int32_t (*text_poll)(char* out, size_t cap);
    void (*text_cancel)(void);

    /* Settings of port.json with `"live": true` can change while the game runs. Call it once per
     * frame until it returns 0: 1 means that `key` now has `value`. get_tweak answers with the new
     * value too. Without "live" the launcher tells the player that a restart is needed. */
    int32_t (*next_setting)(char* key, size_t key_cap, char* value, size_t value_cap);
    /* The player changed one of these settings in the game's own menu: the launcher shows and keeps
     * the new value. `value` must be one of the setting's own. */
    void (*report_setting)(const char* key, const char* value);

    /* The button as the player knows it, in the signs of the game's look, the same as in the launcher
     * around it. A game without a look gets the launcher's own.
     * `button` is one PARADOX_BTN_* as the game receives it, or several of the D-pad. Writes
     * width x height x 4 bytes (RGBA, not premultiplied) and returns how many that are; with a
     * smaller `cap` it only returns the size. Shoulder buttons are wider than high. 0 = no picture.
     * Ask again after set_layout_listener or a changed button_layout. */
    size_t (*button_icon)(uint32_t button, int32_t height, uint8_t* rgba, size_t cap, int32_t* width);
    /* What is printed on it: "A", "Cross", "ZL". Stays valid until the port exits. */
    const char* (*button_name)(uint32_t button);

    /* How long the last frame took to make, without waiting for the screen or for the frame rate
     * limit. Optional: Android then raises the clocks before the game stutters. */
    void (*report_work)(int64_t nanoseconds);

    /* ---- SDK v7: two players on two devices. Only present when sdk_version >= 7. ----
     * paradox_together.h does the hard part. This is only the way to the other device: whole
     * messages, in order, for as long as a connection lasts. Every call returns at once. A game says
     * that it can do this with "online" in port.json's multiplayer.modes. */

    /* 0: nobody. 1: this game is the real one, and a friend may come in at any time. 2: this player
     * visits a friend's game; already set when the game starts. Never open their own save then for
     * writing, and end the game when it goes back to 0. With "live": true in port.json's multiplayer
     * it changes while the game runs, too: save and close what is open, then go over, and at 0 back
     * to your own menu. "tweaks.net.with" is the friend's name, "player_name" the player's own. */
    volatile int32_t net_role;
    /* The number of the connection, 0 while there is none. Every new one has another number. */
    volatile int32_t net_link;
    /* One message of 1 to 65535 bytes over connection `link`. 0: that connection is gone. */
    int32_t (*net_send)(int32_t link, const uint8_t* data, size_t size);
    /* Bytes that have not left yet. Send big things only while this is small, or presses come late. */
    size_t (*net_waiting)(void);
    /* The next message of connection `link`, 0: none. Call it at least once per second, also while
     * the game is paused and while net_role and net_link are 0 (with link 0): the launcher offers
     * friends a place, and connects them, only once the game listens. */
    size_t (*net_poll)(int32_t link, uint8_t* out, size_t cap);
    /* What goes on, for the player, whenever it changes:
     * {"state": "alone|joining|catching|together|waiting|away|ended", "percent": 0-100,
     *  "why": "|left|version|different|broken|refused|gone|self|removed", "reason": <the game's own number>,
     *  "ms": <there and back>, "watching": true while only the host decides here,
     *  "screen": "level|menu|movie|loading|page"}
     * "page": nothing is chosen there, the only way is on (results, or everybody has fallen). The
     * launcher writes nothing over it. A player who dies is still "together": they watch, and come
     * back by the game's own rule. */
    void (*net_report)(const char* json);

    /* ---- SDK v8: the fingers themselves. Only present when sdk_version >= 8. ----
     * For more than buttons: looking around, tapping things in the picture, gestures. Ask for it
     * with "touch": true in set_touch_layout, on each screen of the game that wants it.
     *
     * Call it once per frame until it returns 0; 1 means that `out` was filled. A finger that lands
     * on one of the layout's controls never shows up here. Every other one does, from DOWN until it
     * lifts, also while it is over a control or after another layout with "touch": true. Several
     * moves of a finger since the last frame come as one, with its newest place.
     *
     * Nothing comes while the Paradox menu or the keyboard is open. When one of them opens, another
     * app comes to the front or a layout without "touch": true arrives, every finger on the screen
     * ends with CANCELLED, and has to lift before it counts again. */
    int32_t (*next_touch)(ParadoxTouch* out);

    /* ---- SDK v9: long loads. Only present when sdk_version >= 9. ----
     * While the game has nothing to show, the launcher can: its loading picture lies over the game,
     * in the look of the game, and a bar moves although the game itself is busy. Meant for anything
     * that takes longer than about three seconds, like opening a world.
     *
     * loading 1 brings the picture, 0 takes it away. `part`: how far it is, 0 to 1000, or -1 when
     * nobody can say: then the bar follows the time the same `words` took the last time. `words`:
     * one short line in plain language ("Opening your world"), or null.
     *
     * At the start the picture is there anyway, until the first report_frame. A port that has loading
     * pages of its own after that calls this with 1 before its first frame, and with 0 when the first
     * screen is there that somebody can use. Also on a page that says why it can't go on!
     *
     * Meanwhile no finger and no button reaches the game, and the player can leave. Call it from any
     * thread, as often as you like: only a change costs something. */
    void (*report_loading)(int32_t loading, int32_t part, const char* words);
} AuroraHostApi;

/**
 * Optional entry symbol exported by your C++ port `libgame.so`.
 * If exported, the runner calls `paradox_port_bind(api)` (or, for older ports,
 * `aurora_port_bind(api)`) immediately before invoking `SDL_main` / `android_main`.
 */
typedef void (*AuroraPortBindFn)(const AuroraHostApi* api);

/**
 * Optional: the look of the game's page in the launcher, made on the player's device out of the player's
 * own copy (the kit's docs/SKINS.md). For games whose art must not travel with the pack. Export
 * `paradox_port_skin` and say `"makes_skin": true` in port.json.
 *
 * The launcher calls it once for each version of the game, after `paradox_port_bind`, in a process of its
 * own and in the background. The game is not started: there is no window, and the save folder is an empty
 * one. Write the finished look into `folder`, `skin.json` last, and return 0. Anything else means that
 * there is none, and the page keeps the launcher's own look. `percent` says how far it is, 0 to 100.
 *
 * It has 60 seconds. When the player starts a game meanwhile, the process is ended and it is called again
 * later: write nowhere else. Pictures are png, webp or jpg, letters ttf, otf or woff, sounds wav, ogg or
 * mp3. The music may be a wav, however long: the launcher packs it.
 */
typedef int32_t (*ParadoxPortSkinFn)(const char* folder, void (*percent)(int32_t percent));

#ifdef __cplusplus
}
#endif
