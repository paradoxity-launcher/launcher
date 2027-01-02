// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.gpack

import android.system.Os
import java.io.File

/**
 * Which files of the games are damaged. A game that closes before its first picture may have such a file: the copy over a cable broke off, or
 * a memory card is going bad. So the launcher reads them from front to back then ([whole]: seconds for a big one). It hears how far it is,
 * and false stops it. What is damaged stands in [record] until something else lies in its place.
 *
 * [mark]: what tells one file from another. A new copy of the same file, with the same size and the same date, has to count as another one.
 */
class WholeFiles(private val record: File, private val mark: (File) -> String = ::placeAndTime, private val whole: (File, (Float) -> Boolean) -> Boolean) {
    /** Only until the launcher closes: a file can go bad later. */
    private val good = HashSet<String>()
    private val bad = LinkedHashSet<String>()

    init { runCatching { bad += record.readLines().filter { it.isNotBlank() } } }

    fun damaged(path: String?): Boolean = path != null && synchronized(this) { bad.isNotEmpty() && mark(File(path)) in bad }

    /** For a report: the files that were read, and how they are. */
    fun said(files: List<File>): Map<String, String> = files.filter { it.isFile }.associate { f ->
        val m = mark(f)
        "read to the end: ${f.name}" to synchronized(this) { if (m in bad) "DAMAGED" else if (m in good) "whole" else "not yet" }
    }

    /** Reads those of [files] that nobody has read yet. True: one of them is damaged. [told] hears how far it is with all of them. */
    fun look(files: List<File>, told: (Float) -> Boolean): Boolean {
        val new = files.filter { f -> f.isFile && mark(f).let { synchronized(this) { it !in good && it !in bad } } }
        val all = new.sumOf { it.length() }.coerceAtLeast(1)
        var before = 0L; var found = false
        for (f in new) {
            val (mine, size) = mark(f) to f.length()
            var on = true
            val fine = whole(f) { part -> told(((before + part * size) / all).toFloat()).also { on = it } }
            if (!on) return found
            before += size
            // Somebody put another file there in the meantime: nothing is known about that one.
            if (!f.isFile || mark(f) != mine) continue
            synchronized(this) { if (fine) good += mine else { bad += mine; save() } }
            found = found || !fine
        }
        return found
    }

    private fun save() {
        while (bad.size > MOST) bad.remove(bad.first())
        val next = File(record.path + ".new")
        runCatching { next.writeText(bad.joinToString("") { "$it\n" }); next.renameTo(record) || record.delete() && next.renameTo(record) }
    }

    companion object {
        private const val MOST = 50
        /** Why a game whose own file is damaged can't be started ([com.paradox.launcher.model.GameEntry.refusal]). */
        const val REFUSAL = "its file is damaged, so get it again"

        /** A file copied onto itself may keep its date. When it was written here last, nobody can set. */
        fun placeAndTime(f: File): String {
            val here = runCatching { Os.stat(f.path)?.st_ctim?.let { "${it.tv_sec}.${it.tv_nsec}" } }.getOrNull().orEmpty()
            return "${f.path}|${f.length()}|${f.lastModified()}|$here"
        }
    }
}
