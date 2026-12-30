// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.settings

import com.paradox.launcher.hardware.DeviceTier
import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.model.DisplayFit
import com.paradox.launcher.model.GameProfile
import com.paradox.launcher.model.GpuDriverEntry
import com.paradox.launcher.model.PortSetting
import com.paradox.launcher.model.PortSettingOption
import com.paradox.launcher.model.PowerProfile
import com.paradox.launcher.model.ProfileKeys
import com.paradox.launcher.model.TouchMode

/** How much a choice costs. NONE draws no meter. */
enum class Level(val label: String, val bars: Int) { NONE("None", 0), LOW("Low", 1), MED("Medium", 2), HIGH("High", 3) }

data class Impact(
    val cpu: Level = Level.NONE,
    val gpu: Level = Level.NONE,
    val battery: Level = Level.NONE,
    val ram: Level = Level.NONE
) {
    val isNone: Boolean get() = cpu == Level.NONE && gpu == Level.NONE && battery == Level.NONE && ram == Level.NONE

    companion object {
        val NONE = Impact()
    }
}

/** What the catalog needs to know about the device. */
data class DeviceContext(
    val tier: DeviceTier,
    val maxRefreshHz: Int,
    val ramGb: Double,
    val gpuLabel: String,
    /** The screen in landscape, in pixels. */
    val screenW: Int = 1920,
    val screenH: Int = 1080
)

/** [text]: two to five words about the choice, shown in the list. */
data class Option(val label: String, val value: Any?, val impact: Impact = Impact.NONE, val text: String = "",
    /** The player goes over it in the list: a sound lets itself be heard. */
    val reached: (() -> Unit)? = null,
    /** The buttons of this controller stand beside it. */
    val pad: ButtonGlyphStyle? = null)

/** How a stored value turns into the number the player types, and back. */
class NumberDef(
    val unit: String, val lo: Int, val hi: Int, val step: Int,
    val read: (Any?) -> Int,
    val write: (Int) -> Any,
    val fix: (Int) -> Int,
    val note: (Int) -> String? = { null },
    val impact: (Int) -> Impact = { Impact.NONE }
)

/** One tap for the launcher's own picture and power settings. */
data class QuickPreset(val id: String, val label: String, val text: String, val values: Map<String, Any>)

enum class Scope { GLOBAL, GAME }

/** One profile-backed setting that exists for both the global defaults and each game. */
data class ProfileDef(
    val key: String,
    val label: String,
    val section: SectionId,
    val desc: String,
    val options: (DeviceContext, List<GpuDriverEntry>, Scope) -> List<Option>,
    val recommended: (DeviceContext) -> Any? = { null },
    val number: ((DeviceContext) -> NumberDef)? = null
)

enum class SectionId(val label: String) {
    FRIENDS("Friends"),
    YOU("You"),
    PLAY("Play"),
    PICTURE("Picture"),
    PERFORMANCE("Performance"),
    GRAPHICS("Graphics"),
    CONTROLS("Controls"),
    SOUND("Sound"),
    GAME("Game"),
    LIBRARY("Library"),
    UPDATES("Updates"),
    DRIVERS("GPU drivers"),
    LOOK("Look & sound"),
    SAVES("Saves"),
    ADVANCED("Advanced"),
    MODS("Mods"),
    INFO("Info"),
    ABOUT("About"),
    /** Who made what the game is made of. It has cards instead of lines. */
    CREDITS("Mods")
}

/**
 * The single source of setting definitions. The Settings tab (global defaults) and every game
 * page read these same defs, so value lists and wording can never drift apart again.
 */
object SettingsCatalog {

    /** One control for the icons and Confirm: the button printed with the layout's Confirm label confirms. */
    const val LAYOUT_DESC = "Sets the button icons and which button confirms. Auto follows the controller you use."

    private fun lvl(cost: Float): Level = when {
        cost <= 0f -> Level.NONE
        cost < 0.6f -> Level.LOW
        cost < 1.05f -> Level.MED
        else -> Level.HIGH
    }

    private fun tierFactor(t: DeviceTier) = when (t) {
        DeviceTier.LOW -> 1.6f
        DeviceTier.MID -> 1.0f
        DeviceTier.HIGH -> 0.6f
    }

    private fun down(l: Level): Level = if (l.ordinal > 1) Level.entries[l.ordinal - 1] else l

    fun fpsImpact(fps: Int, tier: DeviceTier): Impact {
        val l = lvl(fps / 60f * tierFactor(tier))
        return Impact(cpu = l, gpu = l, battery = l)
    }

    fun scaleImpact(scale: Float, tier: DeviceTier): Impact {
        val gpu = lvl(scale * scale * tierFactor(tier) / 0.9f)
        return Impact(gpu = gpu, battery = down(gpu))
    }

    fun powerImpact(p: PowerProfile): Impact = when (p) {
        PowerProfile.BATTERY_SAVER -> Impact(Level.LOW, Level.LOW, Level.LOW)
        PowerProfile.BALANCED -> Impact(Level.MED, Level.MED, Level.MED)
        PowerProfile.PERFORMANCE -> Impact(Level.HIGH, Level.HIGH, Level.HIGH)
    }

    fun cacheImpact(mb: Int, ramGb: Double): Impact {
        if (mb <= 0) return Impact(ram = Level.LOW)
        val share = mb / (ramGb * 1024.0)
        return Impact(ram = when {
            share < 0.02 -> Level.LOW
            share < 0.05 -> Level.MED
            else -> Level.HIGH
        })
    }

    /** Frame caps the display can actually show evenly. */
    fun fpsOptions(maxHz: Int): List<Int> = buildList {
        add(30)
        if (maxHz >= 120 && maxHz % 40 == 0) add(40)
        if (maxHz >= 90 && maxHz % 45 == 0) add(45)
        add(60)
        if (maxHz >= 90) add(90)
        if (maxHz >= 120) add(120)
    }

    val SCALES = listOf(0.5f, 0.65f, 0.75f, 0.85f, 1.0f)
    val DEADZONES = listOf(0.10f, 0.15f, 0.20f, 0.25f, 0.30f)
    val CACHE_MB = listOf(0, 64, 128, 256, 512)

    fun cacheNumber(auto: Int, ramGb: Double): NumberDef {
        val most = (ramGb * 1024 / 4).toInt().coerceAtLeast(64)
        return NumberDef(" MB", 32, 512, 16,
            read = { (it as? Number)?.toInt()?.takeIf { n -> n > 0 } ?: auto }, write = { it }, fix = { it.coerceIn(8, most) },
            note = { if (it > most / 2) "A lot for this phone. Android may close a big game sooner." else null },
            impact = { cacheImpact(it, ramGb) })
    }

    fun recommendedFps(c: DeviceContext): Int = if (c.tier == DeviceTier.HIGH && c.maxRefreshHz >= 120) 120 else 60
    fun recommendedScale(c: DeviceContext): Float = when (c.tier) {
        DeviceTier.LOW -> 0.65f
        DeviceTier.MID -> 0.85f
        DeviceTier.HIGH -> 1.0f
    }

    private fun percent(v: Any?): Int = Math.round(((v as? Number)?.toFloat() ?: 0f) * 100)

    /** The tallest picture Android can still put on the screen is 8192 pixels on its long side. */
    fun maxScalePercent(c: DeviceContext): Int = (8192 * 100 / c.screenW.coerceAtLeast(1)).coerceIn(100, 400)

    /**
     * Auto is what suits this phone; the others are the same everywhere except that Performance
     * goes one step below what suits it and uses the screen's full speed.
     */
    fun quickPresets(c: DeviceContext): List<QuickPreset> {
        val rec = recommendedScale(c)
        val below = SCALES.lastOrNull { it < rec - 0.001f } ?: SCALES.first()
        fun of(fps: Int, scale: Float, power: PowerProfile): Map<String, Any> =
            mapOf(ProfileKeys.FPS to fps, ProfileKeys.SCALE to scale, ProfileKeys.POWER to power.name)
        return listOf(
            QuickPreset("auto", "Auto", "What suits your phone", of(recommendedFps(c), rec, PowerProfile.BALANCED)),
            QuickPreset("performance", "Performance", "Highest frame rate, softer picture", of(fpsOptions(c.maxRefreshHz).last(), below, PowerProfile.PERFORMANCE)),
            QuickPreset("balanced", "Balanced", "Good picture, steady frame rate", of(60, 0.85f, PowerProfile.BALANCED)),
            QuickPreset("quality", "Quality", "Sharpest picture, for fast phones", of(60, 1f, PowerProfile.BALANCED))
        )
    }

    /** The preset these values are: the player's own [pick] if it still fits, else the first that does, else null (Custom). */
    fun matchPreset(presets: List<QuickPreset>, pick: String?, value: (String) -> Any?): QuickPreset? {
        fun fits(p: QuickPreset) = p.values.all { (k, v) -> same(value(k), v) }
        return presets.firstOrNull { it.id == pick && fits(it) } ?: presets.firstOrNull(::fits)
    }

    private fun fpsText(fps: Int) = when {
        fps <= 30 -> "Coolest, longest battery"
        fps < 60 -> "Smoother, still cool"
        fps == 60 -> "Smooth"
        fps < 120 -> "Smoother"
        else -> "Smoothest, needs a fast phone"
    }

    private fun powerText(p: PowerProfile) = when (p) {
        PowerProfile.BATTERY_SAVER -> "Cool and quiet"
        PowerProfile.BALANCED -> "For most games"
        PowerProfile.PERFORMANCE -> "Warmer, drains faster"
    }

    val PROFILE_DEFS: List<ProfileDef> = listOf(
        ProfileDef(ProfileKeys.SCALE, "Resolution", SectionId.PERFORMANCE,
            "Higher is sharper and costs the most GPU.",
            options = { c, _, _ -> SCALES.map {
                Option("${percent(it)}%", it, scaleImpact(it, c.tier), if (it == 1f) "Matches your screen" else "About ${Math.round(c.screenH * it / 10) * 10}p")
            } },
            recommended = { recommendedScale(it) },
            number = { c -> NumberDef("%", 30, 100, 1,
                read = ::percent, write = { it / 100f }, fix = { it.coerceIn(10, maxScalePercent(c)) },
                note = { when {
                    it > 100 -> "Larger than your screen: costs a lot, and mainly smooths edges."
                    it < 40 -> "The picture will be very soft."
                    else -> null
                } },
                impact = { scaleImpact(it / 100f, c.tier) }) }),
        ProfileDef(ProfileKeys.FPS, "Frame rate", SectionId.PERFORMANCE,
            "The limit the game may reach. Lower runs cooler.",
            options = { c, _, _ -> fpsOptions(c.maxRefreshHz).map { Option("$it FPS", it, fpsImpact(it, c.tier), fpsText(it)) } },
            recommended = { recommendedFps(it) },
            number = { c -> NumberDef(" FPS", 20, maxOf(60, c.maxRefreshHz), 1,
                read = { (it as? Number)?.toInt() ?: 60 }, write = { it }, fix = { it.coerceIn(1, 999) },
                note = { when {
                    it > c.maxRefreshHz -> "Your screen shows ${c.maxRefreshHz} per second at most. More only makes the phone warmer."
                    it < 20 -> "Movement will look very choppy."
                    else -> null
                } },
                impact = { fpsImpact(it, c.tier) }) }),
        ProfileDef(ProfileKeys.POWER, "Power", SectionId.PERFORMANCE,
            "Cool with long battery, or full speed and warmer.",
            options = { _, _, _ -> PowerProfile.entries.map { Option(it.label, it.name, powerImpact(it), powerText(it)) } },
            recommended = { PowerProfile.BALANCED.name }),
        ProfileDef(ProfileKeys.FIT, "Picture shape", SectionId.GRAPHICS,
            "Fill the screen or keep the shape the game was made in.",
            options = { _, _, _ -> DisplayFit.entries.map { Option(it.label, it.name, text = when (it) {
                DisplayFit.FIT -> "Bars at the sides if needed"
                DisplayFit.STRETCH -> "Can look stretched"
                DisplayFit.INTEGER -> "Whole steps, larger bars"
            }) } }),
        ProfileDef(ProfileKeys.LAYOUT, "Button icons", SectionId.CONTROLS,
            LAYOUT_DESC,
            options = { _, _, _ -> listOf(Option("Auto", null, text = "Follows your controller")) + ButtonGlyphStyle.entries.map { Option(it.label, it.name) } }),
        ProfileDef(ProfileKeys.DEADZONE, "Stick dead zone", SectionId.CONTROLS,
            "Raise it if your character walks alone.",
            options = { _, _, _ -> DEADZONES.map { Option("${percent(it)}%", it) } },
            number = { NumberDef("%", 5, 40, 1,
                read = ::percent, write = { it / 100f }, fix = { it.coerceIn(0, 95) },
                note = { when {
                    it > 50 -> "The stick only works near its edge."
                    it < 5 -> "Most sticks never rest this still. Your character may walk alone."
                    else -> null
                } }) }),
        ProfileDef(ProfileKeys.TOUCH, "Touch buttons", SectionId.CONTROLS,
            "Buttons on the screen, to play without a controller.",
            options = { _, _, _ -> TouchMode.entries.map { Option(it.label, it.name, text = when (it) {
                TouchMode.AUTO -> "Hidden while you use a controller"
                TouchMode.ON -> "Always there"
                TouchMode.OFF -> "Never there"
            }) } }),
        ProfileDef(ProfileKeys.DRIVER, "GPU driver", SectionId.ADVANCED,
            "Some games are faster or look right with another one.",
            options = { _, drivers, scope ->
                val list = drivers.map { Option(it.name, it.id, text = if (it.isStock) "Came with your device" else if (it.own) "Your file" else "Open driver") }
                if (scope == Scope.GAME) listOf(Option("Default", "global", text = "Same as your other games")) + list else list
            }),
        ProfileDef(ProfileKeys.HUD, "FPS counter", SectionId.ADVANCED,
            "Shows the frame rate while you play.",
            options = { _, _, _ -> listOf(Option("Off", false), Option("On", true)) })
    )

    /**
     * What the game gets: the preset's values with the player's own on top. A preset may cap a value
     * (`max_render_scale` caps `render_scale`); a number the player chose lifts that cap, or it would do nothing.
     */
    fun launchTweaks(preset: Map<String, String>, own: Map<String, String>): Map<String, String> {
        val caps = own.filter { (k, v) -> (v.toDoubleOrNull() ?: 0.0) > (preset["max_$k"]?.toDoubleOrNull() ?: DEFAULT_CAP[k] ?: Double.MAX_VALUE) }
        return preset + own + caps.map { (k, v) -> "max_$k" to v }
    }

    /** Caps a game keeps when no preset names one. */
    private val DEFAULT_CAP = mapOf("render_scale" to 3.0)

    /**
     * The launcher's part of a launch. Where the game has its own resolution or frame rate setting,
     * that one decides: the defaults of all games must not change it unseen. A value set for this very
     * game still counts (its page shows it under Advanced until it is reset).
     */
    fun launchProfile(p: GameProfile, settings: List<PortSetting>, tweaks: Map<String, String>, maxHz: Int): GameProfile {
        val owned = PlainWords.ownedBy(settings) - p.overrides
        val scale = if (ProfileKeys.SCALE in owned) 1f else p.resolutionScale
        val fps = if (ProfileKeys.FPS !in owned) p.fpsCap else {
            val s = settings.first { PlainWords.shown(it).owns == ProfileKeys.FPS }
            val at = tweaks[s.key] ?: s.default
            s.options.firstOrNull { it.value == at }?.label?.let { Regex("""\d{2,3}""").find(it)?.value?.toInt() }
                ?: PlainWords.number(s)?.shown(at)?.takeIf { it > 0 } ?: maxHz
        }
        return p.copy(resolutionScale = scale, fpsCap = fps, displayFit = if (ProfileKeys.FIT in owned) DisplayFit.FIT else p.displayFit)
    }

    /** Meters for a port.json option (levels 0–3 from its `impact`). */
    fun portImpact(o: PortSettingOption): Impact {
        fun l(v: Int) = Level.entries[v.coerceIn(0, 3)]
        return Impact(cpu = l(o.cpu), gpu = l(o.gpu), battery = l(o.battery), ram = l(o.ram))
    }

    fun def(key: String): ProfileDef = PROFILE_DEFS.first { it.key == key }

    /** Keys shown per section, in order, for one scope. */
    fun keysFor(section: SectionId): List<String> = PROFILE_DEFS.filter { it.section == section }.map { it.key }

    /** Values equal within float noise (stored floats come back as doubles from JSON). */
    fun same(a: Any?, b: Any?): Boolean = when {
        a is Number && b is Number -> kotlin.math.abs(a.toDouble() - b.toDouble()) < 1e-4
        else -> a == b
    }
}
