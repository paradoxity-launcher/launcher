// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.places

import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.paradox.launcher.credits.Credit
import com.paradox.launcher.credits.CreditList
import com.paradox.launcher.feel.Feel
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.Arrive
import com.paradox.launcher.parts.Hint
import com.paradox.launcher.parts.Rolling
import com.paradox.launcher.parts.Words
import kotlinx.coroutines.flow.MutableSharedFlow

/** Whose work is inside the launcher: every open library, on the same cards as the makers of a modpack's mods. A press shows its licence. */
class OpenSource(around: Around, private val list: () -> CreditList, private val licence: (Credit) -> String, private val visit: (String) -> Unit) : Page(around) {
    private val makers = CreditWall(list, around.feel, visit)
    override val name get() = "sources"
    override val title get() = "Open source"
    override val count get() = makers.count
    override val columns get() = makers.columns(units)
    override fun keyOf(i: Int) = makers.keyOf(i)
    override fun leap(i: Int, on: Boolean) = makers.leap(i, on)
    override fun does(i: Int) { val c = list().all[i]; feel.ok(); around.go(TextPage(around, c.name, licence(c))) }
    override fun tap(i: Int) { if (i != at) { feel.move(); choose(i) } else does(i) }
    override fun other(i: Int): Boolean { makers.does(i); return true }
    override val hints get() = listOfNotNull(if (makers.long) Hint(Act.FAR_DOWN, "Next letter") else null, makers.verb(at)?.let { Hint(Act.OTHER, it) }, Hint(Act.YES, "Its licence"), Hint(Act.BACK, "Back"))
    @Composable override fun RowScope.Sum() = makers.Sum()
    @Composable override fun BoxScope.Things() = makers.Cards(at, grid(), columns, { chosen(it) }, ::tap)
    @Composable override fun ColumnScope.Side() { with(makers) { Side(at) } }
}

/** A long text, such as a licence. */
class TextPage(around: Around, override val title: String, private val text: String) : Page(around) {
    private val reader = Reader(around.feel)
    override val name get() = "text"
    override val count get() = 1
    override val explains get() = false
    override val hints get() = listOf(Hint(Act.UPDOWN, "Read on"), Hint(Act.BACK, "Back"))
    override fun press(act: Act, again: Boolean): Boolean {
        when (act) {
            Act.UP -> reader.push(-1)
            Act.DOWN -> reader.push(1)
            Act.FAR_UP -> reader.push(-4)
            Act.FAR_DOWN -> reader.push(4)
            Act.LEFT, Act.RIGHT, Act.YES -> if (!again) feel.wall()
            else -> return super.press(act, again)
        }
        return true
    }
    @Composable override fun BoxScope.Things() { reader.Moves(); Rolling(Modifier.fillMaxSize(), reader.scroll) { Words(text, Modifier.widthIn(max = 1000.dp)) } }
}

/** Moves a text that is longer than its room, a few lines for each push. */
internal class Reader(private val feel: Feel) {
    val scroll = ScrollState(0)
    private val pushes = MutableSharedFlow<Int>(extraBufferCapacity = 8)
    fun push(by: Int) { pushes.tryEmit(by) }

    @Composable
    fun Moves() {
        val step = with(LocalDensity.current) { 96.dp.toPx() }
        LaunchedEffect(Unit) {
            pushes.collect { by ->
                val before = scroll.value
                scroll.animateScrollBy(by * step, tween(120, easing = Arrive))
                if (scroll.value == before) feel.wall() else feel.move()
            }
        }
    }
}
