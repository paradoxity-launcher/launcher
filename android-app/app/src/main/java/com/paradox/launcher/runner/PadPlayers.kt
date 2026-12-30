// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

import kotlin.math.abs

/**
 * Who plays with what. Every controller is player 1 until it takes another seat, so a pad connected
 * to a handheld just works. The touch buttons belong to one player too: player 1, unless someone
 * else took them. Player 1 always keeps something to play with.
 */
internal class PadPlayers(private val send: (port: Int, axes: Long, controls: Long) -> Unit) {
    class Pad(val id: Int) {
        var player = 0
        var buttons = 0
        var hat = 0
        var axes = 0L
        var leftTrigger = 0
        var rightTrigger = 0
        var leftTriggerKey = false
        var rightTriggerKey = false
        val held get() = buttons or hat

        fun letGo() {
            buttons = 0; hat = 0; axes = 0L
            leftTrigger = 0; rightTrigger = 0
            leftTriggerKey = false; rightTriggerKey = false
        }
    }

    /** How many can play on this device. */
    var players = 1

    /** Who plays by touch. */
    var touchPlayer = 0
        private set

    // The stick moves the left one, the aim the right one.
    var touchButtons = 0
    var touchLeftTrigger = 0
    var touchRightTrigger = 0
    var touchStick = 0L
    var touchAim = 0L

    private val pads = LinkedHashMap<Int, Pad>()

    fun pad(id: Int): Pad = pads.getOrPut(id) { Pad(id) }
    fun playerOf(id: Int): Int = pads[id]?.player ?: 0

    /** A controller of this player, the one used last if it is one. */
    fun padOf(player: Int, last: Int): Int? = pads.values.filter { it.player == player }.let { all -> (all.firstOrNull { it.id == last } ?: all.firstOrNull())?.id }

    /** The player it belonged to, or null when it was no controller of ours. */
    fun remove(id: Int): Int? {
        val pad = pads.remove(id) ?: return null
        publish(pad.player)
        return pad.player
    }

    /** What each controller is called, and the seats of those that went away: with a new battery they come back to them. */
    private val names = HashMap<Int, String>()
    private val kept = HashMap<String, Int>()

    /** A controller is there. The seat it had before, if it got it back. */
    fun came(id: Int, name: String): Int? {
        pad(id)
        names[id] = name
        return kept.remove(name)?.takeIf { !taken(it) }?.also { sit(id, it) }
    }

    /** A controller is gone. The seat that waits for it now. */
    fun went(id: Int): Int? {
        val name = names.remove(id)
        return remove(id)?.takeIf { it > 0 && name != null }?.also { kept[name!!] = it }
    }

    /** Controllers that get a seat as soon as they are there. */
    fun expect(seats: Map<String, Int>) = kept.putAll(seats.filterValues { it in 1 until minOf(players, MAX) })

    /** Everyone but player 1, moved together: a game for two takes the next one, whatever seat that was. */
    fun order(): Map<Int, Int> = (1 until MAX).filter(::taken).withIndex().associate { (i, p) -> p to i + 1 }
    fun seating(): Map<String, Int> = order().let { o -> pads.values.filter { it.player > 0 }.mapNotNull { p -> names[p.id]?.let { it to o.getValue(p.player) } }.toMap() }

    fun letGo() {
        touchButtons = 0; touchLeftTrigger = 0; touchRightTrigger = 0; touchStick = 0L; touchAim = 0L
        pads.values.forEach { it.letGo() }
        (0 until MAX).forEach { if (taken(it)) publish(it) }
    }

    /** Somebody sits there. Player 1 always does. */
    fun taken(player: Int) = player == 0 || touchPlayer == player || pads.values.any { it.player == player }
    fun free(): Int? = (1 until minOf(players, MAX)).firstOrNull { !taken(it) }

    /** A controller next to the one in use, which could become another player. */
    fun couldJoin(id: Int): Boolean = players > 1 && free() != null && pads[id]?.let { it.player == 0 && pads.values.any { o -> o !== it && o.player == 0 } } == true

    /** This controller plays as that player from now on. What that player had goes back to player 1. */
    fun sit(id: Int, player: Int) {
        val pad = pads[id] ?: return
        kept.values.remove(player)   // whoever is moved on purpose has no old place to come back to
        // Player 1 takes someone's controller: that one gets the touch buttons for it.
        move(player, pad.player, { pad.player = it }) { if (it > 0) touchPlayer = it }
    }

    /** The same for the touch buttons. */
    fun touch(player: Int) {
        kept.values.remove(player)
        move(player, touchPlayer, { touchPlayer = it }) { old -> if (old > 0) pads.values.firstOrNull { it.player == 0 }?.player = old }
    }

    private fun move(player: Int, before: Int, set: (Int) -> Unit, swap: (Int) -> Unit) {
        if (player == before || player !in 0 until minOf(players, MAX)) return
        letGo()
        if (player > 0) leave(player) else swap(before)
        set(player)
        (0 until MAX).forEach(::publish)
    }

    /** The seat is empty afterwards. */
    fun leave(player: Int) {
        if (player == 0) return
        kept.values.remove(player)
        letGo()
        if (touchPlayer == player) touchPlayer = 0
        pads.values.forEach { if (it.player == player) it.player = 0 }
        publish(player)
        publish(0)
    }

    fun publish(player: Int) {
        val mine = pads.values.filter { it.player == player }
        val touch = player == touchPlayer
        if (!taken(player)) { send(player, 0, 0); return }
        var buttons = if (touch) touchButtons else 0
        var left = if (touch) touchLeftTrigger else 0
        var right = if (touch) touchRightTrigger else 0
        var stick = 0L
        var aim = 0L
        mine.forEach {
            buttons = buttons or it.held
            left = maxOf(left, if (it.leftTriggerKey) 255 else it.leftTrigger)
            right = maxOf(right, if (it.rightTriggerKey) 255 else it.rightTrigger)
            stick = further(stick, it.axes and HALF)
            aim = further(aim, it.axes ushr 32)
        }
        if (touch && touchStick != 0L) stick = touchStick
        if (touch && touchAim != 0L) aim = touchAim
        // Whoever has a seat stays connected without a pad, so no game stops for a "controller disconnected".
        send(player, stick or (aim shl 32), buttons.toLong() or (left.toLong() shl 32) or (right.toLong() shl 40) or (1L shl 48))
    }

    companion object {
        const val MAX = 4
        private const val HALF = 0xFFFFFFFFL

        private fun reach(pair: Long) = maxOf(abs(pair.toShort().toInt()), abs((pair ushr 16).toShort().toInt()))
        private fun further(a: Long, b: Long) = if (reach(b) > reach(a)) b else a
    }
}
