// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.places

import android.view.KeyEvent
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.BigButton
import com.paradox.launcher.parts.Costs
import com.paradox.launcher.parts.Dark
import com.paradox.launcher.parts.Face
import com.paradox.launcher.parts.FootNote
import com.paradox.launcher.parts.Hint
import com.paradox.launcher.parts.Key
import com.paradox.launcher.parts.Letter
import com.paradox.launcher.parts.ListWindow
import com.paradox.launcher.parts.LocalInWindow
import com.paradox.launcher.parts.Panel
import com.paradox.launcher.parts.PanelKind
import com.paradox.launcher.parts.ProblemWindow
import com.paradox.launcher.parts.QuestionWindow
import com.paradox.launcher.parts.RowLine
import com.paradox.launcher.parts.SignOn
import com.paradox.launcher.parts.Slider
import com.paradox.launcher.parts.Words
import com.paradox.launcher.parts.inSight
import com.paradox.launcher.parts.signs
import com.paradox.launcher.settings.Impact
import com.paradox.launcher.settings.NumberPad
import com.paradox.launcher.settings.NumberSpec
import com.paradox.launcher.sheet.SheetController
import com.paradox.launcher.sheet.SheetRow
import com.paradox.launcher.sheet.Typing
import com.paradox.launcher.shell.LocalUnits
import com.paradox.launcher.shell.WhatButtonsDo
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.Look
import kotlin.math.roundToInt

/**
 * The list on top, as a list, a question or the window for a number. It wears what stands behind it. [tick] changes with what is known outside: a list always shows how things are now. [quiet]: something lies over it, and has the buttons.
 */
@Composable
internal fun BoxScope.Lists(lists: SheetController, look: Look, tick: Any? = null, quiet: Boolean = false) {
    val stack = lists.state.collectAsState().value
    val open = stack.lastOrNull() ?: return
    val list = remember(stack, tick) { derivedStateOf { open.make() } }.value
    if (list == null) { LaunchedEffect(Unit) { lists.closeAll() }; return }
    val typing = open.typing
    val spec = typing?.let { t -> list.rows.firstOrNull { it.id == t.row }?.number }
    CompositionLocalProvider(LocalSkin provides look) {
        // One that opens over another one must not take over how far that was scrolled.
        key(stack.size, typing != null) {
            when {
                typing != null && spec != null -> NumberWindow(lists, "${list.title}: Custom", spec, typing)
                list.question && list.exact.isNotEmpty() -> Dark(0.66f, lists::back) {
                    ProblemWindow(list.title, list.text, list.exact, list.rows.getOrNull(open.focus)?.text.orEmpty()) {
                        list.rows.forEachIndexed { i, r -> BigButton(r.label, i == open.focus, { lists.tap(i) }) }
                    }
                }
                list.question -> Dark(0.66f, lists::back) {
                    QuestionWindow(list.title, list.text, list.rows.getOrNull(open.focus)?.text?.takeIf { list.rows.any { r -> r.text.isNotEmpty() } },
                        wide = list.rows.any { it.value.isNotEmpty() }, more = if (list.lines.isEmpty()) null else ({ for (l in list.lines) Words(l.words, ink = LocalSkin.current.skin.colours.let { if (l.dim) it.dim else it.ink }, align = TextAlign.Center) })) {
                        list.rows.forEachIndexed { i, r ->
                            val sure = r.sure != null && open.sure == r.id
                            BigButton(if (sure) r.sure!! else r.label, i == open.focus, { lists.tap(i) }, note = if (sure) "" else r.value)
                        }
                    }
                }
                else -> Dark(0.6f, lists::back) {
                    ListWindow(list.title, list.text, foot = list.rows.map { FootNote(it.text, it.impact) }, at = open.focus, face = list.face?.let { mark -> { Face(mark, 56) } }) {
                        list.rows.forEachIndexed { i, r -> ListRow(r, i == open.focus, r.sure != null && open.sure == r.id) { lists.tap(i) } }
                    }
                }
            }
        }
        if (typing == null && !quiet) WhatButtonsDo(listOf(Hint(Act.YES, "Choose"), Hint(Act.BACK, "Back")), Modifier.align(Alignment.BottomEnd)) { act -> if (act == Act.BACK) lists.back() else lists.tap(open.focus) }
    }
}

@Composable
private fun ListRow(r: SheetRow, on: Boolean, sure: Boolean, press: () -> Unit) =
    RowLine(if (sure) r.sure.orEmpty() else r.label, on, press, Modifier.inSight(on), value = r.on?.let { if (it) "On" else "Off" } ?: r.value.ifEmpty { if (r.inUse) "Now" else "" }, off = !r.enabled, sure = sure,
        before = r.face?.let { mark -> { Face(mark, 40) } }, after = r.pad?.let { style -> { Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { for (name in signs(style).take(4)) SignOn(name, on, high = 32) } } })

/**
 * Any number the player likes: a slider for the usual range, keys for the rest. It says what will happen and forbids nothing. A number that
 * can't work becomes the nearest one that does, and the window says so before.
 */
@Composable
private fun BoxScope.NumberWindow(lists: SheetController, title: String, spec: NumberSpec, typing: Typing) = Dark(0.6f, lists::back) {
    val units = LocalUnits.current
    val dim = LocalSkin.current.skin.colours.dim
    val n = typing.number
    Panel(PanelKind.WINDOW, Modifier.align(Alignment.TopCenter).padding(top = ((units.high - 80 - minOf(500, units.high - 104)) / 2).coerceAtLeast(12).dp).width(minOf(860, units.wide - 128).dp).height(minOf(500, units.high - 104).dp)
        .pointerInput(Unit) { detectTapGestures { } }, 30, 28, 14.dp) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Words(title, letter = Letter.HEAD, lines = 1)
            Words(if (n == null) "\u2013" else spec.text(n), letter = Letter.NUMBER, lines = 1)
        }
        Row(Modifier.fillMaxWidth().weight(1f), Arrangement.spacedBy(32.dp)) {
            Column(Modifier.weight(1f).fillMaxHeight(), Arrangement.spacedBy(12.dp)) {
                CompositionLocalProvider(LocalInWindow provides true) { Turn(lists, spec, n ?: spec.value, typing.focus == NumberPad.VALUE) }
                val used = n?.let(spec.fix)
                Words(n?.let(spec::advice) ?: if (n == null) "Type a number." else "Any number works. The slider only shows the usual range.", Modifier.heightIn(min = 60.dp), ink = if (n?.let(spec::advice) == null) dim else LocalSkin.current.skin.colours.ink)
                Box(Modifier.heightIn(min = 32.dp)) { Costs(used?.let(spec.impact) ?: Impact.NONE, short = true) }
                Spacer(Modifier.weight(1f))
                BigButton("Use this", typing.focus == NumberPad.USE, lists::useNumber, high = 72)
            }
            Column(Modifier.width(280.dp).fillMaxHeight(), Arrangement.spacedBy(6.dp)) {
                NumberPad.KEYS.chunked(3).forEach { line ->
                    Row(Modifier.fillMaxWidth().weight(1f), Arrangement.spacedBy(6.dp)) {
                        for (k in line) Key(when (k) { NumberPad.CLEAR -> "Clear"; NumberPad.DELETE -> "Del"; else -> "$k" }, typing.focus == NumberPad.placeOf(k), { lists.numberKey(k) }, Modifier.weight(1f).fillMaxHeight())
                    }
                }
            }
        }
    }
    WhatButtonsDo(when (typing.focus) {
        NumberPad.VALUE -> listOf(Hint(Act.SIDE, "Change"), Hint(Act.TAB_RIGHT, "Big steps"), Hint(Act.YES, "Use this"))
        NumberPad.USE -> listOf(Hint(Act.YES, "Use this"))
        else -> listOf(Hint(Act.YES, "Type"))
    } + Hint(Act.BACK, "Keep as it was"), Modifier.align(Alignment.BottomEnd)) { act ->
        when (act) { Act.BACK -> lists.back(); Act.TAB_RIGHT -> lists.stepNumber(true, big = true); Act.YES -> lists.press(KeyEvent.KEYCODE_BUTTON_A); else -> {} }
    }
}

/** Less, a slider, more. The slider follows a finger. */
@Composable
private fun Turn(lists: SheetController, spec: NumberSpec, n: Int, on: Boolean) = Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
    val step = LocalUnits.current.tall(64)
    val look = LocalSkin.current
    val ink = look.skin.row.let { if (on) it.on.ink ?: it.plain?.ink else it.plain?.ink } ?: look.skin.colours.ink
    val density = LocalDensity.current
    Key("\u2212", false, { lists.stepNumber(false) }, Modifier.width(step.dp), high = LocalUnits.current.tall(72))
    RowLine("", on, null, Modifier.weight(1f).pointerInput(spec.lo, spec.hi, spec.step) {
        // The room beside the slider inside of its line.
        val side = 18 * density.density
        fun at(x: Float) = lists.setNumber((((x - side) / (size.width - 2 * side)).coerceIn(0f, 1f) * (spec.hi - spec.lo) / spec.step).roundToInt() * spec.step + spec.lo)
        awaitEachGesture {
            val finger = awaitFirstDown()
            finger.consume(); at(finger.position.x)
            drag(finger.id) { it.consume(); at(it.position.x) }
        }
    }, whole = { Slider((n - spec.lo) / (spec.hi - spec.lo).coerceAtLeast(1).toFloat(), ink, most = Dp.Infinity) })
    Key("+", false, { lists.stepNumber(true) }, Modifier.width(step.dp), high = LocalUnits.current.tall(72))
}
