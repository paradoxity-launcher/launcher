// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.paradox.launcher.account.Mark
import com.paradox.launcher.feel.Feel
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.Arrive
import com.paradox.launcher.parts.Face
import com.paradox.launcher.parts.GoalPicture
import com.paradox.launcher.parts.GoalState
import com.paradox.launcher.parts.Hail
import com.paradox.launcher.parts.LocalHands
import com.paradox.launcher.parts.Note
import com.paradox.launcher.parts.SeatFace
import com.paradox.launcher.parts.Sign
import com.paradox.launcher.parts.Toast
import com.paradox.launcher.parts.fading
import com.paradox.launcher.parts.foldable
import com.paradox.launcher.parts.rememberFinger
import com.paradox.launcher.parts.signOf
import com.paradox.launcher.parts.tap
import com.paradox.launcher.sheet.SheetController
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.Look
import com.paradox.launcher.social.Hailed
import com.paradox.launcher.social.Hails
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** An answer to the last press. */
data class Said(val title: String, val text: String = "") {
    val showMs: Long get() = 4_200L + (title.length + text.length) * 22
}

/** Where news stands. */
enum class NewsAt(internal val from: Float, internal val side: Alignment, /** From the top edge. */ internal val top: Int, /** So far a message pushes it down. */ internal val gives: Int) {
    /** At the upper right, in the launcher. The first line there belongs to messages. */ RIGHT(1f, Alignment.TopEnd, 112, 32),
    /** In the middle of the top edge, over a game: there games have the least. */ MIDDLE(0.5f, Alignment.TopCenter, 34, 104),
    /** At its left end, over a screen of the game's own: titles are in the middle there. */ LEFT(0f, Alignment.TopStart, 34, 104)
}

/** Where a list begins, with some air. */
private const val BESIDE = 484

/** How far from the right edge everything ends that comes in: a list stands at that side, and nothing lies on it. A question and the window for a number are in the middle. */
@Composable
internal fun besides(lists: SheetController): Int {
    val open = lists.state.collectAsState().value.lastOrNull()
    return remember(open) { if (open != null && open.typing == null && open.make()?.question == false) BESIDE else 40 }
}

/** An answer to the last press, at the upper right or in the middle of the top edge, in the look of what is in front. It leaves by itself. [dismiss]: a finger sends it away. */
@Composable
internal fun BoxScope.Message(said: Said?, side: Int, middle: Boolean = false, dismiss: (() -> Unit)?) {
    val units = LocalUnits.current
    val calm = LocalCalm.current
    var last by remember { mutableStateOf<Said?>(null) }
    if (said != null) last = said
    val seen = remember { Animatable(0f) }
    LaunchedEffect(said != null) { if (calm) seen.snapTo(if (said != null) 1f else 0f) else seen.animateTo(if (said != null) 1f else 0f, tween(200, easing = Arrive)) }
    val finger = rememberFinger()
    val words = last ?: return
    if (said == null && seen.value == 0f) return
    // A finger can hit more than the few lines.
    Box(
        Modifier.align(if (middle) Alignment.TopCenter else Alignment.TopEnd).padding(start = 40.dp, top = 34.dp, end = side.dp).widthIn(max = minOf(720, units.wide - side - 40).dp).heightIn(min = units.tap.dp)
            .graphicsLayer { alpha = seen.value; translationY = (seen.value - 1) * 16 * density }.tap(finger, dismiss)
    ) { Note(words.title, words.text) }
}

/**
 * News, one after the other. The circle comes first, the words roll out of it, and at the end back into it. An answer to the player's own press goes first.
 * Nothing here says yes: an invite only opens the question, with Accept and Not now.
 *
 * [may]: now it can be read. [lower]: a message stands there. [press]: what an invite does, null where it can't be pressed. [asked]: whether it can be pressed right now.
 * [inTheWay]: something stands in the middle of the top edge.
 */
@Composable
internal fun BoxScope.Hailing(
    hails: Hails, feel: Feel, at: NewsAt, side: Int, may: Boolean, lower: Boolean, look: (Hailed) -> Look, mark: (String) -> Mark,
    press: (() -> Unit)? = null, asked: (Boolean) -> Unit = {}, inTheWay: (Boolean) -> Unit = {}
) {
    val units = LocalUnits.current
    val hands = LocalHands.current
    var on by remember { mutableStateOf<Hailed?>(null) }
    // It stays where it came until it leaves.
    var there by remember { mutableStateOf(at) }
    val rolled = remember { Animatable(0f) }
    val grown = remember { Animatable(0f) }
    val calm by rememberUpdatedState(LocalCalm.current)
    // While nobody looks there are no pictures, and nothing can roll shut. It would still stand there minutes later, when the player comes back.
    val dark = remember { booleanArrayOf(false) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, hails) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) { dark[0] = true; hails.away() } else if (e == Lifecycle.Event.ON_START) dark[0] = false }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    val now by rememberUpdatedState(at)
    val free by rememberUpdatedState(may && !lower)
    LaunchedEffect(hails) {
        suspend fun come(h: Hailed) = when {
            calm -> { grown.snapTo(1f); rolled.snapTo(1f) }
            h.goal != null -> { grown.snapTo(1f); rolled.animateTo(1f, tween(340, easing = Slides)) }
            else -> coroutineScope {
                launch { grown.animateTo(1f, tween(220, easing = Grows)) }
                delay(190)
                rolled.animateTo(1f, tween(360, easing = Arrive))
            }
        }
        suspend fun leave() {
            val h = on ?: return
            if (h.goal != null && rolled.value == 1f) feel.gone()
            if (!calm && !dark[0]) {
                rolled.animateTo(0f, tween(if (h.goal != null) 340 else 270))
                if (h.goal == null) grown.animateTo(0f, tween(140))
            }
            rolled.snapTo(0f); grown.snapTo(0f)
            on = null
        }
        // The line rolls shut and opens again when the game goes to a screen of its own.
        combine(hails.showing, snapshotFlow { now }) { h, place -> h to if (h?.stays == true) place else null }.distinctUntilChanged().collectLatest { (h, place) ->
            if (h == null) return@collectLatest leave()
            val before = on
            val again = h.sameAs(before) && (place == null || place == there)
            if (!again) {
                leave()
                snapshotFlow { free }.first { it }
                there = now
            }
            on = h
            if (!h.stays && (!again || before?.stays == true)) when { h.goal != null -> feel.earned(); h.bye -> feel.bye(); else -> feel.hello() }
            come(h)
            if (h.stays) awaitCancellation()
            delay(h.showMs)
            leave()
            hails.done()
        }
    }
    val h = on
    val opens = press.takeIf { h?.invite != null }
    SideEffect { asked(opens != null); inTheWay(h != null && there != NewsAt.LEFT) }
    if (h == null) return
    val down = fading(lower, 240)
    CompositionLocalProvider(LocalSkin provides look(h)) {
        if (h.goal != null) {
            // Where the game shows it itself. For fingers in the middle: at the right they have their buttons.
            val art = LocalSkin.current.skin.popup
            val finger = hands.touch
            Toast(LocalSkin.current.skin.word.earned, h.title + if (h.more > 0) " and ${h.more} more" else "",
                (if (finger) Modifier.align(Alignment.TopCenter).padding(top = 34.dp) else Modifier.align(Alignment.TopEnd).padding(top = art.top.dp, end = art.right.dp)).widthIn(max = (units.wide - 80).dp).graphicsLayer {
                    val away = 1f - rolled.value
                    alpha = (rolled.value * 1.7f).coerceAtMost(1f)
                    translationX = if (finger) 0f else away * 1.2f * size.width
                    translationY = (if (finger) -away * 1.7f * size.height else 0f) + down.value * NewsAt.MIDDLE.gives * density
                }) { GoalPicture(h.number, GoalState.POPUP, it) }
        } else Hail(
            foldable(h.title), h.text, { rolled.value },
            Modifier.align(there.side).padding(start = 40.dp, top = there.top.dp, end = side.dp).widthIn(max = (units.wide - side - 40).dp).graphicsLayer { translationY = down.value * there.gives * density },
            there.from, h.stays, opens, if (opens == null || hands.touch) null else signOf(Act.OTHER, hands.set)?.let { name -> { Sign(name) } }
        ) {
            Box(Modifier.graphicsLayer { val g = grown.value; scaleX = 0.3f + 0.7f * g; scaleY = scaleX; alpha = (g * 3).coerceIn(0f, 1f) }) {
                if (h.seat >= 0) SeatFace(h.seat, 84) else Face(mark(h.who), 84)
            }
        }
    }
}

/** A pop-up slides in and stops softly. */
private val Slides = CubicBezierEasing(0.2f, 0.9f, 0.25f, 1f)
/** A circle appears a little too big and settles. */
private val Grows = CubicBezierEasing(0.3f, 1.7f, 0.5f, 1f)
