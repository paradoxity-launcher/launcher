// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.library.Unpacked
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UnpackedTest {
    @get:Rule val folder = TemporaryFolder()
    private val home get() = File(folder.root, "unpacked")
    private val before get() = File(folder.root, "port_bins")
    private fun put(root: File, name: String, text: String) = File(root, name).apply { parentFile!!.mkdirs(); writeText(text) }

    /** On Windows not everybody may make a link, but everybody may make a junction. */
    private fun link(at: File, to: File): Boolean = runCatching { Files.createSymbolicLink(at.toPath(), to.toPath()); true }.getOrElse {
        ProcessBuilder("cmd", "/c", "mklink", "/J", at.path, to.path).redirectErrorStream(true).start().apply { inputStream.readBytes() }.waitFor() == 0
    }

    @Test fun whatAnOlderLauncherUnpackedMovesOver() {
        put(before, "a/lib.so", "12345")
        val u = Unpacked(home, before)
        assertEquals(5, u.bytes())
        assertEquals("12345", File(u.of("a"), "lib.so").readText())
        assertFalse(File(before, "a").exists())
        put(before, "a/lib.so", "old")
        assertEquals("the new one stays", "12345", File(u.of("a"), "lib.so").readText())
        assertTrue(u.of("b").isDirectory)
    }

    @Test fun clearingNeverFollowsALinkToTheSaves() {
        val u = Unpacked(home, before)
        val saves = put(folder.root, "saves/a/world/level.dat", "the world").parentFile!!.parentFile!!
        put(home, "a/content/mods/x.jar", "123")
        put(home, "b/x", "1")
        assumeTrue(link(File(home, "a/content/saves"), saves))
        assertTrue(File(home, "a/content/saves/world/level.dat").isFile)
        assertEquals("only what is really in there counts", 4, u.bytes())
        u.clear("a")
        assertFalse(File(home, "a").exists())
        assertTrue(File(home, "b/x").exists())
        assertEquals("the world", File(saves, "world/level.dat").readText())
        assertTrue(link(File(home, "b/saves"), saves))
        u.clear()
        assertEquals(0, u.bytes())
        assertFalse(home.exists())
        assertEquals("the world", File(saves, "world/level.dat").readText())
    }
}
