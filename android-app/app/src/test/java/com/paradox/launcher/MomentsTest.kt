// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.model.AchievementItem
import com.paradox.launcher.moments.Moments
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The picture of the moment something was achieved. */
class MomentsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun aPictureIsKeptWholeAndOnlyTheFirstOne() {
        val m = Moments(folder.root)
        assertFalse(m.keep("g/1", "a b") { it.write(1); false })
        assertFalse(m.keep("g/1", "a b") { error("storage is full") })
        assertEquals("a picture that could not be written leaves nothing", 0, folder.root.walk().count { it.isFile })
        assertTrue(m.keep("g/1", "a b") { it.write(byteArrayOf(1, 2)); true })
        assertTrue(m.keep("g/1", "a b") { it.write(9); true })
        assertArrayEquals(byteArrayOf(1, 2), m.file("g/1", "a b").readBytes())
        val goals = listOf(AchievementItem("a b", "A", "", 5, unlockedAtMs = 5), AchievementItem("c", "C", "", 5, unlockedAtMs = 9))
        assertEquals("one without a picture isn't shown", listOf("a b"), m.of("g/1", goals).map { it.goal })
    }
}
