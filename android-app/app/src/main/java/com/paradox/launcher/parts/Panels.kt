// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.parts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.Look
import com.paradox.launcher.skin.Piece
import com.paradox.launcher.ui.theme.ParadoxTokens.House
import kotlinx.coroutines.delay

/** How a panel is used. */
enum class PanelKind {
    /** Beside a list, on the page itself. */
    SIDE,
    /** Over a page. It has a floor of its own, so that nothing shines through the letters. */
    WINDOW,
    /** A question in the middle: more room inside. */
    QUESTION,
    /** A message of one or two lines. */
    MESSAGE
}

/** A panel with what is in it below each other. Letters in here have the colour that can be read on it. [apart]: the room between two parts. */
@Composable
fun Panel(kind: PanelKind, modifier: Modifier = Modifier, padX: Int = 28, padY: Int = 28, apart: Dp = 0.dp, across: Alignment.Horizontal = Alignment.Start, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.panel(kind, padX, padY), Arrangement.spacedBy(apart), across) { OnPanel { content() } }

/** For a part that lays its panel out by itself, with [panel]. */
@Composable
internal fun OnPanel(content: @Composable () -> Unit) = CompositionLocalProvider(LocalSkin provides LocalSkin.current.onPanel, content = content)

/**
 * The panel texts, lists, windows and messages stand on, with the room between its frame and what is in it.
 * [padX], [padY]: that room when the look has no frame of its own.
 */
@Composable
internal fun Modifier.panel(kind: PanelKind, padX: Int = 28, padY: Int = 28): Modifier {
    val look = LocalSkin.current
    val art = if (kind == PanelKind.MESSAGE) strip(look) else look.skin.panel
    val density = LocalDensity.current
    val behind = drawBehind {
        if (kind != PanelKind.SIDE && art.file != null) ground(look)
        piece(look, art, look.skin.colours.ink)
    }
    val cut = art.cut ?: return behind.padding(padX.dp, padY.dp)
    val k = if (look.skin.pixel) density.dot(art.dot) / density.density else art.edge / cut.most
    val inner = if (kind == PanelKind.MESSAGE) 0f else (30 - cut.most * k).coerceIn(0f, 8f) + if (kind == PanelKind.QUESTION) 12f else 0f
    val side = if (kind == PanelKind.MESSAGE) 8f else inner
    return behind.padding((cut.d * k + side).dp, (cut.a * k + inner).dp, (cut.b * k + side).dp, (cut.c * k + inner).dp)
}

/** A message is low, so its frame is thinner. */
private fun strip(look: Look): Piece = look.skin.panel.let { if (look.skin.pixel || it.file == null) it else it.copy(edge = minOf(it.edge, 22f)) }

/** It leaves the corners out, because some frames have cut ones. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.ground(look: Look) {
    val floor = look.skin.colours.floor.copy(alpha = 1f)
    val (thin, thick) = 2 * density to 17 * density
    drawRect(floor, Offset(thin, thick), Size(size.width - 2 * thin, size.height - 2 * thick))
    drawRect(floor, Offset(thick, thin), Size(size.width - 2 * thick, size.height - 2 * thin))
}

/** One key of the keyboard. [held]: Shift stays on. [repeats]: a finger that stays on it presses it again and again. [inside]: more than words, in the ink it gets. */
@Composable
fun Key(words: String, on: Boolean, press: () -> Unit, modifier: Modifier = Modifier, held: Boolean = false, high: Int = 52, repeats: Boolean = false, inside: (@Composable BoxScope.(Color) -> Unit)? = null) {
    val look = LocalSkin.current
    val art = look.skin.row
    val ink = if (on) art.on.ink ?: art.plain?.ink ?: look.skin.colours.ink else art.plain?.ink ?: look.skin.colours.ink
    val finger = rememberFinger()
    var again by remember { mutableStateOf(false) }
    val does by rememberUpdatedState(press)
    if (repeats) LaunchedEffect(again, finger.down) { if (!finger.down) again = false else while (again) { does(); delay(AGAIN_MS) } }
    Box(modifier.height(high.dp).semantics { smallOnPurpose = true }.tap(finger, press, if (repeats) ({ again = true }) else null).drawBehind {
        val p = if (on) art.on else art.plain ?: Piece()
        val light = if (finger.down) pressedLight(p) else null
        if (!on && look === Look.HOUSE) drawRect(House.windowRow, colorFilter = light) else piece(look, p.copy(out = com.paradox.launcher.skin.Sides.NONE), ink, light = light)
        if (held) drawRect(ink, Offset(size.width * 0.3f, size.height - 10 * density), Size(size.width * 0.4f, 3 * density))
    }, Alignment.Center) {
        if (inside != null) inside(ink) else Words(words, ink = ink, lines = 1, align = TextAlign.Center)
    }
}

/** So long between two presses of a key that is held. */
private const val AGAIN_MS = 70L

/** Length of a message's frame on one side, for what is drawn beside it. */
internal fun Density.frame(look: Look): Float = strip(look).let { p -> p.cut?.let { (if (look.skin.pixel) dot(p.dot) / density else p.edge / it.most) * it.most } ?: 0f }
