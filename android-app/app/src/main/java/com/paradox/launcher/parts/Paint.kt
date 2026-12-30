// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.parts

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.paradox.launcher.skin.Look
import com.paradox.launcher.skin.Piece
import com.paradox.launcher.skin.Shade
import com.paradox.launcher.skin.Sides
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// The only place that knows how a piece of a skin is drawn (the kit's docs/SKINS.md section 4). On the stage one dp is one
// unit, so `density` is how many dots of the screen a unit has.

/** Pixel art: a dot of [units] units is always a whole number of screen dots. */
internal fun Density.dot(units: Float): Float = max(1f, (units * density).roundToInt().toFloat())

/** A length of [p] in dots of the screen: units, or in pixel art dots of the piece. */
internal fun Density.length(n: Float, p: Piece, look: Look): Float = n * if (look.skin.pixel) dot(p.dot) else density

private fun Density.sides(s: Sides, p: Piece, look: Look) = Sides(length(s.a, p, look), length(s.b, p, look), length(s.c, p, look), length(s.d, p, look))

/** This area without [s] on its four sides. */
internal fun Rect.without(s: Sides) = Rect(left + s.d, top + s.a, right - s.b, bottom - s.c)

/** Makes what a finger or a button presses lighter for a moment, and what is white already a little darker. */
internal fun pressedLight(p: Piece): ColorFilter {
    val bright = p.file == null && p.fill.any { (it.colour?.luminance() ?: 1f) > 0.6f }
    val k = p.pressed ?: if (bright) 0.8f else 1.5f
    return ColorFilter.colorMatrix(ColorMatrix().apply { setToScale(k, k, k, 1f) })
}

/**
 * Draws [p] behind a part that is as big as [box]. [ink] is the colour of its letters.
 *
 * [hollow]: only the frame, its middle stays free. [atRight]: a picture of a fixed size hangs on the right side instead of the middle.
 */
internal fun DrawScope.piece(
    look: Look, p: Piece, ink: Color, box: Rect = size.toRect(), hollow: Boolean = false, atRight: Boolean = false, alpha: Float = 1f, light: ColorFilter? = null
) {
    val o = sides(p.out, p, look)
    val b = Rect(box.left - o.d, box.top - o.a, box.right + o.b, box.bottom + o.c)
    val picture = look.picture(p.file)
    val smooth = if (look.skin.pixel) FilterQuality.None else FilterQuality.Low
    val cut = p.cut
    val own = when {
        p.wide != null && p.tall != null -> Size(length(p.wide, p, look), length(p.tall, p, look))
        look.skin.pixel && picture != null -> Size(length(picture.width.toFloat(), p, look), length(picture.height.toFloat(), p, look))
        else -> null
    }
    when {
        p.file == null -> flat(look, p, b, ink, alpha, light)
        picture == null -> Unit
        cut != null -> {
            val k = if (look.skin.pixel) dot(p.dot) else p.edge * density / cut.most
            val edge = Sides(cut.a * k, cut.b * k, cut.c * k, cut.d * k).fitting(b.size)
            if (p.fill.isNotEmpty()) b.without(edge).let { drawRect(brush(p, it, ink), it.topLeft, it.size, alpha, colorFilter = light) }
            nine(picture, cut, edge, b, hollow, alpha, smooth, light)
            if (!hollow) p.veil?.let { v -> b.without(edge).let { drawRect(v, it.topLeft, it.size, alpha) } }
        }
        own != null -> {
            val at = Offset(if (atRight) box.right - own.width else box.center.x - own.width / 2, box.center.y - own.height / 2)
            whole(picture, Rect(at, own), alpha, smooth, light)
            veil(p, Rect(at, own), alpha)
        }
        else -> { whole(picture, b, alpha, smooth, light); veil(p, b, alpha) }
    }
}

/** On a picture without a frame nobody knows where its edge ends, so the plate stays a little away from it. */
private fun DrawScope.veil(p: Piece, on: Rect, alpha: Float) {
    val dark = p.veil ?: return
    val (x, y) = min(on.width * 0.03f, 12 * density) to min(on.height * 0.14f, 12 * density)
    drawRect(dark, Offset(on.left + x, on.top + y), Size(on.width - 2 * x, on.height - 2 * y), alpha)
}

/** Two corners never overlap: in a small part they get smaller together. */
private fun Sides.fitting(size: Size): Sides {
    val k = min(1f, min(size.width / max(1f, b + d), size.height / max(1f, a + c)))
    return if (k >= 1f) this else Sides(a * k, b * k, c * k, d * k)
}

internal fun DrawScope.whole(picture: ImageBitmap, to: Rect, alpha: Float = 1f, smooth: FilterQuality = FilterQuality.Low, light: ColorFilter? = null) {
    val (x, y) = to.left.roundToInt() to to.top.roundToInt()
    drawImage(picture, dstOffset = IntOffset(x, y), dstSize = IntSize(to.right.roundToInt() - x, to.bottom.roundToInt() - y), alpha = alpha, colorFilter = light, filterQuality = smooth)
}

/** The largest place in [room] for the whole picture in its own shape, in the middle. */
internal fun fitted(picture: ImageBitmap, room: Rect): Rect {
    val k = minOf(room.width / picture.width, room.height / picture.height)
    val (w, h) = picture.width * k to picture.height * k
    return Rect(Offset(room.center.x - w / 2, room.center.y - h / 2), Size(w, h))
}

/** Nine parts: the corners keep their shape, the sides get longer one way, the middle both. */
private fun DrawScope.nine(picture: ImageBitmap, cut: Sides, edge: Sides, to: Rect, hollow: Boolean, alpha: Float, smooth: FilterQuality, light: ColorFilter?) {
    val fromX = intArrayOf(0, cut.d.roundToInt(), picture.width - cut.b.roundToInt(), picture.width)
    val fromY = intArrayOf(0, cut.a.roundToInt(), picture.height - cut.c.roundToInt(), picture.height)
    val toX = intArrayOf(to.left.roundToInt(), (to.left + edge.d).roundToInt(), (to.right - edge.b).roundToInt(), to.right.roundToInt())
    val toY = intArrayOf(to.top.roundToInt(), (to.top + edge.a).roundToInt(), (to.bottom - edge.c).roundToInt(), to.bottom.roundToInt())
    for (r in 0..2) for (c in 0..2) {
        if (hollow && r == 1 && c == 1) continue
        val from = IntSize(fromX[c + 1] - fromX[c], fromY[r + 1] - fromY[r])
        val into = IntSize(toX[c + 1] - toX[c], toY[r + 1] - toY[r])
        if (from.width <= 0 || from.height <= 0 || into.width <= 0 || into.height <= 0) continue
        drawImage(picture, IntOffset(fromX[c], fromY[r]), from, IntOffset(toX[c], toY[r]), into, alpha, colorFilter = light, filterQuality = smooth)
    }
}

/** Colours only: what fills it, a thin line inside, a strong one outside, corners cut off. */
private fun DrawScope.flat(look: Look, p: Piece, b: Rect, ink: Color, alpha: Float, light: ColorFilter?) {
    val corner = p.corner?.let { sides(it, p, look) }
    if (p.fill.isNotEmpty()) {
        if (corner == null) drawRect(brush(p, b, ink), b.topLeft, b.size, alpha, colorFilter = light)
        else drawPath(cutCorners(b, corner), brush(p, b, ink), alpha, colorFilter = light)
    }
    p.line?.let { c -> outline(b.deflate(0.5f * thin), corner, c, thin, alpha) }
    p.outline?.let { c -> val w = if (look.skin.pixel) dot(3f) else 3 * density; outline(b.inflate(w / 2), corner, c, w, alpha) }
}

/** One unit, and at least one dot of the screen. */
internal val Density.thin: Float get() = max(1f, density)

private fun DrawScope.outline(b: Rect, corner: Sides?, colour: Color, wide: Float, alpha: Float) {
    if (corner == null) drawRect(colour, b.topLeft, b.size, alpha, Stroke(wide)) else drawPath(cutCorners(b, corner), colour, alpha, Stroke(wide))
}

/** A rectangle with its corners cut off: top left, top right, bottom right, bottom left. */
internal fun cutCorners(b: Rect, c: Sides) = Path().apply {
    moveTo(b.left + c.a, b.top); lineTo(b.right - c.b, b.top); lineTo(b.right, b.top + c.b); lineTo(b.right, b.bottom - c.c)
    lineTo(b.right - c.c, b.bottom); lineTo(b.left + c.d, b.bottom); lineTo(b.left, b.bottom - c.d); lineTo(b.left, b.top + c.a); close()
}

/** One colour, or a run of them from top to bottom, or from left to right. */
internal fun brush(p: Piece, b: Rect, ink: Color): Brush {
    val run = placed(p.fill)
    if (run.size == 1) return SolidColor(run[0].colour ?: ink)
    val stops = Array(run.size) { run[it].at!! to (run[it].colour ?: ink) }
    return if (p.across) Brush.horizontalGradient(*stops, startX = b.left, endX = b.right) else Brush.verticalGradient(*stops, startY = b.top, endY = b.bottom)
}

/** Every colour gets its place: the first at 0, the last at 1, one that names none evenly between its neighbours. */
internal fun placed(run: List<Shade>): List<Shade> {
    if (run.size < 2) return run
    val at = run.mapIndexed { i, s -> s.at ?: when (i) { 0 -> 0f; run.lastIndex -> 1f; else -> null } }.toMutableList()
    for (i in at.indices) if (at[i] == null) {
        val next = (i + 1..at.lastIndex).first { at[it] != null }
        at[i] = at[i - 1]!! + (at[next]!! - at[i - 1]!!) / (next - i + 1)
    }
    // A place never lies before the one of the colour in front of it.
    for (i in 1..at.lastIndex) at[i] = max(at[i]!!, at[i - 1]!!)
    return run.mapIndexed { i, s -> s.copy(at = at[i]) }
}
