// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

/**
 * Pressing Start on another controller joins the game. But Start also belongs to the game, and a
 * controller lying next to a handheld is often just the one player 1 picks up. So the first press on
 * another controller only asks, and Start joins while the question is on the screen.
 */
internal class JoinOffer {
    enum class Answer { /** Nothing special: the button goes to the game. */ PASS, /** Show the question. */ ASK, /** Show it, and the game must not hear this button. */ ASK_ONLY, JOIN }

    private var first = -1
    private val asked = HashSet<Int>()
    private val used = HashMap<Int, Long>()
    private var open = -1
    private var until = 0L

    /** A button goes down on a controller that plays as player 1. [could]: there is a free place, and someone else to be player 1. */
    fun press(pad: Int, start: Boolean, could: Boolean, now: Long): Answer {
        val other = used.any { (id, at) -> id != pad && now - at < BUSY_MS }
        used[pad] = now
        if (first == -1) first = pad
        // Whoever plays now is asked again after leaving.
        if (!could) { asked -= pad; return Answer.PASS }
        if (start && open == pad && now < until) { open = -1; asked -= pad; return Answer.JOIN }
        // Asked once by itself. Later only Start asks again, and only while somebody else is playing.
        val again = start && other
        if (!again && (pad == first || !asked.add(pad))) return Answer.PASS
        asked += pad
        open = pad
        until = now + SHOW_MS
        return if (start) Answer.ASK_ONLY else Answer.ASK
    }

    /** Pressed in the menu: that is playing too. */
    fun used(pad: Int, now: Long) { if (first == -1) first = pad; used[pad] = now }

    fun gone(pad: Int) { used -= pad; asked -= pad; if (first == pad) first = -1; if (open == pad) open = -1 }

    companion object {
        const val SHOW_MS = 9_000L
        /** Someone who pressed something in this time is playing. */
        const val BUSY_MS = 30_000L
    }
}
