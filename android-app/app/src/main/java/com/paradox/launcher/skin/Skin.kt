// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.skin

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * How a game's menu looks and sounds, as its `skin.json` says it. Every field is described in the kit's docs/SKINS.md.
 * A skin says how things look. Never where they stand, what they do or what they say.
 *
 * Lengths are units (720 to the height of a screen). In a skin with [pixel] the lengths of a [Piece] are dots.
 */
@Immutable
data class Skin(
    val id: String,
    val word: Word,
    val pixel: Boolean,
    val colours: Colours,
    val letters: Letters,
    val home: HomeArt,
    val pages: PageArt,
    val button: Pieces,
    val row: Pieces,
    val tab: Pieces,
    val panel: Piece,
    val cell: Pieces,
    val photo: Photo,
    val slider: SliderArt,
    val popup: PopupArt,
    val loading: LoadingArt,
    val goals: GoalSheet?,
    val signs: SignSheet?,
    /** move, ok, back, tab, no, start, popup, popup_gone: the file of each. Empty: the voice of the launcher. */
    val sounds: Map<String, String>,
    /** The upper corner the FPS counter goes to: "left" or "right". Null: the middle, where it normally stands. */
    val counter: String?,
    /** What appears behind the cloud under the menu when it is chosen. Null: it is made of [button], see [small]. */
    val square: Pieces? = null,
    /** Only some parts, such as colours and signs, all made by whoever made the port. It is worn when nothing fuller of this game is there. */
    val partial: Boolean = false
) {
    /** What a small button wears. Most big buttons can be drawn that small, too. One that is a whole picture can't, so then it is a plain plate in the game's colours. */
    val small: Pieces get() = square ?: button.takeIf { b -> listOfNotNull(b.plain, b.on).none { it.file != null && it.cut == null && (pixel || it.wide != null) } }
        ?: Pieces(Piece(fill = listOf(Shade(colours.floor.copy(alpha = 0.78f))), line = colours.dim, ink = colours.ink), Piece(fill = listOf(Shade(colours.mark)), ink = colours.floor.copy(alpha = 1f)))

    /** Every picture the parts need. Those of Home are big: they are read when its page is made, and don't stay in memory. */
    fun pictures(): Set<String> = buildSet {
        listOfNotNull(button, square, row, tab, cell).forEach { addAll(it.files()) }
        listOf(panel, photo.frame, popup.piece).forEach { addAll(it.files()) }
        listOfNotNull(slider.track, slider.fill, slider.knob, loading.bar).forEach { addAll(it.files()) }
        listOfNotNull(pages.line, loading.strip?.file, loading.turn?.file, goals?.file, signs?.file).forEach { add(it) }
    }

    /** What stands behind a page, and behind the loading. Each is as big as the screen, so only the game in front keeps them in memory. */
    fun walls(): Set<String> = setOfNotNull(pages.achievements, pages.settings, loading.back) - pictures()
}

/** What this game calls the things a player collects. A skin picks one of these, it never brings words of its own. */
enum class Word(val key: String, val many: String, val earned: String) {
    ACHIEVEMENTS("achievements", "Achievements", "Achievement"),
    TROPHIES("trophies", "Trophies", "Trophy earned"),
    ADVANCEMENTS("advancements", "Advancements", "Advancement Made!"),
    CHALLENGES("challenges", "Challenges", "Challenge done")
}

/** [ink] letters, [dim] quieter ones, [mark] what stands out, [floor] the dark things fade into, [next] the line with the next goal. */
@Immutable
data class Colours(val ink: Color, val dim: Color, val mark: Color, val floor: Color, val next: Color? = null)

@Immutable
data class Letters(
    val text: String? = null, val title: String? = null,
    val size: Float = 24f,
    /** On the big buttons. Null: a quarter more than [size]. */
    val big: Float? = null,
    val line: Float = 1.24f,
    val shadow: Color? = null, val glow: Color? = null,
    /** For letters that sit too high in their line. */
    val down: Float = 0f
)

/** [logoInBack]: x, y, wide, high on 1280 x 720, where the picture shows the logo already. [keep]: 0 the left side stays on a narrow screen, 1 the right one. */
@Immutable
data class HomeArt(
    val back: String? = null, val keep: Float = 0.5f, val shade: Float = 0f, val figure: Figure? = null,
    val logo: String? = null, val logoInBack: Sides? = null, val music: String? = null
)

/** The main figure, [x] [y] [wide] [high] on 1280 x 720. */
@Immutable
data class Figure(val file: String, val x: Float, val y: Float, val wide: Float, val high: Float)

@Immutable
data class PageArt(val achievements: String? = null, val settings: String? = null, val shade: Color? = null, val blur: Boolean = false, val line: String? = null)

/** The same part twice: as it is, and chosen. No [plain]: only the chosen one is drawn, and it grows in from the middle. */
@Immutable
data class Pieces(val plain: Piece?, val on: Piece, val left: Boolean = false) {
    fun files(): List<String> = plain?.files().orEmpty() + on.files()
}

/** Four numbers. For lengths: top, right, bottom, left. For corners: top left, top right, bottom right, bottom left. */
@Immutable
data class Sides(val a: Float, val b: Float, val c: Float, val d: Float) {
    constructor(all: Float) : this(all, all, all, all)
    val most: Float get() = maxOf(a, b, c, d)

    companion object { val NONE = Sides(0f) }
}

/** One colour of a run of colours. [at]: where it stands, 0 to 1. Null: evenly between its neighbours. Null for [colour]: the colour of the letters. */
@Immutable
data class Shade(val colour: Color?, val at: Float? = null)

/** What most parts are made of: a picture, or only colours, or both. */
@Immutable
data class Piece(
    val file: String? = null,
    /** In dots of the picture: where its corners end. They keep their shape, only the middle is stretched. */
    val cut: Sides? = null,
    /** How wide the widest cut is drawn. */
    val edge: Float = 24f,
    /** Drawn in the middle in exactly this size. */
    val wide: Float? = null, val tall: Float? = null,
    val fill: List<Shade> = emptyList(), val across: Boolean = false,
    val line: Color? = null, val outline: Color? = null,
    val under: Color? = null, val underFile: String? = null,
    val corner: Sides? = null,
    /** How far it sticks out of its part. Below 0: smaller. */
    val out: Sides = Sides.NONE,
    val ink: Color? = null, val note: Color? = null,
    val padLeft: Float? = null, val padRight: Float? = null,
    /** Pixel art: how many units one dot gets. */
    val dot: Float = 3f,
    /** Keeps [fill] off the frame of the chosen button. */
    val inside: Sides? = null,
    /** Sliders: how high the bar is. */
    val high: Float? = null,
    /** A dark plate behind the letters, where a picture is too restless to read on. No skin asks for it: [SkinCheck] does. */
    val veil: Color? = null,
    /** How much lighter it gets while it is pressed, below 1 darker. Null: not measured yet. */
    val pressed: Float? = null
) {
    /** Nothing to see: then only the chosen one is drawn. */
    val bare: Boolean get() = file == null && fill.isEmpty() && line == null
    fun files(): List<String> = listOfNotNull(file, underFile)
}

/** A frame around pictures. [hole] and [wordsAt] in % of the frame. */
@Immutable
data class Photo(
    val frame: Piece = Piece(), val hole: Sides? = null, val shape: Float = 1.6f, val columns: Int = 2,
    val wordsAt: Sides? = null, val wordsFill: Color? = null, val wordsInk: Color? = null
)

@Immutable
data class SliderArt(val track: Piece = Piece(), val fill: Piece? = null, val knob: Piece? = null)

/** What the game shows for an achievement. [right] and [top]: how far from the corner. */
@Immutable
data class PopupArt(
    val piece: Piece, val right: Float = 40f, val top: Float = 34f, val high: Float = 92f, val wide: Float = 0f,
    val gap: Float = 16f, val picture: Float? = null
)

@Immutable
data class LoadingArt(
    val back: String? = null, val shade: Color? = null, val strip: Strip? = null, val turn: Turn? = null, val bar: Piece? = null, val flash: Color? = null
)

/** Pictures beside each other in one file, shown one after the other. */
@Immutable
data class Strip(val file: String, val pictures: Int, val seconds: Float, val size: Float = 96f)

/** One picture that turns, in [steps] or without them. */
@Immutable
data class Turn(val file: String, val size: Float = 300f, val steps: Int = 0, val seconds: Float = 1f)

/** The pictures of all achievements in one file, in the order of the list. [full]: the numbers of those that need no [room]. */
@Immutable
data class GoalSheet(val file: String, val columns: Int, val rows: Int, val states: Int = 1, val room: Float = 0f, val full: Set<Int> = emptySet())

/**
 * The signs of all controllers in one file, all of them [high] dots high. [dots]: pixel art, which only grows by whole dots. In a partial look that says
 * nothing about its other parts: they are those of the house.
 */
@Immutable
data class SignSheet(val file: String, val high: Int, val at: Map<String, SignBox>, val dots: Boolean = false)

@Immutable
data class SignBox(val x: Int, val y: Int, val wide: Int)
