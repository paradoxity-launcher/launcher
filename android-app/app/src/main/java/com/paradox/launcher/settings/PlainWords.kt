// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.settings

import com.paradox.launcher.model.PortNumber
import com.paradox.launcher.model.PortSetting
import com.paradox.launcher.model.PortSettingOption
import com.paradox.launcher.model.ProfileKeys

/**
 * Games name their settings in their own ways. The player sees one name, one sentence and one place
 * for the same thing in every game (the kit's docs/SETTINGS.md). Nothing here knows a game by name:
 * whatever a game writes well itself stays as it is.
 */
object PlainWords {

    /** How one game setting is shown. [owns] is the launcher setting it takes the place of. */
    data class Shown(
        val label: String,
        val desc: String,
        /** The rest of the game's own text, for the list that opens. */
        val note: String,
        val section: SectionId,
        val group: String?,
        val rank: Int,
        val owns: String? = null
    )

    private class Word(
        val names: List<String>, val label: String, val desc: String?, val section: SectionId, val owns: String? = null
    )

    /** In the order the rows are shown. A null text keeps the game's own first sentence. */
    private val WORDS = listOf(
        Word(listOf("resolution", "internal resolution", "render resolution", "resolution scale", "render scale", "picture size"),
            "Resolution", "Higher is sharper and costs the most GPU.", SectionId.PERFORMANCE, ProfileKeys.SCALE),
        Word(listOf("frame rate", "frame rate limit", "framerate", "fps limit", "fps cap"),
            "Frame rate", "The limit the game may reach. Lower runs cooler.", SectionId.PERFORMANCE, ProfileKeys.FPS),
        Word(listOf("smooth motion"), "Smooth motion", "Extra frames between the game's own. The game keeps its speed.", SectionId.PERFORMANCE),
        Word(listOf("lowest 3d detail", "dynamic resolution"), "Dynamic resolution",
            "The lowest resolution the game may drop to in heavy scenes.", SectionId.PERFORMANCE),

        Word(listOf("textures", "texture quality"), "Textures", "Detail on walls, clothes and ground. Mostly costs memory.", SectionId.GRAPHICS),
        Word(listOf("texture filtering", "anisotropic filtering"), "Texture filtering",
            "Keeps the ground and walls sharp in the distance.", SectionId.GRAPHICS),
        Word(listOf("anti-aliasing", "msaa", "edge smoothing"), "Anti-aliasing", "Smooths jagged edges.", SectionId.GRAPHICS),
        Word(listOf("sharpness", "sharpening"), "Sharpness", "Makes edges crisper.", SectionId.GRAPHICS),
        Word(listOf("upscaler", "upscaling"), "Upscaling", "How the picture is enlarged to fit your screen.", SectionId.GRAPHICS),
        Word(listOf("aspect ratio", "picture shape"), "Picture shape",
            "Fill the screen or keep the shape the game was made in.", SectionId.GRAPHICS, ProfileKeys.FIT),
        Word(listOf("hud position"), "HUD position", "Where the health bar and icons sit in a wide picture.", SectionId.GRAPHICS),
        Word(listOf("menus"), "Menus", "Menus over the whole screen, or in the middle.", SectionId.GRAPHICS),

        Word(listOf("view distance", "draw distance"), "View distance", "How far away trees, walls and buildings are drawn.", SectionId.GRAPHICS),
        Word(listOf("model detail"), "Model detail", "How detailed people and things look from a distance.", SectionId.GRAPHICS),
        Word(listOf("remade assets"), "Remade models", "Uses the remade models and textures, if you have them.", SectionId.GRAPHICS),
        Word(listOf("shadow edges"), "Shadow edges", "How soft the edges of shadows are.", SectionId.GRAPHICS),

        Word(listOf("on-screen text"), "On-screen text", "How tips and menus name the buttons.", SectionId.CONTROLS),
        Word(listOf("touch controls"), "Touch layout", "Buttons made for this game, or a full controller.", SectionId.CONTROLS),

        Word(listOf("game speed limit", "game speed"), "Game speed",
            "Normal, or as fast as your phone can: movement, timers and music too.", SectionId.GAME),

        Word(listOf("vsync", "v-sync", "present mode", "screen sync"), "Screen sync",
            "Smooth has no torn frames, Fast reacts quicker.", SectionId.ADVANCED),
        Word(listOf("frame generation"), "Frame generation", null, SectionId.ADVANCED),
        Word(listOf("fast-core placement"), "Fast cores", "Keeps the game on your phone's fastest cores.", SectionId.ADVANCED)
    )

    /** A game's own preset row: it sets the others, so it goes on top. */
    private val PRESETS = listOf("preset", "picture mode", "graphics preset", "quality preset")

    fun isPreset(s: PortSetting): Boolean = plainName(s.label) in PRESETS

    private fun plainName(label: String) = label.replace(PARENS, "").trim().lowercase()

    private val PARENS = Regex("""\s*\([^)]*\)""")
    /** The machines games come from. A player here has none of them. */
    private const val CONSOLES = """PS[1-5]|PSP|Vita|Wii(?: U| Remote)?|GameCube|Xbox(?: 360| One)?|Switch|iOS|iPhone|TV"""
    private val CONSOLE = Regex("""\b(?:$CONSOLES)\b""")
    private val CONSOLE_NOTE = Regex("""\s*\([^)]*\b(?:$CONSOLES)\b[^)]*\)""")
    private val CONSOLE_CLAUSE = Regex("""[,:;]?\s*(?:exactly\s+|just\s+)?(?:as|like)\s+(?:\w+\s+)?(?:on|in)\s+(?:a|an|the)\s+(?:$CONSOLES)\b[^.,;:]*""")
    private val DEVELOPER = Regex("""(?i)\b(?:render(?:s|ed|er|ing| pass)?|pipelines?|vulkan|swapchain|shaders?|gpu memory|bandwidth|threads?|decoder|polygons?|resolved|upscaler|latency|bilinear|updates a second)\b""")
    private val DEVELOPER_NOTE = Regex("""(?i)\s*\([^)]*\b(?:render pass|pipelines?|vulkan|swapchain)\b[^)]*\)""")
    private val CHOICE_TEXT = Regex("""^[A-Z0-9][\w -]{0,24}: """)
    private val SENTENCE = Regex("""(?<=[.!?])\s+(?=[A-Z0-9])""")

    /** The game's own text without console comparisons and developer words. */
    fun sentences(text: String): List<String> {
        val clean = text.trim().replace(CONSOLE_CLAUSE, "").replace(CONSOLE_NOTE, "").replace(DEVELOPER_NOTE, "")
        return clean.split(SENTENCE).map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun plain(sentence: String) = !CONSOLE.containsMatchIn(sentence) && !DEVELOPER.containsMatchIn(sentence)

    fun shown(s: PortSetting): Shown {
        val at = WORDS.indexOfFirst { plainName(s.label) in it.names }
        val word = WORDS.getOrNull(at)
        val all = sentences(s.desc)
        // Ours says what it does, so the game's opening sentence is not needed twice.
        val own = if (word?.desc != null && all.size > 1) all.drop(1) else all
        // "Short: ... Far: ..." explains choice by choice. With one of them left out, the rest makes no sense.
        val perChoice = own.filter { CHOICE_TEXT.containsMatchIn(it) }
        val whole = perChoice.all(::plain)
        val desc = word?.desc ?: own.firstOrNull(::plain) ?: own.firstOrNull().orEmpty()
        val section = SectionId.entries.firstOrNull { it.name.equals(s.section, true) && it in GAME_PLACES }
            ?: word?.section ?: sectionOf(s.group)
        return Shown(
            label = word?.label ?: s.label.trim(),
            desc = desc,
            note = s.note.ifBlank { own.filter { it != desc && plain(it) && (whole || it !in perChoice) }.joinToString(" ") },
            section = section,
            group = if (section == SectionId.GRAPHICS) groupOf(s.group) else null,
            rank = if (at >= 0) at else WORDS.size,
            owns = word?.owns
        )
    }

    /** Sections a game's own setting may name in port.json `section`. */
    private val GAME_PLACES = setOf(SectionId.PERFORMANCE, SectionId.GRAPHICS, SectionId.CONTROLS, SectionId.SOUND, SectionId.GAME, SectionId.ADVANCED)

    private fun sectionOf(group: String): SectionId = when (group.trim().lowercase()) {
        "performance" -> SectionId.PERFORMANCE
        "controls", "touch", "keyboard", "input" -> SectionId.CONTROLS
        "sound", "audio" -> SectionId.SOUND
        "advanced" -> SectionId.ADVANCED
        "game", "gameplay", "" -> SectionId.GAME
        else -> SectionId.GRAPHICS
    }

    /** World, Light, Camera, then everything about the picture as a whole. */
    val GROUPS = listOf("World", "Light", "Camera", "Picture")
    private fun groupOf(group: String): String = GROUPS.firstOrNull { it.equals(group.trim(), true) } ?: "Picture"

    /** A choice as the list shows it: a short name, and what stood in brackets as the line under it. */
    data class Choice(val label: String, val text: String)

    fun choice(setting: PortSetting, o: PortSettingOption): Choice = split(option(setting, o.label), o.text)

    /** "Low (30 fps)" is Low, with 30 FPS under it. */
    fun split(label: String, text: String = ""): Choice {
        val hit = BRACKETS.matchEntire(label.replace(SMALL_FPS, "FPS")) ?: return Choice(label.replace(SMALL_FPS, "FPS"), text)
        return Choice(hit.groupValues[1], text.ifBlank { hit.groupValues[2].replace("GPU memory", "memory").replaceFirstChar { it.uppercase() } })
    }

    private val BRACKETS = Regex("""(.+?)\s*\(([^)]+)\)""")
    private val SMALL_FPS = Regex("""\bfps\b""")

    /** One name, short: "1x (480p)" is 480p, "High (PS4)" is High, "PS4" is Original. */
    fun option(setting: PortSetting, label: String): String {
        MULTIPLE.matchEntire(label.trim())?.let { return it.groupValues[2] + "p" }
        var t = label.trim().replace(CONSOLE_NOTE, "").trim()
        if (Regex("""(?:$CONSOLES)(?:\s+original)?""").matches(t)) return "Original"
        t = t.replace(Regex("""(?i)^original\s+(?:$CONSOLES)\s+"""), "Original ")
        if (Regex("""(?i)as (?:picture mode|preset)""").matches(t)) return FROM_PRESET
        if (t.all { it.isDigit() } && plainName(setting.label) in WORDS.first { it.owns == ProfileKeys.FPS }.names) return "$t FPS"
        if (setting.label.trim().lowercase() in listOf("vsync", "v-sync")) {
            if (t == "On") return "Smooth"
            if (t == "Off") return "Fast"
        }
        return TERMS.entries.fold(t) { x, (from, to) -> x.replace(from, to) }
    }

    /** Words from the graphics world for things a player only wants to be more or less of. */
    private val TERMS = mapOf(Regex("""^Trilinear$""") to "Basic", Regex("""^Bilinear\b""") to "Basic", Regex("""^(\d+x) anisotropic$""") to "$1",
        Regex("""^Automatic$""") to "Auto", Regex("""^Paradox (?=\w)""") to "", Regex("""(?<=\d) %$""") to "%")

    const val FROM_PRESET = "From preset"

    /** "2x (960p)": the game draws in whole steps of 480 lines and takes any number of them. */
    private val MULTIPLE = Regex("""(\d+)x \((\d+)p\)""")

    /**
     * How a game's number works: from port.json `number`, or read from choices written as "2x (960p)"
     * in packs made before that field. Null when the game only knows the choices it lists.
     */
    fun number(s: PortSetting): PortNumber? {
        s.number?.let { return it }
        val steps = s.options.mapNotNull { o ->
            val hit = MULTIPLE.matchEntire(o.label.trim()) ?: return@mapNotNull null
            val times = hit.groupValues[1].toInt()
            if (times < 1 || o.value != times.toString() || hit.groupValues[2].toInt() % times != 0) return null
            hit.groupValues[2].toInt() / times
        }
        val one = steps.firstOrNull() ?: return null
        if (steps.size < 2 || steps.any { it != one }) return null
        return PortNumber(unit = "p", step = one, lo = one, hi = one * 8, per = one.toDouble())
    }

    /** The launcher settings this game has its own version of. */
    fun ownedBy(settings: List<PortSetting>): Set<String> = settings.mapNotNull { shown(it).owns }.toSet()
}
