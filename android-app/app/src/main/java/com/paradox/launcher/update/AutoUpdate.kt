// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.update

import com.paradox.launcher.model.Broken

/**
 * Which installed games load their update by themselves, so that a change reaches everybody who has the game and not only those who press a button.
 * Only what the player would say yes to anyway: small, for a version that the games list knows as an older one, and nothing
 * they stopped. A pack that isn't known there may well be newer than the list, so it is left alone. So is one whose new version wants another disc
 * or copy than the player has: the game would stop working until they bring it, and that is theirs to decide.
 *
 * A game in one file with everything in it gets ours beside it and keeps the game in that file ([GameUpdate.part]). That comes by itself as well when
 * the file can't be played as it is, or when its version is an earlier one.
 */
object AutoUpdate {
    /** More than this, and the player picks it. */
    const val MOST = 300L shl 20

    /** [stopped]: the updates somebody paused by hand ([mark]). */
    fun of(u: UpdatesState, stopped: Set<String>): List<String> = u.available.filter { o ->
        val mine = o.installed ?: return@filter false
        val wanted = if (o.part) mine.broken == Broken.NOTHING && (mine.refusal.isNotBlank() || UpdateNews.isBehind(o.entry, mine.build, mine.version))
            else mine.refusal.isBlank() && UpdateNews.isOlder(o.entry, mine.build) && !o.entry.asksMoreThan(mine)
        wanted && o.downloadBytes <= MOST && o.entry.id !in u.troubles && mark(o) !in stopped
    }.map { it.entry.id }

    /** This update to this version, and not the next one. */
    fun mark(o: GameUpdate): String = o.entry.id + " " + o.entry.build.take(16)
}
