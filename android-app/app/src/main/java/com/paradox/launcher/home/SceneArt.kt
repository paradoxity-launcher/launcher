// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.home

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.paradox.launcher.parts.ParadoxMark
import com.paradox.launcher.parts.paradoxMark
import com.paradox.launcher.shell.Units
import com.paradox.launcher.skin.Finished
import com.paradox.launcher.skin.Look
import com.paradox.launcher.skin.Soft
import com.paradox.launcher.ui.theme.ParadoxTokens.House
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * What stands behind a page, finished for this screen: [back] is the whole screen with everything that makes it darker already in it.
 * [figure] moves a little further than the rest when the row turns. It stands at [x], [y].
 */
class SceneArt(
    val back: ImageBitmap, val figure: ImageBitmap? = null, val x: Int = 0, val y: Int = 0,
    /** The picture alone, small and out of focus: it stands behind the pages of a game. */
    val soft: ImageBitmap? = null
)

/** [d]: how far it is from its place, -1 to 1. Two pictures at most, whatever the game brings. */
internal fun DrawScope.scene(art: SceneArt, d: Float, alpha: Float) {
    val k = size.width / art.back.width
    val smooth = if (k == 1f && d == 0f) FilterQuality.None else FilterQuality.Low
    val away = d * density
    val more = 1 + abs(d) * 0.07f
    withTransform({ if (d != 0f) { translate(away * 44, 0f); scale(more, more) } }) {
        drawImage(art.back, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), alpha = alpha, filterQuality = smooth)
        art.figure?.let { f ->
            drawImage(f, dstOffset = IntOffset((art.x * k + away * 110).roundToInt(), (art.y * k).roundToInt()), dstSize = IntSize((f.width * k).roundToInt(), (f.height * k).roundToInt()), alpha = alpha, filterQuality = smooth)
        }
    }
}

/**
 * Makes scenes for a screen of [size] dots with [dot] dots for a unit. [read] gets a picture of a pack, about as big as asked for.
 * The same code makes the small ones that stand in while many games run past.
 */
internal class SceneMaker(private val units: Units, private val size: IntSize, private val dot: Float, private val weak: Boolean, private val ground: androidx.compose.ui.graphics.Color, private val read: (String, Int) -> Bitmap?) {
    private val k = units.high / 720f * dot
    private val whole = RectF(0f, 0f, size.width.toFloat(), size.height.toFloat())

    fun make(page: HomePage, look: Look): SceneArt {
        val back = Bitmap.createBitmap(size.width, size.height, if (weak) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888)
        val canvas = Canvas(back)
        val own = !page.dressed
        val floor = if (own) House.floor else look.skin.colours.floor
        canvas.drawColor((if (own) ground else floor).toArgb())
        val home = look.skin.home
        var soft: Bitmap? = null
        // The colour of the game: the one it names itself, or the one of its look. A partial look has no colour of its own, only signs.
        val colour = if (page.own) null else page.colour.takeIf { it != 0 }?.let { androidx.compose.ui.graphics.Color(it) } ?: if (!own && look.id != Look.HOUSE.id) look.skin.colours.mark else null
        val figure = when {
            page.own -> mark()
            !page.dressed -> { colour?.let { light(canvas, it) }; cover(page, colour) }
            else -> {
                val drawn = if (page.ownBack) null else look.file(home.back)?.let { read(it.path, size.width) }
                val art = drawn ?: page.back?.let { read(it, size.width) }
                val hung = if (art == null) page.cover?.let { read(it, (size.height * 0.7f).roundToInt()) } else null
                if (size.height > SMALL) soft = (art ?: hung)?.let { Soft.of(it, 160, 1) }
                when {
                    drawn != null && home.logoInBack != null -> hanging(canvas, drawn, look)
                    art != null -> covering(canvas, art, home.keep, !look.skin.pixel)
                    // Without a picture of its own the cover stands there whole, in front of a soft copy of itself.
                    hung != null -> soft(canvas, hung)
                    home.figure == null -> colour?.let { light(canvas, it) }
                }
                if (home.shade > 0) canvas.drawRect(whole, Paint(Paint.DITHER_FLAG).apply {
                    shader = LinearGradient(0f, 0f, whole.width(), 0f, intArrayOf(floor.argb(home.shade), floor.argb(home.shade * 0.64f), floor.argb(0f)), floatArrayOf(0f, 0.3f, 0.56f), Shader.TileMode.CLAMP)
                })
                home.figure?.takeIf { !page.ownBack }?.let { f -> look.file(f.file)?.let { read(it.path, (max(f.wide, f.high) * k).roundToInt()) }?.let { figure(it, f.x, f.y, f.wide, f.high, look.skin.pixel) } } ?: if (art == null) cover(page, colour) else null
            }
        }
        dark(canvas, 0f, floor, null)
        if (figure == null) return SceneArt(Finished.picture(back), soft = soft?.asImageBitmap())
        val (picture, at) = figure
        dark(Canvas(picture), at.y, floor, PorterDuff.Mode.SRC_ATOP)
        return SceneArt(Finished.picture(back), Finished.picture(picture), at.x.roundToInt(), at.y.roundToInt(), soft?.asImageBitmap())
    }

    /** Light in the colour of the game, from where its figure would stand. So no two pages look the same, also without any picture. */
    private fun light(canvas: Canvas, colour: androidx.compose.ui.graphics.Color) = canvas.drawRect(whole, Paint(Paint.DITHER_FLAG).apply {
        shader = android.graphics.RadialGradient(right - 210 * dot, size.height * 0.46f, size.width * 0.66f, intArrayOf(colour.argb(0.42f), colour.argb(0.17f), colour.argb(0.05f), colour.argb(0f)), floatArrayOf(0f, 0.4f, 0.75f, 1f), Shader.TileMode.CLAMP)
    })

    /** Darker at the top, where the time stands, and at the bottom, where the buttons are. [down]: how far below the top this picture begins. */
    private fun dark(canvas: Canvas, down: Float, floor: androidx.compose.ui.graphics.Color, mode: PorterDuff.Mode?) {
        val pen = Paint(Paint.DITHER_FLAG).apply { mode?.let { xfermode = PorterDuffXfermode(it) } }
        val black = androidx.compose.ui.graphics.Color.Black
        val (top, low) = 150 * dot to size.height - 430 * dot
        pen.shader = LinearGradient(0f, -down, 0f, top - down, intArrayOf(black.argb(0.74f), black.argb(0.5f), black.argb(0f)), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        if (top > down) canvas.drawRect(0f, 0f, canvas.width.toFloat(), top - down, pen)
        pen.shader = LinearGradient(0f, low - down, 0f, size.height - down, intArrayOf(floor.argb(0f), floor.argb(0.5f), floor.argb(0.84f), floor.argb(0.95f)), floatArrayOf(0f, 0.32f, 0.6f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, max(0f, low - down), canvas.width.toFloat(), canvas.height.toFloat(), pen)
    }

    /** Fills the screen with the middle of [art], or with the side a game wants to [keep]. Never stretched. */
    private fun covering(canvas: Canvas, art: Bitmap, keep: Float, smooth: Boolean, on: RectF = whole) {
        val s = max(on.width() / art.width, on.height() / art.height)
        val (w, h) = min(art.width.toFloat(), on.width() / s) to min(art.height.toFloat(), on.height() / s)
        val x = (art.width - w) * keep; val y = (art.height - h) / 2
        canvas.drawBitmap(art, Rect(x.roundToInt(), y.roundToInt(), (x + w).roundToInt(), (y + h).roundToInt()), on, Paint(Paint.DITHER_FLAG).apply { isFilterBitmap = smooth })
    }

    /** The logo is painted into this picture, so it is never cut there. What it leaves free on a wide screen is filled with a soft copy of it. */
    private fun hanging(canvas: Canvas, art: Bitmap, look: Look) {
        val wide = 1280 * k
        if (size.width <= wide * 1.008f) return canvas.drawBitmap(art, null, RectF(size.width - wide, 0f, size.width.toFloat(), size.height.toFloat()), Paint().apply { isFilterBitmap = !look.skin.pixel })
        soft(canvas, art, 0f)
        // Its left edge melts into the soft copy.
        val layer = canvas.saveLayer(size.width - wide, 0f, size.width.toFloat(), size.height.toFloat(), null)
        canvas.drawBitmap(art, null, RectF(size.width - wide, 0f, size.width.toFloat(), size.height.toFloat()), Paint().apply { isFilterBitmap = !look.skin.pixel })
        canvas.drawRect(size.width - wide, 0f, size.width - wide + 90 * dot, size.height.toFloat(), Paint().apply {
            shader = LinearGradient(size.width - wide, 0f, size.width - wide + 90 * dot, 0f, 0, android.graphics.Color.BLACK, Shader.TileMode.CLAMP); xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        })
        canvas.restoreToCount(layer)
    }

    /** A soft, darker copy of [art] over the whole screen. */
    private fun soft(canvas: Canvas, art: Bitmap, keep: Float = 0.5f) {
        val small = Soft.of(art, 64, 3)
        covering(canvas, small, keep, true)
        canvas.drawColor(androidx.compose.ui.graphics.Color.Black.argb(0.45f))
    }

    private fun figure(art: Bitmap, x: Float, y: Float, wide: Float, high: Float, dots: Boolean): Pair<Bitmap, Offset> {
        // Close to 4:3 there is less room beside the buttons: a little smaller, and a little further out.
        val s = if (units.narrow) 0.875f else 1f
        val right = 1280 - x - wide - if (units.narrow) 148 else 0
        val (w, h) = wide * s * k to high * s * k
        return copy(art, w, h, dots) to Offset(size.width - right * k - w, (y + if (units.narrow) 32 else 0) * k)
    }

    private fun copy(art: Bitmap, wide: Float, high: Float, dots: Boolean = false): Bitmap =
        Bitmap.createBitmap(max(1, wide.roundToInt()), max(1, high.roundToInt()), Bitmap.Config.ARGB_8888).also { b ->
            Canvas(b).drawBitmap(art, null, Rect(0, 0, b.width, b.height), Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = !dots })
        }

    /** What stands on the right side ends here, and has this much room: it never lies under the name and the buttons. */
    private val right = size.width * 0.91f
    private val room = right - (units.left + Row.MENU + 56) * dot

    /** The game's cover, whole and in its own shape. Without one the mark stands there, as on our own page: the game's name is already its logo. */
    private fun cover(page: HomePage, colour: androidx.compose.ui.graphics.Color?): Pair<Bitmap, Offset> {
        val high = 430 * k
        val art = page.cover?.let { read(it, high.roundToInt()) } ?: return mark(colour)
        val s = min(high / art.height, room / art.width)
        val b = copy(art, art.width * s, art.height * s)
        return b to Offset(right - b.width, 112 * k + (high - b.height) / 2)
    }

    /** The mark, big and dark: on our own page, and wherever a game brings no picture. There it has a touch of the game's [colour]. */
    private fun mark(colour: androidx.compose.ui.graphics.Color? = null): Pair<Bitmap, Offset> {
        val high = min(480 * dot, room / ParadoxMark.SHAPE)
        val b = Bitmap.createBitmap(max(1, (high * ParadoxMark.SHAPE).roundToInt()), max(1, high.roundToInt()), Bitmap.Config.ARGB_8888)
        LogoMaker.draw(Canvas(b), b.width, b.height) { paradoxMark(Offset.Zero, size.height, if (colour == null) ParadoxMark.shade else ParadoxMark.shade.map { lerp(it, colour, 0.3f) }) }
        return b to Offset(right - b.width, (size.height - high) / 2)
    }

    private companion object {
        /** The tiny scenes for a fast run are never behind a page. */
        const val SMALL = 400
    }
}
