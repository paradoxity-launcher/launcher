// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.home

import com.paradox.launcher.home.Row.Companion.clamp
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * What moves the row: a spring that lands after a fifth of a second, a finger that holds it, and the fast run when somebody presses quickly
 * or holds a direction. The next press never has to wait for the last one.
 *
 * It knows no clock and draws nothing: every picture calls [step] with the time that has passed.
 */
class RowMotion(val count: Int, start: Int, private val hear: Hear) {
    /** What somebody hears and feels, in the moment it happens. */
    interface Hear {
        /** Game [n] goes by. [side]: the row moves to the left (-1) or to the right (1). [more]: how many went by just before, 0 to 1. */
        fun pass(n: Int, side: Int, more: Float)
        /** The logo of game [n] stands still. */
        fun land(n: Int, more: Float)
        /** The screen belongs to game [n] now. */
        fun chosen(n: Int)
    }

    /** The game in front: the one that gets the buttons. */
    var at = start; private set
    /** Where the row stands, between two games too. */
    var place = start.toFloat(); private set
    /** 0 at rest, 1 while many games run past. */
    var run = 0f; private set
    /** Does it have to be drawn again? */
    var moving = false; private set
    var holding = false; private set
    /** Left or right is held down. */
    var held = false
    /** Nothing slides: it is there at once. */
    var calm = false

    /** The pictures behind: [under] lies there, [over] comes up over it as far as [mix] says, from the side [way]. */
    var under = start; private set
    var over = start; private set
    var mix = 0f; private set
    var way = 1; private set

    private var to = start.toFloat()
    private var speed = 0f
    private var running = false
    /** A logo left its place, so it has to click in again. */
    private var away = false
    private var heard = start
    private var lastTurn = -10_000L
    private var chain = 0
    private var turnWay = 1
    private var landAt = 0L

    // The finger
    private var grabbed = 0f
    private val trailAt = LongArray(TRAIL); private val trail = FloatArray(TRAIL); private var trails = 0

    private fun index(n: Int) = n.mod(count)
    private val more get() = min(1f, chain / 5f)
    private fun turning(now: Long) = running && (held || now - lastTurn < 130)

    /** One game further, to the right (1) or to the left (-1), or several. False: there is no other game. */
    fun turn(by: Int, now: Long): Boolean {
        if (count < 2 || by == 0) return false
        val from = to.roundToInt()
        turnWay = by.sign
        chain = if (now - lastTurn < 330) chain + 1 else 0
        lastTurn = now
        if (!calm && (chain > 0 || abs(by) > 1)) running = true
        passed(from + turnWay, turnWay)
        settle(from + by, now)
        return true
    }

    /** Game [n] is in front, and nothing moved. */
    fun show(n: Int) {
        at = index(n); place = at.toFloat(); to = place; heard = at; speed = 0f; run = 0f
        running = false; away = false; holding = false; moving = false; landAt = 0
        under = at; over = at; mix = 0f
    }

    /** Behind the start picture the row stands at [p] for a moment, so that everything is drawn once. Nothing is heard and nobody is chosen. [show] ends it. */
    fun rehearse(p: Float) { place = p; behind(0f, false) }

    /** A finger takes hold of the row and pushes it by [games]. */
    fun grab(games: Float, now: Long) { holding = true; running = false; grabbed = place + games; trails = 0; moving = true; push(games, now) }

    /** So far the finger has moved since then, in games. */
    fun push(games: Float, now: Long) {
        if (!holding) return
        place = grabbed - games
        speed = 0f
        if (trails == TRAIL) { trailAt.copyInto(trailAt, 0, 1); trail.copyInto(trail, 0, 1); trails-- }
        trailAt[trails] = now; trail[trails++] = place
    }

    /** The finger lets go. A push goes at most one game further than the finger did. */
    fun release(now: Long) {
        if (!holding) return
        holding = false
        var first = 0
        while (first < trails - 1 && now - trailAt[first] > 90) first++
        val last = trails - 1
        val v = if (last > first && trailAt[last] > trailAt[first] && now - trailAt[last] < 80) (trail[last] - trail[first]) / (trailAt[last] - trailAt[first]) * 1000 else 0f
        val n = (place + (v * 0.1f).coerceIn(-0.45f, 0.45f)).roundToInt()
        speed = v.coerceIn(-7f, 7f)
        if (n != heard) passed(n, (n - heard).sign)
        settle(n, now)
    }

    private fun settle(n: Int, now: Long) {
        if (index(n) != at) { at = index(n); hear.chosen(at) }
        to = n.toFloat()
        moving = true
        if (calm) { show(at); moving = true; landAt = now + 70 }
    }

    private fun passed(n: Int, side: Int) { heard = n; hear.pass(index(n), side, more) }

    private fun landed() { away = false; hear.land(at, more); chain = 0 }

    /** The next picture, [dt] seconds after the last one. */
    fun step(dt: Float, now: Long) {
        if (!moving) return
        if (calm && !holding) {
            if (now >= landAt) { moving = false; landed() }
            return
        }
        val passes = min(dt, 0.05f)
        // Small steps, so that it moves the same on a slow phone.
        var left = passes
        while (!holding && left > 1e-6f) {
            val h = min(left, 0.004f)
            speed += ((to - place) * STIFF - speed * DAMP) * h
            place += speed * h
            left -= 0.004f
        }
        val near = place.roundToInt()
        if (near != heard && (holding || (to - heard) * (near - heard) > 0)) passed(near, (near - heard).sign)
        val turns = turning(now)
        run += ((if (turns) 1f else 0f) - run) * (1 - exp(-passes * 20))
        if (run < 0.004f) run = 0f
        val far = abs(to - place)
        if (holding || far > 0.12f) away = true
        behind(passes, turns)
        if (away && !holding && far < 0.035f && run < 0.12f && !turns) landed()
        if (holding || far > 0.0006f || abs(speed) > 0.01f || run > 0 || running && (turns || under != index(to.roundToInt()))) return
        val rest = index(to.roundToInt())
        place = rest.toFloat(); to = place; heard = rest; speed = 0f; running = false; moving = false
        under = rest; over = rest; mix = 0f
    }

    /** The picture behind goes with the row. While many games run past it waits: nothing flickers, and only the last one comes up. */
    private fun behind(dt: Float, turns: Boolean) {
        val goal = index(to.roundToInt())
        if (!running) {
            val k = kotlin.math.floor(place + 1e-6f).toInt()
            under = index(k); over = index(k + 1); mix = clamp(place - k); way = 1
        } else if (turns || mix > 0 && over != goal) {
            // Whatever was half way there goes to its end, or back.
            mix = if (mix > 0.5f) min(1f, mix + dt / 0.12f) else maxOf(0f, mix - dt / 0.12f)
            if (mix == 1f) { under = over; mix = 0f }
        } else if (under != goal) {
            if (mix == 0f) { over = goal; way = turnWay }
            mix = min(1f, mix + dt / 0.22f)
            if (mix == 1f) { under = goal; mix = 0f }
        }
    }

    /** How far the picture of page [i] is from its place: 0 there, -1 and 1 beside it. 2: it isn't seen at all. */
    fun shift(i: Int): Float = if (i == under) -mix * way else if (i == over && mix > 0) (1 - mix) * way else 2f

    /** How much of the picture of page [i] covers the one below it. */
    fun cover(i: Int): Float = if (i == under) 1f else Row.soft(clamp((mix - 0.16f) / 0.62f))

    /** How clearly the words of page [i] are seen: they leave first and come last. */
    fun words(i: Int): Float = clamp(1 - abs(shift(i)) * 2.6f)

    private companion object {
        const val STIFF = 430f
        const val DAMP = 36f
        const val TRAIL = 12
    }
}
