// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.Arrive
import com.paradox.launcher.parts.Hands
import com.paradox.launcher.parts.Letter
import com.paradox.launcher.parts.LocalHands
import com.paradox.launcher.parts.Sign
import com.paradox.launcher.parts.Words
import com.paradox.launcher.parts.rememberFinger
import com.paradox.launcher.parts.signOf
import com.paradox.launcher.parts.tap
import com.paradox.launcher.shell.LocalCalm
import com.paradox.launcher.shell.LocalUnits
import com.paradox.launcher.shell.Stage
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.Look
import com.paradox.launcher.ui.theme.ParadoxTokens.House
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Moves the touch buttons over the paused game. [pad] draws them; they press nothing while this is open. The bar looks like the launcher
 * and not like the game: it lies among the game's own buttons, and nobody should take it for one of them.
 */
@Composable
internal fun TouchEditorScreen(editor: TouchEditor, hands: Hands, calm: Boolean, pad: @Composable (TouchPlaces) -> Unit) {
    val st = editor.state.collectAsState().value ?: return
    Box(Modifier.fillMaxSize().systemGestureExclusion().background(Color.Black.copy(alpha = 0.35f))) {
        pad(st.places)
        val s = st.spot(st.control)
        // White on black, so that it can be seen on every game.
        Box(Modifier.fillMaxSize().drawBehind {
            val at = Offset((s.x - AIR) * density, (s.y - AIR) * density)
            val room = Size((s.w + 2 * AIR) * density, (s.h + 2 * AIR) * density)
            for ((ink, line) in listOf(Color.Black to 5f, Color.White to 2f)) drawRoundRect(ink, at, room, CornerRadius(8 * density), Stroke(line * density))
        })
        Fingers(editor)
        CompositionLocalProvider(LocalHands provides hands, LocalCalm provides calm, LocalSkin provides Look.HOUSE) { Stage(bars = false) { Bar(editor, st) } }
    }
}

/** Between a button and the line around it, in dp. */
private const val AIR = 4f

/** One finger moves the control under it, two make it larger or smaller. Lies over the pad, so nothing is pressed. */
@Composable
private fun Fingers(editor: TouchEditor) = Box(
    Modifier.fillMaxSize().pointerInput(editor) {
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            val hit = editor.at(down.position.x.toDp().value, down.position.y.toDp().value)
            if (hit != null) editor.pick(hit)
            var moving = false
            var moved = Offset.Zero
            try {
                do {
                    val e = awaitPointerEvent()
                    val zoom = e.calculateZoom()
                    moved += e.calculatePan()
                    val two = e.changes.count { it.pressed } > 1
                    // A tap only picks: a little trembling moves nothing.
                    if (!moving && (two || (hit != null && moved.getDistance() > viewConfiguration.touchSlop * 0.7f))) { moving = true; editor.dragStart() }
                    if (moving) { editor.drag(moved.x.toDp().value, moved.y.toDp().value, zoom); moved = Offset.Zero }
                    e.changes.forEach { it.consume() }
                } while (e.changes.any { it.pressed })
            } finally { if (moving) editor.dragEnd() }
        }
    }
)

private const val WIDE = 640
/** Where the bar likes to be, from the top. */
private const val REST = 150

/** What can be done with the chosen button: one before and one after it, smaller, larger, and what can't be done with a finger alone. */
@Composable
private fun BoxScope.Bar(editor: TouchEditor, st: TouchEditorState) {
    val units = LocalUnits.current
    val hands = LocalHands.current
    val high = units.tall(84)
    val tall = 2 * high + 3
    // It never lies on the chosen button: it goes up, or down.
    val s = st.spot(st.control)
    fun free(at: Int) = abs((s.x + s.w / 2) / units.scale - units.wide / 2f) > (WIDE + s.w / units.scale) / 2 + 10 || (s.y + s.h) / units.scale < at - 10 || s.y / units.scale > at + tall + 10
    val top by animateFloatAsState((listOf(REST, 8, units.high - tall - 8).firstOrNull(::free) ?: REST).toFloat(), if (LocalCalm.current) snap() else tween(200, easing = Arrive), label = "bar")
    val line = Color.White.copy(alpha = 0.14f)
    Column(
        Modifier.align(Alignment.TopCenter).graphicsLayer { translationY = top * density }.width(WIDE.dp)
            // A finger on its free parts does nothing to what lies under it.
            .pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false) } }
            .drawBehind {
                drawRect(House.panel)
                drawRect(line, Offset(0f, (high + 1) * density), Size(size.width, density))
                drawRect(Color.White.copy(alpha = 0.2f), style = Stroke(density))
            }.padding(1.dp)
    ) {
        val hidden = st.places.hidden(st.picked)
        val percent = "${((st.places.of[st.picked]?.scale ?: 1f) * 100).roundToInt()}%"
        val name = @Composable { modifier: Modifier -> Words(st.control.name, modifier, Letter.STRONG, lines = 1, align = TextAlign.Center) }
        if (hands.touch) {
            Row(Modifier.fillMaxWidth().height(high.dp), verticalAlignment = Alignment.CenterVertically) {
                Key("\u2039", "Previous button", Modifier.width(high.dp), big = true) { editor.next(-1) }
                name(Modifier.weight(1f))
                Key("\u203a", "Next button", Modifier.width(high.dp), big = true) { editor.next(1) }
                Key("\u2212", "Smaller", Modifier.width(high.dp), big = true) { editor.size(-TouchEditor.SIZE) }
                Words(percent, Modifier.width(80.dp), lines = 1, align = TextAlign.Center)
                Key("+", "Larger", Modifier.width(high.dp), big = true) { editor.size(TouchEditor.SIZE) }
            }
            Row(Modifier.padding(top = 1.dp).fillMaxWidth().height(high.dp), verticalAlignment = Alignment.CenterVertically) {
                Key(if (hidden) "Show" else "Hide", modifier = Modifier.weight(1f)) { editor.hide() }
                Key("Undo", modifier = Modifier.weight(1f), on = st.canUndo) { editor.undo() }
                Key("Reset", modifier = Modifier.weight(1f), on = st.picked in st.places.of) { editor.putBack() }
                Key("Reset all", modifier = Modifier.weight(1.2f), on = st.controls.any { it.key in st.places.of }) { editor.allBack() }
                Key("Done", modifier = Modifier.weight(1f)) { editor.close() }
            }
        } else {
            Row(Modifier.fillMaxWidth().height(high.dp).padding(horizontal = 28.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Signs(Act.TAB_LEFT); name(Modifier.weight(1f)); Signs(Act.TAB_RIGHT)
                Spacer(Modifier.width(28.dp))
                Signs(Act.FAR_UP); Words(percent, Modifier.width(80.dp), lines = 1, align = TextAlign.Center); Signs(Act.FAR_DOWN)
            }
            Row(Modifier.padding(top = 1.dp).fillMaxWidth().height(high.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                Tip("Move", Act.SIDE, Act.UPDOWN); Tip(if (hidden) "Show" else "Hide", Act.OTHER); Tip("Undo", Act.MORE); Tip("Done", Act.BACK)
            }
        }
    }
}

@Composable
private fun Signs(vararg acts: Act) { val set = LocalHands.current.set; for (a in acts) signOf(a, set)?.let { Sign(it) } }

@Composable
private fun Tip(words: String, vararg acts: Act) = Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { Signs(*acts); Words(words, lines = 1) }

@Composable
private fun Key(words: String, says: String = words, modifier: Modifier = Modifier, on: Boolean = true, big: Boolean = false, press: () -> Unit) {
    val finger = rememberFinger()
    Box(
        modifier.fillMaxHeight().tap(finger, if (on) press else null).semantics { contentDescription = says }.drawBehind { if (finger.down) drawRect(Color.White.copy(alpha = 0.14f)) },
        contentAlignment = Alignment.Center
    ) { Words(words, letter = if (big) Letter.HEAD else Letter.TEXT, ink = if (on) House.ink else House.dim.copy(alpha = 0.5f), lines = 1) }
}
