// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.gpack.WholeFiles
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A game that doesn't start may have a damaged file. The launcher finds it, remembers it, and lets a new copy count as new. */
class WholeFilesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val record by lazy { File(tmp.root, "damaged.txt") }
    private val read = mutableListOf<String>()
    private var time = 1
    private fun files() = WholeFiles(record, { f -> "${f.path}|${f.length()}|$time" }) { f, told ->
        read += f.name
        (0 until 4).all { told(it / 4f) && "x" !in f.readText() }
    }
    private fun file(name: String, text: String) = File(tmp.root, name).apply { writeText(text) }
    private val on: (Float) -> Boolean = { true }

    @Test fun aDamagedFileIsFoundOnceAndRemembered() {
        val small = file("coin.paradox", "good"); val big = file("coin.data.paradox", "goodxgood")
        val w = files()
        assertFalse("nobody looked yet", w.damaged(big.path)); assertFalse(w.damaged(null))
        assertEquals(listOf("not yet", "not yet"), w.said(listOf(small, big)).values.toList())
        assertTrue(w.look(listOf(small, big, File(tmp.root, "gone.paradox")), on))
        assertTrue(w.damaged(big.path)); assertFalse(w.damaged(small.path))
        assertEquals(mapOf("read to the end: coin.paradox" to "whole", "read to the end: coin.data.paradox" to "DAMAGED"), w.said(listOf(small, big)))
        assertFalse("nothing new", w.look(listOf(small, big), on)); assertEquals("each of them once", listOf("coin.paradox", "coin.data.paradox"), read)
        assertTrue("after the launcher was closed", files().damaged(big.path))
    }

    /** The same file once more, with the same size and the same date: only when it was written here tells them apart. */
    @Test fun aNewCopyIsAnotherFile() {
        val big = file("coin.data.paradox", "goodxgood"); val w = files()
        w.look(listOf(big), on); assertTrue(w.damaged(big.path))
        big.writeText("goodygood"); time = 2
        assertFalse(w.damaged(big.path)); assertFalse(w.look(listOf(big), on)); assertFalse(w.damaged(big.path))
    }

    @Test fun whatWasNotReadToItsEndCountsForNothing() {
        val small = file("coin.paradox", "good"); val big = file("coin.data.paradox", "good".repeat(10)); val w = files()
        val heard = mutableListOf<Float>()
        assertFalse(w.look(listOf(small, big)) { heard += it; it < 0.5f })
        assertEquals("it is heard as one way", heard.sorted(), heard)
        assertEquals("a game started", listOf("whole", "not yet"), w.said(listOf(small, big)).values.toList()); assertFalse(w.damaged(big.path))
        // Another file was put there while it was read.
        val torn = WholeFiles(record, { f -> "${f.path}|${time++}" }) { _, _ -> false }
        assertFalse(torn.look(listOf(big), on)); assertFalse(record.exists())
    }
}
