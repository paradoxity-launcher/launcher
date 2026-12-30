// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.parts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.paradox.launcher.account.Mark
import com.paradox.launcher.account.PictureColor
import com.paradox.launcher.skin.HouseLetters
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.Piece
import com.paradox.launcher.ui.theme.ParadoxTokens.House
import kotlin.math.roundToInt
import kotlin.math.sqrt

// Round is always a person, square is always a game.

/** The dark colour behind a white letter: the player's own colour, quieter. */
internal fun PictureColor.ground(): Color = when (this) {
    PictureColor.GREEN -> House.faceGreen
    PictureColor.ORANGE -> House.faceOrange
    PictureColor.BLUE -> House.faceBlue
    PictureColor.PURPLE -> House.facePurple
    PictureColor.PINK -> House.facePink
    PictureColor.YELLOW -> House.faceYellow
    PictureColor.RED -> House.faceRed
    PictureColor.SILVER -> House.faceSilver
}

/** The colours of the seats at this device, the same everywhere. */
internal val Seats = listOf(House.seatOne, House.seatTwo, House.seatThree, House.seatFour)

/** In a game made of dots a circle is made of dots as well: [across] of them. */
private class Dotted(private val across: Int) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = Outline.Generic(ring(size, across / 2f))

    private fun ring(size: Size, r: Float) = Path().apply {
        val d = size.width / across
        val half = across / 2f
        val left = (0 until across).map { y -> (half - sqrt(maxOf(0f, r * r - (y + 0.5f - half).let { it * it }))).roundToInt() }
        moveTo(left[0] * d, 0f)
        left.forEachIndexed { y, x -> lineTo(x * d, y * d); lineTo(x * d, (y + 1) * d) }
        for (y in across - 1 downTo 0) { val x = across - left[y]; lineTo(x * d, (y + 1) * d); lineTo(x * d, y * d) }
        close()
    }
}

private val Dots = Dotted(14)

/** The name of a player goes on in the next line after its `_`, when it has to. It is never cut. */
internal fun foldable(words: String) = words.replace("_", "_\u200B")

/** A person: their photo, or their first letter on their colour. */
@Composable
fun Face(mark: Mark, size: Int, modifier: Modifier = Modifier, photo: ImageBitmap? = null, pale: Boolean = false) = Round(mark.name.take(1).uppercase().ifBlank { "P" }, mark.color.ground(), size, modifier, photo, pale)

/** Somebody at this device, by the number of the seat (from 0). */
@Composable
fun SeatFace(seat: Int, size: Int, modifier: Modifier = Modifier) = Round("${seat + 1}", Seats[seat % Seats.size], size, modifier, null, false)

@Composable
private fun Round(letter: String, ground: Color, size: Int, modifier: Modifier, photo: ImageBitmap?, pale: Boolean) {
    val shape: Shape = if (LocalSkin.current.skin.pixel) Dots else CircleShape
    Box(modifier.size(size.dp).clip(shape).drawBehind {
        if (photo == null) drawRect(ground) else covering(photo, this.size.toRect())
        // Pale means dark here. Seen through, a letter could not be read on a bright card.
        if (pale) drawRect(House.room.copy(alpha = 0.55f))
    }, Alignment.Center) {
        // Always in house letters, so that a person looks the same over every game.
        if (photo == null) BasicText(letter, style = remember(size, pale) {
            TextStyle(if (pale) Color.White.copy(alpha = 0.7f) else Color.White, (size * 0.56f).sp, FontWeight.SemiBold, fontFamily = HouseLetters, textAlign = TextAlign.Center, platformStyle = PlatformTextStyle(includeFontPadding = false))
        }, maxLines = 1)
    }
}

/** A free place: a ring. With [plus] it can be filled. */
@Composable
fun FreePlace(size: Int, ink: Color, modifier: Modifier = Modifier, plus: Boolean = false) {
    val dots = LocalSkin.current.skin.pixel
    Box(modifier.size(size.dp).alpha(0.55f).drawBehind { ring(ink, dots, dashed = !plus); if (plus) plus(ink) })
}

private fun DrawScope.ring(ink: Color, dots: Boolean, dashed: Boolean) {
    val w = if (dots) size.width / 14 else 2 * density
    if (dots) drawOutlineOf(Dots, ink, w) else drawCircle(ink, size.width / 2 - w / 2, style = Stroke(w, pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(6 * density, 5 * density)) else null))
}

private fun DrawScope.drawOutlineOf(shape: Shape, ink: Color, wide: Float) {
    val inner = Size(size.width - wide, size.height - wide)
    val path = (shape.createOutline(inner, layoutDirection, this) as Outline.Generic).path
    path.translate(Offset(wide / 2, wide / 2))
    drawPath(path, ink, style = Stroke(wide))
}

private fun DrawScope.plus(ink: Color) {
    val (l, w) = size.width * 0.4f to maxOf(1f, size.width / 28)
    drawRect(ink, Offset(center.x - l / 2, center.y - w / 2), Size(l, w)); drawRect(ink, Offset(center.x - w / 2, center.y - l / 2), Size(w, l))
}

/** A person, a free place or a plus on a card. Always a card, never a line in a list. [face]: its picture. */
@Composable
fun Seat(words: String, note: String, on: Boolean, press: () -> Unit, modifier: Modifier = Modifier, high: Int = 250, hold: (() -> Unit)? = null, strong: Boolean = false, face: @Composable (Color) -> Unit) {
    val look = LocalSkin.current
    val art = look.skin.row
    val plain = art.plain ?: Piece()
    val flat = art.on.file == null && art.on.fill.isNotEmpty()
    val colours = look.skin.colours
    val ink = if (on && flat) art.on.ink ?: colours.ink else colours.ink
    val finger = rememberFinger()
    Box(modifier.heightIn(min = high.dp).tap(finger, press, hold)
        .drawBehind {
            val p = if (on && flat) art.on.copy(corner = art.on.corner ?: plain.corner, line = art.on.line ?: plain.line) else plain
            val light = if (finger.down) pressedLight(p) else null
            if (p.file != null || p.fill.isEmpty()) drawRect(colours.floor.copy(alpha = 0.6f), colorFilter = light) else piece(look, p, ink, light = light)
        }
        .drawWithContent { drawContent(); if (on && !flat) look.skin.cell.on.let { piece(look, it, colours.ink, hollow = it.cut != null) } }
        .padding(horizontal = 4.dp, vertical = 10.dp), Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (note.isEmpty()) 14.dp else 8.dp)) {
            face(ink)
            Words(foldable(words), letter = Letter.TEXT, ink = ink, align = TextAlign.Center)
            if (note.isNotEmpty()) Words(note, ink = if (on && flat || strong) ink else colours.dim, align = TextAlign.Center)
        }
    }
}
