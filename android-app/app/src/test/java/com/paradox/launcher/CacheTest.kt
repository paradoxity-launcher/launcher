// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Android empties an app's cache by itself when the storage is nearly full, also while the launcher or a game is open. So nothing may lie there
 * that somebody remembers and that isn't made again when it is gone. On 2026-12-31 a game had bare touch buttons because of that.
 */
class CacheTest {
    /** Who uses the cache, how many times, and why it may be gone at any moment. */
    private val fine = mapOf(
        "ParadoxViewModel.kt" to (4 to "clears the shaders, and takes out the pictures an older launcher kept there"),
        "bring/BringDesk.kt" to (2 to "saves that wait for the player's answer"),
        "debug/DebugLog.kt" to (1 to "a report on its way to the player"),
        "driver/DriverManager.kt" to (1 to "a driver while it loads"),
        "driver/DriverTry.kt" to (2 to "a driver while it is tried"),
        "feel/PoolSpeaker.kt" to (1 to "the launcher's sounds: worked out again, and in memory once they are loaded"),
        "runner/PortRunnerActivity.kt" to (3 to "shaders, which the game makes again, and fonts, which are written again with every start"),
        "saves/LauncherSaves.kt" to (2 to "saves that are just arriving"),
        "shell/Shell.kt" to (1 to "fonts, written again whenever a look is read"),
        "skin/SkinMaker.kt" to (3 to "a look while it is made")
    )

    @Test fun nothingLiesThereThatSomebodyRemembers() {
        val code = File("src/main/java/com/paradox/launcher")
        val word = Regex("""\b(cacheDir|externalCacheDir)\b""")
        val found = code.walk().filter { it.extension == "kt" }.map { f ->
            f.relativeTo(code).invariantSeparatorsPath to f.readLines().count { line ->
                word.containsMatchIn(line.substringBefore("//")) && line.trim().let { !it.startsWith("*") && !it.startsWith("/*") }
            }
        }.filter { it.second > 0 }.toMap()
        assertEquals("Android empties the cache whenever it needs room. A file the launcher remembers belongs into noBackupFilesDir. One that is made again by itself: write it down here, and why.",
            fine.mapValues { it.value.first }.toSortedMap(), found.toSortedMap())
    }
}
