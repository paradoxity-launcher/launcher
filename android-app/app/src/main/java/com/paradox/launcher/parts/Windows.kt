// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.parts

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import com.paradox.launcher.settings.Impact
import com.paradox.launcher.shell.LocalUnits
import com.paradox.launcher.skin.LocalSkin

// Windows lie over a page, which stays visible but dark. One title, one way out: Back closes and changes nothing.

/** The dark in front of the page. A tap beside the window closes it. */
@Composable
fun Dark(strength: Float, beside: () -> Unit, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) =
    Box(modifier.fillMaxSize().drawBehind { drawRect(Color.Black.copy(alpha = strength)) }.pointerInput(beside) { detectTapGestures { beside() } }, content = content)

/**
 * A list. It stands where a page explains things, and grows upwards when it is long.
 * [foot]: what is chosen, explained. All explanations are given at once: the longest one says how much room there is, so nothing moves
 * while somebody goes through the list. [at]: the one to show.
 */
@Composable
fun BoxScope.ListWindow(title: String, text: String = "", foot: List<FootNote> = emptyList(), at: Int = 0, face: (@Composable () -> Unit)? = null, rows: @Composable ColumnScope.() -> Unit) {
    val units = LocalUnits.current
    val most = units.high - 136
    Panel(PanelKind.WINDOW, Modifier.align(Alignment.BottomEnd).padding(end = 64.dp, bottom = 96.dp).width(404.dp).heightIn(minOf(500, most).dp, most.dp)
        .pointerInput(Unit) { detectTapGestures { } }, 26, 24) {
        Row(Modifier.padding(bottom = if (text.isEmpty()) 14.dp else 8.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            face?.invoke()
            Words(title, letter = Letter.HEAD)
        }
        if (text.isNotEmpty()) Words(text, Modifier.padding(bottom = 14.dp), ink = LocalSkin.current.skin.colours.dim)
        CompositionLocalProvider(LocalInWindow provides true) {
            Rolling(Modifier.weight(1f), under = false) { Rows(lines = rows) }
        }
        if (foot.any { it.text.isNotEmpty() || !it.impact.isNone }) Foot(foot, at, if (units.short) 0 else 104)
    }
}

/** What a line of a list means, and what it costs the phone. */
class FootNote(val text: String, val impact: Impact = Impact.NONE)

/** The explanation at the foot of a list. */
@Composable
private fun Foot(notes: List<FootNote>, at: Int, least: Int) {
    val dim = LocalSkin.current.skin.colours.dim
    Layout({ notes.forEach { n -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { if (n.text.isNotEmpty()) Words(n.text, ink = dim); Costs(n.impact, short = true) } } }, Modifier.padding(top = 14.dp).fillMaxWidth().drawBehind { drawRect(dim, Offset(0f, 0f), Size(size.width, density), alpha = 0.3f) }.padding(top = 14.dp)) { all, limits ->
        val placed = all.map { it.measure(limits.copy(minWidth = 0, minHeight = 0)) }
        layout(limits.maxWidth, maxOf(placed.maxOf { it.height }, (least.dp - 14.dp).roundToPx().coerceAtLeast(0)).coerceAtMost(limits.maxHeight)) { placed.getOrNull(at)?.place(0, 0) }
    }
}

/** A question in the middle. The safe answer stands first and is chosen. */
@Composable
fun BoxScope.QuestionWindow(title: String, text: String, foot: String? = null, /** Between the title and the text. */ more: (@Composable ColumnScope.() -> Unit)? = null, /** The answers carry something at their right end. */ wide: Boolean = false, answers: @Composable ColumnScope.() -> Unit) =
    Panel(PanelKind.QUESTION, Modifier.align(Alignment.Center).width(minOf(640, LocalUnits.current.wide - 128).dp).pointerInput(Unit) { detectTapGestures { } }, 44, 40, across = Alignment.CenterHorizontally) {
        Words(title.replace("_", "_\u200B"), letter = Letter.QUESTION, align = TextAlign.Center)
        if (more != null) Column(Modifier.padding(top = 12.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally, more)
        if (text.isNotEmpty()) Words(text, Modifier.padding(top = 12.dp), align = TextAlign.Center)
        Column(Modifier.padding(top = 24.dp).width(if (wide) 520.dp else 408.dp), content = answers)
        if (foot != null) Words(foot, Modifier.padding(top = 14.dp).heightIn(min = 30.dp), ink = LocalSkin.current.skin.colours.dim, align = TextAlign.Center)
    }

/** Something went wrong: what the player needs to know, what exactly it was (quieter, in the launcher's own letters, for whoever helps), and beside it what can be done. All of it on one photo. */
@Composable
fun BoxScope.ProblemWindow(title: String, text: String, exact: List<String>, foot: String, answers: @Composable ColumnScope.() -> Unit) =
    Panel(PanelKind.QUESTION, Modifier.align(Alignment.Center).width(minOf(1120, LocalUnits.current.wide - 64).dp).pointerInput(Unit) { detectTapGestures { } }, 40, 32, across = Alignment.CenterHorizontally) {
        Words(title, letter = Letter.QUESTION, align = TextAlign.Center)
        Row(Modifier.fillMaxWidth().padding(top = 18.dp), Arrangement.spacedBy(28.dp)) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(10.dp)) {
                Words(text)
                Column(Modifier.padding(top = 4.dp), Arrangement.spacedBy(3.dp)) { exact.forEachIndexed { i, l -> Words(l, ink = LocalSkin.current.skin.colours.dim, lines = if (i == 0) 4 else 2, house = true) } }
            }
            Column(Modifier.width(if (LocalUnits.current.narrow) 330.dp else 408.dp)) {
                answers()
                Words(foot, Modifier.padding(top = 12.dp).heightIn(min = 48.dp), ink = LocalSkin.current.skin.colours.dim)
            }
        }
    }

/** A list that may be longer than its room. A frame around the chosen line may stick out a little, and is not cut there. [under]: also at the lower end. */
@Composable
fun Rolling(modifier: Modifier = Modifier, state: ScrollState = rememberScrollState(), under: Boolean = true, content: @Composable () -> Unit) =
    Box(modifier.wider(14.dp, if (under) 14.dp else 0.dp).verticalScroll(state).padding(14.dp)) { content() }

/** Bigger than its place on every side, so that a frame around something at its edge is not cut. */
internal fun Modifier.wider(by: Dp, below: Dp) = layout { child, limits ->
    val more = by.roundToPx()
    val high = more + below.roundToPx()
    val placed = child.measure(limits.offset(2 * more, high))
    layout((placed.width - 2 * more).coerceAtLeast(0), (placed.height - high).coerceAtLeast(0)) { placed.place(-more, -more) }
}

/** The chosen line of a long list stays in sight, with a piece of the next one. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.inSight(on: Boolean, room: Dp = 58.dp): Modifier {
    val ask = remember { BringIntoViewRequester() }
    val size = remember { intArrayOf(0, 0) }
    val more = with(LocalDensity.current) { room.toPx() }
    LaunchedEffect(on) { if (on) ask.bringIntoView(Rect(0f, -more, size[0].toFloat(), size[1] + more)) }
    return onSizeChanged { s: IntSize -> size[0] = s.width; size[1] = s.height }.bringIntoViewRequester(ask)
}
