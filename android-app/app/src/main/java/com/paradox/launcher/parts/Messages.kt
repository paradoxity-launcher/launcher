// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.parts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.paradox.launcher.shell.LocalUnits
import com.paradox.launcher.skin.LocalSkin

// Three kinds of messages, and never two at once. They leave by themselves, and none of
// them ever stands at the bottom, where the buttons are.

/** What the game shows for an achievement. [small] is the line above the [title]. */
@Composable
fun Toast(small: String, title: String, modifier: Modifier = Modifier, picture: @Composable (Modifier) -> Unit) {
    val look = LocalSkin.current
    val art = look.skin.popup
    val p = art.piece
    val density = LocalDensity.current
    val u = { n: Float -> density.length(n, p, look) / density.density }
    // A pop-up of a pixel game is one picture and keeps its size.
    val own = if (look.skin.pixel && p.cut == null) look.picture(p.file) else null
    val high = own?.let { u(it.height.toFloat()) } ?: art.high
    val ink = p.ink ?: look.skin.colours.ink
    Row(
        modifier.height(high.dp).widthIn(min = (own?.let { u(it.width.toFloat()) } ?: art.wide).dp).drawBehind { piece(look, p, ink, atRight = true) }
            .padding(start = u(p.padLeft ?: 24f).dp, end = u(p.padRight ?: 24f).dp),
        Arrangement.spacedBy(u(art.gap).dp), Alignment.CenterVertically
    ) {
        picture(Modifier.size((art.picture?.let(u) ?: 64f).dp))
        Column {
            Words(small, ink = p.note ?: ink, lines = 1)
            Words(title, letter = Letter.POPUP, ink = ink, lines = 1)
        }
    }
}

/** An answer to what was just pressed: one or two lines, no picture. */
@Composable
fun Note(title: String, text: String = "", modifier: Modifier = Modifier) = Panel(PanelKind.MESSAGE, modifier, 26, 16) { TwoLines(title, text) }

@Composable
private fun TwoLines(title: String, text: String) {
    Words(title, letter = Letter.STRONG)
    if (text.isNotEmpty()) Words(text, ink = LocalSkin.current.skin.colours.dim)
}

/**
 * News from people. Closed it is only their circle. Then the circle rolls to the left and leaves the words behind.
 * [rolled]: 0 closed, 1 open. [from]: where the closed circle stands, 1 at the right end, 0.5 in the middle, 0 at the left end.
 * [keeps]: it stays as wide as it once was, for words with a number that counts up. [sign]: the button that opens it, where there is one.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun Hail(
    title: String, text: String, rolled: () -> Float, modifier: Modifier = Modifier, from: Float = 1f, keeps: Boolean = false,
    press: (() -> Unit)? = null, sign: (@Composable () -> Unit)? = null, face: @Composable () -> Unit
) {
    val look = LocalSkin.current
    val finger = rememberFinger()
    val framed = look.skin.panel.cut != null
    val least = if (press == null) 0 else LocalUnits.current.tap
    val widest = remember { IntArray(1) }
    Layout(contents = listOf({
        // The bar begins behind the middle of the circle, so any frame fits. It is seen from there to where the circle's other end would roll to.
        Row(Modifier.semantics { if (rolled() == 0f) invisibleToUser() }.drawWithContent {
            val r = rolled()
            val way = (size.width - 42 * density) * (1f - r)
            if (r > 0f) clipRect(left = way * from, right = size.width - way * (1f - from)) { this@drawWithContent.drawContent() }
        }
            .then(if (framed) Modifier.panel(PanelKind.MESSAGE).padding(start = 30.dp) else Modifier.panel(PanelKind.MESSAGE, 0, 0).padding(start = 60.dp, end = 28.dp, top = 6.dp, bottom = 6.dp)),
            Arrangement.spacedBy(22.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f, fill = false)) { OnPanel { TwoLines(title, text) } }
            sign?.let { OnPanel(it) }
        }
    }, face), modifier.tap(finger, press)) { (bars, faces), limits ->
        val round = faces.first().measure(Constraints())
        val half = round.width / 2
        val most = (limits.maxWidth - half).coerceAtLeast(0)
        val bar = bars.first().measure(limits.copy(minWidth = if (keeps) minOf(widest[0], most) else 0, minHeight = minOf(74.dp.roundToPx(), limits.maxHeight), maxWidth = most))
        widest[0] = bar.width
        val high = maxOf(round.height, bar.height + 10.dp.roundToPx(), least.dp.roundToPx())
        layout(half + bar.width, high) {
            bar.place(half, (high - bar.height) / 2)
            // The whole way to the left end, however long the words are.
            round.placeWithLayer(0, (high - round.height) / 2) { translationX = (half + bar.width - round.width) * from * (1f - rolled()) }
        }
    }
}
