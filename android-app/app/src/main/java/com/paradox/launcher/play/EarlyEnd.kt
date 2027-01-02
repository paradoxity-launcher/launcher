// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.play

/** Why a game closed by itself: what Android wrote down about it, in the player's words. [sure]: it says so itself. */
data class EarlyEnd(val kind: Kind, val sure: Boolean = true) {
    enum class Kind { MEMORY, CRASH, STUCK, CLOSED, ITSELF, PLAYER, UNKNOWN }

    /** The graphics driver or a setting may be to blame. */
    val ofTheGame get() = kind != Kind.MEMORY && kind != Kind.CLOSED

    /** After its first picture only this is worth a word: something is known, and it wasn't the player or the game itself. */
    val news get() = kind == Kind.MEMORY || kind == Kind.CRASH || kind == Kind.STUCK || kind == Kind.CLOSED

    /** [needsGb]: the memory the game was made for, 0 when it doesn't say. [playing]: it had shown its first picture. [less]: from now on it uses less memory. */
    fun text(needsGb: Int, hasGb: Double, playing: Boolean = false, less: Boolean = false): String {
        val small = !Fits.memory(needsGb, hasGb)
        val sizes = "It was made for devices with $needsGb\u00a0GB, this one has ${Fits.named(hasGb)}\u00a0GB."
        val loading = if (playing) "" else " while it was loading"
        if (kind == Kind.MEMORY) return (if (sure) "Your device ran out of memory$loading." else "Android stopped it$loading, most likely because the memory ran out.") +
            (if (small) " $sizes" else if (less) "" else " Close other apps, then try again.") + if (less) " It uses less from now on, so try again." else ""
        val what = when (kind) {
            Kind.CRASH -> "It crashed$loading."
            Kind.STUCK -> "It stopped answering$loading."
            Kind.CLOSED -> "Android closed it$loading."
            Kind.ITSELF -> "It ended by itself$loading."
            else -> if (playing) "It closed by itself." else "It closed before its first picture."
        }
        return if (small) "$what $sizes That may be why." else if (playing) "$what You go on from your last save." else what
    }

    companion object {
        /**
         * [reason] and [status] as in ApplicationExitInfo (Android 11 and newer). [tellsMemory]: this device says so when the memory
         * ran out. Others only write down that the game was stopped at once (signal 9).
         */
        fun of(reason: Int, status: Int, tellsMemory: Boolean) = when (reason) {
            1 -> EarlyEnd(if (status >= 128) Kind.CRASH else Kind.ITSELF)   // 128 and more: a program's own way to say "I crashed"
            2 -> if (status != 9) EarlyEnd(Kind.CRASH) else if (tellsMemory) EarlyEnd(Kind.CLOSED) else EarlyEnd(Kind.MEMORY, sure = false)
            3 -> EarlyEnd(Kind.MEMORY)
            4, 5 -> EarlyEnd(Kind.CRASH)
            6 -> EarlyEnd(Kind.STUCK)
            9 -> EarlyEnd(Kind.CLOSED)
            10, 11 -> EarlyEnd(Kind.PLAYER)   // swiped away, or "Force stop"
            else -> EarlyEnd(Kind.UNKNOWN)
        }
    }
}
