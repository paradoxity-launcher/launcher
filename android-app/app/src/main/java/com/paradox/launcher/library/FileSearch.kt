// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.library

import java.io.File

/**
 * Finds files by their name. Only names are read. Android is asked about a name only when it is wanted, or when it could be a folder that
 * is still to be looked through. A game may keep fifty thousand files of its own beside its pack, and asking about each of them took 1.8
 * seconds at every start (measured on 2026-12-29).
 */
object FileSearch {
    /**
     * Every file in [folder] whose name is [wanted], down to [levels]: 1 is the folder alone, 2 also the folders in it. [into]: folders to look into.
     * Names with a dot in front are left out: that is how Android keeps what is in the bin or still being downloaded.
     * [quiet]: big folders where there was nothing the last time.
     */
    fun files(folder: File, levels: Int, into: (String) -> Boolean = { true }, quiet: QuietFolders? = null, wanted: (String) -> Boolean): Sequence<File> = sequence {
        if (quiet?.still(folder) == true) return@sequence
        // Before the names are read: what is added in the meantime has to count the next time.
        val time = folder.lastModified()
        val names = folder.list().orEmpty()
        var nothing = true
        for (name in names) {
            if (name.startsWith(".")) continue
            val file = File(folder, name)
            if (wanted(name) && file.isFile) { nothing = false; yield(file) }
            else if (levels > 1 && file.isDirectory) { nothing = false; if (into(name)) yieldAll(files(file, levels - 1, into, quiet, wanted)) }
        }
        if (nothing) quiet?.note(folder, time, names.size)
    }
}

/**
 * Big folders that hold only a game's own files, and when each of them was changed last. Reading fifty thousand names takes Android a second
 * and a half, and nobody wants to wait for that at every start. As long as nothing is added or taken away a folder keeps its time, so it
 * doesn't have to be read again. [sure]: where that is true. A PC that writes to a memory card doesn't always change the time.
 */
class QuietFolders(private val file: File, private val sure: (File) -> Boolean) {
    private val times: HashMap<String, Long> by lazy {
        HashMap<String, Long>().apply { runCatching { file.readLines().forEach { line -> line.substringBefore(' ').toLongOrNull()?.let { put(line.substringAfter(' '), it) } } } }
    }
    private var changed = false

    /**
     * True for the first look of a start: then a big folder without a game is taken as it was, also when something changed in it. A game that writes
     * its own files there made the next start wait six seconds. [FolderWatch] looks properly as soon as the page is there.
     */
    @Volatile var asBefore = false

    @Synchronized fun still(folder: File): Boolean = times[folder.path].let { it != null && (asBefore || it == folder.lastModified()) }

    @Synchronized fun note(folder: File, time: Long, names: Int) {
        if (names < BIG || time <= 0 || '\n' in folder.path || !sure(folder)) return
        if (times.put(folder.path, time) != time) changed = true
    }

    /** The player asks to look again: then everything is read. */
    @Synchronized fun forget() { if (times.isNotEmpty()) { times.clear(); changed = true } }

    @Synchronized fun save() {
        if (!changed) return
        changed = false
        times.keys.retainAll { File(it).isDirectory }
        runCatching { file.writeText(times.entries.joinToString("\n") { (path, time) -> "$time $path" }) }
    }

    private companion object { const val BIG = 200 }
}
