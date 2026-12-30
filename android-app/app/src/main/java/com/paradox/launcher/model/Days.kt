// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A day in words: today, yesterday, Dec 20, and with its year when that is another one. */
fun dayOf(ms: Long, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
    val (day, today) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate() to Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when (day) {
        today -> "today"
        today.minusDays(1) -> "yesterday"
        else -> DateTimeFormatter.ofPattern(if (day.year == today.year) "MMM\u00a0d" else "MMM\u00a0d, yyyy", Locale.ENGLISH).format(day)
    }
}

/** In a sentence: today at 22:41, yesterday at 09:03, Dec 20 at 18:00. */
fun whenOf(ms: Long, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String =
    dayOf(ms, now, zone) + " at\u00a0" + DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH).format(Instant.ofEpochMilli(ms).atZone(zone))

/** On a button: Today, 22:41. Yesterday, 09:03. Dec 20, 18:00. Another year only has its day. */
fun shortWhen(ms: Long, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
    val at = Instant.ofEpochMilli(ms).atZone(zone)
    val day = dayOf(ms, now, zone).replaceFirstChar(Char::uppercase)
    return if (at.year == Instant.ofEpochMilli(now).atZone(zone).year) day + DateTimeFormatter.ofPattern(", HH:mm", Locale.ENGLISH).format(at) else day
}

/** Dec 28, 22:41. */
fun momentOf(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    DateTimeFormatter.ofPattern("MMM\u00a0d, HH:mm", Locale.ENGLISH).format(Instant.ofEpochMilli(ms).atZone(zone))
