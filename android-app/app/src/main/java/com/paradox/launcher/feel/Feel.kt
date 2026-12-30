// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.feel

import com.paradox.launcher.audio.Sfx
import com.paradox.launcher.audio.UiSounds
import com.paradox.launcher.home.RowMotion
import com.paradox.launcher.skin.HouseSkin
import com.paradox.launcher.skin.Look

/** How firm a tick in the hand is. */
enum class Tick { LIGHT, FIRM, CLEAR }

/** Whatever makes the sound and the tick. A test only writes down what was asked for. */
interface Speaker {
    /** [sound]: the name of one of the launcher's own, or `game/name` for one of a game. It is silent when there is none. */
    fun say(sound: String, left: Float = 1f, right: Float = 1f)
    fun tick(how: Tick)
}

/**
 * One call for one action: its sound and its tick come from here, so no screen forgets one of them.
 *
 * Inside a game's menu only that game's sounds are heard. One it doesn't have stays silent, ours never stands in for it. A game without any
 * sounds, and the launcher's own pages, have the launcher's voice. Turning the row is always ours.
 */
class Feel(private val speaker: Speaker) : RowMotion.Hear, UiSounds {
    /** The look in front. */
    var look: Look = Look.HOUSE

    private fun say(name: String) {
        val own = look.id != HouseSkin.ID && look.skin.sounds.isNotEmpty()
        speaker.say(if (own) "${look.id}/$name" else name)
    }

    fun move() { say("move"); speaker.tick(Tick.LIGHT) }
    fun tab() { say("tab"); speaker.tick(Tick.LIGHT) }
    fun ok() { say("ok"); speaker.tick(Tick.CLEAR) }
    fun back() { say("back"); speaker.tick(Tick.LIGHT) }
    fun no() { say("no"); speaker.tick(Tick.FIRM) }
    fun start() { say("start"); speaker.tick(Tick.CLEAR) }
    /** The end of a list. Only the launcher's own pages have a sound for it. */
    fun wall() { if (look.id == HouseSkin.ID) speaker.say("wall") }
    /** News from people: somebody comes, somebody leaves. The same in every game. */
    fun hello() { speaker.say("hello"); speaker.tick(Tick.CLEAR) }
    fun bye() = speaker.say("bye")
    /** An achievement comes, and its pop-up leaves again. */
    fun earned() { say("popup"); speaker.tick(Tick.CLEAR) }
    fun gone() = say("popup_gone")

    // ---- Turning the row

    override fun pass(n: Int, side: Int, more: Float) {
        val loud = 0.77f + 0.23f * more
        // It comes a little from the side the row moves to.
        speaker.say("pass${n % Struck.NOTES}", loud * if (side > 0) 0.72f else 1f, loud * if (side < 0) 0.72f else 1f)
        speaker.tick(Tick.LIGHT)
    }

    override fun land(n: Int, more: Float) {
        val loud = 0.83f + 0.17f * more
        speaker.say("land${n % Struck.NOTES}", loud, loud)
        speaker.tick(Tick.FIRM)
    }

    override fun chosen(n: Int) {}

    // ---- The lists that are the same in both launchers

    override fun play(s: Sfx) = when (s) {
        Sfx.MOVE -> move()
        Sfx.TAB -> tab()
        Sfx.BACK, Sfx.OFF -> back()
        Sfx.NO -> no()
        Sfx.PLAY -> start()
        Sfx.NOTICE, Sfx.CONFIRM, Sfx.ON, Sfx.STAR -> ok()
        Sfx.DONE, Sfx.ACHIEVEMENT -> earned()
    }

    override fun playNavigate() = move()
    override fun playNews() = hello()
    override fun playWall() = wall()
}
