// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.play

/** Whether a game that says what it needs (`needs` in its port.json) can run on this device. */
object Fits {
    /** A device sold with 12 GB names a bit less as its own, because Android keeps some for itself. */
    fun memory(needsGb: Int, hasGb: Double) = needsGb <= 0 || hasGb <= 0 || hasGb >= needsGb * 0.88

    /** The number on the box: 7.4 is a device with 8 GB. */
    fun named(hasGb: Double): Int = listOf(2, 3, 4, 6, 8, 10, 12, 16, 18, 24, 32).firstOrNull { it >= hasGb } ?: Math.round(hasGb).toInt()

    /** Free room that is missing before the game can unpack itself, 0: it fits. Counting what is [unpacked] already takes a moment, so only when it matters. */
    fun roomMissing(needs: Long, free: Long, unpacked: () -> Long): Long = if (needs <= 0 || free >= needs) 0 else (needs - unpacked() - free).coerceAtLeast(0)
}
