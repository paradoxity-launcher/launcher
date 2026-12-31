// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.parts

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.paradox.launcher.media.rememberArtBitmap
import com.paradox.launcher.skin.GoalSheet
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.Look
import com.paradox.launcher.ui.theme.ParadoxTokens.House
import kotlin.math.max

/** Which picture of an achievement: not earned yet, earned, or the one in the pop-up. Hidden ones show only that they are there. */
enum class GoalState { MISSING, EARNED, POPUP, HIDDEN }

/** What isn't earned yet has no colour. */
private val Grey = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f); timesAssign(ColorMatrix().apply { setToScale(0.62f, 0.62f, 0.62f, 1f) }) })

/** The picture of achievement [number] in the game's list. [count]: a number on it, when it has to be done several times. */
@Composable
fun GoalPicture(number: Int, state: GoalState, modifier: Modifier = Modifier, count: String = "", roomy: Boolean = true) {
    val look = LocalSkin.current
    Box(modifier.drawBehind {
        val sheet = look.skin.goals
        val picture = look.picture(sheet?.file)
        when {
            state == GoalState.HIDDEN -> lock(look.skin.colours.ink)
            sheet == null || picture == null -> blank(if (state == GoalState.MISSING) look.skin.colours.dim else look.skin.colours.ink)
            else -> goal(look, sheet, picture, number, state, roomy)
        }
    }) {
        if (count.isNotEmpty() && state != GoalState.HIDDEN) Words(count, Modifier.align(Alignment.BottomEnd).drawBehind { drawRect(Color.Black.copy(alpha = 0.8f)) }.padding(horizontal = 9.dp), Letter.TEXT, Color.White, lines = 1)
    }
}

private fun DrawScope.goal(look: Look, sheet: GoalSheet, picture: ImageBitmap, number: Int, state: GoalState, roomy: Boolean) {
    val part = sheet.rows / sheet.states
    val shown = when (state) { GoalState.POPUP -> minOf(2, sheet.states - 1); GoalState.EARNED -> if (sheet.states > 1) 1 else 0; else -> 0 }
    val (w, h) = picture.width / sheet.columns to picture.height / sheet.rows
    // The game has more of them than its sheet: the next pictures on it are the same ones in another state.
    if (number >= sheet.columns * part) return blank(if (state == GoalState.MISSING) look.skin.colours.dim else look.skin.colours.ink)
    val at = IntOffset(number % sheet.columns * w, (number / sheet.columns + shown * part) * h)
    val room = if (roomy && number !in sheet.full) sheet.room / 100 else 0f
    val b = size.toRect().let { Rect(it.left + it.width * room, it.top + it.height * room, it.right - it.width * room, it.bottom - it.height * room) }
    piece(picture, at, IntSize(w, h), IntOffset(b.left.toInt(), b.top.toInt()), IntSize(b.width.toInt(), b.height.toInt()), look.skin.pixel, if (state == GoalState.MISSING && sheet.states == 1) Grey else null)
}

/**
 * One picture of a sheet: [of] dots from [at]. While a picture is made bigger or smaller, the dots beside it are mixed into its edge. Where the
 * next picture lies there, that is a thin line in its colour, so the outermost dots stay away on that side. [sharp]: every dot stays a square, and nothing is mixed.
 */
internal fun DrawScope.piece(sheet: ImageBitmap, at: IntOffset, of: IntSize, toAt: IntOffset, to: IntSize, sharp: Boolean, light: ColorFilter? = null) {
    fun cut(nextToAnother: Boolean) = if (!sharp && nextToAnother) 1 else 0
    val (l, t) = cut(at.x > 0) to cut(at.y > 0)
    val (r, b) = cut(at.x + of.width < sheet.width) to cut(at.y + of.height < sheet.height)
    drawImage(sheet, IntOffset(at.x + l, at.y + t), IntSize(of.width - l - r, of.height - t - b), toAt, to, colorFilter = light, filterQuality = if (sharp) FilterQuality.None else FilterQuality.Low)
}

/** An achievement without a picture: a square in a square. */
private fun DrawScope.blank(ink: Color) {
    val w = 2 * density
    drawRect(ink, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), style = Stroke(w))
    drawRect(ink, Offset(size.width * 0.3f, size.height * 0.3f), Size(size.width * 0.4f, size.height * 0.4f))
}

private fun DrawScope.lock(ink: Color) {
    val w = 2 * density
    drawRect(ink, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), style = Stroke(w))
    val u = size.width * 0.52f / 24
    val (x, y) = size.width * 0.24f to size.height * 0.22f
    drawArc(ink, 180f, 180f, false, Offset(x + 7.5f * u, y + 3.5f * u), Size(9 * u, 9 * u), style = Stroke(2.6f * u))
    drawRect(ink, Offset(x + 6.2f * u, y + 8 * u), Size(2.6f * u, 3.5f * u)); drawRect(ink, Offset(x + 15.2f * u, y + 8 * u), Size(2.6f * u, 3.5f * u))
    drawRect(ink, Offset(x + 4.5f * u, y + 11 * u), Size(15 * u, 10.5f * u))
}

/** What the game draws around the achievement, picture or cover that is chosen. Its middle always stays free. */
private fun DrawScope.chosenRing(look: Look) = look.skin.cell.on.let { piece(look, it, look.skin.colours.ink, hollow = it.cut != null) }

/** One achievement on its page. */
@Composable
fun Cell(number: Int, state: GoalState, on: Boolean, press: () -> Unit, modifier: Modifier = Modifier, count: String = "") {
    val look = LocalSkin.current
    val finger = rememberFinger()
    Box(modifier.size(104.dp).tap(finger, press).drawBehind { look.skin.cell.plain?.let { piece(look, it, look.skin.colours.ink, light = if (finger.down) pressedLight(it) else null) } }
        .drawWithContent { drawContent(); if (on) chosenRing(look) }) {
        GoalPicture(number, state, Modifier.fillMaxSize(), count)
    }
}

/** A picture in the game's own frame. [words]: its name, where the frame has a place for one. */
@Composable
fun Shot(picture: ImageBitmap?, words: String, on: Boolean, press: () -> Unit, modifier: Modifier = Modifier) {
    val look = LocalSkin.current
    val art = look.skin.photo
    val finger = rememberFinger()
    Box(modifier.fillMaxWidth().aspectRatio(art.shape).tap(finger, press)
        .drawBehind {
            if (art.frame.file != null) piece(look, art.frame, look.skin.colours.ink)
            val hole = art.hole
            val b = if (hole == null) size.toRect() else Rect(size.width * hole.d / 100, size.height * hole.a / 100, size.width * (1 - hole.b / 100), size.height * (1 - hole.c / 100))
            if (picture == null) drawRect(House.windowRow, b.topLeft, b.size) else covering(picture, b, if (finger.down) pressedLight(art.frame) else null)
            art.frame.line?.let { drawRect(it, b.topLeft - Offset(thin / 2, thin / 2), Size(b.width + thin, b.height + thin), style = Stroke(thin)) }
        }
        .drawWithContent { drawContent(); if (on) chosenRing(look) }) {
        val at = art.wordsAt
        if (at != null && words.isNotEmpty()) FrameWords(words, at.a, at.b, at.c, at.d, art.wordsFill, art.wordsInk ?: look.skin.colours.ink)
    }
}

@Composable
private fun BoxScope.FrameWords(words: String, top: Float, right: Float, bottom: Float, left: Float, fill: Color?, ink: Color) {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.matchParentSize()) {
        val (w, h) = maxWidth to maxHeight
        Box(Modifier.padding(w * (left / 100), h * (top / 100), w * (right / 100), h * (bottom / 100)).fillMaxSize().drawBehind { fill?.let { drawRect(it) } }.padding(start = 6.dp), Alignment.CenterStart) {
            Words(words, ink = ink, lines = 1)
        }
    }
}

/** Fills [b] with the middle of [picture]. Never stretched. */
internal fun DrawScope.covering(picture: ImageBitmap, b: Rect, light: ColorFilter? = null, keep: Float = 0.5f, smooth: FilterQuality = FilterQuality.Low, alpha: Float = 1f) {
    val k = max(b.width / picture.width, b.height / picture.height)
    val from = IntSize((b.width / k).toInt().coerceIn(1, picture.width), (b.height / k).toInt().coerceIn(1, picture.height))
    drawImage(picture, IntOffset(((picture.width - from.width) * keep).toInt(), (picture.height - from.height) / 2), from,
        IntOffset(b.left.toInt(), b.top.toInt()), IntSize(b.width.toInt(), b.height.toInt()), alpha, colorFilter = light, filterQuality = smooth)
}

/**
 * What stands for the cover of a game that has none: its own background, its figure and its logo, as its look has them. A look without pictures gives
 * its colours, and the name stands on them. [keep]: which side of the wide background stays, 0 the left one.
 */
@Immutable
data class CoverScene(val back: String?, val logo: String?, val figure: String?, val at: Rect, val keep: Float, val floor: Color, val mark: Color, val ink: Color, val dots: Boolean) {
    companion object {
        /** How much of a background, 1280 x 720, a cover shows. */
        internal const val WIDE = 720f * 160 / 214

        /** [colour]: the one a game names itself, for one without a look. 0: none, and then there is nothing to make a cover of. */
        fun of(look: Look, colour: Int = 0): CoverScene? {
            if (look.id == Look.HOUSE.id) return if (colour == 0) null else CoverScene(null, null, null, Rect.Zero, 0.5f, House.floor, Color(colour), House.ink, false)
            val h = look.skin.home; val c = look.skin.colours; val f = h.figure
            val keep = when {
                f != null -> ((f.x + f.wide / 2 - WIDE / 2) / (1280 - WIDE)).coerceIn(0f, 1f)
                // The logo is in the background already, and half of it would be cut off. So the other side is shown.
                h.logoInBack != null -> if (h.logoInBack.a + h.logoInBack.c / 2 > 640) 0f else 1f
                else -> h.keep
            }
            return CoverScene(look.file(h.back)?.path, look.file(h.logo)?.path, look.file(f?.file)?.path, f?.let { Rect(it.x, it.y, it.x + it.wide, it.y + it.high) } ?: Rect.Zero, keep, c.floor, if (colour != 0) Color(colour) else c.mark, c.ink, look.skin.pixel)
        }
    }
}

/** Draws it as big as the place is. */
private fun DrawScope.scene(s: CoverScene, back: ImageBitmap?, figure: ImageBitmap?, logo: ImageBitmap?, light: ColorFilter?) {
    val smooth = if (s.dots) FilterQuality.None else FilterQuality.Medium
    if (back == null) {
        drawRect(s.floor)
        drawRect(Brush.radialGradient(0f to s.mark.copy(alpha = 0.5f), 0.55f to s.mark.copy(alpha = 0.18f), 1f to s.mark.copy(alpha = 0.04f), center = Offset(size.width / 2, size.height * 0.3f), radius = size.height * 0.8f))
        val high = size.height * 0.44f
        paradoxMark(Offset((size.width - high * ParadoxMark.SHAPE) / 2, size.height * 0.09f), high, ParadoxMark.shade.map { lerp(it, s.mark, 0.3f) })
        if (light != null) drawRect(Color.Black.copy(alpha = 0.3f))
    } else clipRect {
        covering(back, size.toRect(), light, s.keep, smooth)
        val k = size.height / 720; val left = s.keep * (1280 - CoverScene.WIDE)
        if (figure != null) whole(figure, Rect((s.at.left - left) * k, s.at.top * k, (s.at.right - left) * k, s.at.bottom * k), smooth = smooth, light = light)
        drawRect(Brush.verticalGradient(0.42f to s.floor.copy(alpha = 0f), 1f to s.floor.copy(alpha = 0.92f)))
    }
    if (logo == null) return
    val k = minOf(size.width * 0.86f / logo.width, size.height * 0.34f / logo.height)
    val (w, h) = logo.width * k to logo.height * k
    whole(logo, Rect(Offset((size.width - w) / 2, size.height * 0.95f - h), Size(w, h)), smooth = if (s.dots && k >= 1) FilterQuality.None else FilterQuality.Medium, light = light)
}

/**
 * A game in the list of all games: its cover, whole, and what there is to say about it. [pale]: it isn't ready to be played.
 * [most]: how wide its place is. A wide cover gets lower there, so that all of them stand on one line. [high]: how high its place is.
 */
@Composable
fun Cover(picture: ImageBitmap?, name: String, note: String, on: Boolean, press: () -> Unit, modifier: Modifier = Modifier, pale: Boolean = false, part: Float? = null, hold: (() -> Unit)? = null, most: Float = Float.MAX_VALUE, high: Int = 214, scene: CoverScene? = null) {
    val look = LocalSkin.current
    val finger = rememberFinger()
    val made = scene.takeIf { picture == null }
    val back = rememberArtBitmap(made?.back, 768); val figure = rememberArtBitmap(made?.figure, 512); val logo = rememberArtBitmap(made?.logo, 320)
    val shape = if (picture == null) 160f / 214 else (picture.width / picture.height.toFloat()).coerceIn(0.5f, 1.6f)
    val wide = minOf(high * shape, most)
    Column(modifier.width(wide.dp).tap(finger, press, hold), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height((high - wide / shape).dp))
        Box(Modifier.size(wide.dp, (wide / shape).dp).drawBehind {
            val light = if (finger.down) pressedLight(look.skin.panel) else if (pale) Pale else null
            if (picture != null) whole(picture, size.toRect(), light = light) else if (made != null) scene(made, back, figure, logo, light) else drawRect(House.shadeMiddle)
            part?.let { bar(it, Color.White) }
            if (on) chosenRing(look)
        }) {
            // A game without a cover says its name, in the letters of the house: the ones in front belong to another game, and wide ones break words here.
            if (picture == null && made?.logo == null) CoverName(name, wide - 24, Modifier.align(Alignment.BottomStart).padding(12.dp), made?.ink ?: House.ink)
        }
        // The word may be a little wider than a narrow cover: there is a gap on both sides.
        CoverNote(note, maxOf(wide, if (most == Float.MAX_VALUE) 0f else most + 12), if (on) look.skin.colours.ink else look.skin.colours.dim)
    }
}

/** The same cover, small, in front of a line that says the name itself. A game with neither a cover nor a look has an empty frame. */
@Composable
fun SmallCover(picture: ImageBitmap?, scene: CoverScene?, modifier: Modifier = Modifier) {
    val made = scene.takeIf { picture == null }
    val back = rememberArtBitmap(made?.back, 256); val figure = rememberArtBitmap(made?.figure, 160); val logo = rememberArtBitmap(made?.logo, 160)
    Box(modifier.size(if (picture != null) 54.dp else 49.dp, 66.dp).drawBehind {
        when {
            picture != null -> whole(picture, fitted(picture, size.toRect()))
            made != null -> scene(made, back, figure, logo, null)
            else -> { drawRect(House.shadeMiddle); drawRect(House.panelLine, style = Stroke(density)) }
        }
    })
}

/** The word below a cover. It is never cut: where a game's letters are too wide for it, they get narrower. */
@Composable
private fun CoverNote(note: String, room: Float, ink: Color) {
    val look = LocalSkin.current
    val density = LocalDensity.current
    val measure = rememberTextMeasurer(4)
    val own = look.text != null && look.canWrite(note)
    val down = if (own) look.skin.letters.down * (if (look.skin.pixel) density.dot(2.4f) / density.density else 1f) else 0f
    val style = remember(note, room, density, look) {
        val plain = density.letterStyle(look, Letter.TEXT, own)
        // Tried, not worked out: the letters of some games don't get narrower by exactly as much as they are told.
        fun wide(s: TextStyle) = measure.measure(note, s, softWrap = false).size.width / density.density + 1
        generateSequence(1f) { it - 0.03f }.takeWhile { it >= NARROWEST }.map { if (it == 1f) plain else plain.copy(textGeometricTransform = TextGeometricTransform(it)) }.firstOrNull { wide(it) <= room }
            ?: plain.copy(textGeometricTransform = TextGeometricTransform(NARROWEST))
    }
    BasicText(note, Modifier.offset(y = down.dp).padding(top = 10.dp).heightIn(min = 32.dp).requiredWidth(room.dp), style.copy(color = ink, textAlign = TextAlign.Center), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
}

/** Letters as high as everywhere, but narrower when the longest word needs it: "Lighthouse" must not end in a line with one e. [room]: how wide the place for it is. */
@Composable
private fun CoverName(name: String, room: Float, modifier: Modifier, ink: Color) {
    val look = LocalSkin.current
    val density = LocalDensity.current
    val measure = rememberTextMeasurer(4)
    val style = remember(name, room, density) {
        val plain = density.letterStyle(look, Letter.COVER, own = false)
        val longest = name.split(' ').maxOf { measure.measure(it, plain, softWrap = false).size.width } / density.density + 1
        if (longest <= room) plain else plain.copy(textGeometricTransform = TextGeometricTransform((room / longest).coerceAtLeast(NARROWEST)))
    }
    BasicText(name, modifier, style.copy(color = ink), maxLines = 7, overflow = TextOverflow.Ellipsis)
}

/** Narrower than this, letters are hard to read. */
private const val NARROWEST = 0.66f

private val Pale = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0.4f); timesAssign(ColorMatrix().apply { setToScale(0.7f, 0.7f, 0.7f, 1f) }) })

/** The last place in that list: add a game. */
@Composable
fun PlusCover(words: String, on: Boolean, press: () -> Unit, modifier: Modifier = Modifier, high: Int = 214) {
    val look = LocalSkin.current
    val finger = rememberFinger()
    Column(modifier.width(149.dp).tap(finger, press), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(149.dp, high.dp).drawBehind {
            drawRect(look.skin.colours.ink.copy(alpha = if (finger.down) 0.6f else 0.3f), Offset(thin / 2, thin / 2), Size(size.width - thin, size.height - thin), style = Stroke(thin))
            val (w, l) = 3 * density to 44 * density
            drawRoundRect(look.skin.colours.ink, Offset(center.x - l / 2, center.y - w / 2), Size(l, w), CornerRadius.Zero)
            drawRoundRect(look.skin.colours.ink, Offset(center.x - w / 2, center.y - l / 2), Size(w, l), CornerRadius.Zero)
            if (on) chosenRing(look)
        })
        Words(words, Modifier.padding(top = 10.dp).heightIn(min = 32.dp), ink = if (on) look.skin.colours.ink else look.skin.colours.dim, lines = 1)
    }
}
