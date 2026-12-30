// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.feel.Feel
import com.paradox.launcher.feel.Speaker
import com.paradox.launcher.feel.Struck
import com.paradox.launcher.feel.Tick
import com.paradox.launcher.skin.HouseSkin
import com.paradox.launcher.skin.Look
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What SOUND.md asks of every sound: it answers at once, it isn't silent, it can be heard on the small speaker of a phone. */
class VoiceTest {
    private val all = (0 until Struck.NOTES).flatMap { listOf("pass$it" to Struck.pass(it), "land$it" to Struck.land(it)) } + Struck.house.toList()

    @Test fun everySoundAnswersAtOnce() {
        for ((name, strikes) in all) {
            val s = Struck.sound(strikes)
            val peak = s.maxOf { abs(it) }
            assertTrue("$name peaks at $peak", peak in 0.03f..0.95f)
            val start = s.indexOfFirst { abs(it) > peak * 0.1f } * 1000f / Struck.RATE
            assertTrue("$name starts after $start ms", start < 10)
            assertTrue("$name ends without a click", s.takeLast(8).all { abs(it) < 0.004f })
        }
    }

    /** How much of a sound lies above [hz]. A phone's speaker is weak below 300. */
    private fun above(s: FloatArray, hz: Double): Double {
        // A plain first order filter is enough to tell bass from the rest.
        val k = 1 / (1 + 2 * PI * hz / Struck.RATE)
        var y = 0.0; var x = 0.0; var high = 0.0; var sum = 0.0
        for (v in s) { y = k * (y + v - x); x = v.toDouble(); high += y * y; sum += v * v }
        return high / sum
    }

    @Test fun aPhoneCanPlayThem() {
        for ((name, strikes) in all) if (name.startsWith("pass") || name.startsWith("land")) assertTrue("$name: ${above(Struck.sound(strikes), 300.0)}", above(Struck.sound(strikes), 300.0) > 0.4)
    }

    @Test fun theLogoLandsLouderThanItPasses() {
        fun loudest(s: FloatArray) = s.toList().windowed(Struck.RATE / 20, Struck.RATE / 100, true).maxOf { w -> 20 * log10(sqrt(w.sumOf { (it * it).toDouble() } / (Struck.RATE / 20))) }
        for (n in 0 until 5) assertTrue(loudest(Struck.sound(Struck.land(n))) > loudest(Struck.sound(Struck.pass(n))) + 2)
    }

    /** The same numbers as in the preview, where the user heard it (workshop, frame/voice.js). */
    @Test fun itIsTheVoiceOfThePreview() {
        fun same(s: FloatArray, size: Int, vararg at: Double) {
            assertEquals(size, s.size)
            listOf(100, 500, 1000, 2400, 5000).forEachIndexed { i, n -> assertEquals("dot $n", at[i], s[n].toDouble(), 2e-6) }
        }
        val pass = Struck.sound(Struck.pass(0))
        same(pass, 10081, -0.119962, -0.072734, 0.107582, 0.000511, -0.014470)
        same(Struck.sound(Struck.land(0)), 20401, -0.120034, -0.036127, 0.139414, 0.009820, -0.080194)
        same(Struck.sound(Struck.house.getValue("ok")), 14400, -0.102377, -0.162685, 0.181010, 0.011645, -0.053145)
        val file = Struck.wav(pass)
        assertEquals(44 + 2 * pass.size, file.size); assertEquals("RIFF", String(file, 0, 4))
    }

    private class Book : Speaker {
        val said = ArrayList<String>()
        override fun say(sound: String, left: Float, right: Float) { said += sound + if (left == right) "" else if (left > right) " left" else " right" }
        override fun tick(how: Tick) { said += how.name.lowercase() }
        fun take() = said.joinToString().also { said.clear() }
    }

    @Test fun onlyTheGameInFrontIsHeard() {
        val book = Book()
        val feel = Feel(book)
        feel.move(); feel.wall()
        assertEquals("the launcher's own page", "move, light, wall", book.take())
        feel.look = Look(HouseSkin.skin.copy(id = "game", sounds = mapOf("move" to "m.wav")))
        feel.move(); feel.wall(); feel.ok()
        assertEquals("what it lacks stays silent, ours never stands in for it", "game/move, light, game/ok, clear", book.take())
        feel.look = Look(HouseSkin.skin.copy(id = "game"))
        feel.move()
        assertEquals("a game without any sounds", "move, light", book.take())
        feel.pass(7, 1, 0f); feel.land(12, 0f)
        assertEquals("turning is always ours", "pass7 right, light, land2, firm", book.take())
    }

    /** A recorded hit brings the feel, the note stays ours, and nothing breaks when there is no recording. */
    @Test fun aRecordedHitGetsTheGamesNote() {
        val hit = FloatArray(2400) { i -> (.5 * sin(2 * PI * 1810 * i / Struck.RATE) * exp(-i / 300.0)).toFloat() }
        fun has(s: FloatArray, hz: Double): Double { var a = 0.0; var b = 0.0; for (i in s.indices) { a += s[i] * sin(2 * PI * hz * i / Struck.RATE); b += s[i] * cos(2 * PI * hz * i / Struck.RATE) }; return sqrt(a * a + b * b) }
        for (n in 0 until Struck.NOTES) for (part in listOf(Struck.pass(n), Struck.land(n))) {
            val s = Struck.on(hit, n, part)
            assertTrue("never too loud", s.all { abs(it) < 1f })
            assertTrue("the note of game $n can be heard", has(s, Struck.note(n)) > 1.5 * has(s, Struck.note(n) * 1.19))
        }
        val back = Struck.read(Struck.wav(hit))!!
        assertTrue(back.size == hit.size && back.indices.all { abs(back[it] - hit[it]) < 1e-3 })
        assertNull(Struck.read(ByteArray(60))); assertNull(Struck.read(ByteArray(3)))
    }
}
