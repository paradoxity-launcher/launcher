// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.feel

import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** What is struck: for each of its tones how many times its own note, how loud, how long it sings. */
enum class Stuff(internal vararg val tones: DoubleArray) {
    WOOD(doubleArrayOf(1.0, 1.0, 1.0), doubleArrayOf(3.93, .34, .34), doubleArrayOf(9.24, .12, .12)),
    BEAM(doubleArrayOf(1.0, .5, 1.0), doubleArrayOf(2.0, 1.0, .75), doubleArrayOf(7.86, .34, .26))
}

/**
 * One strike. [note] in Hz, [ring]: seconds it sings, [hit]: the click it starts with, [low]: the weight under it, [level]: how loud,
 * [at]: seconds after the first one.
 */
data class Strike(val note: Double, val ring: Double = .1, val hit: Double = .3, val low: Double = 0.0, val level: Double = 1.0, val of: Stuff = Stuff.WOOD, val at: Double = 0.0)

/** The launcher's own voice: struck wood, worked out note by note. Nothing is recorded, so nobody else has rights to it. */
object Struck {
    const val RATE = 48_000
    private const val SOFT = .0012

    /** Five notes that fit together in any order. A game keeps its note: to the right the row climbs, to the left it falls. */
    private val notes = doubleArrayOf(440.0, 523.25, 587.33, 659.26, 783.99)
    fun note(game: Int): Double = notes[game % 5] * 2.0.pow((game / 5) % 2)
    /** After this many games the notes start again. */
    const val NOTES = 10

    /** A game goes by: a light tick. */
    fun pass(game: Int) = listOf(Strike(note(game), ring = .042, hit = .55, level = .2))
    /** Its logo clicks into place: an octave lower, with weight. */
    fun land(game: Int) = listOf(Strike(note(game) / 2, ring = .085, hit = .5, low = .42, level = .3, of = Stuff.BEAM))

    /**
     * A recorded [hit] with a game's note under it. The hit moves with the note a little, so that a row of games still climbs.
     * `tools/row_voice.py` makes the same sums for its page, and cuts and levels the recordings.
     */
    fun on(hit: FloatArray, game: Int, strikes: List<Strike>): FloatArray {
        val ours = sound(strikes.map { it.copy(hit = 0.0, low = 0.0, level = it.level * UNDER) })
        val step = (notes[game % 5] / notes[2]).pow(.6)
        val moved = (hit.size / step).toInt()
        return FloatArray(max(moved, ours.size)) { i ->
            val at = i * step; val k = at.toInt()
            val real = if (i < moved && k + 1 < hit.size) hit[k] + (hit[k + 1] - hit[k]) * (at - k).toFloat() else 0f
            real + if (i < ours.size) ours[i] else 0f
        }
    }

    /** How much of our own strike stays under a recorded one: only its note. */
    private const val UNDER = .5

    /** What the launcher's own pages say. */
    val house: Map<String, List<Strike>> = mapOf(
        "move" to listOf(Strike(659.26, .016, .4, level = .13)), "wall" to listOf(Strike(220.0, .022, .2, level = .16)),
        "no" to listOf(Strike(185.0, .03, .25, level = .18)), "tab" to listOf(Strike(523.25, .035, .4, level = .19)),
        "ok" to listOf(Strike(440.0, .06, .45, .6, .28)), "back" to listOf(Strike(293.66, .05, .3, .4, .27)),
        "start" to listOf(Strike(220.0, .3, .4, 1.0, .3), Strike(329.63, .3, .2, level = .24, at = .09), Strike(440.0, .4, .2, level = .22, at = .18)),
        // Somebody comes, somebody leaves: the same two notes, up or down.
        "hello" to listOf(Strike(523.25, .09, .22, .3, .19), Strike(783.99, .16, .16, level = .17, at = .11)),
        "bye" to listOf(Strike(587.33, .08, .2, .3, .16), Strike(392.0, .14, .14, level = .14, at = .11)),
        "popup" to listOf(Strike(440.0, .25, .3, .5, .24), Strike(659.26, .3, .2, level = .22, at = .1), Strike(880.0, .4, .15, level = .2, at = .2))
    )

    fun sound(strikes: List<Strike>): FloatArray {
        val all = strikes.map { (it.at * RATE).roundToInt() to one(it) }
        val out = FloatArray(all.maxOf { (at, s) -> at + s.size })
        for ((at, s) in all) for (i in s.indices) out[at + i] += s[i]
        return out
    }

    private fun one(s: Strike): FloatArray {
        val n = ceil(RATE * min(1.6, max(.05, max(s.ring * 5, if (s.low > 0) .2 else 0.0)))).toInt()
        val end = RATE * .008
        var r = floor(s.note * 7 + .5) % 233280
        var a = 0.0; var b = 0.0
        return FloatArray(n) { i ->
            val t = i / RATE.toDouble()
            var v = 0.0
            for ((times, loud, long) in s.of.tones) if (s.note * times < 13000) v += sin(2 * PI * s.note * times * t) * loud * exp(-t / (s.ring * long))
            if (s.low > 0) v += s.low * sin(2 * PI * (105 * t + 1.9 * (1 - exp(-t / .018)))) * exp(-t / .04)
            // The click: a breath of noise that is gone after a few thousandths of a second.
            r = (r * 9301 + 49297) % 233280
            a += (r / 116640 - 1 - a) * .5; b += (a - b) * .16
            v += s.hit * 2.2 * (a - b) * exp(-t / .0024)
            (v * s.level * min(1.0, t / SOFT) * min(1.0, (n - i) / end)).toFloat()
        }
    }

    /** A file as [wav] writes it, null when it is anything else. */
    fun read(file: ByteArray): FloatArray? {
        fun int(at: Int) = (0..3).sumOf { (file[at + it].toInt() and 255) shl (8 * it) }
        if (file.size < 46 || String(file, 0, 4) != "RIFF" || String(file, 36, 4) != "data" || int(24) != RATE || int(20) != 0x10001) return null
        return FloatArray(min(int(40), file.size - 44) / 2) { ((file[45 + it * 2].toInt() shl 8) or (file[44 + it * 2].toInt() and 255)) / 32767f }
    }

    /** As a file every phone can play. */
    fun wav(sound: FloatArray): ByteArray {
        val out = ByteArrayOutputStream(44 + sound.size * 2)
        fun put(v: Int, bytes: Int) = repeat(bytes) { out.write(v shr (8 * it)) }
        out.write("RIFF".toByteArray()); put(36 + sound.size * 2, 4); out.write("WAVEfmt ".toByteArray())
        put(16, 4); put(1, 2); put(1, 2); put(RATE, 4); put(RATE * 2, 4); put(2, 2); put(16, 2)
        out.write("data".toByteArray()); put(sound.size * 2, 4)
        for (v in sound) put((v.coerceIn(-1f, 1f) * 32767).roundToInt(), 2)
        return out.toByteArray()
    }
}
