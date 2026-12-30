// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.input

/** Something that lies on top and gets the buttons while it is open. */
fun interface Layer {
    /** One press. False when this layer does nothing with it: it is still not passed on. */
    fun press(code: Int): Boolean
    /** The same button, still held. */
    fun again(code: Int): Boolean = press(code)
}

/**
 * Who gets a button. The top layer, always. And nobody gets half a press: a button that is down
 * while a layer opens or closes does nothing more until it is let go. So the button that opened
 * the keyboard types no letter, and the one that closed it does nothing in the game.
 */
class Layers {
    private val open = ArrayList<Layer>()
    private val down = HashSet<Int>()
    private val spent = HashSet<Int>()

    val any: Boolean get() = open.isNotEmpty()

    fun open(layer: Layer) { if (layer !in open) { open += layer; spent += down } }
    fun close(layer: Layer) { if (open.remove(layer)) spent += down }

    /** A button goes down. True when it must go no further. */
    fun down(code: Int): Boolean {
        if (!down.add(code)) return any || code in spent
        return press(code)
    }

    /** Again, because it is held. */
    fun repeat(code: Int): Boolean {
        val top = open.lastOrNull()
        if (code !in spent) top?.again(code)
        return code in spent || top != null
    }

    /** A button comes up. True when what lies below must not hear of it. */
    fun up(code: Int): Boolean {
        down -= code
        return spent.remove(code) || any
    }

    /** Focus was lost: nothing is held any more. */
    fun forget() { down.clear(); spent.clear() }

    private fun press(code: Int): Boolean {
        val top = open.lastOrNull() ?: return code in spent
        top.press(code)
        return true
    }
}
