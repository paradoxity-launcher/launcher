// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.bring.Bringer
import com.paradox.launcher.bring.Brought
import com.paradox.launcher.bring.NotTaken
import com.paradox.launcher.bring.Source
import com.paradox.launcher.gpack.DataPins
import com.paradox.launcher.gpack.GpackReader
import com.paradox.launcher.model.GameEntry
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Everything a player brings: looked at first, taken only after a yes. */
class BringTest {
    @get:Rule val tmp = TemporaryFolder()
    private var games: List<GameEntry> = emptyList()
    private var refused = ""
    private val bringer = Bringer({ games }, { f -> f.readText().takeIf { it.startsWith("DISC ") }?.removePrefix("DISC ") }, { refused })

    private fun pack(name: String, json: JSONObject) = TestPacks.write(File(tmp.root, name), json)
    private fun source(f: File, seen: Boolean = true) = Source(f.name, f.length(), if (seen) f else null) { f.inputStream() }
    private fun zip(name: String, vararg files: Pair<String, ByteArray>) = File(tmp.root, name).also { f -> ZipOutputStream(f.outputStream()).use { z -> files.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } } }
    private fun no(f: File, seen: Boolean = true) = runCatching { bringer.look(source(f, seen)) }.exceptionOrNull().let { assertTrue("$it", it is NotTaken); it!!.message!! }

    @Test fun itSaysWhatAFileIs() {
        val game = pack("coin.paradox", JSONObject().put("id", "coin").put("title", "Coin Run").put("version", "1.2"))
        val first = bringer.look(source(game)) as Brought.Game
        assertEquals("Coin Run" to null, first.entry.title to first.has)
        games = listOf(GpackReader.inspectArchive(game)!!)
        assertEquals("coin", (bringer.look(source(game)) as Brought.Game).has?.id)
        assertEquals("cogs", (bringer.look(source(pack("m.paradox", JSONObject().put("kind", "mod").put("id", "cogs").put("name", "Cogs")))) as Brought.Mod).mod.id)
        assertEquals("Dark", (bringer.look(source(pack("l.paradox", JSONObject().put("kind", "look").put("id", "dark").put("title", "Dark")))) as Brought.Extra).title)
        assertEquals("nobody can look into a stream", Brought.Unseen, bringer.look(source(game, seen = false)))
    }

    @Test fun aDiscFindsItsGame() {
        val disc = File(tmp.root, "ben.iso").apply { writeText("DISC RB9E52") }
        assertEquals(null, (bringer.look(source(disc)) as Brought.Disc).game)
        games = listOf(GpackReader.inspectArchive(pack("b.paradox", JSONObject().put("id", "b").put("title", "B").put("requires_disc", JSONObject().put("id", "RB9E52"))))!!)
        assertEquals("b", (bringer.look(source(disc)) as Brought.Disc).game?.id)
        assertTrue(no(disc, seen = false).contains("Copy it to Download"))
    }

    @Test fun aZipIsLookedInto() {
        val z = zip("all.zip", "readme.txt" to ByteArray(9), "in/small.paradox" to ByteArray(50), "disc.iso" to ByteArray(900))
        assertEquals(Brought.Zipped("disc.iso", 900, true), bringer.look(source(z)))
        val to = File(tmp.root, "out/disc.iso")
        assertEquals(900, bringer.take(source(z), to, Brought.Zipped("disc.iso", 900, true)) { true }.length())
        assertTrue("the zip stays", z.isFile)
        assertTrue(no(zip("none.zip", "a.txt" to ByteArray(3))).contains("no game and no disc"))
        assertTrue(no(File(tmp.root, "x.7z").apply { writeText("7z") }).contains("Unpack this file first"))
    }

    @Test fun whatCantRunIsNotTaken() {
        assertTrue(no(File(tmp.root, "half.paradox").apply { writeText("half") }).contains("damaged or not complete"))
        assertTrue(no(File(tmp.root, "song.mp3").apply { writeText("la") }).contains("doesn't know this file"))
        refused = "Not added: it was changed after Paradox signed it."
        assertEquals(refused, no(pack("c.paradox", JSONObject().put("id", "coin"))))
    }

    @Test fun theDataOfAPlayersOwnCopyBelongsToItsGame() {
        val half = pack("craft.data.paradox", JSONObject().put("kind", "data").put("id", "craft.data").put("target_game", "craft"))
        refused = "nobody signed it, and that is as it should be"
        assertEquals(Brought.Copy("craft", null), bringer.look(source(half)))
        games = listOf(GpackReader.inspectArchive(pack("craft.paradox", JSONObject().put("id", "craft").put("title", "Craft").put("requires_copy", JSONObject().put("title", "Craft 1").put("of", "aa"))))!!)
        assertEquals("craft", (bringer.look(source(half)) as Brought.Copy).game?.id)
        assertEquals("Craft 1" to "aa", games[0].copyName to games[0].copyList)
        assertTrue("it lies beside the game, and nobody has compared it", games[0].dataPackPath != null)
        assertTrue(games[0].copy(copyUnsure = true).needsCopy); assertFalse(games[0].needsCopy); assertTrue(games[0].copy(dataPackPath = null).needsCopy)
        games = listOf(games[0].copy(requiresCopy = "", requiresDisc = "{}"))
        assertTrue(no(half).contains("Add your disc here"))
    }

    @Test fun aCopyIsOnRecordForOneList() {
        val roots = HashMap<String, String>(); val pins = DataPins(File(tmp.root, "pins.json")) { roots[File(it).name] }
        roots["c.data.paradox"] = "r1"; val at = File(tmp.root, "c.data.paradox").path
        assertFalse(pins.fits("c", at, "list1"))
        pins.proven("c", "r1", "list1")
        assertTrue(pins.fits("c", at, "list1")); assertFalse("the game needs other files now", pins.fits("c", at, "list2"))
        roots["c.data.paradox"] = "r2"
        assertFalse("the file was changed", pins.fits("c", at, "list1"))
    }

    @Test fun onOneStorageItMovesAndReplacesWithoutEverHavingNeither() {
        val from = File(tmp.root, "Download/game.paradox").apply { parentFile!!.mkdirs(); writeText("new") }
        val to = File(tmp.root, "Games/old name.paradox").apply { parentFile!!.mkdirs(); writeText("old") }
        assertEquals(to, bringer.take(source(from), to) { true })
        assertEquals("new", to.readText()); assertFalse(from.exists()); assertEquals(1, to.parentFile!!.list()!!.size)
        assertEquals("it lies there already", "new", bringer.take(source(to), to) { true }.readText())
    }

    @Test fun aStreamIsCopiedWithItsPercentAndLeavesNothingHalf() {
        val bytes = ByteArray(5 shl 20) { it.toByte() }; val shares = ArrayList<Float>()
        val to = File(tmp.root, "Games/a.paradox")
        bringer.take(Source("a.paradox", bytes.size.toLong(), null) { bytes.inputStream() }, to) { shares += it; true }
        assertArrayEquals(bytes, to.readBytes()); assertEquals(1f, shares.last()); assertEquals(shares.sorted(), shares)
        fun fails(size: Long, go: (Float) -> Boolean = { true }) = runCatching { bringer.take(Source("a.paradox", size, null) { bytes.inputStream() }, to, progress = go) }.exceptionOrNull()!!.message!!
        assertTrue(fails(bytes.size + 5L).contains("ended too early"))
        assertTrue(fails(bytes.size.toLong()) { false }.contains("Nothing was changed"))
        assertTrue(fails(Long.MAX_VALUE / 4).contains("more free storage"))
        assertArrayEquals("the old one is still whole", bytes, to.readBytes()); assertEquals(1, to.parentFile!!.list()!!.size)
    }

    @Test fun aNameStaysInItsFolder() {
        assertEquals("evil.paradox", Bringer.safeName("../../evil.paradox"))
        assertEquals("a_b.paradox", Bringer.safeName("C:\\x\\a:b.paradox"))
        assertEquals("game.paradox", Bringer.safeName("..."))
    }
}
