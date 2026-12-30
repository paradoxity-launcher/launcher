// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import android.view.KeyEvent
import com.paradox.launcher.audio.Sfx
import com.paradox.launcher.audio.UiSounds
import com.paradox.launcher.input.Layer
import com.paradox.launcher.input.Layers
import com.paradox.launcher.keyboard.Act
import com.paradox.launcher.keyboard.KeyLayout
import com.paradox.launcher.keyboard.KeyboardController
import com.paradox.launcher.keyboard.KeyboardMemory
import com.paradox.launcher.keyboard.TextKind
import com.paradox.launcher.keyboard.TextRequest
import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.ui.buttons.PadButton
import com.paradox.launcher.ui.buttons.padLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardTest {
    private object Quiet : UiSounds {
        val heard = ArrayList<Sfx?>()
        override fun play(sfx: Sfx) { heard += sfx }
        override fun playNavigate() = Unit
        override fun playConfirm() = Unit
        override fun playBack() = Unit
        override fun playToggle(on: Boolean) = Unit
        override fun playWall() { heard += null }
    }
    private class Memory : KeyboardMemory { override var layout = KeyLayout.QWERTY; override var place = 0.5f to 1f }
    private val memory = Memory()
    private val k = KeyboardController(Quiet, memory)
    private var got: String? = "nothing yet"
    private fun ask(r: TextRequest, touch: Boolean = false) = k.ask(r, touch) { got = it }
    private val st get() = k.state.value!!
    private fun find(c: Char) = st.keys.withIndex().firstNotNullOf { (r, row) -> row.indexOfFirst { it.char == c }.takeIf { it >= 0 }?.let { r to it } }
    private fun tap(s: String) = s.forEach { c -> find(c).let { (r, i) -> k.use(r, i) } }

    @Test fun typingWithTheControllerButtons() {
        ask(TextRequest("Name", "ab", max = 5))
        k.press(KeyEvent.KEYCODE_BUTTON_L1)
        k.press(KeyEvent.KEYCODE_BUTTON_THUMBL)
        tap("q")
        assertEquals("aQb", st.text)
        k.press(KeyEvent.KEYCODE_BUTTON_Y)
        k.press(KeyEvent.KEYCODE_BUTTON_X)
        k.press(KeyEvent.KEYCODE_BUTTON_X)
        assertEquals("ab", st.text)
        assertEquals(1, st.cursor)
        k.press(KeyEvent.KEYCODE_BUTTON_L2)
        assertTrue(st.symbols)
        k.press(KeyEvent.KEYCODE_BUTTON_R2)
        assertEquals("ab", got)
        assertNull(k.state.value)
    }

    @Test fun cancelKeepsTheOldText() {
        ask(TextRequest("Name", "old"))
        tap("x")
        k.press(KeyEvent.KEYCODE_BUTTON_B)
        assertNull(got)
    }

    @Test fun nothingLongerOrOtherThanAllowed() {
        ask(TextRequest("Name", "abcdefgh", max = 3))
        assertEquals("abc", st.text)
        tap("x")
        assertEquals("abc", st.text)
        ask(TextRequest("@name", kind = TextKind.NAME, max = 16))
        assertFalse(st.shift)
        tap("p_1")
        k.type('!'); k.type(' '); k.type('é')
        assertEquals("p_1", st.text)
        ask(TextRequest("Level", kind = TextKind.NUMBER))
        tap("407")
        k.hardware(0, 'x'.code)
        assertEquals("407", st.text)
    }

    @Test fun doneWaitsUntilTheTextIsFine() {
        ask(TextRequest("@name", kind = TextKind.NAME, check = { if (it.length < 3) "Too short" else null }))
        tap("a")
        assertNull("nobody is corrected while they type", st.problem)
        tap("b")
        k.press(KeyEvent.KEYCODE_BUTTON_R2)
        assertEquals("Too short", st.problem); assertEquals("it stays open", "nothing yet", got)
        tap("c")
        assertNull("the next letter takes the words away", st.problem)
        k.press(KeyEvent.KEYCODE_BUTTON_START)
        assertEquals("abc", got)
    }

    /** A name has letters, digits and _, so it needs no page of signs. A finger has the digits on a page of their own. */
    @Test fun aNameHasOnlyTheKeysItTakes() {
        ask(TextRequest("@name", kind = TextKind.NAME))
        assertFalse(st.has(Act.SYMBOLS)); k.press(KeyEvent.KEYCODE_BUTTON_L2); assertFalse(st.symbols)
        k.press(KeyEvent.KEYCODE_BUTTON_Y); assertEquals("what stands for a space in a name", "_", st.text)
        ask(TextRequest("@name", kind = TextKind.NAME), touch = true)
        assertTrue(st.keys.flatten().none { it.char in '0'..'9' }); assertTrue(st.has(Act.PHONE)); assertFalse(st.has(Act.LEFT))
        k.act(Act.SYMBOLS); assertEquals("1234567890_", st.keys.flatten().mapNotNull { it.char }.joinToString("")); tap("7_"); assertEquals("7_", st.text)
        k.act(Act.PHONE); assertTrue(st.phone); k.phone(false); assertEquals("7_", st.text)
    }

    /** Where nothing goes on, it sounds like that. */
    @Test fun theEndsCanBeHeard() {
        ask(TextRequest("x", "a")); Quiet.heard.clear()
        k.act(Act.RIGHT); k.act(Act.LEFT); k.act(Act.LEFT); assertEquals(listOf(null, Sfx.MOVE, null), Quiet.heard)
        repeat(6) { k.press(KeyEvent.KEYCODE_DPAD_UP) }; assertNull(Quiet.heard.last())
    }

    /** The right stick is only listened to while it is pushed. */
    @Test fun theStick() {
        ask(TextRequest("x")); assertFalse(k.pushed); k.stick = 0.1f to -0.15f; assertFalse(k.pushed); k.stick = 0f to -0.6f; assertTrue(k.pushed)
        ask(TextRequest("y")); assertFalse("a new text starts at rest", k.pushed)
    }

    @Test fun everyLayoutHasEveryLetterAndRowsEndTogether() {
        for (l in KeyLayout.entries) for (kind in TextKind.entries) for (touch in listOf(false, true)) {
            memory.layout = l
            ask(TextRequest("x", kind = kind), touch)
            for (symbols in listOf(false, true)) for (shift in listOf(false, true)) {
                val s = st.copy(symbols = symbols, shift = shift)
                assertEquals("$l $kind touch=$touch", listOf(100L), s.keys.map { r -> Math.round(r.sumOf { it.width.toDouble() } * 10) }.distinct())
                if (!symbols && kind != TextKind.NUMBER) {
                    val letters = s.keys.flatten().mapNotNull { it.char }.filter { it in 'a'..'z' }
                    assertEquals("$l", ('a'..'z').toList(), letters.sorted())
                }
            }
            if (kind == TextKind.NAME) assertTrue("$l has no _", st.keys.flatten().any { it.char == '_' })
        }
    }

    @Test fun everyDigitAndSignCanBeReached() {
        for (touch in listOf(false, true)) {
            ask(TextRequest("x"), touch)
            val all = listOf(false to false, true to false, true to true).flatMap { (sym, shift) -> st.copy(symbols = sym, shift = shift).keys.flatten().mapNotNull { it.char } }.toSet()
            val missing = (('0'..'9') + "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~".toList()).filter { it !in all }
            assertEquals("touch=$touch", emptyList<Char>(), missing)
        }
    }

    @Test fun movingEndsNowhereAndComesBack() {
        ask(TextRequest("x"))
        repeat(20) { k.press(KeyEvent.KEYCODE_DPAD_DOWN) }
        assertEquals(st.keys.lastIndex, st.row)
        repeat(3) { k.press(KeyEvent.KEYCODE_DPAD_RIGHT) }
        repeat(20) { k.press(KeyEvent.KEYCODE_DPAD_UP) }
        assertEquals(0, st.row)
        k.press(KeyEvent.KEYCODE_BUTTON_L2)          // another page: focus stays inside
        k.press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertTrue(st.col in st.keys[st.row].indices)
    }

    @Test fun placeAndLayoutAreRemembered() {
        ask(TextRequest("x"))
        k.moveTo(-4f, 0.25f); k.rest(); k.act(Act.LAYOUT)
        k.finish(false)
        assertEquals(0f to 0.25f, memory.place)
        assertEquals(KeyLayout.AZERTY, memory.layout)
        ask(TextRequest("y"))
        assertEquals(0f to 0.25f, k.place)
        k.press(KeyEvent.KEYCODE_BUTTON_THUMBR)
        assertEquals(0.5f to 1f, memory.place)
    }

    @Test fun fromButtonsToAFingerAndBack() {
        ask(TextRequest("x"))
        val key = st.keys[st.row][st.col]
        k.byTouch(true)
        assertEquals(4, st.keys.size)
        assertEquals(key, st.keys[st.row][st.col])
        k.byTouch(false)
        assertEquals(5, st.keys.size)
        assertEquals(key, st.keys[st.row][st.col])
    }

    @Test fun aRealKeyboard() {
        ask(TextRequest("x", "bc"))
        "A".forEach { k.hardware(KeyEvent.KEYCODE_A, it.code) }
        assertEquals("bcA", st.text)
        k.press(KeyEvent.KEYCODE_DPAD_LEFT)
        k.hardware(KeyEvent.KEYCODE_DEL, 0)
        assertEquals("bA", st.text)
        k.hardware(KeyEvent.KEYCODE_ENTER, 10)
        assertEquals("bA", got)
    }

    @Test fun aButtonNeverCountsForTwoLayers() {
        val layers = Layers()
        val seen = mutableListOf<String>()
        val top = Layer { seen += "top $it"; true }
        assertFalse(layers.down(1))                  // the page gets it and opens the keyboard
        layers.open(top)
        assertTrue(layers.repeat(1)); assertTrue(layers.down(1))
        assertTrue(layers.up(1))                     // the page must not hear the rest of it
        assertEquals(emptyList<String>(), seen)
        assertTrue(layers.down(2))                   // this one closes it
        layers.close(top)
        assertTrue(layers.repeat(2))
        assertTrue(layers.up(2))
        assertEquals(listOf("top 2"), seen)
        assertFalse(layers.down(2)); assertFalse(layers.up(2))
        assertFalse(layers.any)
    }

    @Test fun everyButtonHasALabelInEverySet() {
        for (s in ButtonGlyphStyle.entries) assertEquals(PadButton.entries.size, PadButton.entries.map { padLabel(s, it) }.distinct().size)
        assertEquals("ZR", padLabel(ButtonGlyphStyle.NINTENDO, PadButton.R2))
    }
}
