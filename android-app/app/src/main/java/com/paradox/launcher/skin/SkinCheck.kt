// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.skin

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.paradox.launcher.parts.piece
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** What a look has to keep, whoever made it. */
object SkinCheck {
    /** Every text, against the dots right around its letters. */
    const val LEAST = 4.5f

    /** The parts whose pictures are there and make sense. Another part is the house's. [walls]: the big pictures that are there, but not in memory. */
    fun whole(skin: Skin, pictures: Map<String, ImageBitmap>, walls: Set<String> = emptySet()): Skin {
        val house = HouseSkin.skin
        fun Piece.fine(): Boolean {
            if (underFile != null && underFile !in pictures) return false
            val p = pictures[file ?: return true] ?: return false
            // A frame needs a middle, or nothing stays between its corners.
            return cut == null || cut.a + cut.c < p.height && cut.b + cut.d < p.width
        }
        fun Pieces.fine() = (plain?.fine() ?: true) && on.fine()
        fun has(file: String?) = file?.takeIf { it in pictures || it in walls }
        return skin.copy(
            home = skin.home, pages = skin.pages.copy(achievements = has(skin.pages.achievements), settings = has(skin.pages.settings), line = has(skin.pages.line)),
            button = skin.button.takeIf { it.fine() } ?: house.button, square = skin.square?.takeIf { it.fine() },
            row = skin.row.takeIf { it.fine() } ?: house.row,
            tab = skin.tab.takeIf { it.fine() } ?: house.tab,
            panel = skin.panel.takeIf { it.fine() } ?: house.panel,
            cell = skin.cell.takeIf { it.fine() } ?: house.cell,
            photo = skin.photo.takeIf { it.frame.fine() } ?: house.photo,
            slider = skin.slider.takeIf { s -> listOfNotNull(s.track, s.fill, s.knob).all { it.fine() } } ?: house.slider,
            popup = skin.popup.takeIf { it.piece.fine() } ?: house.popup,
            loading = skin.loading.let { l ->
                l.copy(back = has(l.back), strip = l.strip?.takeIf { s -> pictures[s.file]?.let { it.width >= s.pictures } == true }, turn = l.turn?.takeIf { it.file in pictures }, bar = l.bar?.takeIf { it.fine() })
            },
            goals = skin.goals?.takeIf { g -> pictures[g.file]?.let { g.rows % g.states == 0 && it.width / g.columns >= 8 && it.height / g.rows >= 8 } == true },
            signs = skin.signs?.takeIf { s -> pictures[s.file]?.let { p -> s.at.values.all { it.x >= 0 && it.y >= 0 && it.wide > 0 && it.x + it.wide <= p.width && it.y + s.high <= p.height } } == true })
    }

    /**
     * The same look, and every text in it can be read. Contrast is measured, not believed: each part is drawn once, and the letters are
     * compared with the dots they will stand on. Letters that don't show get another strength of the same colour, then white or
     * black, and where a picture is bright and dark at once, a dark plate comes behind them.
     *
     * Letters that can be read stay exactly as the game wants them. What has to be changed goes further than it must, because
     * thin letters never reach their full colour on a small screen.
     */
    fun readable(look: Look): Look {
        val s = look.skin
        val floor = s.colours.floor.copy(alpha = 1f)
        val ground = listOf(floor.luminance())
        val ink = onGround(s.colours.ink, ground, CLEAR)
        val colours = s.colours.copy(ink = ink, dim = onGround(s.colours.dim, ground, QUIET, ink), next = s.colours.next?.let { onGround(it, ground, QUIET, ink) })
        val base = look.with(s.copy(colours = colours))
        // [under]: what is drawn behind it, when it only lights up inside of that.
        fun fixed(p: Piece, wide: Int, high: Int, had: Color, note: Color?, under: Piece? = null): Piece {
            if (p.bare) return p
            var q = p
            for (veil in VEILS) {
                q = if (veil == 0f) p else darker(p, Color.Black.copy(alpha = veil))
                val dots = ground(base, q, under, had, wide, high, floor)
                val letters = onGround(p.ink ?: had, dots, CLEAR)
                q = q.copy(ink = letters, note = (p.note ?: note)?.let { onGround(it, dots, QUIET, letters) }, pressed = pressed(letters, dots))
                if (worst(letters, dots) >= LEAST) break
            }
            return q
        }
        fun fixed(p: Pieces, wide: Int, high: Int, under: Boolean): Pieces {
            val plain = p.plain?.let { fixed(it, wide, high, ink, colours.dim) }
            val quiet = plain?.ink ?: ink
            // What the chosen one says beside its words is as strong as the words.
            return p.copy(plain = plain, on = fixed(p.on, wide, high, p.on.ink ?: quiet, p.on.ink ?: quiet, if (under) p.plain else null))
        }
        return base.with(base.skin.copy(
            button = fixed(s.button, 408, 80, s.button.on.inside != null && s.button.on.file == null),
            square = s.square?.let { fixed(it, 80, 80, it.on.inside != null && it.on.file == null) },
            row = fixed(s.row, 560, 72, s.row.on.file != null && s.row.plain?.file == null),
            tab = fixed(s.tab, 180, 64, true),
            panel = fixed(s.panel, 404, 300, ink, colours.dim),
            popup = s.popup.copy(piece = fixed(s.popup.piece, 420, s.popup.high.toInt().coerceIn(60, 200), ink, s.popup.piece.ink ?: ink))))
    }

    private val VEILS = floatArrayOf(0f, 0.35f, 0.55f, 0.75f)

    /** Behind a picture's letters comes a plate. What is only a colour gets darker itself. */
    private fun darker(p: Piece, plate: Color) = if (p.file != null) p.copy(veil = plate) else p.copy(fill = p.fill.map { s -> s.copy(colour = s.colour?.let { plate.compositeOver(it) }) })

    /** Where a colour goes that has to be changed: for words, and for what is quieter on purpose. */
    private const val CLEAR = 9f
    private const val QUIET = 6.5f

    /** What is pressed gets lighter, or darker where it is bright already. The first way that leaves its letters readable. */
    private fun pressed(ink: Color, ground: List<Float>): Float {
        val ways = if (ground[ground.size / 2] > 0.35f) floatArrayOf(0.8f, 0.88f, 0.93f) else floatArrayOf(1.5f, 1.25f, 0.8f, 0.65f)
        return ways.firstOrNull { k -> worst(ink, ground.map { min(1f, it.pow(1 / 2.2f) * k).pow(2.2f) }) >= LEAST + 0.5f } ?: ways.last()
    }

    /**
     * How bright it is where the letters of [p] stand, from the darkest to the brightest place. Words are small and stand anywhere, so it is
     * looked at in places of the size of two or three letters. In each one the outermost dots don't count: sparks and scratches stop nobody from reading.
     */
    private fun ground(look: Look, p: Piece, under: Piece?, ink: Color, wide: Int, high: Int, floor: Color): List<Float> {
        val picture = ImageBitmap(wide, high)
        CanvasDrawScope().draw(Density(1f, 1f), LayoutDirection.Ltr, Canvas(picture), Size(wide.toFloat(), high.toFloat())) {
            drawRect(floor)
            under?.let { piece(look, it, ink) }
            piece(look, p, ink)
        }
        val dots = picture.toPixelMap()
        val left = min(28, wide / 6)
        val top = if (high > 120) 30 else max(4, high / 2 - 18)
        return buildList {
            for (y in top..high - top - PLACE / 2 step PLACE / 2) for (x in left..wide - left - PLACE step PLACE) {
                val place = ArrayList<Float>(PLACE * PLACE / 4)
                for (v in y until min(y + PLACE / 2, high) step 2) for (u in x until x + PLACE step 2) place += dots[u, v].compositeOver(floor).luminance()
                place.sort()
                add(place[place.size / 10]); add(place[place.size * 9 / 10])
            }
        }.sorted()
    }
    private const val PLACE = 36

    private fun against(a: Float, b: Float) = (max(a, b) + 0.05f) / (min(a, b) + 0.05f)

    private fun worst(ink: Color, ground: List<Float>): Float = ink.luminance().let { l -> ground.minOf { against(l, it) } }

    /** [ink], when it can be read there. Otherwise as little changed as it takes to reach [goal]. [towards]: letters that can be read there already. */
    private fun onGround(ink: Color, ground: List<Float>, goal: Float, towards: Color? = null): Color {
        val full = ink.copy(alpha = 1f)
        if (worst(full, ground) >= LEAST) return full
        val dark = ground[ground.size / 2] < 0.18f
        val ways = listOfNotNull(towards, if (dark) Color.White else Color.Black, if (dark) Color.Black else Color.White)
        for (way in ways) for (k in 1..8) lerp(full, way, k / 8f).let { if (worst(it, ground) >= goal) return it }
        // Nothing gets there, so whatever comes closest.
        return ways.maxBy { worst(it, ground) }
    }
}
