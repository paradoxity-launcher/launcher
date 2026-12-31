// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.model.LookSource
import com.paradox.launcher.skin.AppLooks
import com.paradox.launcher.skin.LookFiles
import com.paradox.launcher.skin.SkinPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The looks that came with the app: they are the last choice, and always there. */
class AppLooksTest {
    @get:Rule val dir = TemporaryFolder()
    private val inside = HashMap<String, String>()
    private fun looks() = AppLooks { inside[it]?.byteInputStream() }
    private fun put(name: String, build: String, vararg games: String) {
        inside["looks/index.json"] = """{"format": 1, "looks": [{"name": "$name", "title": "The $name", "games": [${games.joinToString { "\"$it\"" }}], "build": "$build", "files": ["skin.json", "back.png"]}]}"""
        inside["looks/$name/skin.json"] = """{"format": 1}"""; inside["looks/$name/back.png"] = "picture $build"
    }

    @Test fun aGameIsKnownByItsIdOrItsGroup() {
        put("tower", "b1", "tower", "tower_tv", "towers")
        val looks = looks()
        assertEquals(LookSource("app:tower", "b1"), looks.of("tower_tv")); assertEquals("b1", looks.of("tower_phone", "towers")?.build)
        assertNull(looks.of("other")); assertNull(looks.of("other", ""))
    }

    @Test fun anAppWithoutLooksIsFine() {
        assertEquals(0, looks().all.size); assertNull(looks().of("tower"))
        inside["looks/index.json"] = "half of an ind"
        assertEquals(0, looks().all.size)
    }

    @Test fun whatTheGameBringsWinsAndTheAppFillsTheGap() {
        put("tower", "b1", "tower")
        val looks = looks(); val own = LookSource("game.paradox", "g1")
        var good = true
        val files = LookFiles(File(dir.root, "skins")) { pack, into ->
            if (AppLooks.isHere(pack)) looks.copy(pack, into) else if (!good) "this pack is not signed" else { File(into).mkdirs(); File(into, "skin.json").writeText("""{"format": 1}"""); null }
        }
        fun place(build: String) = SkinPlace.of(File(dir.root, "skins"), "tower", build, making = false)
        val from = mapOf("tower" to listOf(own, looks.of("tower")!!))
        assertEquals("g1", files.bring(from)["tower"]?.build)
        File(dir.root, "skins").deleteRecursively(); good = false
        assertEquals("the game's own look is not signed", "b1", files.bring(from)["tower"]?.build)
        assertEquals("picture b1", File(place("b1")!!, "back.png").readText())
    }

    /** A port may bring only colours and signs of its own. They are for a launcher that has nothing more of the game. */
    @Test fun aPartialOneStandsBack() {
        put("tower", "b1", "tower")
        val looks = looks(); val own = LookSource("game.paradox", "g1"); var asked = 0
        val files = LookFiles(File(dir.root, "skins")) { pack, into ->
            if (AppLooks.isHere(pack)) looks.copy(pack, into) else { asked++; File(into).mkdirs(); File(into, "skin.json").writeText("""{"format": 1, "partial": true}"""); null }
        }
        val both = mapOf("tower" to listOf(own, looks.of("tower")!!))
        repeat(3) { assertEquals("the whole one", "b1", files.bring(both)["tower"]?.build) }
        repeat(3) { assertEquals("nothing else is there", "g1", files.bring(mapOf("tower" to listOf(own)))["tower"]?.build) }
        assertEquals("copied once, not each time somebody looks", 1, asked)
        assertNull("the one of the app is gone", SkinPlace.of(File(dir.root, "skins"), "tower", "b1", making = false))
        assertEquals("b1", files.bring(both)["tower"]?.build)
    }

    @Test fun aLookWithAHoleIsNotWorn() {
        put("tower", "b1", "tower"); inside -= "looks/tower/back.png"
        val looks = looks(); val files = LookFiles(File(dir.root, "skins"), looks::copy)
        assertEquals("back.png is missing", looks.copy("app:tower", File(dir.root, "x").path))
        assertNull(files.bring(mapOf("tower" to listOf(looks.of("tower")!!)))["tower"])
        assertNotNull(looks.copy("app:nobody", File(dir.root, "y").path))
    }

    /** Without access to the files no game can be seen. That says nothing about the looks they had. */
    @Test fun whoSeesNothingClearsNothing() {
        val files = LookFiles(File(dir.root, "skins")) { _, into -> File(into).mkdirs(); File(into, "skin.json").writeText("""{"format": 1}"""); null }
        files.bring(mapOf("tower" to listOf(LookSource("file.paradox", "f1")), "other" to listOf(LookSource("other.paradox", "o1"))))
        val app = mapOf("tower" to listOf(LookSource("app:tower", "b1")))
        repeat(2) { assertEquals("b1", files.bring(app, tidy = false)["tower"]?.build) }
        fun there(id: String, build: String) = SkinPlace.of(File(dir.root, "skins"), id, build, making = false) != null
        assertTrue(there("tower", "f1") && there("tower", "b1") && there("other", "o1"))
        repeat(2) { files.bring(app) }
        assertTrue(!there("tower", "f1") && there("tower", "b1") && !there("other", "o1"))
    }
}
