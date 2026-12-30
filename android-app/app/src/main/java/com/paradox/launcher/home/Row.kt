// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.home

import androidx.compose.runtime.Immutable
import com.paradox.launcher.shell.Units
import com.paradox.launcher.skin.Sides
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sqrt

/**
 * How big a logo is and where it goes, all in units. [wide], [high]: open, over its buttons, with its middle at [openX], [openY].
 * [small]: how much of that is left in the row, with its middle at [smallY]. [painted]: the picture of the game shows the logo there
 * already, so the flying one leaves when it arrives.
 */
@Immutable
data class LogoSize(val wide: Float, val high: Float, val openX: Float, val openY: Float, val small: Float, val smallY: Float, val painted: Boolean = false) {
    val smallWide: Float get() = wide * small

    companion object {
        /** Every logo gets the same area, whatever its shape: a wide one is wider, a square one is higher. */
        private const val OPEN = 56_000f
        private const val SMALL = 7_800f
        /** A name in the row stays readable: its letters are at least this high. */
        private const val LETTER = 22f

        private fun fitting(shape: Float, area: Float, wide: Float, high: Float): Pair<Float, Float> = min(sqrt(area * shape), min(wide, high * shape)).let { it to it / shape }

        /** How high the letters of a name are over the buttons. */
        internal fun letters(name: NameLines): Float = fitting(name.shape, OPEN, 490f, 214f).first / name.wide

        /**
         * [shape]: wide divided by high. [lines]: how many buttons stand under it, the sentence over them counts too.
         * [inPicture]: x, y, wide, high on 1280 x 720, where the picture shows the logo. [letter]: of a name, how much of its height a letter has.
         */
        fun of(units: Units, shape: Float, lines: Int, inPicture: Sides? = null, letter: Float = 0f): LogoSize {
            val top = units.high - Row.FLOOR - lines * units.tall(80)
            val usual = fitting(shape, SMALL, 196f, 84f)
            val (smallWide, smallHigh) = if (letter > 0 && usual.second * letter < LETTER) min(LETTER / letter * shape, 280f).let { it to it / shape } else usual
            val smallY = units.high - Row.FOOT - smallHigh / 2
            if (inPicture != null) {
                // Such a picture stands at the right side of the screen, as high as the screen.
                val k = units.high / 720f
                val (x, y, w, h) = inPicture
                return LogoSize(w * k, h * k, units.wide - 1280 * k + (x + w / 2) * k, (y + h / 2) * k, smallWide / (w * k), smallY, true)
            }
            val (w, h) = fitting(shape, OPEN, 490f, min(214f, top - 40f))
            return LogoSize(w, h, units.left + Row.MENU / 2f, top - 26 - h / 2, smallWide / w, smallY)
        }
    }
}

/**
 * Where every logo stands, for any number between two games: 2.0 is game 2, and 2.4 is on the way to game 3. The row has no end.
 *
 * It is arithmetic only and draws nothing. So finger, buttons and wheel can take over from each other at any moment, and a test can walk
 * through all of it.
 */
class Row(private val units: Units, val logos: List<LogoSize>) {
    val count = logos.size
    /** The middle of each logo, how big it is, and how clearly it is seen. */
    val x = FloatArray(count); val y = FloatArray(count); val scale = FloatArray(count); val see = FloatArray(count)
    /** 0 in the row, 1 over its buttons. While many games run past they all stay small, and only the last one opens. */
    val open = FloatArray(count)
    /** Where its buttons come from: the left (-1) or the right (1). */
    private val side = FloatArray(count)
    /** Is it on its way, or open? Then it is drawn over the ones that wait. */
    val front = BooleanArray(count)

    /** How clearly the buttons under logo [i] are seen, and how far they still are from their place. */
    /** Exactly 1 at rest: with a hair less, everything in the menu would be mixed with what is behind it, and cut at its edge. */
    fun menuSee(i: Int): Float = 1 - clamp((1 - open[i]) / 0.4f)
    fun menuShift(i: Int): Float = side[i] * (1 - open[i]) * 60

    fun index(n: Int): Int = n.mod(count)

    /** [at]: the number. [run]: 0 at rest, 1 while many games run past. */
    fun place(at: Float, run: Float) {
        if (count == 0) return
        if (count == 1) return fly(0, 1f, 0f, 1f, 1f, run)
        val k = floor(at + 1e-6f).toInt()
        val f = clamp(at - k)
        val a = index(k); val b = index(k + 1)
        fun wide(i: Int) = logos[i].smallWide
        fun near(rest: Float, close: Float) = rest + (close - rest) * run
        // At rest only the next logo is there, small, far away in the lower right corner. The one before waits outside on the left.
        // While many games run past, the row closes up beside the buttons, so that one sees what goes by.
        val left = near(-30f, units.left - 46f)
        val right = near(units.wide - EDGE - wide(b) * (1 - f) - wide(index(k + 2)) * f, units.left + MENU + ROOM)
        val gap = near(FAR, GAP)
        val room = units.left > 86
        // With only two pages they change places.
        fly(a, 1 - f, if (count > 2) left - wide(a) / 2 else right + wide(a) / 2, if (room || count < 3) 1f else clamp((1 - f) * 4), -1f, run)
        fly(b, f, right + wide(b) / 2, 1f, 1f, run)
        var next = right + (wide(b) + gap) * (1 - f)
        for (j in 2 until count) {
            val i = index(k + j)
            val end = j == count - 1
            // The last one is also the one before: it leaves on the left, and comes back on the far right.
            if (end && f < 0.5f) fly(i, 0f, left - wide(i) / 2 - f * (wide(a) + gap), if (room) clamp(1 - f / 0.4f) else 0f, 1f, run)
            else fly(i, 0f, next + wide(i) / 2, if (end) clamp((f - 0.55f) / 0.4f) else 1f, 1f, run)
            next += wide(i) + gap
        }
    }

    /** [out]: how far logo [i] has come out of the row. [at]: its place in the row. */
    private fun fly(i: Int, out: Float, at: Float, seen: Float, from: Float, run: Float) {
        val z = logos[i]
        val far = out * (1 - 0.66f * run)
        val e = soft(far)
        val column = units.left + MENU / 2f
        x[i] = at + (z.openX + (column - z.openX) * run - at) * out
        y[i] = z.smallY + (z.openY - z.smallY) * e
        scale[i] = z.small + (1 - z.small) * e
        see[i] = seen * if (z.painted) 1 - clamp((far - 0.93f) / 0.07f) else 1f
        open[i] = far
        side[i] = from
        front[i] = out > 0
    }

    companion object {
        /** Under the small logos, from the bottom. */
        const val FOOT = 102f
        /** The next logo ends this far from the right side. */
        const val EDGE = 64f
        /** Between the ones that wait outside. */
        const val FAR = 130f
        /** The column of buttons is this wide, and ends this far above the bottom. */
        const val MENU = 408
        const val FLOOR = 80
        /** Only while many games run past: beside the buttons, and between the logos. */
        const val ROOM = 58f
        const val GAP = 64f

        internal fun clamp(v: Float) = v.coerceIn(0f, 1f)
        internal fun soft(v: Float) = v * v * (3 - 2 * v)
    }
}
