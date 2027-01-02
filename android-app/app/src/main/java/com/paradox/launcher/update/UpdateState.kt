// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.update

import com.paradox.launcher.model.GameEntry

/** One game the feed offers: an update of an installed game, or a game not installed yet. */
data class GameUpdate(
    val entry: CatalogEntry,
    /** The installed game. Null: a new download. */
    val installed: GameEntry?,
    /** Bytes this player downloads (only the changed pieces when the feed knows their build). */
    val downloadBytes: Long,
    /**
     * [installed] is one file with everything in it, and ours asks for the player's own disc or copy. So the download doesn't take the place of that
     * file: the game itself is taken out of it and joins the new version, and nobody has to bring anything.
     */
    val part: Boolean = false
)

/** Not the newest version. */
data class Behind(/** Null: the launcher itself. */ val game: String?, val title: String)

data class UpdatesState(
    val configured: Boolean = false,
    /** The feed's host, shown in Settings → Updates. */
    val host: String = "",
    val checking: Boolean = false,
    val lastChecked: Long = 0L,
    val error: String? = null,
    val catalog: Catalog? = null,
    val available: List<GameUpdate> = emptyList(),
    /** Game id being updated or downloaded. */
    val running: String? = null,
    val progress: UpdateProgress? = null,
    /** What loads next, in this order. */
    val waiting: List<String> = emptyList(),
    /** Games with an interrupted download that can resume. */
    val resumable: Set<String> = emptySet(),
    /** A newer build of the launcher itself, when the feed has one. */
    val launcher: LauncherOffer? = null,
    /** That build is downloaded and verified: the next press installs it. */
    val launcherReady: Boolean = false,
    /** Android's installer has the launcher update. */
    val installing: Boolean = false,
    /** Why the last try of an update didn't work, by id. The window says it next to that update. */
    val troubles: Map<String, String> = emptyMap()
) {
    fun forGame(id: String): GameUpdate? = available.firstOrNull { it.entry.id == id }
    /**
     * What has to be updated before playing with somebody on another device: the launcher first, then
     * the game. Null: both are the newest that is known. A game that already runs is never asked, and neither is one played alone.
     */
    fun behind(gameId: String? = null): Behind? = launcher?.let { Behind(null, it.entry.title.ifBlank { "Paradoxity Launcher" }) }
        ?: gameId?.let(::forGame)?.takeIf { it.installed != null }?.let { Behind(it.entry.id, it.entry.title) }

    /** Everything [behind] could say, for a game's own process, which looks at no feed: ids of games, and [LAUNCHER]. */
    val allBehind: Set<String> get() = available.filter { it.installed != null }.map { it.entry.id }.toSet() + listOfNotNull(launcher?.let { LAUNCHER })

    val gameUpdateCount: Int get() = available.count { it.installed != null }
    val hasInstallableLauncherUpdate: Boolean get() = launcher != null && !launcher.foreignSigner
    val totalUpdateCount: Int get() = gameUpdateCount + if (hasInstallableLauncherUpdate) 1 else 0

    companion object {
        const val LAUNCHER = "launcher"

        /** What the feed offers for [games]: newer builds of installed games, and new games. */
        fun offers(catalog: Catalog, games: List<GameEntry>): List<GameUpdate> =
            catalog.entries.filter { it.kind == "game" }.mapNotNull { e ->
                val installed = games.firstOrNull { it.id == e.id && !it.isDemoEntry && it.archivePath != null }
                // A refused pack is offered again even when it claims to be the current build.
                // An update never leads back to an older version ("1.2 to 1.1", seen on 2026-12-31).
                if (installed != null && installed.refusal.isBlank() && installed.build.isNotBlank() && (installed.build == e.build || UpdateNews.isAhead(e, installed.build, installed.version))) null
                // A build that the list knows is one of ours and gets its updates in its place, whatever it says about itself.
                else if (installed != null && installed.whole && e.asks && !UpdateNews.knows(e, installed.build)) GameUpdate(e, installed, e.downloadFrom(null), part = true)
                else GameUpdate(e, installed, e.downloadFrom(installed?.build?.takeIf { it.isNotBlank() }) + e.fromMakers(installed))
            }

    }
}

/** What the game page shows about a game's saves. */
data class SaveInfo(
    val hasLocal: Boolean,
    val backups: Int,
    val lastBackup: Long?,
)
