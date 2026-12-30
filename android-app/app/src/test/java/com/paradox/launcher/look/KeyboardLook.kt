// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.look

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.paradox.launcher.account.NameRules
import com.paradox.launcher.feel.Feel
import com.paradox.launcher.feel.Speaker
import com.paradox.launcher.feel.Tick
import com.paradox.launcher.keyboard.KeyLayout
import com.paradox.launcher.keyboard.KeyboardController
import com.paradox.launcher.keyboard.KeyboardMemory
import com.paradox.launcher.keyboard.KeyboardWindow
import com.paradox.launcher.keyboard.TextKind
import com.paradox.launcher.keyboard.TextRequest
import com.paradox.launcher.keyboard.Act
import com.paradox.launcher.parts.Hands
import com.paradox.launcher.parts.LocalHands
import com.paradox.launcher.shell.LocalCalm
import com.paradox.launcher.shell.Stage
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.Look
import com.paradox.launcher.skin.SignSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The keyboard: every kind of text, with a controller, a finger and a real keyboard, in the house look and in one of our own. */
class KeyboardLook : PagesLookBase() {
    private class Memory : KeyboardMemory { override var layout = KeyLayout.QWERTY; override var place = 0.5f to 1f }
    private val memory = Memory()
    private val feel = Feel(object : Speaker { override fun say(sound: String, left: Float, right: Float) { heard += sound }; override fun tick(how: Tick) {} })
    private val keys = KeyboardController(feel, memory)
    private var got: String? = "nothing yet"
    private val name = TextRequest("Pick your @name", "", 16, TextKind.NAME, "3 to 16 letters, numbers or _", check = NameRules::problem)
    private fun ask(r: TextRequest, touch: Boolean) = keys.ask(r, touch) { got = it }

    /** Over a page, as in the launcher. */
    private fun over(screen: Screen, look: Look, set: SignSet = SignSet.XBOX, touch: Boolean = screen.touch): Studio.Shown = Studio.show(screen) {
        Stage(Modifier.background(Color(0xFF6A7F95)), touch = screen.touch) {
            CompositionLocalProvider(LocalSkin provides look, LocalCalm provides false, LocalHands provides Hands(set, touch)) { KeyboardWindow(keys) }
        }
    }.also { it.play(120) }

    @Test fun everyScreen() {
        val wrong = ArrayList<String>()
        for (screen in Screen.all + Screen.BIG_LETTERS) for ((which, look) in listOf("house" to Look.HOUSE, "lighthouse" to dressed)) for (touch in listOf(false, true)) {
            if (touch && !screen.touch) continue
            fun Studio.Shown.see(what: String) { play(60); "keys_${which}_${what}_${if (touch) "finger" else "pad"}_${screen.name}".let { n ->
                // With a controller in the hand the keys are small on purpose. The first touch makes them larger.
                wrong += check(save(n), look).filter { touch || !it.startsWith("too small for a finger") }.map { "$n: $it" }
            } }
            ask(name, touch); over(screen, look, SignSet.PLAYSTATION, touch).run {
                see("name"); "marina".forEach(keys::type); see("typed"); if (touch) { keys.act(Act.SYMBOLS); see("numbers") }
                keys.replace("ab", 1); keys.finish(true); see("wrong")
            }
            ask(TextRequest("Search", "The lamp of 1899", 40, done = "Search"), touch); over(screen, look, SignSet.NINTENDO, touch).run {
                see("text"); keys.act(Act.SHIFT); see("shift"); keys.act(Act.SYMBOLS); see("signs"); keys.act(Act.SHIFT); see("more")
                if (touch) { keys.act(Act.PHONE); see("phone") } else { keys.hardware(0, 'x'.code); see("real") }
            }
            ask(TextRequest("How many boats?", "12", 5, TextKind.NUMBER), touch); over(screen, look, touch = touch).see("number")
            keys.finish(false)
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** A finger types, sets the cursor, holds Delete, and a tap beside it takes nothing away. */
    @Test fun aFinger() {
        ask(name, true); val s = over(Screen.HANDHELD, Look.HOUSE); fun press(what: String, held: Long = 60) = s.words(what).let { (x, y) -> s.tap(x, y, held) }
        "marina".forEach { press("$it") }; assertEquals("marina", keys.state.value!!.text)
        press("Space"); press("Numbers"); press("7"); assertEquals("marina_7", keys.state.value!!.text)
        val (x, y) = s.words("@marina_7"); s.tap(x - 200, y); assertTrue("behind the last letter or in front of the first: it stays in the text", keys.state.value!!.cursor in 0..8)
        s.tap(x + 160, y); assertEquals("a tap behind the text", 8, keys.state.value!!.cursor)
        s.tap(30f, 30f); s.tap(60f, s.screen.units.high - 30f); assertEquals("nothing is lost beside it", "marina_7", keys.state.value!!.text); assertTrue(keys.open)
        press("Delete"); assertEquals("marina_", keys.state.value!!.text)
        press("Delete", held = 900); assertTrue("it goes on while it is held: ${keys.state.value!!.text}", keys.state.value!!.text.length < 3)
        press("Cancel"); assertNull(got); assertFalse(keys.open)
    }

    /** It is moved by its title, stays on the screen, and remembers its place. The stick does the same, and rests when it is let go. */
    @Test fun itMoves() {
        ask(name, true); val s = over(Screen.HANDHELD, Look.HOUSE); val (x, y) = s.words("Pick your @name")
        s.push(x, y, x, y - 60); val now = s.words("Pick your @name"); assertEquals("it follows the finger, once that has moved enough to mean it", y - 52, now.second, 9f); assertTrue(memory.place.second in 0.2f..0.95f)
        s.push(now.first, now.second, now.first, -400f); assertEquals("not beyond the edge", 0f, memory.place.second, 0.001f); assertTrue(s.words("Pick your @name").second > 24)
        // A slide on a key is no letter and doesn't move it.
        val (kx, ky) = s.words("g"); s.push(kx, ky, kx, ky + 80); assertEquals(0f, keys.place.second, 0.001f)
        keys.press(KeyEvent.KEYCODE_BUTTON_THUMBR); s.play(32); assertEquals("back in its place", y, s.words("Pick your @name").second, 1f)
        keys.stick = 0f to -1f; s.play(200); val up = keys.place.second; assertTrue("$up", up < 0.9f); keys.stick = 0f to 0f; s.play(32); val rest = keys.place.second; s.play(300)
        assertEquals("it rests", rest, keys.place.second, 0f); assertEquals(rest, memory.place.second, 0f)
        keys.finish(false)
    }
}
