// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.saves

import com.paradox.launcher.play.PlayFiles
import java.io.File

/**
 * Which pieces of a save this device has packed before. Packing well takes time and warmth, and from one session to the next most of a save stays
 * the same: what is known here is neither packed nor sent again. [who]: another player's pieces have other names.
 */
class PieceBook(private val file: File, private val who: String) {
    /** How a stretch of a save was packed: into these pieces, each with the length it had before and after. */
    class Made(val name: String, val raw: Int, val size: Int, val level: Int)

    private val before: Map<String, List<Made>> = runCatching {
        file.takeIf { it.isFile }?.readLines()?.takeIf { it.firstOrNull() == who }?.drop(1)?.associate { l ->
            l.split(' ').let { w -> w[0] to w.drop(1).map { m -> m.split(':').let { Made(it[0], it[1].toInt(), it[2].toInt(), it[3].toInt()) } } }
        }
    }.getOrNull().orEmpty()
    private val now = LinkedHashMap<String, List<Made>>()

    fun find(raw: String): List<Made>? = (now[raw] ?: before[raw])?.also { now[raw] = it }
    fun note(raw: String, made: List<Made>) { now[raw] = made }

    /** Only what the save of now is made of stays in the book. */
    fun keep() {
        if (now == before) return
        file.parentFile?.mkdirs()
        PlayFiles.writeWhole(file, (listOf(who) + now.map { (raw, made) -> raw + made.joinToString("") { " ${it.name}:${it.raw}:${it.size}:${it.level}" } }).joinToString("\n"))
    }
    fun forget() { file.delete() }
}
