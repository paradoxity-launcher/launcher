// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

import android.view.Surface
import com.paradox.launcher.BuildConfig

/**
 * JNI bridge to `native-host` (`libaurora_port_host.so`, which links `libparadox_core`).
 * The host registers these methods itself in `JNI_OnLoad` (RegisterNatives), so the class can
 * move freely. Reports `isNativeHostLoaded = false` until the ARM64 library is bundled.
 */
object NativePortBridge {

    val isNativeHostLoaded: Boolean = runCatching {
        System.loadLibrary("aurora_port_host")
        // Before anything can be mounted, in both processes. What players get only runs packs signed
        // with the feed key; there is no setting to turn that off. OWN is decided when it is built,
        // and such a build can't be published.
        nativeSetTrust(BuildConfig.FEED_KEY, BuildConfig.DEBUG || BuildConfig.OWN)
        true
    }.getOrDefault(false)

    /** Whose packs may run. The host accepts the first call only. */
    private external fun nativeSetTrust(publisherKey: String, allowUnsigned: Boolean)

    private external fun nativePackCheck(path: String): String?

    private external fun nativePackRoot(path: String): String?
    private external fun nativePackWhole(path: String, part: Int, parts: Int): String?

    private external fun nativePackLook(path: String, into: String): String?

    private external fun nativeSqueeze(data: ByteArray, size: Int, level: Int): ByteArray?
    private external fun nativeExpand(data: ByteArray, from: Int, most: Int): ByteArray?

    private external fun nativeTryDriver(dir: String, lib: String, hooks: String, temp: String, cache: String, seconds: Float): String
    private external fun nativePackCredits(path: String, root: String, into: String): String?

    /** Why the launcher will not run or mount this pack, or "" when it will. Takes milliseconds. */
    fun packRefusal(path: String): String =
        if (isNativeHostLoaded) nativePackCheck(path).orEmpty() else "the launcher's native library is missing"

    /**
     * Reads all of a pack and compares it with what went in. A signature says who made it ([packRefusal]), this says that nothing in the middle
     * is missing, also of a player's own copy, which nobody signs. False also when [told], who hears how far it is, wants to stop.
     */
    fun packWhole(path: String, told: (Float) -> Boolean): Boolean {
        val parts = (java.io.File(path).length() / (64L shl 20) + 1).coerceAtMost(200).toInt()
        return !isNativeHostLoaded || (0 until parts).all { told(it / parts.toFloat()) && nativePackWhole(path, it, parts) == null }
    }

    /** The first [size] bytes, packed with Zstandard. Null when that makes nothing smaller, or there is no native library. */
    fun squeeze(data: ByteArray, size: Int, level: Int): ByteArray? = if (isNativeHostLoaded) nativeSqueeze(data, size, level) else null

    /** What was packed that way and lies behind [from]. Null when it is damaged or longer than [most]. */
    fun expand(data: ByteArray, from: Int, most: Int): ByteArray? = if (isNativeHostLoaded) nativeExpand(data, from, most) else null

    /** Copies the look a pack brings [into] a folder. Null when it lies there, else why not. */
    fun packLook(path: String, into: String): String? =
        if (isNativeHostLoaded) nativePackLook(path, into) else "the launcher's native library is missing"

    /** Compares [data], made of a player's own copy, with what the game in [pack] needs. "=" and its root, or why it doesn't fit. Reads all of it. */
    fun copyCheck(pack: String, data: String): String = if (isNativeHostLoaded) nativeCopyCheck(pack, data) ?: "failed" else "the launcher's native library is missing"

    /** What [theirs], the player's data or a complete game, lacks for the game in [pack]: "=" and a list ([com.paradox.launcher.bring.Lack]), or why nobody can say. */
    fun copyGap(pack: String, theirs: String): String = if (isNativeHostLoaded) nativeCopyGap(pack, theirs) ?: "failed" else "the launcher's native library is missing"

    /** What is printed on a disc image, such as RB9E52. Null: this is no disc image, or a damaged one. */
    fun discId(path: String): String? = if (!isNativeHostLoaded) null else nativeDiscProbe(path)?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }?.optString("game_id")?.takeIf { it.isNotBlank() }

    /** Tries a graphics driver, see driver_try.h. Only in a process that ends afterwards ([com.paradox.launcher.driver.DriverTryService]). */
    fun tryDriver(dir: String, lib: String, hooks: String, temp: String, cache: String, seconds: Float): String =
        if (isNativeHostLoaded) nativeTryDriver(dir, lib, hooks, temp, cache, seconds) else """{"ok":false,"why":"load"}"""

    /** Copies who made what a game is made of [into] a folder. [root]: of a data pack that is on record here, else empty. Null: it is there. */
    fun packCredits(path: String, root: String, into: String): String? =
        if (isNativeHostLoaded) nativePackCredits(path, root, into) else "the launcher's native library is missing"

    /** What identifies a disc data pack built on this device ([com.paradox.launcher.gpack.DataPins]). */
    fun packRoot(path: String): String? = if (isNativeHostLoaded) nativePackRoot(path) else null

    external fun nativeMountAndPrepare(
        archivePath: String,
        gameId: String,
        cowSaveDir: String,
        execCacheDir: String,
        driverName: String,
        driverDir: String,
        driverLib: String,
        hookDir: String,
        tempDir: String,
        shaderCacheDir: String,
        presentMode: String,
        cacheBudgetBytes: Long,
        gpuTurbo: Boolean,
        hudEnabled: Boolean
    ): String

    /** `{game_id,title,revision,disc}` of a disc image, or null when it is not one. */
    external fun nativeDiscProbe(path: String): String?
    external fun nativeCopyCheck(pack: String, data: String): String?
    private external fun nativeCopyGap(pack: String, theirs: String): String?

    /** Builds a game's data pack from a disc image (blocking). null = done, else the error. */
    external fun nativeDiscBuild(disc: String, out: String, specJson: String): String?

    /** [bytes read, bytes total] of the running [nativeDiscBuild]. */
    external fun nativeDiscProgress(): LongArray

    external fun nativeDiscCancel()

    external fun nativeRunPort(libraryPath: String, virtualPath: String, symbol: String): String?

    /** The game that is mounted makes the look of its page [into] a folder (`paradox_port_skin`). Null: done, else why not. Only in a process that ends afterwards. */
    external fun nativeMakeSkin(libraryPath: String, virtualPath: String, symbol: String, into: String): String?

    external fun nativeSetSurface(surface: Surface?)

    external fun nativePresentedFrames(): Long

    external fun nativeHasExitRequest(): Boolean

    external fun nativeSetGamepad(port: Int, axes: Long, controls: Long)

    external fun nativePollVfsStats(): LongArray

    external fun nativeUnmount()

    /** SDK v3: the whole [LaunchConfig] as JSON (mods, layout, tweaks…). Call before mounting. */
    external fun nativeSetLaunchConfig(json: String): Boolean

    /** SDK v3: the player switched to a pad with other labels, or the confirm side changed. */
    external fun nativeSetButtonLayout(layout: Int, confirmSwapped: Boolean)

    /**
     * Adreno GPU turbo on/off (KGSL DCVS off at the top clock / kernel governor). The KGSL
     * setting is device-wide and outlives this process, so the runner turns it off whenever
     * the game leaves the foreground. No-op on non-Adreno devices.
     */
    external fun nativeSetGpuTurbo(turbo: Boolean)

    /** SDK v5: bumps whenever the port sets other touch controls ([nativeTouchLayout]). */
    external fun nativeTouchLayoutVersion(): Long

    /** SDK v5: the port's own touch controls as JSON, or "" for none. */
    external fun nativeTouchLayout(): String

    /** SDK v5: the overlay in dp, "width height top left bottom right" (insets last). */
    external fun nativeSetTouchViewport(viewport: String)

    /** SDK v6: one of the game's own settings changed in the menu over it. */
    external fun nativeSetTweak(key: String, value: String)

    /** A game that draws its touch buttons itself moves them itself, too. It says "0" again when the player is done. */
    fun askToMove() { if (isNativeHostLoaded) runCatching { for (v in listOf("0", "1")) nativeSetTweak(MOVE_TOUCH, v) } }
    private const val MOVE_TOUCH = "touch.edit"
    /** Who plays along from another device, without the @. Blank: nobody. */
    fun playsWith(name: String) = setTweak("net.with", name)
    external fun nativeSetTouchPlayer(player: Int)

    /** SDK v8: one finger on the open screen, for a game that asked for them. */
    external fun nativeTouch(finger: Int, what: Int, x: Float, y: Float, timeNs: Long)
    external fun nativeSetMenuOpen(open: Boolean)
    /** What the player typed for the game; null: cancelled. */
    external fun nativeTextResult(text: String?)
    /** Average nanoseconds the game worked per frame since the last call; 0 when it does not say. */
    external fun nativeWorkTime(): Long

    /** SDK v7: 0 nobody, 1 this game is the real one, 2 the player visits a friend's. */
    external fun nativeNetRole(role: Int)
    external fun nativeNetLink(link: Int)
    external fun nativeNetListens(): Boolean
    external fun nativeNetTake(link: Int, into: ByteArray): Int
    external fun nativeNetHeard(link: Int, from: ByteArray, size: Int): Boolean

    /** A friend on another device (SDK v7). 0 nobody, 1 this game is the real one, 2 a visit. */
    fun netRole(role: Int) { if (isNativeHostLoaded) runCatching { nativeNetRole(role) } }
    /** The game's end of the connection. */
    val net = object : com.paradox.launcher.social.PlayPort {
        override fun listens() = isNativeHostLoaded && runCatching { nativeNetListens() }.getOrDefault(false)
        private var now = 0
        @Synchronized override fun link(number: Int) { now = number; nativeNetLink(number) }
        @Synchronized override fun unlink(number: Int) { if (now == number) { now = 0; nativeNetLink(0) } }
        override fun take(link: Int, into: ByteArray) = nativeNetTake(link, into)
        override fun heard(link: Int, from: ByteArray, size: Int) = nativeNetHeard(link, from, size)
    }

    fun setTweak(key: String, value: String) { if (isNativeHostLoaded) runCatching { nativeSetTweak(key, value) } }
    /** Whose touch buttons are on the screen: 1 or higher, 0 for none. A game reads `touch_player`, and as `touch_in_use` whether they are player 1's: its tips then name them. */
    fun setTouchPlayer(player: Int) { if (isNativeHostLoaded) runCatching { nativeSetTouchPlayer(player) } }
    fun setMenuOpen(open: Boolean) { if (isNativeHostLoaded) runCatching { nativeSetMenuOpen(open) } }
    fun textResult(text: String?) { if (isNativeHostLoaded) runCatching { nativeTextResult(text) } }
    fun workTime(): Long = if (isNativeHostLoaded) runCatching { nativeWorkTime() }.getOrDefault(0L) else 0L

    /** What a finger did where none of the game's buttons lies ([RawTouches]). Android counts the same clock as the game, in ms. */
    fun touch(finger: Int, what: Int, x: Float, y: Float, ms: Long) { if (isNativeHostLoaded) runCatching { nativeTouch(finger, what, x, y, ms * 1_000_000) } }

    fun touchLayoutVersion(): Long =
        if (isNativeHostLoaded) runCatching { nativeTouchLayoutVersion() }.getOrDefault(0L) else 0L

    fun touchLayout(): String =
        if (isNativeHostLoaded) runCatching { nativeTouchLayout() }.getOrDefault("") else ""

    fun setTouchViewport(viewport: String) {
        if (isNativeHostLoaded) runCatching { nativeSetTouchViewport(viewport) }
    }

    fun setGpuTurbo(turbo: Boolean) {
        if (isNativeHostLoaded) runCatching { nativeSetGpuTurbo(turbo) }
    }

    /** Hosts older than SDK v3 lack the new methods; those calls then do nothing. */
    fun setLaunchConfig(json: String): Boolean =
        isNativeHostLoaded && runCatching { nativeSetLaunchConfig(json) }.getOrDefault(false)

    fun setButtonLayout(layout: Int, confirmSwapped: Boolean) {
        if (isNativeHostLoaded) runCatching { nativeSetButtonLayout(layout, confirmSwapped) }
    }

    /** Receives `unlock_achievement` from the port (any thread). */
    @Volatile
    var achievementListener: ((id: String, title: String, points: Int) -> Unit)? = null

    /** What a game may ask the running [PortRunnerActivity] for (SDK v6). Called on the game's threads. */
    interface GameAsks {
        fun text(request: com.paradox.launcher.keyboard.TextRequest)
        fun textCancel()
        fun settingChanged(key: String, value: String)
        fun buttonIcon(bits: Int, height: Int): IntArray?
        fun buttonName(bits: Int): String
        fun netReport(json: String)
        /** SDK v9. [part]: 0 to 1000, or -1. */
        fun loading(on: Boolean, part: Int, words: String)
    }

    @Volatile
    var asks: GameAsks? = null

    // Looked up by name in the native host, like onAchievementUnlocked.

    @JvmStatic
    fun onTextBegin(kind: Int, max: Int, title: String, text: String, hint: String, done: String) {
        val request = GameText.request(kind, max, title, text, hint, done)
        asks?.text(request) ?: textResult(null)
    }

    @JvmStatic fun onTextCancel() { asks?.textCancel() }
    @JvmStatic fun onSettingReported(key: String, value: String) { asks?.settingChanged(key, value) }
    @JvmStatic fun onButtonIcon(bits: Int, height: Int): IntArray? = asks?.buttonIcon(bits, height)
    @JvmStatic fun onButtonName(bits: Int): String = asks?.buttonName(bits).orEmpty()

    @JvmStatic fun onNetReport(json: String) { asks?.netReport(json) }
    @JvmStatic fun onLoading(on: Boolean, part: Int, words: String) { asks?.loading(on, part, words) }

    /** Called by the native host (looked up by name in `JNI_OnLoad`). */
    @JvmStatic
    fun onAchievementUnlocked(id: String, title: String, points: Int) {
        achievementListener?.invoke(id, title, points)
    }
}
