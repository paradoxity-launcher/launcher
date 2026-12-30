// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.library

import android.content.Context
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * What games have unpacked on this device so that they can run. All of it can be made again from the game's file at any time.
 *
 * A game may have put links in there that lead to the player's saves. So nothing here ever goes through a link.
 */
class Unpacked(private val home: File, private val before: File) {
    constructor(app: Context) : this(File(app.noBackupFilesDir, "unpacked"), File(app.codeCacheDir, "port_bins"))

    /** The game's folder. Older launchers had it where Android empties everything at each update of the launcher. */
    fun of(id: String): File {
        val here = File(home, id)
        val old = File(before, id)
        if (!here.exists() && old.isDirectory) { home.mkdirs(); old.renameTo(here) }
        return here.apply { mkdirs() }
    }

    fun bytes(): Long = size(home) + size(before)
    fun bytes(id: String): Long = size(File(home, id)) + size(File(before, id))
    private fun size(root: File): Long { var sum = 0L; walk(root, { sum += it }, false); return sum }

    fun clear(id: String) = listOf(home, before).forEach { walk(File(it, id), {}, true) }
    fun clear() = listOf(home, before).forEach { walk(it, {}, true) }

    private fun walk(root: File, size: (Long) -> Unit, delete: Boolean) {
        if (!Files.isDirectory(root.toPath())) return
        runCatching {
            Files.walkFileTree(root.toPath(), object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, a: BasicFileAttributes): FileVisitResult {
                    // Another kind of link, which only Windows has.
                    if (!a.isOther) return FileVisitResult.CONTINUE
                    if (delete) Files.deleteIfExists(dir)
                    return FileVisitResult.SKIP_SUBTREE
                }
                override fun visitFile(file: Path, a: BasicFileAttributes): FileVisitResult {
                    if (a.isRegularFile) size(a.size())
                    if (delete) runCatching { Files.deleteIfExists(file) }
                    return FileVisitResult.CONTINUE
                }
                override fun visitFileFailed(file: Path, e: IOException) = FileVisitResult.CONTINUE
                override fun postVisitDirectory(dir: Path, e: IOException?): FileVisitResult {
                    if (delete) runCatching { Files.deleteIfExists(dir) }
                    return FileVisitResult.CONTINUE
                }
            })
        }
    }
}
