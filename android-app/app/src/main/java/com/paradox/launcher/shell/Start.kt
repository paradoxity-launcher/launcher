// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.paradox.launcher.home.HomePlace
import com.paradox.launcher.parts.Arrive
import com.paradox.launcher.parts.Behind
import com.paradox.launcher.parts.ParadoxMark
import com.paradox.launcher.parts.TURN
import com.paradox.launcher.parts.Wordmark
import com.paradox.launcher.parts.Words
import com.paradox.launcher.parts.lit
import com.paradox.launcher.parts.paradoxMark
import com.paradox.launcher.parts.turning
import com.paradox.launcher.places.PartsPage
import com.paradox.launcher.places.PartsSheet
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.Look
import com.paradox.launcher.ui.theme.ParadoxTokens.House
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The start: three bars become the mark, then comes the name. What it is for happens behind it: the look and the pictures of the game somebody
 * played last are read, and everything the player can meet is drawn once. The first time something is drawn a phone has to prepare it, and that
 * stutters. Here nobody sees it.
 *
 * It never makes anybody wait for itself. As soon as the launcher is ready, Home is there, and any press leaves out the rest of the work.
 * When the launcher needs longer than usual, the picture says so: big files are looked through once after an update or a restart of the phone.
 */
class Start(private val home: HomePlace, /** Every look in memory, the nearest ones first. */ private val looks: () -> List<Look>, private val gone: () -> Unit) {
    /** One page of parts in one look. */
    class Sample(val look: Look, val sheet: PartsSheet)

    /** What is drawn behind the picture right now. */
    var sample by mutableStateOf<Sample?>(null); private set
    /** The bars stand still. What happens behind them may cost a picture now and then, nobody sees it. */
    var joined by mutableStateOf(false)
    /** Home is there, and the picture fades. Until it is gone no press counts: whoever pressed twice to get in would press something they can't see yet. */
    var leaving by mutableStateOf(false); private set
    /** It takes longer than usual to find the games. */
    var waits by mutableStateOf(false); private set
    /** So many pictures were drawn behind it. */
    var drawn = 0; private set
    private var hurried by mutableStateOf(false)

    fun hurry() { hurried = true }
    fun end() = gone()

    /** All the work. It runs with the pictures of the screen, one piece for each. */
    suspend fun run() {
        StartClock.note("first picture")
        val known = snapshotFlow { home.pages.isNotEmpty() }
        if (withTimeoutOrNull(SILENT) { known.first { it } } == null) { waits = true; known.first { it }; waits = false }
        StartClock.note("games known")
        // A picture that takes very long comes later, by itself. The launcher doesn't wait for it.
        withTimeoutOrNull(PATIENCE) { snapshotFlow { home.ready && (joined || hurried) }.first { it } }
        StartClock.note("first page complete")
        val began = withFrameNanos { it }
        var last = began
        suspend fun next(limit: Long = MOST): Boolean { last = withFrameNanos { it }; drawn++; return !hurried && last - began < limit }
        suspend fun parts(look: Look): Boolean {
            for (sheet in PartsSheet.entries) { sample = Sample(look, sheet); if (!next()) return false }
            return true
        }
        // First what is sure to be seen: the look in front, the launcher's own, and one turn to each side. Then the other looks, as far as the time goes.
        val near = listOf(home.look, Look.HOUSE).distinct()
        var goes = !hurried
        if (goes) home.light()
        for (look in near) if (goes) goes = parts(look)
        sample = null
        StartClock.note("$drawn parts drawn")
        if (home.pages.size > 1) {
            while (goes && !home.art.around) goes = next()
            for (quarter in -4..4) if (goes) { home.rehearse(quarter / 4f); goes = next() }
            home.rehearse(null)
        }
        StartClock.note("$drawn with the row")
        for (look in looks().distinct() - near.toSet()) if (goes) goes = parts(look)
        sample = null
        // Until the pictures come in time again: what is still being prepared must not be felt by the first press.
        var calm = 0
        while (!hurried && calm < 3 && last - began < MOST + REST) { val before = last; next(); calm = if (last - before < IN_TIME) calm + 1 else 0 }
        StartClock.note("$drawn, over")
        StartClock.tell(home.pages.joinToString { "${it.id} (${it.build})" })
        leaving = true
    }

    private companion object {
        const val SILENT = 1_900L
        const val PATIENCE = 4_000L
        const val MOST = 1_100_000_000L
        const val REST = 300_000_000L
        const val IN_TIME = 26_000_000L
    }
}

private const val JOINED = 660
private const val NAMED = 1120

@Composable
fun StartPicture(start: Start) {
    val calm = LocalCalm.current
    val time = remember(start) { Animatable(0f) }
    val left = remember(start) { Animatable(1f) }
    LaunchedEffect(start, calm) {
        if (!calm) time.animateTo(JOINED.toFloat(), tween((JOINED - time.value).toInt().coerceAtLeast(0), easing = LinearEasing))
        start.joined = true
        if (calm) time.snapTo(NAMED.toFloat()) else time.animateTo(NAMED.toFloat(), tween(NAMED - JOINED, easing = LinearEasing))
    }
    LaunchedEffect(start) { start.run() }
    val wait by animateFloatAsState(if (start.waits) 1f else 0f, tween(if (calm) 0 else 300), label = "wait")
    val slow by remember { derivedStateOf { wait > 0f } }
    val turn = if (slow) turning(TURN) else null
    LaunchedEffect(start.leaving) { if (start.leaving) { if (!calm) left.animateTo(0f, tween(300, easing = LinearEasing)); start.end() } }

    start.sample?.let { s ->
        Behind(true, Modifier.fillMaxSize()) { key(s) { CompositionLocalProvider(LocalSkin provides s.look) { PartsPage(s.sheet) } } }
    }
    Box(
        Modifier.fillMaxSize().graphicsLayer { alpha = left.value; compositingStrategy = CompositingStrategy.ModulateAlpha }
            // One step from black. A black without any light through it covers everything, and then a phone leaves out what is behind it.
            .drawBehind { drawRect(Color.Black, alpha = if (start.leaving) 1f else 254 / 255f) }
            .semantics { contentDescription = "Paradox" }.pointerInput(start) { awaitEachGesture { awaitFirstDown().consume(); start.hurry() } },
        Alignment.Center
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.width(MARK.dp).height((MARK / ParadoxMark.SHAPE).dp).drawBehind {
                fun part(i: Int) = Arrive.transform(((time.value - 160 * i) / 340f).coerceIn(0f, 1f))
                paradoxMark(Offset.Zero, size.height, ParadoxMark.light, { i -> Offset(size.width * FROM[i].x, size.height * FROM[i].y) * (1 - part(i)) }) { i ->
                    part(i) * if (turn == null || calm) 1f else 1 - wait * (1 - lit(turn.value, i))
                }
            })
            Wordmark(28f, House.ink, Modifier.graphicsLayer { alpha = ((time.value - 620) / 500f).coerceIn(0f, 1f); compositingStrategy = CompositingStrategy.ModulateAlpha })
        }
        if (slow) Words("Getting your games ready", Modifier.align(Alignment.BottomCenter).padding(bottom = 84.dp).graphicsLayer { alpha = wait }, ink = House.dim, house = true)
    }
}

private const val MARK = 150
/** Where each bar comes from, in parts of the mark. */
private val FROM = listOf(Offset(-0.22f, 0f), Offset(0.16f, 0.16f), Offset(0.16f, -0.16f))
