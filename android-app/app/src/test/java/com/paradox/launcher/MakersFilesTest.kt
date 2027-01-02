// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.bring.Lack
import com.paradox.launcher.bring.MakersFiles
import com.paradox.launcher.data.Trouble
import com.paradox.launcher.home.HomeDo
import com.paradox.launcher.home.HomePages
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GpackProfileKind
import com.paradox.launcher.update.FeedException
import com.paradox.launcher.update.UpdateCancelled
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.net.UnknownHostException
import java.util.Collections

/** What a player's copy lacks comes from whoever made it, and nobody is asked for the game again. */
class MakersFilesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val asked: MutableList<String> = Collections.synchronizedList(ArrayList<String>())
    private val there = HashMap<String, ByteArray>()
    private val makers by lazy { MakersFiles(File(tmp.root, "from_makers"), ::open) }

    private fun open(url: String): InputStream { asked += url; return (there[url] ?: throw FeedException("$url: HTTP 404")).inputStream() }
    private fun lack(n: Int, size: Int, must: Boolean = false) = Lack("art/$n.png", size.toLong(), "%064x".format(n), "https://maker.test/$n", must).also { there[it.at!!] = ByteArray(size) { n.toByte() } }
    private fun here() = makers.of("craft").list().orEmpty().sorted()

    @Test fun whatTheNativeSideSays() {
        assertEquals(listOf(Lack("a b.png", 5, "aa", "https://m.test/a%20b.png", false), Lack("c.jar", 9, "bb", null, true)),
            Lack.read("""=[{"path":"a b.png","size":5,"blake3":"aa","at":"https://m.test/a%20b.png","must":false},{"path":"c.jar","size":9,"blake3":"bb","must":true}]"""))
        assertEquals(emptyList<Lack>(), Lack.read("=[]"))
        assertNull(Lack.read("this game needs no copy")); assertNull("an older native part", Lack.read("=nonsense"))
    }

    @Test fun onlyWhatIsMissingIsLoaded() {
        val (a, b, c) = Triple(lack(1, 10), lack(2, 200_000), lack(3, 0))
        var last = 0L to 0L
        assertTrue(makers.fetch("craft", listOf(a, b, c, a.copy(path = "art/twin.png")), { d, t -> last = d to t }).isEmpty())
        assertEquals(listOf(a.hash, b.hash, c.hash), here()); assertEquals(200_010L to 200_010L, last); assertEquals("one file for two places", 3, asked.size)
        assertTrue(File(makers.of("craft"), b.hash).readBytes().all { it == 2.toByte() })
        // Once more, as after a stop: nothing loads again. And what another version wanted is gone.
        makers.fetch("craft", listOf(a, lack(4, 7))); assertEquals(4, asked.size); assertEquals(listOf(a.hash, "%064x".format(4)), here())
        makers.drop("craft"); assertEquals(emptyList<String>(), here())
    }

    @Test fun whatDoesNotComeLeavesNothingHalf() {
        val (good, gone, short, long) = listOf(lack(1, 10), lack(2, 10), lack(3, 10), lack(4, 10))
        there.remove(gone.at); there[short.at!!] = ByteArray(9); there[long.at!!] = ByteArray(11)
        val failed = makers.fetch("craft", listOf(good, gone, short, long, lack(5, 5).copy(at = null), lack(6, 5).copy(hash = "../../evil")))
        assertEquals(setOf(gone, short, long), failed.keys); assertEquals(listOf(good.hash), here())
        // That place hasn't got it any more, which is something else than no internet: only then the launcher stops waiting for it.
        for (e in failed.values) assertTrue(Trouble.why(e), Trouble.why(e).let { Trouble.OFFLINE !in it && Trouble.SILENT !in it })
        val off = MakersFiles(File(tmp.root, "off")) { throw UnknownHostException("maker.test") }.fetch("craft", listOf(good)).values.single()
        assertTrue(Trouble.why(off).startsWith(Trouble.OFFLINE))
        assertFalse("no address in front of players", "maker.test" in failed.values.joinToString { Trouble.why(it) })
    }

    @Test fun itCanBeStopped() {
        val slow = object : InputStream() { override fun read(): Int { Thread.sleep(5); return 1 } override fun read(b: ByteArray, off: Int, len: Int): Int { Thread.sleep(5); b[off] = 1; return 1 } }
        val e = runCatching { MakersFiles(File(tmp.root, "slow")) { slow }.fetch("craft", listOf(lack(1, 1_000_000))) { true } }.exceptionOrNull()
        assertTrue("$e", e is UpdateCancelled); assertEquals(emptyList<String>(), File(tmp.root, "slow/craft").list().orEmpty().toList())
    }

    @Test fun thePageSaysWhatItWaitsFor() {
        val g = GameEntry("g", "Craft", "", "", "", "a", "b", "", "g.paradox", GpackProfileKind.LOSSLESS, 0, 0, 0, 0, 0, 0, "", "", 2026, 0, 0, false, false, 0, 0)
            .copy(requiresCopy = """{"title":"Craft 2","of":"aa"}""", dataPackPath = "g.data.paradox")
        fun same(now: String, before: String) = g.copy(requiresCopy = now).sameCopy(g.copy(requiresCopy = before))
        val two = """{"title":"Craft 2","of":"aa","bytes":5}"""
        assertTrue(same(two, """{"bytes":6,"title":"Craft 2","of":"aa"}""")); assertTrue(same("", ""))
        assertFalse(same(two, "")); assertFalse(same("", two)); assertFalse(same(two, """{"title":"Craft 1","of":"bb"}"""))
        assertTrue("its makers offer the difference", same("""{"title":"Craft 2","of":"aa","follows":{"Craft 1":9}}""", """{"title":"Craft 1","of":"bb"}"""))
        fun page(st: ParadoxUiState) = HomePages.of(st.copy(allGames = listOf(g.copy(copyUnsure = true)))).first()
        page(ParadoxUiState(copyWaits = mapOf("g" to "No internet connection."))).run { assertEquals("Try again", buttons[0].words); assertEquals(HomeDo.DISC, buttons[0].what); assertEquals("No internet connection.", why?.then) }
        assertEquals("Add your copy", page(ParadoxUiState()).buttons[0].words)
        page(ParadoxUiState(discBuild = DiscBuild("g", "x", 5, 10, copy = true, adding = true))).run { assertEquals("Stop", buttons[0].words); assertEquals("Adding what is new.", why?.first) }
    }
}
