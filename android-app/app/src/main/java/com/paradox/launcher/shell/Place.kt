// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.Hint
import com.paradox.launcher.skin.Look

/** Something the player is in. The top one gets the buttons and is drawn last. */
interface Place {
    val name: String
    /** What it wears: the game in front, so nearly always `around.look()`. Every place has to say it. The update window once didn't, and was the only plain one. */
    val look: Look
    /** What the buttons do here, for the line at the lower right. */
    val hints: List<Hint> get() = emptyList()
    /** Nothing below it can be seen. A window over a page isn't full. */
    val full: Boolean get() = true
    /** The game it belongs to. The title music of that game goes on here, quieter. */
    val game: String? get() = null
    /** The words at the lower right lie on a picture here, so they bring a dark ground of their own. */
    val bright: Boolean get() = false

    /** [again]: the button is still held. False: it does nothing here. */
    fun press(act: Act, again: Boolean): Boolean
    /** Back ends something on the page first, such as a search. False: there is nothing to end, so it goes one step up. */
    fun back(): Boolean = false
    /** A held button was let go. */
    fun released(act: Act) {}
    /** It is on top now. [again]: it was there before, and something closed over it. */
    fun enter(again: Boolean) {}
    /** Something opened over it, or it closes. */
    fun leave() {}
    /** It is gone for good. */
    fun close() {}
    @Composable fun Draw()
}

/** One stack instead of many flags. Back is always right, because it is always the same thing. */
class Places(first: Place, /** Another place is on top. */ private val changed: () -> Unit = {}) {
    private val all = mutableStateListOf(first)
    val top: Place get() = all.last()
    val deep: Int get() = all.size

    /** What has to be drawn, from below: the last one that fills the screen, and what lies over it. */
    val seen: List<Place> get() = all.subList(all.indexOfLast { it.full }.coerceAtLeast(0), all.size).toList()

    fun go(place: Place) { top.leave(); all += place; place.enter(false); changed() }

    /** One step up. False: this is the first one. */
    fun back(): Boolean {
        if (all.size < 2) return false
        gone()
        top.enter(true)
        changed()
        return true
    }

    /** Up to [name], or to the first one. */
    fun backTo(name: String) {
        if (top.name == name || all.size < 2) return
        while (all.size > 1 && top.name != name) gone()
        top.enter(true)
        changed()
    }

    private fun gone() { val place = all.removeAt(all.lastIndex); place.leave(); place.close() }
}
