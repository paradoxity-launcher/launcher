// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.look

import android.view.KeyEvent.*
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Somebody who presses anything at all, on every shape of screen: buttons, keys, taps, long presses and pushes. Nothing breaks, and Back always leads home. */
class AnyPressLook : ShellLookBase() {
    private val broken = ConcurrentLinkedQueue<Throwable>()
    private val before = HashMap<String, String?>()
    private var handler: Thread.UncaughtExceptionHandler? = null

    /** No press here reaches the network, and what breaks on another thread counts too. */
    @Before fun alone() {
        for ((k, v) in mapOf("http.proxyHost" to "127.0.0.1", "http.proxyPort" to "9", "https.proxyHost" to "127.0.0.1", "https.proxyPort" to "9")) before[k] = System.setProperty(k, v)
        handler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> broken += e }
    }

    @After fun again() {
        before.forEach { (k, v) -> if (v == null) System.clearProperty(k) else System.setProperty(k, v) }
        Thread.setDefaultUncaughtExceptionHandler(handler)
    }

    private val ways = listOf(KEYCODE_DPAD_LEFT, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_UP, KEYCODE_DPAD_DOWN)
    private val others = listOf(KEYCODE_BUTTON_X, KEYCODE_BUTTON_Y, KEYCODE_BUTTON_L1, KEYCODE_BUTTON_R1, KEYCODE_BUTTON_L2, KEYCODE_BUTTON_R2, KEYCODE_BUTTON_START, KEYCODE_BUTTON_SELECT,
        KEYCODE_BUTTON_THUMBL, KEYCODE_BUTTON_THUMBR, KEYCODE_ENTER, KEYCODE_ESCAPE, KEYCODE_DEL, KEYCODE_A, KEYCODE_7, KEYCODE_SPACE, KEYCODE_TAB, KEYCODE_BACK, KEYCODE_PAGE_DOWN, KEYCODE_MENU)

    /** The folders of this test are ten times as long as those of a phone. A very long name on a small cover ends with dots: it stands in full beside the covers. */
    private fun known(what: String) = "robolectric" in what || "cut off" in what && "Extraordinarily" in what

    private fun anything(screen: Screen, seed: Int, presses: Int = 500) {
        val r = Random(seed)
        // Files that may go: nothing of the project is among them.
        val packs = temp.newFolder("packs")
        val a = app(screen) { all -> all.map { g -> g.copy(archivePath = g.archivePath?.let { File(packs, g.id + ".paradox").apply { writeText("x") }.path }, dataPackPath = null, mods = emptyList()) } }
        val wide = a.view.width.toFloat(); val high = a.view.height.toFloat()
        val last = ArrayDeque<String>()
        val seen = sortedSetOf<String>(); val wrong = LinkedHashSet<String>()
        fun note(what: String) { last += "${a.top.name}: $what"; if (last.size > 14) last.removeFirst() }
        fun fine(e: Throwable?) { if (e != null) throw AssertionError("seed $seed on ${screen.name}, the last presses were\n" + last.joinToString("\n"), e) }
        repeat(presses) { i ->
            try {
                val n = r.nextInt(100)
                if (screen.touch && n < 45) {
                    val x = r.nextFloat() * wide; val y = r.nextFloat() * high
                    if (n < 30) { note("tap $x, $y"); a.tap(x, y) }
                    else if (n < 34) { note("held $x, $y"); a.tap(x, y, 700) }
                    else { val to = r.nextFloat() * wide; note("push $x, $y to $to"); a.push(x, y, to) }
                } else {
                    val code = when (r.nextInt(100)) { in 0..51 -> ways.random(r); in 52..70 -> KEYCODE_BUTTON_A; in 71..77 -> KEYCODE_BUTTON_B; else -> others.random(r) }
                    note(keyCodeToString(code)); a.down(code); a.play(listOf(16L, 48L, 48L, 480L).random(r)); a.up(code)
                }
                a.play(listOf(16L, 48L, 160L, 420L).random(r))
            } catch (e: Throwable) { fine(e) }
            fine(broken.poll())
            seen += a.top.name; a.vm.sheets.top?.let { seen += "list ${it.title}" }
            // A message lies over the page for a moment, which is what it is for. Without one nothing may lie on anything.
            if (i % 12 == 0 && a.vm.uiState.value.statusBanner == null) {
                a.play(700)
                // With a controller in the hand the keys of the keyboard are small on purpose. The first touch makes them larger.
                val pad = a.vm.keyboard.open && !a.vm.uiState.value.touchMode
                val found = a.check(look = a.top.look).filterNot { known(it) || pad && it.startsWith("too small for a finger") }
                if (a.vm.uiState.value.statusBanner == null && found.isNotEmpty()) { wrong += found.map { "${a.top.name}: $it" }; a.save("any_${screen.name}_$i") }
            }
        }
        repeat(30) { if (a.top.name != "home" || a.vm.layers.any) { a.key(KEYCODE_BUTTON_B); a.play(200) } }
        assertEquals("seed $seed: Back leads home\n" + last.joinToString("\n"), "home", a.top.name)
        assertFalse(a.vm.layers.any)
        assertEquals("", wrong.joinToString("\n"))
        assertTrue("it came around: $seen", seen.size >= 8)
        a.play(40_000); a.key(KEYCODE_DPAD_RIGHT); a.play(900); fine(broken.poll())
    }

    @Test fun onATelevision() = anything(Screen.TV, 1)
    @Test fun onAPhone() = anything(Screen.PHONE, 2)
    @Test fun onASquare() = anything(Screen.SQUARE, 3)
    @Test fun onAHandheld() = anything(Screen.HANDHELD, 4)
    @Test fun withLargeLetters() = anything(Screen.BIG_LETTERS, 5)
}
