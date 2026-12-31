// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.parts

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.draw
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.paradox.launcher.shell.LocalUnits
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.Look
import com.paradox.launcher.skin.Piece
import com.paradox.launcher.ui.theme.ParadoxTokens.House

/**
 * One of the big buttons of a menu. [note]: what there is to know beside its words, quieter ("2 h 05 m"). It never moves them: they stay on
 * their line, and without room for all of it there is [brief], or nothing. [part]: how far something is, 0 to 1.
 * [on]: chosen. [down]: a controller presses it right now, a finger shows by itself.
 */
@Composable
fun BigButton(
    words: String, on: Boolean, press: (() -> Unit)?, modifier: Modifier = Modifier, note: String = "", down: Boolean = false,
    part: Float? = null, high: Int = 80, hold: (() -> Unit)? = null, brief: String = ""
) {
    val look = LocalSkin.current
    val art = look.skin.button
    val plain = art.plain ?: Piece()
    val chosen = art.on
    val colours = look.skin.colours
    val quiet = plain.ink ?: colours.ink
    val ink = if (on) chosen.ink ?: quiet else quiet
    val finger = rememberFinger()
    val held = down || finger.down
    // Without a plain look the chosen one grows in from the middle.
    val see by fading(on, if (plain.bare) 140 else 80)
    val wide by fading(on, 220)
    val density = LocalDensity.current
    val pad = { n: Float? -> n?.let { (density.length(it, plain, look) / density.density).dp } ?: 28.dp }
    Box(
        modifier.fillMaxWidth().height(LocalUnits.current.tall(high).dp).tap(finger, press, hold)
            .drawBehind {
                ground(look, plain, chosen, ink, on, held, see, wide)
                part?.let { bar(it, ink) }
            }
            .padding(start = pad(plain.padLeft), end = pad(plain.padRight)),
        Alignment.Center
    ) { OneLine(words, listOf(note, brief).filter { it.isNotEmpty() }, ink, if (on) chosen.note ?: ink else plain.note ?: colours.dim, art.left) }
}

/** The words of a button, and beside them the first of the [notes] that has room there. Words that are too long by themselves take two lines. */
@Composable
private fun OneLine(words: String, notes: List<String>, ink: Color, quiet: Color, left: Boolean) = Layout({
    Words(words, letter = Letter.BUTTON, ink = ink, lines = 2, align = if (left) TextAlign.Start else TextAlign.Center)
    for (n in notes) Words(n, letter = Letter.NOTE, ink = quiet, lines = 1, even = true)
}) { all, room ->
    val gap = 16.dp.roundToPx()
    val wide = all[0].maxIntrinsicWidth(Constraints.Infinity) + gap
    val note = all.drop(1).firstOrNull { wide + it.maxIntrinsicWidth(Constraints.Infinity) <= room.maxWidth }?.measure(Constraints())
    val beside = if (note == null) 0 else gap + note.width
    val text = all[0].measure(Constraints(maxWidth = room.maxWidth - beside))
    val high = maxOf(text.height, note?.height ?: 0)
    layout(room.maxWidth, high) {
        val from = if (left) 0 else (room.maxWidth - text.width - beside) / 2
        text.place(from, (high - text.height) / 2)
        note?.place(if (left) room.maxWidth - note.width else from + text.width + gap, (high - note.height) / 2)
    }
}

/** What a button stands on. [see] and [wide]: how far the chosen look has come, 0 to 1. */
private fun DrawScope.ground(look: Look, plain: Piece, chosen: Piece, ink: Color, on: Boolean, held: Boolean, see: Float, wide: Float) {
    fun light(p: Piece) = if (held) pressedLight(p) else null
    when {
        plain.bare -> if (see > 0f) piece(look, chosen, ink, size.toRect().narrowed(0.6f + 0.4f * wide), alpha = see, light = light(chosen))
        on && (chosen.file != null || chosen.inside == null) -> piece(look, if (chosen.inside == null) chosen else chosen.copy(fill = emptyList()), ink, light = light(chosen))
        else -> piece(look, plain, ink, light = light(plain))
    }
    inside(look, chosen, ink, see)
}

/** The game's frame stays, and what is chosen lights up inside of it. */
private fun DrawScope.inside(look: Look, chosen: Piece, ink: Color, see: Float) = chosen.inside?.let { s ->
    if (see > 0f) piece(look, Piece(fill = chosen.fill, across = chosen.across, corner = chosen.corner), ink,
        Rect(length(s.d, chosen, look), length(s.a, chosen, look), size.width - length(s.b, chosen, look), size.height - length(s.c, chosen, look)), alpha = see)
}

/**
 * One of the game's signs as a small button of its own. Until somebody goes there it is only a sign beside a line, and then the ground of the game's
 * buttons appears behind it. [said]: what somebody hears who listens to the screen. [around]: how much further than its ground a finger finds it.
 */
@Composable
fun SignButton(name: String, said: String, on: Boolean, press: (() -> Unit)?, modifier: Modifier = Modifier, down: Boolean = false, around: Int = 0, hold: (() -> Unit)? = null) {
    val look = LocalSkin.current
    val plain = look.skin.small.plain ?: Piece()
    val chosen = look.skin.small.on
    val finger = rememberFinger()
    val held = down || finger.down
    val lit = on || held
    val see by fading(lit, 100)
    val frame = if (chosen.inside == null) chosen else if (chosen.file != null) chosen.copy(fill = emptyList()) else plain
    val ink = if (lit) chosen.ink ?: plain.ink ?: look.skin.colours.ink else look.skin.colours.ink
    Box(modifier.tap(finger, press, hold).semantics { contentDescription = said }.padding(around.dp).drawBehind {
        // Frames are made for a big button. Here they are drawn smaller, but dots always stay whole.
        if (see > 0f) draw(Density(density * if (look.skin.pixel) 1f else 0.68f, fontScale), layoutDirection, drawContext.canvas, size) {
            piece(look, frame, ink, alpha = see, light = if (held) pressedLight(frame) else null)
            inside(look, chosen, ink, see)
        }
    }.padding(SIGN_SIDE.dp, 3.dp), Alignment.Center) {
        Sign(name, high = 48, ink = ink, paper = if (lit) chosen.fill.firstOrNull()?.colour ?: House.room else House.room)
    }
}

/** The ground of a [SignButton] reaches this far beyond its sign. */
const val SIGN_SIDE = 9

private fun Rect.narrowed(k: Float) = Rect(center.x - width / 2 * k, top, center.x + width / 2 * k, bottom)

/** How far something is, along the lower edge of a part. */
internal fun DrawScope.bar(part: Float, ink: Color, high: Float = 6f) {
    val h = high * density
    drawRect(House.track.copy(alpha = 0.45f), Offset(0f, size.height - h), Size(size.width, h))
    drawRect(ink, Offset(0f, size.height - h), Size(size.width * part.coerceIn(0f, 1f), h))
}
