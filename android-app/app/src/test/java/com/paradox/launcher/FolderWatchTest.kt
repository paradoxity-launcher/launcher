// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.library.FolderWatch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.time.Duration.Companion.seconds
import kotlin.time.ExperimentalTime
import kotlin.time.TestTimeSource

/** A game that is copied into the folder shows up by itself: once, when it is complete, and nothing happens without a change. */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTime::class)
class FolderWatchTest {
    @get:Rule val room = TemporaryFolder()
    private fun here() = room.root.listFiles().orEmpty().toList()

    @Test fun waitsUntilSomethingIsThereAndComplete() = runTest {
        File(room.root, "old.paradox").writeText("old")
        val watch = FolderWatch(files = ::here).apply { reads(here()) }
        var seen = 0
        val job = launch { while (true) { watch.news(); seen++; watch.reads(here()) } }
        advanceTimeBy(60_000); runCurrent()
        assertTrue("nothing changed", seen == 0)

        // It is copied for ten seconds, and grows all the time.
        val new = File(room.root, "new.paradox")
        repeat(10) { new.appendText("more"); advanceTimeBy(1_000); runCurrent() }
        assertTrue("half a game was read", seen == 0)
        advanceTimeBy(FolderWatch.EVERY + FolderWatch.SETTLED); runCurrent()
        assertTrue("seen $seen times", seen == 1)
        advanceTimeBy(60_000); runCurrent()
        assertTrue("seen again without a change", seen == 1)

        assertTrue(new.delete())
        advanceTimeBy(FolderWatch.EVERY + FolderWatch.SETTLED + 1); runCurrent()
        assertTrue("a game that is gone", seen == 2)
        job.cancel()
    }

    /** A memory card with fifty thousand files needs two seconds for one look. */
    @Test fun aSlowCardIsLookedAtLessOften() = runTest {
        val clock = TestTimeSource()
        var looks = 0
        val watch = FolderWatch(clock) { looks++; clock += 2.seconds; here() }.apply { reads(here()) }
        val job = launch { watch.news() }
        advanceTimeBy(600_000); runCurrent()
        assertTrue("$looks looks in ten minutes", looks in 8..11)
        job.cancel()
    }

    @Test fun whatCameWhileTheLauncherWasAwayIsSeenAtOnce() = runTest {
        val watch = FolderWatch(files = ::here).apply { reads(here()) }
        File(room.root, "new.paradox").writeText("new")
        var seen = false
        val job = launch { watch.news(); seen = true }
        runCurrent()
        assertFalse(seen)
        advanceTimeBy(FolderWatch.SETTLED + 1); runCurrent()
        assertTrue(seen)
        job.cancel()
    }
}
