// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.parts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.paradox.launcher.shell.LocalUnits
import com.paradox.launcher.skin.HouseSkin
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.Look
import com.paradox.launcher.skin.Piece
import com.paradox.launcher.skin.Shade
import com.paradox.launcher.ui.theme.ParadoxTokens.House
import kotlin.math.max
import kotlin.math.min

/** Lines in a window stand closer to each other and to its edge. */
internal val LocalInWindow = staticCompositionLocalOf { false }

/** Lines below each other, as far apart as the look needs it. */
@Composable
fun Rows(modifier: Modifier = Modifier, lines: @Composable ColumnScope.() -> Unit) {
    val ring = LocalSkin.current.skin.row.on.outline != null
    Column(modifier.fillMaxWidth(), Arrangement.spacedBy(if (ring) 12.dp else if (LocalInWindow.current) 4.dp else 8.dp), content = lines)
}

/** A heading between the lines of a list. */
@Composable
fun RowsHead(words: String, first: Boolean = false) =
    Words(words, Modifier.padding(start = 24.dp, end = 24.dp, top = if (first) 0.dp else 14.dp, bottom = 2.dp), ink = LocalSkin.current.skin.colours.dim)

/**
 * One line of a list: its [name] and, on the right, its [value] in words or [after] as a picture or a slider.
 *
 * [off]: it can't be pressed now. [mine]: the player changed it, so it has a mark at its left edge. [sure]: these are the words of
 * the second question, only the next press does it. [part]: how far something is. [before]: a picture in front of the name.
 *
 * The name takes what the value leaves, on two lines if it must, and keeps its longest word whole. After that the value takes a second line.
 */
@Composable
fun RowLine(
    name: String, on: Boolean, press: (() -> Unit)?, modifier: Modifier = Modifier, value: String = "", off: Boolean = false, mine: Boolean = false,
    sure: Boolean = false, down: Boolean = false, part: Float? = null, hold: (() -> Unit)? = null, second: String = "",
    before: (@Composable () -> Unit)? = null, after: (@Composable () -> Unit)? = null, /** Instead of a name and a value. */ whole: (@Composable () -> Unit)? = null
) {
    val look = LocalSkin.current
    val art = look.skin.row
    val plain = art.plain ?: Piece()
    val colours = look.skin.colours
    val window = LocalInWindow.current
    val quiet = plain.ink ?: colours.ink
    val ink = if (sure) Color.White else if (on) art.on.ink ?: quiet else quiet
    val finger = rememberFinger()
    val held = down || finger.down
    val see by fading(on, 100)
    val density = LocalDensity.current
    val room = if (window) 18 else 24
    val pad = { n: Float? -> n?.let { (density.length(it, plain, look) / density.density).dp } ?: room.dp }
    val least = LocalUnits.current.tall(if (art.on.outline != null) (if (window) 66 else 70) else 72)
    val pale = if (!off) 1f else if (on) 0.75f else 0.5f
    val box = modifier.fillMaxWidth().heightIn(min = least.dp).tap(finger, press, hold)
        .drawBehind { line(look, on, sure, see, held, window, ink); part?.let { bar(it, ink) }; if (mine) mark(if (on) ink else colours.mark) }
        .padding(start = pad(plain.padLeft), end = pad(plain.padRight))
    if (whole != null) return Box(box, Alignment.Center) { whole() }
    RowRoom(
        box,
        gap = if (window) 12 else 16,
        before = before,
        name = {
            Column(Modifier.alpha(pale).padding(vertical = 6.dp)) {
                Words(name, letter = if (second.isEmpty()) Letter.TEXT else Letter.STRONG, ink = ink, lines = 4)
                if (second.isNotEmpty()) Words(second, ink = if (on) ink else plain.note ?: colours.dim, lines = 4, even = true)
            }
        },
        value = when {
            sure -> null
            after != null -> ({ Box(Modifier.alpha(pale), Alignment.CenterEnd) { after() } })
            value.isNotEmpty() -> ({ Words(value, Modifier.alpha(pale), ink = if (on) ink else plain.note ?: colours.dim, align = TextAlign.End, even = true) })
            else -> null
        })
}

/** What stands behind a line. */
private fun DrawScope.line(look: Look, on: Boolean, sure: Boolean, see: Float, held: Boolean, window: Boolean, ink: Color) {
    val art = look.skin.row
    val plain = art.plain ?: Piece()
    val chosen = art.on
    fun light(p: Piece) = if (held) pressedLight(p) else null
    if (sure) { drawRect(House.sure, colorFilter = light(chosen)); return }
    val flat = chosen.file == null && chosen.fill.isNotEmpty()
    when {
        // Its own shape stays, only the colour changes.
        on && flat -> piece(look, chosen.copy(line = chosen.line ?: plain.line, corner = chosen.corner ?: plain.corner), ink, light = light(chosen))
        on && plain.file != null && chosen.file != null -> piece(look, chosen, ink, light = light(chosen))
        // In the launcher's own windows the lines need a ground of their own.
        window && look.id == HouseSkin.ID -> drawRect(House.windowRow, colorFilter = light(plain))
        else -> {
            piece(look, plain, ink, light = light(plain))
            val wide = size.width * 0.98f; val h = 4 * density
            val edge = Rect(Offset((size.width - wide) / 2, size.height - h), Size(wide, h))
            plain.under?.let { drawRect(it, edge.topLeft, edge.size) }
            look.picture(plain.underFile)?.let { whole(it, edge) }
        }
    }
    if (!flat && plain.file == null && see > 0f) piece(look, chosen, ink, alpha = see, light = light(chosen))
    if (on && chosen.outline != null && !flat && chosen.file != null) piece(look, Piece(outline = chosen.outline), ink)
}

/** The player changed this line. */
private fun DrawScope.mark(colour: Color) = drawRect(colour, Offset(9 * density, size.height / 2 - 13 * density), Size(4 * density, 26 * density))

/** Shares the room between the name and the value, as [RowLine] says. */
@Composable
private fun RowRoom(modifier: Modifier, gap: Int, before: (@Composable () -> Unit)?, name: @Composable () -> Unit, value: (@Composable () -> Unit)?) {
    Layout(contents = listOf(before ?: {}, name, value ?: {}), modifier) { (firsts, names, values), limits ->
        val space = gap.dp.roundToPx()
        val first = firsts.firstOrNull()?.measure(limits.copy(minWidth = 0, minHeight = 0))
        val free = max(0, limits.maxWidth - if (first == null) 0 else first.width + space)
        val v = values.firstOrNull()
        val n = names.first()
        // A single word of 15 letters or more, such as the name of a file, may break anywhere.
        val word = min(n.minIntrinsicWidth(Constraints.Infinity), free)
        val last = v?.measure(Constraints(maxWidth = max(0, min(v.maxIntrinsicWidth(Constraints.Infinity), max(free - space - word, free / 3)))))
        val rest = max(0, free - if (last == null) 0 else last.width + space)
        val middle = n.measure(Constraints(maxWidth = rest))
        val high = maxOf(limits.minHeight, middle.height, max(first?.height ?: 0, last?.height ?: 0)).coerceIn(limits.minHeight, limits.maxHeight)
        layout(limits.maxWidth, high) {
            first?.place(0, (high - first.height) / 2)
            middle.place(if (first == null) 0 else first.width + space, (high - middle.height) / 2)
            last?.place(limits.maxWidth - last.width, (high - last.height) / 2)
        }
    }
}

/** A slider: a track, what fills it, a knob. [part]: 0 to 1. */
@Composable
fun Slider(part: Float, ink: Color, modifier: Modifier = Modifier, most: Dp = if (LocalUnits.current.narrow) 104.dp else 210.dp) {
    val look = LocalSkin.current
    Box(modifier.widthIn(max = most).fillMaxWidth().heightIn(min = 28.dp).drawBehind { slider(look, part.coerceIn(0f, 1f), ink) })
}

/** How much of something is there, in the head of a page. */
@Composable
fun Meter(part: Float, modifier: Modifier = Modifier) {
    val look = LocalSkin.current
    Box(modifier.heightIn(min = 28.dp).drawBehind { slider(look, part.coerceIn(0f, 1f), look.skin.colours.mark, meter = true) })
}

private fun DrawScope.slider(look: Look, part: Float, ink: Color, meter: Boolean = false) {
    val art = look.skin.slider
    val track = art.track
    val mark = look.skin.colours.mark
    val inside = if (track.cut != null) 5 * density else 0f
    var high = if (look.skin.pixel && track.file != null) length((look.picture(track.file)?.height ?: 4).toFloat(), track, look) else (track.high ?: 10f) * density
    val fill = art.fill ?: Piece(fill = listOf(Shade(mark)))
    var thick = fill.high?.times(density) ?: (high - 2 * inside)
    // A thin line is right under a knob. Alone it would be overlooked.
    if (meter) { high = max(high, 10 * density); thick = max(thick, 10 * density) }
    fun strip(h: Float, from: Float, to: Float) = Rect(from, (size.height - h) / 2, to, (size.height + h) / 2)
    piece(look, track, ink, strip(high, 0f, size.width))
    val end = inside + (size.width - 2 * inside) * part
    if ((meter || art.fill != null || art.knob == null) && end > inside) strip(thick, inside, end).let { b ->
        val picture = look.picture(fill.file)
        when {
            // Its end stands at the value, so it is cut off at the other side.
            picture != null -> { val k = b.height / picture.height; val w = min(b.width / k, picture.width.toFloat()); val from = (picture.width - w).toInt()
                drawImage(picture, androidx.compose.ui.unit.IntOffset(from, 0), androidx.compose.ui.unit.IntSize(picture.width - from, picture.height),
                    androidx.compose.ui.unit.IntOffset((b.right - w * k).toInt(), b.top.toInt()), androidx.compose.ui.unit.IntSize((w * k).toInt(), b.height.toInt())) }
            meter && thick <= 10 * density && fill.fill.any { it.colour == null } -> drawRect(mark, b.topLeft, b.size)
            else -> drawRect(brush(fill, b, ink), b.topLeft, b.size)
        }
    }
    val knob = art.knob
    if (!meter && knob != null) {
        val picture = look.picture(knob.file)
        val w = length(knob.wide ?: picture?.width?.toFloat() ?: 8f, knob, look)
        val h = length(knob.tall ?: picture?.height?.toFloat() ?: 20f, knob, look)
        val b = Rect(Offset(size.width * part - w / 2, (size.height - h) / 2), Size(w, h))
        if (picture != null) whole(picture, b, smooth = if (look.skin.pixel) androidx.compose.ui.graphics.FilterQuality.None else androidx.compose.ui.graphics.FilterQuality.Low)
        else drawRect(brush(knob, b, ink), b.topLeft, b.size)
    }
}

/** The number beside a slider keeps its room, so that nothing moves while it changes. */
@Composable
fun SliderValue(part: Float, words: String, ink: Color) = Row(Modifier, Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
    Slider(part, ink)
    Words(words, Modifier.widthIn(min = 53.dp), ink = ink, align = TextAlign.End, lines = 1, even = true)
}
