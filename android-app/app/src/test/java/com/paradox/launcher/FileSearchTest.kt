// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.library.FileSearch
import com.paradox.launcher.library.QuietFolders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileSearchTest {
    @get:Rule val temp = TemporaryFolder()
    private fun put(vararg names: String) = names.forEach { File(temp.root, it).run { parentFile!!.mkdirs(); writeText("x") } }
    private fun found(levels: Int = 3, into: (String) -> Boolean = { true }) =
        FileSearch.files(temp.root, levels, into) { it.endsWith(".paradox") }.map { it.relativeTo(temp.root).invariantSeparatorsPath }.toSortedSet().toList()

    @Test fun asDeepAsAskedAndNoDeeper() {
        put("a.paradox", "one/b.paradox", "one/two/c.paradox", "one/two/three/d.paradox", "one/two/readme.txt")
        assertEquals(listOf("a.paradox"), found(1))
        assertEquals(listOf("a.paradox", "one/b.paradox"), found(2))
        assertEquals(listOf("a.paradox", "one/b.paradox", "one/two/c.paradox"), found(3))
    }

    @Test fun whatIsLeftOut() {
        put("a.paradox", "mods/b.paradox", ".trashed-1767000000-c.paradox", ".pending-1767000000-d.paradox", ".hidden/e.paradox")
        assertEquals(listOf("a.paradox"), found { it != "mods" })
    }

    /** A game's own fifty thousand files are read once, and again when something changed there. */
    @Test fun bigFoldersAreReadOnce() {
        val notes = File(temp.newFolder("notes"), "quiet.txt")
        val games = temp.newFolder("games"); val big = File(games, "data/textures")
        fun put(name: String) = File(games, name).run { parentFile!!.mkdirs(); writeText("x") }
        fun found(quiet: QuietFolders) = FileSearch.files(games, 3, quiet = quiet) { it.endsWith(".paradox") }.map { it.name }.toList().also { quiet.save() }
        repeat(250) { put("data/textures/$it.dds") }
        put("game.paradox")
        assertEquals(listOf("game.paradox"), found(QuietFolders(notes) { true }))
        assertEquals("only that one folder", 1, notes.readLines().size)
        val time = big.lastModified()

        put("data/textures/new.paradox"); big.setLastModified(time)
        assertEquals("the same time, also after a restart: it isn't read", listOf("game.paradox"), found(QuietFolders(notes) { true }))
        assertEquals("the player asks to look again", setOf("game.paradox", "new.paradox"), found(QuietFolders(notes) { true }.apply { forget() }).toSet())
        assertEquals("a folder with a game is never quiet", "", notes.readText())

        File(big, "new.paradox").delete(); found(QuietFolders(notes) { true })
        assertEquals(1, notes.readLines().size)
        put("data/textures/another.paradox"); big.setLastModified(time + 5000)
        assertEquals("the first look of a start doesn't wait for it", listOf("game.paradox"), found(QuietFolders(notes) { true }.apply { asBefore = true }))
        assertEquals("something changed there", setOf("game.paradox", "another.paradox"), found(QuietFolders(notes) { true }).toSet())
    }

    @Test fun whatIsNeverQuiet() {
        val notes = File(temp.newFolder("notes"), "quiet.txt")
        val games = temp.newFolder("games")
        repeat(250) { File(games, "$it.txt").writeText("x") }
        FileSearch.files(games, 3, quiet = QuietFolders(notes) { false }) { false }.count()
        assertTrue("a memory card", QuietFolders(notes) { true }.run { !still(games) })
        File(games, "folder").mkdir()
        val quiet = QuietFolders(notes) { true }
        FileSearch.files(games, 3, quiet = quiet) { false }.count()
        assertTrue("a folder with folders in it: what changes deeper down doesn't change its time", !quiet.still(games))
        FileSearch.files(games, 1, quiet = quiet) { false }.count()
        assertTrue("unless nobody looks into them", quiet.still(games))
    }

    @Test fun aFolderWithTheNameOfAGame() {
        put("a.paradox/b.paradox")
        assertEquals(listOf("a.paradox/b.paradox"), found())
        assertTrue(FileSearch.files(File(temp.root, "nothing"), 3) { true }.none())
    }
}
