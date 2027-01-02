// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.debug

import android.content.Context
import com.paradox.launcher.library.Unpacked
import com.paradox.launcher.model.GameEntry
import java.io.File
import java.io.RandomAccessFile

/** What a game wrote down itself about its end: Java's own record, its crash reports, its last log. A player's report takes it along. */
object CrashFiles {
    private val names = Regex("hs_err.*\\.log|crash-.*\\.txt|latest\\.log")
    private const val DAYS = 7 * 86_400_000L
    private const val MOST = 1 shl 20

    fun of(ctx: Context, game: GameEntry) = newest(listOfNotNull(Unpacked(ctx).of(game.id), File(ctx.filesDir, "saves/${game.id}"),
        game.archivePath?.let { File(File(it).parentFile, "${game.id}/logs") }), System.currentTimeMillis())

    /** The newest few of the last days. Only near the top: worlds can have thousands of folders. */
    fun newest(folders: List<File>, now: Long): List<File> = folders.flatMap { f ->
        f.walkTopDown().maxDepth(4).onEnter { it.name != "jre" && it.name != "saves" || it == f }.filter { it.isFile && names.matches(it.name) && now - it.lastModified() < DAYS }
    }.distinctBy { it.canonicalPath }.sortedByDescending { it.lastModified() }.take(5)

    /** The last part of a file: that is where it says why. */
    fun end(f: File, most: Int = MOST): ByteArray = RandomAccessFile(f, "r").use { r ->
        val from = (r.length() - most).coerceAtLeast(0)
        r.seek(from)
        ByteArray((r.length() - from).toInt()).also(r::readFully)
    }
}
