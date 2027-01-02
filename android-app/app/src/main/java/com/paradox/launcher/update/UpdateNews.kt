// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.update

import com.paradox.launcher.model.GameEntry

/** What changed in one version. */
data class Release(val build: String, val version: String, val versionCode: Long, val notes: String) {
    /** The notes as separate points. */
    val points: List<String> get() = notes.lines().map { it.trim().removePrefix("- ").removePrefix("• ").trim() }.filter { it.isNotEmpty() }
}

/** One thing that can be updated: the launcher or a game, and every version the player missed. */
data class News(
    val id: String,
    val title: String,
    val from: String,
    val to: String,
    val bytes: Long,
    /** Newest first. */
    val missed: List<Release>,
    val launcher: Boolean,
    /** A game that was never on this device: it is on its way here. */
    val fresh: Boolean = false,
    /** What such a game is about. */
    val about: String = ""
)

/**
 * Everything an update brings, also for a player who missed several versions. The download always
 * goes straight to the newest build, so there is one button however many versions lie between.
 */
object UpdateNews {
    fun of(u: UpdatesState, launcherCode: Long, launcherVersion: String): List<News> = buildList {
        u.launcher?.takeIf { !it.foreignSigner }?.let { l ->
            val e = l.entry
            add(News(e.id, e.title.ifBlank { "Paradoxity Launcher" }, launcherVersion, e.version, l.downloadBytes,
                releases(e).takeWhile { it.versionCode > launcherCode }.ifEmpty { listOf(newest(e)) }, launcher = true))
        }
        u.available.forEach { g ->
            val mine = g.installed ?: return@forEach
            add(News(g.entry.id, g.entry.title, mine.version, g.entry.version, g.downloadBytes, missed(g.entry, mine.build), launcher = false))
        }
    }

    /** Games on their way to this device for the first time: loading, waiting, paused, or gone wrong. */
    fun loads(games: List<GameEntry>, u: UpdatesState): List<News> = games.filter { it.remote && (it.id == u.running || it.id in u.waiting || it.id in u.resumable || it.id in u.troubles) }
        .map { g -> News(g.id, g.title, "", g.version, u.forGame(g.id)?.downloadBytes ?: g.packedBytes, emptyList(), launcher = false, fresh = true, about = g.synopsis) }

    /** The versions after [installed]. One nobody has notes for (older than all, or not from here) gets the newest only. */
    fun missed(e: CatalogEntry, installed: String): List<Release> {
        val all = releases(e)
        val at = all.indexOfFirst { installed.isNotBlank() && it.build == installed.take(16) }
        return if (at > 0) all.take(at) else listOf(all.first())
    }

    /** [build] is or was in the games list. */
    fun knows(e: CatalogEntry, build: String): Boolean = build.isNotBlank() && releases(e).any { it.build == build.take(16) }

    /** The games list knows [installed], and something newer came after it. */
    fun isOlder(e: CatalogEntry, installed: String): Boolean = installed.isNotBlank() && releases(e).indexOfFirst { it.build == installed.take(16) } > 0

    /**
     * This device has something newer than the games list, which happens while a version is tried before it goes out. The list doesn't know that
     * build, and its number is higher. A build that the list knows is never ahead, so a version that was taken back is replaced like any other.
     */
    fun isAhead(e: CatalogEntry, build: String, version: String): Boolean =
        build.isNotBlank() && !knows(e, build) && higher(version, e.version)

    /** The list doesn't know [build], but its [version] is lower than the newest. */
    fun isBehind(e: CatalogEntry, build: String, version: String): Boolean = version.isNotBlank() && !knows(e, build) && higher(e.version, version)

    /** "1.10" is higher than "1.9", and "1.37.0-android.18" than "1.37.0-android.17". */
    private fun higher(one: String, other: String): Boolean {
        val a = numbers(one)
        val b = numbers(other)
        for (i in 0 until maxOf(a.size, b.size)) {
            val by = (a.getOrNull(i) ?: 0L).compareTo(b.getOrNull(i) ?: 0L)
            if (by != 0) return by > 0
        }
        return false
    }

    private fun numbers(version: String): List<Long> = Regex("[0-9]{1,9}").findAll(version).map { it.value.toLong() }.toList()

    /** Which offers these are: the window opens by itself once for each. */
    fun key(news: List<News>): String = news.map { it.id + ":" + it.missed.first().build }.sorted().joinToString(",")

    private fun releases(e: CatalogEntry): List<Release> = e.history.ifEmpty { listOf(newest(e)) }
    private fun newest(e: CatalogEntry) = Release(e.build.take(16), e.version, e.versionCode, e.notes)
}
