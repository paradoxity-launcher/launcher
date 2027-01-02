// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.gpack.DataPins
import com.paradox.launcher.runner.LaunchConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TrustTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Stands in for the native hash: the file's text. */
    private fun pins(f: File) = DataPins(f) { path -> File(path).takeIf { it.isFile }?.readText() }

    @Test fun existingDataIsAdoptedOnceThenOnlyWhatWasBuiltHereCounts() {
        val store = File(tmp.root, "data_pins.json")
        val old = tmp.newFile("old.data.paradox").apply { writeText("old") }
        val planted = tmp.newFile("planted.data.paradox").apply { writeText("planted") }
        pins(store).adoptExisting(listOf("a" to old.path))
        assertTrue(pins(store).matches("a", old.path))

        pins(store).adoptExisting(listOf("a" to planted.path, "b" to planted.path))
        assertFalse(pins(store).matches("a", planted.path))
        assertFalse(pins(store).matches("b", planted.path))
        assertEquals("", pins(store).rootOf("b"))

        pins(store).pin("b", planted.path)
        assertTrue(pins(store).matches("b", planted.path))
        assertTrue(pins(store).fits("b", planted.path)); assertFalse("its page asks for the disc", pins(store).fits("a", planted.path))
        planted.writeText("changed")
        assertFalse(pins(store).matches("b", planted.path)); assertFalse(pins(store).fits("b", planted.path))
        assertFalse(pins(store).matches("b", File(tmp.root, "gone").path))
    }

    @Test fun aFirstRunWithoutDataOrADamagedPinFileAdoptsNothingLater() {
        val store = File(tmp.root, "data_pins.json")
        val planted = tmp.newFile("p").apply { writeText("x") }
        pins(store).adoptExisting(emptyList())
        pins(store).adoptExisting(listOf("a" to planted.path))
        assertFalse(pins(store).matches("a", planted.path))
        store.writeText("not json")
        pins(store).adoptExisting(listOf("a" to planted.path))
        assertFalse(pins(store).matches("a", planted.path))
    }

    @Test fun theExpectedDataHashReachesTheHost() {
        val config = LaunchConfig(dataPack = "/x.data.paradox", dataPackRoot = "ab12")
        assertEquals("ab12", org.json.JSONObject(config.toJson()).getString("data_pack_root"))
        assertEquals(config, LaunchConfig.fromJson(config.toJson()))
    }

    @Test fun smallerDiscDataTakesThePlaceOfTheOldOneAndIsRemembered() {
        val store = File(tmp.root, "data_pins.json")
        val now = tmp.newFile("g.data.paradox").apply { writeText("old") }
        val made = tmp.newFile("g.data.paradox.new").apply { writeText("new") }
        pins(store).pin("g", now.path)
        assertTrue(pins(store).replace("g", made, now))
        assertEquals("new", now.readText())
        assertFalse(made.exists())
        assertTrue(pins(store).matches("g", now.path))
        pins(store).settle("g", now.path)
        assertTrue(pins(store).matches("g", now.path))
    }

    /** The phone went off while the files were being swapped: whichever is there still starts, nothing else does. */
    @Test fun aStopInTheMiddleOfTheSwapKeepsThePackThatIsThere() {
        val store = File(tmp.root, "data_pins.json")
        val there = tmp.newFile("g.data.paradox")
        for ((text, starts) in listOf("old" to true, "new" to true, "planted" to false)) {
            store.writeText("""{"g":"new","g#before":"old"}""")
            there.writeText(text)
            val after = pins(store)
            after.settle("g", there.path)
            assertEquals(text, starts, after.matches("g", there.path))
            assertEquals("", after.rootOf("g#before"))
        }
    }
}
