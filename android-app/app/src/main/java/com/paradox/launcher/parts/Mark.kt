// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.parts

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp
import com.paradox.launcher.ui.theme.ParadoxTokens.House

/**
 * The mark of Paradox: an impossible triangle that points right, so it is also a Play button. Straight edges only.
 * It is worked out, not drawn by hand: three equal bars, each one turned by a third.
 */
object ParadoxMark {
    private const val SIDE = 7
    private val height = Math.sqrt(3.0).toFloat() / 2

    /** Wide divided by high. */
    const val SHAPE = 0.8660254f

    /** The three bars, in a box from 0 to 1, 1 high. */
    val bars: List<List<Offset>> by lazy {
        fun turn(p: Pair<Int, Int>) = SIDE - p.first - p.second to p.first
        val first = listOf(1 to 0, SIDE - 1 to 0, 2 to SIDE - 3, 2 to SIDE - 4, SIDE - 3 to 1, 0 to 1)
        val second = first.map(::turn)
        listOf(first, second, second.map(::turn)).map { bar -> bar.map { (i, j) -> Offset(j * height / (SIDE - 1), (i + j / 2f - 0.5f) / (SIDE - 1)) } }
    }

    /** Light from the left, as on the icon. */
    val light = listOf(House.markLight, House.markDark, House.markMiddle)

    /** Behind a page of the launcher itself. */
    val shade = listOf(House.shadeLight, House.shadeDark, House.shadeMiddle)
}

/** [away]: how far each of the three bars is from its place, for the start. [alphas]: how clearly each is seen, for the start and for loading. */
internal fun DrawScope.paradoxMark(at: Offset, high: Float, tones: List<Color>, away: (Int) -> Offset = { Offset.Zero }, alphas: (Int) -> Float = { 1f }) {
    ParadoxMark.bars.forEachIndexed { i, bar ->
        val from = at + away(i)
        val path = Path().apply { bar.forEachIndexed { n, p -> val (x, y) = from.x + p.x * high to from.y + p.y * high; if (n == 0) moveTo(x, y) else lineTo(x, y) }; close() }
        drawPath(path, tones[i], alphas(i))
    }
}

/** While something loads, the three bars light up one after the other. [at]: from 0 to 1, again and again. */
internal fun lit(at: Float, bar: Int): Float = if (bar == (at * 3).toInt().coerceIn(0, 2)) 1f else 0.35f

@Composable
fun Mark(high: Int, modifier: Modifier = Modifier, tones: List<Color> = ParadoxMark.light) =
    Box(modifier.width((high * ParadoxMark.SHAPE).dp).height(high.dp).drawWithCache { onDrawBehind { paradoxMark(Offset.Zero, size.height, tones) } })

/** PARADOX in letters of our own: straight strokes with cut corners. Every letter is one unit high here. */
object Wordmark {
    private const val STROKE = 0.13f
    private const val GAP = 0.34f
    private class Sign(val wide: Float, val lines: List<List<Offset>>, val closed: Boolean = false)

    private fun line(vararg xy: Float) = xy.toList().chunked(2).map { Offset(it[0], it[1]) }
    private val signs = mapOf(
        'P' to Sign(0.66f, listOf(line(0f, 1f, 0f, 0f, 0.46f, 0f, 0.66f, 0.115f, 0.66f, 0.455f, 0.46f, 0.57f, 0f, 0.57f))),
        'A' to Sign(0.76f, listOf(line(0f, 1f, 0.38f, 0f, 0.76f, 1f), line(0.14f, 0.66f, 0.62f, 0.66f))),
        'R' to Sign(0.68f, listOf(line(0f, 1f, 0f, 0f, 0.46f, 0f, 0.66f, 0.115f, 0.66f, 0.455f, 0.46f, 0.57f, 0f, 0.57f), line(0.38f, 0.57f, 0.68f, 1f))),
        'D' to Sign(0.72f, listOf(line(0f, 0f, 0.42f, 0f, 0.72f, 0.173f, 0.72f, 0.827f, 0.42f, 1f, 0f, 1f)), closed = true),
        'O' to Sign(0.84f, listOf(line(0.3f, 0f, 0.54f, 0f, 0.84f, 0.173f, 0.84f, 0.827f, 0.54f, 1f, 0.3f, 1f, 0f, 0.827f, 0f, 0.173f)), closed = true),
        'X' to Sign(0.74f, listOf(line(0f, 0f, 0.74f, 1f), line(0.74f, 0f, 0f, 1f)))
    )
    private const val NAME = "PARADOX"

    /** Wide divided by high, with the strokes that stick out. */
    val shape: Float = (NAME.sumOf { signs.getValue(it).wide.toDouble() }.toFloat() + GAP * (NAME.length - 1) + 2 * STROKE) / (1 + STROKE)

    internal fun DrawScope.wordmark(at: Offset, high: Float, ink: Color) {
        val k = high / (1 + STROKE)
        translate(at.x + STROKE * k, at.y + STROKE / 2 * k) {
            scale(k, k, Offset.Zero) {
                var x = 0f
                for (c in NAME) {
                    val sign = signs.getValue(c)
                    val path = Path().apply { sign.lines.forEach { l -> l.forEachIndexed { i, p -> if (i == 0) moveTo(x + p.x, p.y) else lineTo(x + p.x, p.y) }; if (sign.closed) close() } }
                    drawPath(path, ink, style = Stroke(STROKE, miter = 8f, join = StrokeJoin.Miter))
                    x += sign.wide + GAP
                }
            }
        }
    }
}

@Composable
fun Wordmark(high: Float, ink: Color, modifier: Modifier = Modifier) {
    val shape = remember { Wordmark.shape }
    Box(modifier.width((high * shape).dp).height(high.dp).drawWithCache { onDrawBehind { with(Wordmark) { wordmark(Offset.Zero, size.height, ink) } } })
}
