// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.model

import android.view.KeyEvent
import com.paradox.launcher.hardware.DeviceTier
import com.paradox.launcher.hardware.GpuClass
import com.paradox.launcher.hardware.GpuKind
import com.paradox.launcher.play.PlayRecord
import java.util.Locale

enum class ButtonGlyphStyle(val label: String) {
    XBOX("Xbox"),
    NINTENDO("Nintendo"),
    PLAYSTATION("PlayStation");

    /**
     * The layout decides which button confirms: the one printed with this layout's Confirm label
     * (A on Xbox and Nintendo, ✕ on PlayStation). Xbox and PlayStation print it at the bottom;
     * Nintendo prints A on the right, so Confirm sits on the right there.
     */
    val confirmOnRight: Boolean get() = this == NINTENDO

    /**
     * Android face key codes describe *positions* (`BUTTON_A` = bottom), once a pad that sends
     * them by label has been made positional. The launcher treats `BUTTON_A` as Confirm, so on a
     * layout with [confirmOnRight] A/B and X/Y trade places.
     */
    fun launcherKeyCode(keyCode: Int, swapConfirm: Boolean = false): Int = if (swapConfirm) swapFace(keyCode) else keyCode

    companion object {
        fun swapFace(keyCode: Int): Int = when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_BUTTON_B
            KeyEvent.KEYCODE_BUTTON_B -> KeyEvent.KEYCODE_BUTTON_A
            KeyEvent.KEYCODE_BUTTON_X -> KeyEvent.KEYCODE_BUTTON_Y
            KeyEvent.KEYCODE_BUTTON_Y -> KeyEvent.KEYCODE_BUTTON_X
            else -> keyCode
        }
    }
}

/**
 * Legacy (read from old prefs and profiles, ignored): which button confirmed on a Nintendo pad.
 * The layout decides it now, see [ButtonGlyphStyle.confirmOnRight].
 */
enum class ConfirmButton(val label: String) {
    BOTTOM("Bottom (B)"),
    RIGHT("Right (A, Switch style)")
}

/** Colour presets for the filled Nintendo glyphs. */
enum class NintendoColors(val label: String) {
    BIT16("16-bit"),
    SNES_US("SNES US"),
    SWITCH("Switch")
}

/**
 * Power mode, per game (inherits the global default). It folds three older knobs into one:
 * sustained-performance clocks, the ADPF hint session and the Adreno GPU turbo hint.
 * Declared low → high so the settings list reads in that order; stored by name.
 */
enum class PowerProfile(val label: String, val summary: String) {
    BATTERY_SAVER("Battery saver", "Steady, lower clocks and a power-efficiency hint. Longest battery life."),
    BALANCED("Balanced", "Steady clocks with ADPF frame pacing. Smooth without heating up."),
    PERFORMANCE("Full speed", "Peak clocks, ADPF and GPU turbo (Adreno GPUs, any driver). Runs hotter.");

    /** window.setSustainedPerformanceMode */
    val sustained: Boolean get() = this != PERFORMANCE
    /** PerformanceHintManager session */
    val adpf: Boolean get() = true
    /**
     * Adreno GPU turbo: KGSL governor off at the top clock while the game is in front (any Adreno
     * driver). Every other mode turns the governor back on at launch (native-host gpu_power.cpp).
     */
    val gpuTurbo: Boolean get() = this == PERFORMANCE
    /** PerformanceHintManager.Session.setPreferPowerEfficiency (API 35+) */
    val preferEfficiency: Boolean get() = this == BATTERY_SAVER
}

/** Launcher animations. Auto picks Off on low-tier devices. */
enum class UiMotion(val label: String) { AUTO("Auto"), FULL("Full"), OFF("Off") }

enum class LibraryFilter(val label: String) {
    ALL("All"),
    FAVORITES("Favorites"),
    RECENT("Recent")
}

enum class LibrarySort(val label: String) {
    TITLE("A–Z"),
    LAST_PLAYED("Last played"),
    PLAYTIME("Most played")
}

/**
 * One choice of a port setting. Costs are 0 (none) to 3 (high), from the pack's optional
 * `impact` object, e.g. `{"gpu": "high", "battery": "med"}`.
 */
data class PortSettingOption(
    val value: String,
    val label: String,
    val gpu: Int = 0,
    val cpu: Int = 0,
    val battery: Int = 0,
    val ram: Int = 0,
    /** Two to five words under the choice. */
    val text: String = ""
)

/**
 * port.json `number`: the game takes any number here, not only the listed choices. The player sees
 * value x [per] (render scale 2 is 960p with per 480), in steps of [step]; [lo] to [hi] is the usual
 * range, not a limit.
 */
data class PortNumber(val unit: String, val step: Int, val lo: Int, val hi: Int, val per: Double = 1.0) {
    fun shown(value: String): Int? = value.toDoubleOrNull()?.let { Math.round(it * per).toInt() }
    fun value(shown: Int): String {
        val v = shown / per
        return if (v == Math.rint(v)) v.toLong().toString() else "%.4f".format(java.util.Locale.US, v).trimEnd('0')
    }
}

/**
 * A setting the port declares in port.json `settings` (key, label, group, desc, default, options).
 * The chosen value travels in the profile's port tweaks; the port reads it as `tweaks.<key>`.
 */
data class PortSetting(
    val key: String,
    val label: String,
    val group: String,
    val desc: String,
    val default: String,
    val options: List<PortSettingOption>,
    /** Optional: which section it belongs in, what it means in this game, and how its number works. */
    val section: String = "",
    val note: String = "",
    val number: PortNumber? = null,
    /** The game takes a new value while it runs (SDK v6). */
    val live: Boolean = false
)

/**
 * One graphics preset of port.json `tuning.presets` (best first). The launcher picks the best
 * one this phone meets (min_gpu / min_cpu against [com.paradox.launcher.hardware.DeviceProfile])
 * and, after the game's benchmark (`tuning.benchmark`), the one measured to hold full speed.
 * Its settings become the defaults of the port options; options the player set still win.
 */
data class TuningPreset(
    val id: String,
    val label: String,
    val minGpu: Int,
    val minCpu: Int,
    val settings: Map<String, String>
)

/** Optional `multiplayer` block of a game's port.json. */
data class MultiplayerInfo(
    val maxPlayers: Int, val modes: List<String>,
    /** The running game goes to a friend and comes back by itself. Others start again for it. */
    val live: Boolean = false
) {
    /** On one device, each with a controller. */
    val local get() = LOCAL in modes
    /** From different devices: only then can friends join. */
    val online get() = modes.isEmpty() || modes.any { it != LOCAL }
    /** How many, and where from. */
    val line get() = label + when { local && online -> ", here or online"; local -> " on one device"; else -> " online" }
    val label get() = if (maxPlayers == 2) "2 players" else "2 to $maxPlayers players"

    companion object { const val LOCAL = "local" }
}

enum class GpackProfileKind(val id: Int, val label: String) {
    LOSSLESS(0, "Lossless"),
    HANDHELD(1, "Handheld Sweet-Spot"),
    ULTRA(2, "Ultra-Tiny");

    companion object {
        fun fromId(id: Int): GpackProfileKind = entries.firstOrNull { it.id == id } ?: HANDHELD
    }
}

enum class PresentMode(val envValue: String, val label: String) {
    FIFO("fifo", "VSync"),
    MAILBOX("mailbox", "Low latency"),
    IMMEDIATE("immediate", "Uncapped")
}

data class GpuDriverEntry(
    val id: String,
    val name: String,
    val version: String,
    val vendor: String,
    val libraryName: String,
    val extractedDir: String,
    val requiresAdreno: Boolean,
    val isStock: Boolean = false,
    /** A file the player added. */
    val own: Boolean = false
)

data class AchievementItem(
    val id: String,
    val title: String,
    val description: String,
    val gamerscore: Int,
    /** Hidden ones show only that there is one, until they are unlocked. */
    val hidden: Boolean = false,
    /** The name of a pixel icon ([com.paradox.launcher.ui.components.AchievementIcon]), or blank. */
    val icon: String = "",
    val unlockedAtMs: Long = 0L
) {
    val unlocked: Boolean get() = unlockedAtMs > 0L
    val secret: Boolean get() = hidden && !unlocked
}

/** The buttons drawn on the screen for players without a controller. */
enum class TouchMode(val label: String) { AUTO("Auto"), ON("On"), OFF("Off") }

/** How the game surface fills the screen. */
enum class DisplayFit(val label: String) { FIT("Whole picture"), STRETCH("Fill screen"), INTEGER("Sharp pixels") }

/**
 * Effective per-game settings. Every field is either inherited from the global defaults or
 * overridden for this game; [overrides] names the overridden keys (see [ProfileKeys]).
 */
data class GameProfile(
    val driverId: String = "global",
    val resolutionScale: Float = 1.0f,
    val fpsCap: Int = 60,
    val presentMode: PresentMode = PresentMode.MAILBOX,
    val gpuTurbo: Boolean = false,
    val showPerfHud: Boolean = false,
    val adpfEnabled: Boolean = true,
    val customEnvVars: Map<String, String> = emptyMap(),
    val portTweaks: Map<String, String> = emptyMap(),
    /** null = follow the controller (Auto). */
    val buttonLayout: ButtonGlyphStyle? = null,
    /** Legacy, kept so old profiles load; the layout decides Confirm. */
    val confirmButton: ConfirmButton = ConfirmButton.BOTTOM,
    val stickDeadzone: Float = 0.15f,
    val displayFit: DisplayFit = DisplayFit.FIT,
    val touchMode: TouchMode = TouchMode.AUTO,
    /** Folds sustained clocks, ADPF and GPU turbo into one choice (see [PowerProfile]). */
    val powerMode: PowerProfile = PowerProfile.BALANCED,
    val overrides: Set<String> = emptySet()
)

object ProfileKeys {
    const val DRIVER = "driverId"
    const val SCALE = "resolutionScale"
    const val FPS = "fpsCap"
    const val PRESENT = "presentMode"
    /** Legacy: derived from [POWER] at launch; old overrides migrate to Performance. */
    const val TURBO = "gpuTurbo"
    const val HUD = "showPerfHud"
    /** Legacy: derived from [POWER] at launch. */
    const val ADPF = "adpfEnabled"
    const val ENV = "customEnvVars"
    const val TWEAKS = "portTweaks"
    const val LAYOUT = "buttonLayout"
    const val CONFIRM = "confirmButton"
    const val DEADZONE = "stickDeadzone"
    const val FIT = "displayFit"
    const val POWER = "powerMode"
    const val TOUCH = "touchButtons"
    val all = listOf(DRIVER, SCALE, FPS, PRESENT, TURBO, HUD, ADPF, ENV, TWEAKS, LAYOUT, CONFIRM, DEADZONE, FIT, POWER, TOUCH)
}

/** The pack that brings the look of a game: a look file, or the game itself. [build]: which version of it. */
data class LookSource(val pack: String, val build: String)

/**
 * Who made what a game is made of lies in [pack], in the version [build]. [data]: that is the pack made from the player's own copy. "500 [many]",
 * "1 [one]", and [why] none of it can be turned off.
 */
data class CreditsSource(val pack: String, val build: String, val data: Boolean, val one: String, val many: String, val why: String)

/** A mod attached to one game (Phase 3 mounts these as VFS layers). */
data class ModEntry(
    val id: String,
    val name: String,
    val version: String,
    val author: String,
    val path: String,
    val enabled: Boolean,
    val fileCount: Int = 0,
    val sizeBytes: Long = 0L,
    val files: List<String> = emptyList(),
    val isGlyphPack: Boolean = false,
    /** Glyph packs: the layout whose button art they carry (xbox / playstation / nintendo). */
    val glyphLayout: String? = null,
    /** The id of the game it was made for. Empty: it doesn't say. See `gpack/ModHome`. */
    val target: String = ""
)

/** Which file of a game is damaged: its own, or the big one made of the player's disc or copy. */
enum class Broken { NOTHING, GAME, DATA }

data class GameEntry(
    val id: String,
    val title: String,
    val subtitle: String,
    val engine: String,
    val graphicsApi: String,
    val entryLib: String,
    val entrySymbol: String,
    val recommendedDriver: String,
    val archivePath: String?,
    val archiveProfile: GpackProfileKind,
    val originalRawBytes: Long,
    val packedBytes: Long,
    val dedupSavedBytes: Long,
    val transcodeSavedBytes: Long,
    val fileCount: Int,
    val uniqueChunks: Int,
    val synopsis: String,
    val developer: String,
    val releaseYear: Int,
    val playtimeMinutes: Int,
    val lastPlayedEpochMs: Long,
    val isFavorite: Boolean,
    val isDemoEntry: Boolean,
    val coverPrimaryColor: Long,
    val coverSecondaryColor: Long,
    val coverImagePath: String? = null,
    val fanartImagePath: String? = null,
    val achievements: List<AchievementItem> = emptyList(),
    val profile: GameProfile = GameProfile(),
    val mods: List<ModEntry> = emptyList(),
    /** Progress beside the pack (0–100), shown as a ring when Developer is on. */
    val decompPercent: Float? = null,
    /** The size the game was made for (QuickMeta `native_width/height`); Fit and Integer use it. */
    val nativeWidth: Int = 1280,
    val nativeHeight: Int = 720,
    /** From port.json `multiplayer`; null for single-player games. */
    val multiplayer: MultiplayerInfo? = null,
    /** From port.json `settings`: the port's own options, shown on the game page. */
    val portSettings: List<PortSetting> = emptyList(),
    /** From port.json `tuning`: graphics presets, best first, and whether the port has a benchmark. */
    val tuningPresets: List<TuningPreset> = emptyList(),
    val hasBenchmark: Boolean = false,
    /** port.json `touch_skin`: what lies where on the pack's `touch` art sheet, as JSON. The game reads the sheet out of its pack itself. */
    val touchSkin: String = "",
    /** port.json `version` as packed (shown on the game page and in updates). */
    val version: String = "",
    /** The pack's content hash (QuickMeta `content_hash`): which build is installed. */
    val build: String = "",
    /** Where the look of its menu can come from, the best first. After [com.paradox.launcher.skin.LookFiles] only the one it wears. Empty: the launcher wears its own. */
    val looks: List<LookSource> = emptyList(),
    /** port.json `makes_skin`: it makes the look of its page itself, on this device, out of the player's own copy ([com.paradox.launcher.skin.MadeLooks]). */
    val makesSkin: Boolean = false,
    /** port.json `group` / `variant`: versions of one game share a group, so they make one cover
     *  and one hub; the variant is the version's name in the hub's ▾ list (e.g. "Wii (Beta)"). */
    val group: String = "",
    val variant: String = "",
    /** Listed by the update feed but not installed: a pale cover whose hub offers Download. */
    val remote: Boolean = false,
    /** The games list only announces it. It is [remote], and nothing can be loaded yet. */
    val soon: Boolean = false,
    /** The game's own colour (`touch_accent`), for its page and its cover while there is no picture. 0: it has none. */
    val colour: Int = 0,
    /** port.json `requires_disc` (JSON): the game's files come from the player's own disc image. */
    val requiresDisc: String = "",
    /** `requires_copy` of the pack: the game is made of the player's own copy, gathered on a PC (the kit's docs/GAME.md). */
    val requiresCopy: String = "",
    /** `cloud` of the pack: "off" when its saves are too big for that, or `"off": true` beside the folder with the small ones for the backups on the device (the kit's docs/GAME.md). */
    val cloud: String = "",
    /** From port.json `needs`: the memory of a device the game was made for, and the room it takes to unpack itself. 0: it says nothing. */
    val needsMemoryGb: Int = 0,
    /** How long its first start takes, in seconds. 0: nobody said. */
    val startSeconds: Int = 0,
    val needsRoomMb: Int = 0,
    /** `needs.less_memory`: it uses less when it is told that the memory ran out before (the value `memory_ends`). */
    val lessMemory: Boolean = false,
    /** There is a file with that copy, and nobody has compared it with this version of the game yet. */
    val copyUnsure: Boolean = false,
    /** There is disc data, but it isn't what this device made of a disc: it came from another one, or it was changed. */
    val discUnsure: Boolean = false,
    /** `<pack>.data.paradox` next to the pack: the disc files, built on this device. */
    val dataPackPath: String? = null,
    /** [dataPackPath] was built by an older launcher: packing it again makes it a good deal smaller. */
    val dataPackOld: Boolean = false,
    /** One of its files was read to the end, and something in it is damaged ([com.paradox.launcher.gpack.WholeFiles]). */
    val broken: Broken = Broken.NOTHING,
    /** Why this launcher will not start the pack (not signed by its publisher, or changed). Blank = fine. */
    val refusal: String = "",
    /** The game's name as a picture with a clear background (art slot `logo`, or `<pack>_logo.png`). */
    val logoImagePath: String? = null,
    /** The cover's own width / height, so the shelf shows all of it. */
    val coverRatio: Float = 2f / 3f,
    /** What playing it left behind: measured speed, the settings that work. */
    val play: PlayRecord = PlayRecord(),
    /** Who made what the game is made of (`port.json` `credits`). */
    val credits: CreditsSource? = null
) {
    /** It draws with Vulkan, so the graphics driver makes a difference. Not said: it does, like nearly all. */
    val usesDriver: Boolean get() = graphicsApi.isBlank() || graphicsApi.contains("vulkan", true)

    /** Local preservation packs intentionally have no native entry point. */
    val archiveOnly: Boolean get() = !remote && entryLib.isBlank() && entrySymbol.isBlank()

    /** A code-only pack whose disc data is not built yet: its hub offers Add disc. */
    val needsDisc: Boolean get() = !remote && requiresDisc.isNotBlank() && (dataPackPath == null || discUnsure || broken == Broken.DATA)
    val needsCopy: Boolean get() = !remote && requiresCopy.isNotBlank() && (dataPackPath == null || copyUnsure || broken == Broken.DATA)
    /** What the download alone is not enough for, in a sentence. Empty: it is. */
    val alsoNeeds: String get() = when {
        requiresDisc.isNotBlank() -> "It also needs your own disc image, once."
        requiresCopy.isNotBlank() -> "It also needs your own $copyName from a PC, once."
        else -> ""
    }
    /** Everything is in its one file, and nobody has to bring a disc or a copy for it. */
    val whole: Boolean get() = !remote && !soon && requiresDisc.isBlank() && requiresCopy.isBlank()
    /** What joins it from the player's own disc or copy. What lies beside a [whole] game is left over from another version of it. */
    val ownData: String? get() = dataPackPath.takeIf { !whole }
    /** Nothing speaks against starting its file. What it still needs is another question. */
    val sound: Boolean get() = refusal.isBlank() && !archiveOnly
    /** Its saves are too big for the cloud. */
    val cloudOff: Boolean by lazy { cloud == "off" || cloud.startsWith("{") && runCatching { org.json.JSONObject(cloud).optBoolean("off") }.getOrDefault(false) }
    /** What of its saves goes to the cloud. Null: all of them. */
    val cloudIn: com.paradox.launcher.saves.SaveScope? get() = com.paradox.launcher.saves.SaveScope.of(cloud)
    /** What the player should know about that, in the game's words. */
    val cloudNote: String get() = if (!cloud.startsWith("{")) "" else runCatching { org.json.JSONObject(cloud).optString("note") }.getOrDefault("")
    /** The hash of the list a copy has to fit. */
    val copyList: String get() = runCatching { org.json.JSONObject(requiresCopy).optString("of") }.getOrDefault("")
    /** It needs the same copy as [other], or one that the launcher makes out of that ([com.paradox.launcher.bring.MakersFiles]). Not every word about it has to be the same. */
    fun sameCopy(other: GameEntry): Boolean = if (requiresCopy.isBlank() || other.requiresCopy.isBlank()) requiresCopy.isBlank() == other.requiresCopy.isBlank()
        else copyList == other.copyList && copyName == other.copyName || runCatching { org.json.JSONObject(requiresCopy).getJSONObject("follows").has(other.copyName) }.getOrDefault(false)
    /** "Islands 1.4": the copy it needs. */
    val copyName: String get() = runCatching { org.json.JSONObject(requiresCopy).optString("title") }.getOrDefault("").ifBlank { title }

    /** The shelf / hub key: versions of one game share it. */
    val groupKey: String get() = group.ifBlank { id }

    /** Which version of its look belongs to it. */
    val wears: String get() = looks.firstOrNull()?.build ?: build
    val activeMods: List<ModEntry> get() = mods.filter { it.enabled && !it.isGlyphPack }

}

data class HardwareCapabilities(
    val gpuVendor: String,
    val gpuRenderer: String,
    val gpuFamily: String,
    val totalRamGb: Double,
    val ramTierLabel: String,
    val autoVfsCacheMb: Int,
    val displayResolution: String,
    val maxRefreshHz: Int,
    val internalFreeBytes: Long,
    val internalTotalBytes: Long,
    val externalSdFreeBytes: Long?,
    val externalSdTotalBytes: Long?,
    val externalSdPath: String?,
    val supportsAdpf: Boolean,
    val batteryPercent: Int,
    val isCharging: Boolean,
    val androidApiLevel: Int,
    /** GPU family, chip and CPU facts the device tier is computed from. */
    val gpuKind: GpuKind = GpuKind.OTHER,
    val gpuClass: GpuClass = GpuClass.MAINSTREAM,
    val socLabel: String = "",
    val cpuCores: Int = Runtime.getRuntime().availableProcessors(),
    val cpuMaxGhz: Double? = null,
    val vulkanVersion: String = "Unknown",
    val lowRamDevice: Boolean = false,
    val detectedTier: DeviceTier = DeviceTier.MID
)

data class LauncherSettings(
    val globalDriverId: String = "stock_vulkan",
    /** Effective glyph style. When [glyphAuto] is on, the ViewModel keeps it in sync with the controller in use. */
    val glyphStyle: ButtonGlyphStyle = ButtonGlyphStyle.XBOX,
    val glyphAuto: Boolean = true,
    /** Legacy, ignored: the layout decides Confirm ([ButtonGlyphStyle.confirmOnRight]). */
    val confirmButton: ConfirmButton = ConfirmButton.BOTTOM,
    val nintendoColors: NintendoColors = NintendoColors.BIT16,
    val oledPureBlack: Boolean = false,
    val uiSoundsEnabled: Boolean = true,
    /** Save each game session's log for a debug report (Advanced). */
    val debugLog: Boolean = false,
    val vfsCacheBudgetMb: Int = 0, // 0 = Auto (determined by HardwareCapabilityEngine)
    val contentPaths: List<String> = emptyList(),
    val motion: UiMotion = UiMotion.AUTO,
    /** null = use the detected tier. */
    val deviceClass: DeviceTier? = null,
    val repeatInitialMs: Int = 290,
    val developerBridge: Boolean = false,
    /** Shows the rows only people who make games need (Advanced). */
    val developerOptions: Boolean = false,
    val showDemoEntries: Boolean = true,
    /** Folders the user added with the system folder picker (persisted). */
    val extraContentPaths: List<String> = emptyList(),
    /** Look for game updates when the launcher starts (at most every 6 hours). */
    val autoUpdateCheck: Boolean = true,
    /** Small updates of installed games load by themselves ([com.paradox.launcher.update.AutoUpdate]). */
    val autoUpdateGames: Boolean = true,
    /** A pack that arrives somewhere on this device comes into the library by itself ([com.paradox.launcher.bring.Arrivals]). */
    val takeArrivals: Boolean = true,
    /** Defaults every game inherits unless it overrides a key. */
    val globalProfile: GameProfile = GameProfile(),
    /** The title music of the game somebody stays on. Never without [uiSoundsEnabled]. */
    val titleMusic: Boolean = true,
    /** Buttons, frames, letters and sounds come from the game in front. */
    val dress: Boolean = true,
    /** A short tick in the hand for a step and a press. */
    val ticks: Boolean = true
) {
    /** True when the launcher should exchange A/B and X/Y (Nintendo: A, on the right, confirms). */
    val swapConfirm: Boolean get() = glyphStyle.confirmOnRight
}

fun formatByteSize(bytes: Long): String {
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    val b = bytes.toDouble()
    return when {
        // A number stays with its unit.
        b >= gb -> String.format(Locale.US, "%.2f\u00a0GB", b / gb)
        b >= mb -> String.format(Locale.US, "%.0f\u00a0MB", b / mb)
        b >= kb -> String.format(Locale.US, "%.1f\u00a0KB", b / kb)
        else -> "$bytes\u00a0B"
    }
}
