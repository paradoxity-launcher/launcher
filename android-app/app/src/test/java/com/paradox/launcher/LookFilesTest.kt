// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.model.LookSource
import com.paradox.launcher.skin.LookFiles
import com.paradox.launcher.skin.SkinPlace
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** How the look of a game comes from its file into the folder the launcher reads. */
class LookFilesTest {
    @get:Rule val dir = TemporaryFolder()
    private val root by lazy { File(dir.root, "skins") }
    private val asked = ArrayList<String>()
    private var text = """{"format": 1}"""
    private var bad = emptySet<String>()
    private val files by lazy { LookFiles(root) { pack, into ->
        asked += pack
        if (File(pack).name in bad) "this pack is not signed" else run { File(into).mkdirs(); File(into, "skin.json").writeText(text); File(into, "a.png").writeText(pack); null }
    } }
    private fun place(build: String) = SkinPlace.of(root, "light:house", build, making = false)
    private fun bring(pack: String?, build: String = "1") = files.bring(mapOf("light:house" to listOfNotNull(pack?.let { LookSource(it, build) })))

    @Test fun aVersionIsCopiedOnce() {
        bring("a.paradox"); bring("a.paradox")
        assertEquals(listOf("a.paradox"), asked)
        assertEquals("a.paradox", File(place("1")!!, "a.png").readText())
    }

    @Test fun aNewVersionTakesThePlaceOfTheOldOne() {
        bring("a.paradox"); bring("b.paradox", "2")
        assertTrue("the open page may still read from the old one", place("1") != null && place("2") != null)
        bring("b.paradox", "2")
        assertNull(place("1")); assertEquals("b.paradox", File(place("2")!!, "a.png").readText())
    }

    @Test fun whatIsRefusedLeavesNothingAndIsNotAskedAgain() {
        bad = setOf("a.paradox"); bring("a.paradox"); bring("a.paradox")
        assertEquals(1, asked.size); assertNull(place("1"))
        assertEquals(emptyList<String>(), File(root, SkinPlace.safe("light:house")).list().orEmpty().toList())
        text = "no description"; bring("b.paradox", "2"); assertNull(place("2"))
        text = """{"format": 1}"""; bring("c.paradox", "3"); assertTrue("another file is another matter", place("3") != null)
    }

    /** Somebody puts a look file there that is not signed: the game keeps the look it brings itself. */
    @Test fun aBadFileTakesNothingAway() {
        val file = File(dir.root, "file.paradox").apply { writeText("half") }
        val from = mapOf("light:house" to listOf(LookSource(file.path, "9"), LookSource("game.paradox", "1")))
        bad = setOf("file.paradox")
        repeat(2) { assertEquals("1", files.bring(from)["light:house"]?.build) }
        assertEquals(listOf(file.path, "game.paradox"), asked)
        assertEquals("game.paradox", File(place("1")!!, "a.png").readText()); assertNull(place("9"))
        bad = emptySet(); file.writeText("the whole file")
        assertEquals("a file that changed is asked again", "9", files.bring(from)["light:house"]?.build); assertNotNull(place("9"))
        bad = setOf("file.paradox", "game.paradox"); File(root, SkinPlace.safe("light:house")).deleteRecursively(); file.writeText("changed")
        assertNull("none is any good: the launcher wears its own", files.bring(from)["light:house"])
    }

    @Test fun whatBelongsToNoGameGoes() {
        bring("a.paradox"); bring(null)
        assertNull("the look file is gone", place("1"))
        bring("a.paradox"); files.bring(mapOf("other" to emptyList()))
        assertFalse(File(root, SkinPlace.safe("light:house")).exists())
        val dev = File(root, "light_house/dev").apply { mkdirs() }; File(dev, "skin.json").writeText(text)
        files.bring(emptyMap()); bring(null)
        assertTrue("a look in the making stays", File(dev, "skin.json").isFile)
    }
}
