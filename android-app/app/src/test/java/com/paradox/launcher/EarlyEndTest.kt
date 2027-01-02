// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.debug.CrashFiles
import com.paradox.launcher.play.EarlyEnd
import com.paradox.launcher.play.EarlyEnd.Kind
import com.paradox.launcher.runner.StartProblem
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EarlyEndTest {
    @Test fun whatAndroidWroteDown() {
        fun of(reason: Int, status: Int = 0, tells: Boolean = true) = EarlyEnd.of(reason, status, tells)
        assertEquals(listOf(Kind.ITSELF, Kind.CRASH, Kind.CRASH, Kind.MEMORY, Kind.CRASH, Kind.CRASH, Kind.STUCK),
            listOf(of(1, 1), of(1, 134), of(2, 11), of(3), of(4), of(5, 6), of(6)).map { it.kind })
        assertEquals("a device that would have said so", EarlyEnd(Kind.CLOSED), of(2, 9))
        assertEquals("a device that never says it", EarlyEnd(Kind.MEMORY, sure = false), of(2, 9, tells = false))
        assertEquals("the player closed it", listOf(Kind.PLAYER, Kind.PLAYER), listOf(10, 11).map { of(it).kind })
        assertEquals(Kind.UNKNOWN, of(13).kind)
        assertFalse("no driver is to blame for a full memory", of(3).ofTheGame)
        assertTrue(of(5, 11).ofTheGame)
    }

    @Test fun theReasonInThePlayersWords() {
        val no = "\u00a0"
        assertEquals("Your device ran out of memory while it was loading. It was made for devices with 12${no}GB, this one has 8${no}GB.", EarlyEnd(Kind.MEMORY).text(12, 7.4))
        assertEquals("Your device ran out of memory while it was loading. Close other apps, then try again.", EarlyEnd(Kind.MEMORY).text(12, 11.3))
        assertEquals("Android stopped it while it was loading, most likely because the memory ran out. Close other apps, then try again.", EarlyEnd(Kind.MEMORY, sure = false).text(0, 7.4))
        assertEquals("It crashed while it was loading.", EarlyEnd(Kind.CRASH).text(12, 15.1))
        assertEquals("It crashed while it was loading. It was made for devices with 12${no}GB, this one has 6${no}GB. That may be why.", EarlyEnd(Kind.CRASH).text(12, 5.5))
        for (k in Kind.entries) for (has in listOf(5.5, 15.1)) for (sure in listOf(true, false)) for (playing in listOf(true, false)) assertTrue("$k", EarlyEnd(k, sure).text(12, has, playing).length < 150)
    }

    /** Somebody played, and then it was gone [seen on the handheld, 2027-01-01: the game crashed after its first picture, and the launcher said nothing]. */
    @Test fun theSameWhileItIsPlayed() {
        val no = "\u00a0"
        assertEquals("Your device ran out of memory. It was made for devices with 12${no}GB, this one has 8${no}GB.", EarlyEnd(Kind.MEMORY).text(12, 7.4, playing = true))
        assertEquals("Android stopped it, most likely because the memory ran out. Close other apps, then try again.", EarlyEnd(Kind.MEMORY, sure = false).text(0, 7.4, playing = true))
        assertEquals("It crashed. You go on from your last save.", EarlyEnd(Kind.CRASH).text(0, 7.4, playing = true))
        assertEquals("It stopped answering. You go on from your last save.", EarlyEnd(Kind.STUCK).text(0, 7.4, playing = true))
        for (k in Kind.entries) assertFalse("$k", EarlyEnd(k).text(12, 7.4, playing = true).contains("loading"))
        assertEquals("who left or closed it knows that, and nobody knows nothing", setOf(Kind.MEMORY, Kind.CRASH, Kind.STUCK, Kind.CLOSED), Kind.entries.filter { EarlyEnd(it).news }.toSet())
    }

    @Test fun aGameThatGivesUpSaysWhy() {
        assertEquals("There is no room left. Free some storage and start it again.", StartProblem.of("Not started: there is no room left. Free some storage and start it again").text)
        val p = StartProblem.of("The game gave up with 1: short lib/x")
        assertEquals("The game itself could not start." to "The game gave up with 1: short lib/x", p.text to p.details)
    }

    @Test fun aReportTakesWhatTheGameWroteItself() {
        val home = Files.createTempDirectory("crash").toFile()
        try {
            val now = System.currentTimeMillis()
            fun file(path: String, text: String, days: Int = 0) = File(home, path).apply { parentFile!!.mkdirs(); writeText(text); setLastModified(now - days * 86_400_000L - path.length * 1000) }
            file("tmp/hs_err_pid7.log", "x".repeat(50) + "why"); file("tmp/other.log", "no"); file("instance/crash-reports/crash-1-client.txt", "b"); file("instance/logs/latest.log", "c")
            file("tmp/hs_err_pid1.log", "long ago", days = 9); file("a/b/c/d/e/latest.log", "too deep"); file("saves/w/latest.log", "a world")
            val found = CrashFiles.newest(listOf(home, File(home, "not there")), now)
            assertEquals(listOf("hs_err_pid7.log", "latest.log", "crash-1-client.txt"), found.map { it.name })
            assertEquals("why", String(CrashFiles.end(found[0], 3)))
        } finally { home.deleteRecursively() }
    }
}
