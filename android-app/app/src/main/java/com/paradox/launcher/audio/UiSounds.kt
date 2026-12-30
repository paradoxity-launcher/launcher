// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.audio

/** What happened, for whoever plays a sound to it ([com.paradox.launcher.feel.Feel]). */
enum class Sfx { MOVE, TAB, CONFIRM, BACK, ON, OFF, NO, STAR, NOTICE, DONE, PLAY, ACHIEVEMENT }

/** What a list or a window may play. */
interface UiSounds {
    fun play(s: Sfx)
    /** The tick for one step. */
    fun playNavigate()
    fun playConfirm() = play(Sfx.CONFIRM)
    fun playBack() = play(Sfx.BACK)
    fun playToggle(on: Boolean) = play(if (on) Sfx.ON else Sfx.OFF)
    /** News from people. */
    fun playNews() = play(Sfx.NOTICE)
    /** The end of a list. */
    fun playWall() = Unit
}
