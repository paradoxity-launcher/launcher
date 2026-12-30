// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.moments

import com.paradox.launcher.model.AchievementItem
import java.io.File
import java.io.OutputStream
import java.net.URLEncoder

/** The picture of the moment in which an achievement was earned. */
data class Moment(/** The id of the achievement. */ val goal: String, val title: String, val file: File)

/**
 * Keeps them in the launcher's own folder: `moments/<game>/<achievement>.jpg`. The process of the game writes them, the launcher shows them.
 * They stay when a game is removed, like its saves and what was earned in it.
 */
class Moments(private val root: File) {
    fun file(game: String, goal: String): File = File(File(root, name(game)), name(goal) + ".jpg")

    /** Of everything that is earned in [game], the newest first. */
    fun of(game: String, goals: List<AchievementItem>): List<Moment> {
        val there = File(root, name(game)).list()?.toHashSet() ?: return emptyList()
        return goals.filter { it.unlocked && name(it.id) + ".jpg" in there }.sortedByDescending { it.unlockedAtMs }.map { Moment(it.id, it.title, file(game, it.id)) }
    }

    /**
     * Keeps a picture, whole or not at all. What was achieved first stays: nothing is written over it. [write] puts the picture into the
     * stream and says whether that worked. True when it is there now.
     */
    fun keep(game: String, goal: String, write: (OutputStream) -> Boolean): Boolean {
        val to = file(game, goal)
        if (to.exists()) return true
        val new = File(to.path + ".new")
        return runCatching { to.parentFile?.mkdirs(); new.outputStream().use(write) && new.renameTo(to) }.getOrDefault(false).also { if (!it) new.delete() }
    }

    companion object {
        /** So wide they are kept, in dots. */
        const val WIDE = 640
        const val QUALITY = 85

        /** A name no file system minds, and never the same for two different ones. */
        private fun name(id: String): String = URLEncoder.encode(id, "UTF-8").replace("*", "%2A").let { if (it.length <= 100) it else it.take(80) + "-" + it.hashCode().toUInt().toString(16) }.ifBlank { "_" }
    }
}
