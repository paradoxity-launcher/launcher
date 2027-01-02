// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.bring.Arrivals
import com.paradox.launcher.bring.Bringer
import com.paradox.launcher.bring.Brought
import com.paradox.launcher.bring.Elsewhere
import com.paradox.launcher.gpack.GpackReader
import com.paradox.launcher.model.GameEntry
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A game that arrives somewhere on the device comes into the library by itself, and nothing else happens by itself. */
class ArrivalsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val phone by lazy { File(tmp.root, "emulated/0") }
    private val card by lazy { File(tmp.root, "1234-ABCD") }
    private var listed = emptyList<File>()
    private var games: List<GameEntry> = emptyList()
    private var refusal: (File) -> String = { "" }
    private val around by lazy { Elsewhere({ listOf(phone, card) }, { listed }, { listOf(File(phone, "ParadoxGames"), File(card, "ParadoxGames"), File(phone, "Mine")) }) }
    private val bringer = Bringer({ games }, { null }, { refusal(it) })
    private fun arrivals() = Arrivals(File(tmp.root, "arrivals.txt"), around::arrived, bringer::pack)

    private fun pack(path: String, id: String = "coin", version: String = "1.0", at: Long = 1_700_000_000_000, more: JSONObject.() -> Unit = {}) =
        TestPacks.write(File(tmp.root, path), JSONObject().put("id", id).put("title", id).put("version", version).apply(more)).also { it.setLastModified(at) }
    private fun disc(j: JSONObject) { j.put("requires_disc", JSONObject().put("id", "RB9E52")) }
    private fun copy(j: JSONObject) { j.put("requires_copy", JSONObject().put("title", "Craft 1").put("of", "aa")) }
    private fun has(f: File) { games = games + GpackReader.inspectArchive(f)!! }
    private fun List<File>.names() = map { it.name }.sorted()
    private fun Arrivals.names(files: List<File> = around.files(), asked: Boolean = false) = look(files, asked).found.map { it.file.name + if (it.sure) "" else "?" }

    @Test fun whatArrivesIsSeenAndWhatBelongsToSomebodyIsNot() {
        for (p in listOf("Download/a.paradox", "Download/Some App/b.paradox", "c.paradox", "bluetooth/d.gpack", "Download/.pending-17-e.paradox", ".Trash/f.paradox", "ParadoxGames/g.paradox",
            "ParadoxGames video/h.paradox", "Mine/i.paradox", "Download/j.paradox.crdownload", "Backups/k.paradox", "Android/media/com.chat/Documents/l.paradox", "ParadoxSaves/m.paradox")) pack("emulated/0/$p")
        pack("1234-ABCD/Download/n.paradox")
        assertEquals("without Android's list", listOf("a.paradox", "b.paradox", "c.paradox", "d.gpack", "n.paradox"), around.files().names())
        listed = phone.walk().filter { it.isFile }.toList() + File(phone, "Download/gone.paradox") + File(tmp.root, "other/o.paradox") + File(phone, "download/a.paradox")
        assertEquals("with it", listOf("a.paradox", "b.paradox", "c.paradox", "d.gpack", "k.paradox", "l.paradox", "n.paradox"), around.files().names())
        assertEquals("somebody may have put this one there on purpose", listOf("k.paradox"), around.files().filterNot(around::arrived).names())
    }

    /** What another program copied without telling Android. */
    @Test fun aLookIntoEveryFolderFindsWhatAndroidsListDoesNotKnow() {
        for (p in listOf("emulated/0/My packs/2026/a.paradox", "emulated/0/Android/media/com.chat/b.paradox", "emulated/0/Android/data/com.other/c.paradox",
            "emulated/0/.hidden/d.paradox", "emulated/0/ParadoxGames test/e.paradox", "1234-ABCD/Roms/f.paradox")) pack(p)
        assertEquals("not yet", emptyList<String>(), around.files().names())
        around.walk()
        val found = around.files()
        assertEquals(listOf("a.paradox", "b.paradox", "f.paradox"), found.names())
        assertEquals("asked about, not taken", listOf("a.paradox", "f.paradox"), found.filterNot(around::arrived).names())
        found.forEach { it.delete() }
        assertEquals("what is gone is gone", emptyList<String>(), around.files().names())
    }

    @Test fun aNewGameComesInByItselfAndTheBestOneOfItCounts() {
        pack("emulated/0/Download/old.paradox", version = "1.9"); pack("emulated/0/Download/new.paradox", version = "1.10"); pack("emulated/0/Download/other.paradox", "cogs")
        val a = arrivals()
        assertEquals(listOf("new.paradox", "other.paradox"), a.names().sorted())
        // The one that brings everything goes before a newer one that is of no use yet.
        pack("emulated/0/Download/small.paradox", version = "2.0") { disc(this) }
        assertEquals(listOf("new.paradox"), a.look(around.files()).found.filter { (it.what as Brought.Game).entry.id == "coin" }.map { it.file.name })
        listed = listOf(pack("emulated/0/Backups/lamp.paradox", "lamp"))
        assertEquals("asked about, after the others", "lamp.paradox?", a.names().last())
        a.leave(listed)
        assertFalse("once", arrivals().names().any { "lamp" in it })
        assertTrue("the player searches", "lamp.paradox" in arrivals().names(asked = true))
    }

    /** The one in the library is damaged, or somebody changed it: the same version again is what the player brought it for. */
    @Test fun whatCanNotBeStartedIsReplaced() {
        games = listOf(GpackReader.inspectArchive(pack("emulated/0/ParadoxGames/coin.paradox", version = "1.2"))!!.copy(refusal = "its file is damaged, so get it again"))
        pack("emulated/0/Download/same.paradox", version = "1.2")
        assertEquals(listOf("same.paradox"), arrivals().names())
    }

    @Test fun whatCanBePlayedIsNeverReplacedWithoutAYes() {
        has(pack("emulated/0/ParadoxGames/coin.paradox", version = "1.2"))
        pack("emulated/0/Download/same.paradox", version = "1.2"); pack("emulated/0/Download/older.paradox", version = "1.1")
        assertEquals(emptyList<String>(), arrivals().names()); assertEquals(emptyList<String>(), arrivals().names(asked = true))
        pack("emulated/0/Download/newer.paradox", version = "1.3")
        assertEquals(listOf("newer.paradox?"), arrivals().names())
        assertTrue(File(phone, "Download/newer.paradox").delete())
        pack("emulated/0/Download/needs more.paradox", version = "1.4") { disc(this) }
        assertEquals("the game in the one that is here joins it", listOf("needs more.paradox?"), arrivals().names())
        // Here is only the small one that waits for a disc.
        games = emptyList(); has(pack("emulated/0/ParadoxGames/coin.paradox", version = "1.4") { disc(this) })
        assertTrue(games[0].needsDisc)
        assertEquals(listOf("same.paradox"), arrivals().names())
    }

    @Test fun aCopyWaitsForItsGame() {
        pack("emulated/0/Download/craft.data.paradox", "craft.data") { put("kind", "data"); put("target_game", "craft") }
        val a = arrivals()
        assertEquals(emptyList<String>(), a.names())
        has(pack("emulated/0/ParadoxGames/craft.paradox", "craft") { copy(this) })
        assertEquals(listOf("craft.data.paradox"), a.names())
        games = listOf(games[0].copy(dataPackPath = "here"))
        assertEquals("it has one", emptyList<String>(), a.names())
    }

    @Test fun whatThePlayerTookOutStaysOut() {
        val game = pack("emulated/0/ParadoxGames/coin.paradox"); has(game)
        arrivals().here(listOf(game))
        val out = File(phone, "Download/coin.paradox").apply { parentFile!!.mkdirs() }
        assertTrue(game.renameTo(out)); games = emptyList()
        assertEquals("moved out by hand", emptyList<String>(), arrivals().names())
        assertEquals("and the search finds it", listOf("coin.paradox"), arrivals().names(asked = true))

        val second = pack("emulated/0/ParadoxGames/coin.paradox", at = 1_700_000_100_000); has(second)
        val twin = pack("emulated/0/Download/twin.paradox", at = 1_700_000_200_000); pack("emulated/0/Download/cogs.paradox", "cogs", at = 1_700_000_300_000)
        arrivals().apply { here(listOf(second)); gone("coin", second, around.files()) }
        assertTrue(second.delete()); games = emptyList()
        assertEquals("removed, with another one of it in Download", listOf("cogs.paradox"), arrivals().names())
        twin.delete(); out.delete()
        pack("emulated/0/Download/again.paradox", at = 1_700_000_100_000)
        assertEquals("got again one day, the very same file", listOf("again.paradox", "cogs.paradox"), arrivals().names().sorted())
    }

    @Test fun whatCantBeTakenIsSaidToWhoeverAsks() {
        pack("emulated/0/Download/strange.paradox")
        refusal = { "Not added: nobody signed it." }
        val look = arrivals().look(around.files(), asked = true)
        assertEquals(emptyList<String>(), look.found.map { it.file.name })
        assertEquals(listOf("strange.paradox" to "Not added: nobody signed it."), look.refused.map { it.file.name to it.why })
        assertEquals("nothing of ours", 0, arrivals().look(listOf(File(phone, "Download/half.paradox").apply { writeText("half") })).let { it.found.size + it.refused.size })
    }

    /** Somebody who downloaded a file that can't be used here waits for a game that never comes, unless they are told. */
    @Test fun whoeverWaitsForAGameHearsOnceWhyItDoesNotCome() {
        fun told(a: Arrivals = arrivals()) = a.look(around.files()).refused.filter { it.tell }.map { it.file.name }
        refusal = { if (it.name.startsWith("no")) "Not added: nobody signed it." else "" }
        val no = pack("emulated/0/Download/no.paradox"); listed = listOf(pack("emulated/0/Backups/no old.paradox", "lamp"))
        pack("emulated/0/Download/no mod.paradox", "hat") { put("kind", "mod"); put("target_game", "coin") }
        pack("emulated/0/Download/no data.paradox", "craft.data") { put("kind", "data"); put("target_game", "craft") }
        assertEquals("only what would have come in by itself", listOf("no.paradox"), told())
        val said = arrivals().look(around.files()).refused.first { it.tell }
        assertEquals("Not added: nobody signed it.", said.why); assertEquals("coin", said.what!!.entry.id); assertFalse(said.fresh(System.currentTimeMillis()))
        no.setLastModified(System.currentTimeMillis()); assertTrue("it may still be on its way", arrivals().look(around.files()).refused.first { it.tell }.fresh(System.currentTimeMillis()))
        arrivals().leave(listOf(no)); assertEquals("once", emptyList<String>(), told())
        no.setLastModified(1_700_000_500_000); assertEquals("another file with the same name", listOf("no.paradox"), told())
        has(pack("emulated/0/ParadoxGames/coin.paradox")); assertEquals("they can play already", emptyList<String>(), told())
        pack("emulated/0/Download/no more.paradox", version = "2.0"); assertEquals(listOf("no more.paradox"), told())
        games = emptyList(); has(pack("emulated/0/ParadoxGames/coin.paradox") { disc(this) }); 
        assertEquals("the small one waits for a disc, and what it needs is in there, whoever made it", listOf("no more.paradox"), arrivals().names()); assertEquals(emptyList<String>(), told())
    }

    /** Whoever searches hears about a broken download, too. */
    @Test fun aSearchSaysThatAFileIsNotComplete() {
        File(phone, "Download/half.paradox").apply { parentFile!!.mkdirs(); writeText("half") }
        assertEquals(listOf("half.paradox" to "This file is damaged or not complete. Get it again."), arrivals().look(around.files(), asked = true).refused.map { it.file.name to it.why })
    }

    /** What came in one file with everything in it can't be made again from what we give out. */
    @Test fun aCompleteGameIsNeverOverwrittenByOneThatNeedsMore() {
        val whole = pack("emulated/0/ParadoxGames/coin.paradox"); has(whole)
        pack("emulated/0/Download/small.paradox", version = "9.0") { disc(this) }
        assertEquals("offered", listOf("small.paradox?"), arrivals().names())
        (arrivals().look(around.files()).found.single().what as Brought.Game).let { assertEquals("and it comes beside it", null to whole.path, it.over?.archivePath to it.joins?.archivePath) }
        games = listOf(games[0].copy(refusal = "nobody signed it"))
        val small = arrivals().look(around.files()).found.single().what as Brought.Game
        assertEquals("it comes beside it", null, small.over)
        pack("emulated/0/Download/better.paradox", version = "9.1")
        assertEquals("a complete one takes its place", whole.path, (arrivals().look(around.files()).found.single().what as Brought.Game).over?.archivePath)
        games = listOf(games[0].copy(requiresDisc = "{\"id\":\"RB9E52\"}"))
        assertEquals("and a small one that of a small one", whole.path, (bringer.pack(File(phone, "Download/small.paradox")) as Brought.Game).over?.archivePath)
    }

    /** The data that was made for the small version is no use to the complete one, and that is no fault of the file. */
    @Test fun aCompleteGameNeedsNoData() {
        val data = pack("emulated/0/Download/craft.data.paradox", "craft.data") { put("kind", "data"); put("target_game", "craft") }
        has(pack("emulated/0/ParadoxGames/craft.paradox", "craft"))
        assertEquals(listOf("craft has everything in its file already, so it doesn't need this one."), arrivals().look(listOf(data), asked = true).refused.map { it.why })
        assertEquals("nobody asked", emptyList<Boolean>(), arrivals().look(listOf(data)).refused.map { it.tell }.filter { it })
        games = listOf(games[0].copy(refusal = "nobody signed it")); assertEquals("it waits for the one that needs it", null, (bringer.pack(data) as Brought.Copy).game)
    }

    /** The small one and the complete one in the same folder, put there by hand in any order. */
    @Test fun ofTwoFilesOfOneGameTheOneThatCanBePlayedCounts() {
        val a = pack("emulated/0/ParadoxGames/a.paradox", version = "2.0") { disc(this) }; val b = pack("emulated/0/ParadoxGames/b.paradox", version = "1.0")
        val c = pack("emulated/0/ParadoxGames/c.paradox", version = "1.2"); val lamp = pack("emulated/0/ParadoxGames/lamp.paradox", "lamp")
        fun read(vararg f: File, no: File? = null) = GpackReader.read(f.toList()) { it == no }.map { File(it.archivePath!!).name }
        for (two in listOf(arrayOf(a, b), arrayOf(b, a))) { assertEquals("nothing is missing for it", listOf("b.paradox"), read(*two)); assertEquals("it can't be started", listOf("a.paradox"), read(*two, no = b)) }
        assertEquals("the newest", listOf("c.paradox", "lamp.paradox"), read(a, b, lamp, c))
        val data = pack("emulated/0/ParadoxGames/coin.data.paradox", "coin.data") { put("kind", "data"); put("target_game", "coin") }
        assertEquals("the disc was added", listOf("a.paradox"), read(a, b, c)); assertTrue(data.delete())
        assertEquals("the first of two that are the same", listOf("b.paradox"), read(b, pack("emulated/0/ParadoxGames/d.paradox", version = "1.0")))
        var asked = 0; GpackReader.read(listOf(a, lamp)) { asked++; false }; assertEquals("nobody checks a file twice for nothing", 0, asked)
    }

    @Test fun aNameIsNeverTakenFromAnotherFile() {
        val f = File(tmp.root, "coin.paradox")
        assertEquals(f, Bringer.unused(f)); f.writeText("1")
        assertEquals("coin (2).paradox", Bringer.unused(f).name); Bringer.unused(f).writeText("2")
        assertEquals("coin (3).paradox", Bringer.unused(f).name)
        // The number goes when the plain name is free, and nothing is ever written over.
        val two = File(f.parentFile, "coin (2).paradox"); assertEquals(two, Bringer.named(two)); assertEquals("1", f.readText())
        f.delete(); assertEquals(f, Bringer.named(two)); assertEquals("2", f.readText()); assertFalse(two.exists())
        assertEquals(f, Bringer.named(f))
    }

    /** The complete file has the game's name, so ours is "(2)". Ours gets that name, and the next step must not take it for the complete one. */
    @Test fun aCompleteFileBecomesTheDataOfOurs() {
        for (elsewhere in listOf(false, true)) for (used in listOf(true, false)) {
            val games = tmp.newFolder(); val from = if (elsewhere) tmp.newFolder() else games
            val whole = File(from, "coin.paradox").apply { writeText("game") }; val ours = File(games, if (elsewhere) "coin.paradox" else "coin (2).paradox").apply { writeText("ours") }
            val out = File(games, "coin.data.paradox").apply { writeText("older") }
            val into = { f: File -> f.parentFile == games && f.renameTo(out.apply { delete() }) }
            assertTrue(Bringer.settle(ours, whole, out, used, into) { near -> whole.copyTo(near) })
            assertEquals(listOfNotNull("coin.data.paradox", "coin.paradox"), games.list()!!.sorted())
            assertEquals("ours", File(games, "coin.paradox").readText()); assertEquals("game", out.readText())
            if (elsewhere) assertEquals("what the player keeps elsewhere stays, a used one doesn't", !used, whole.exists())
        }
        // No room, or the card was pulled out: everything stays as it was.
        val games = tmp.newFolder(); val whole = File(games, "coin.paradox").apply { writeText("game") }; val ours = File(games, "coin (2).paradox").apply { writeText("ours") }
        assertFalse(Bringer.settle(ours, whole, File(games, "coin.data.paradox"), true, { false }) { near -> near.writeText("ga"); throw java.io.IOException("no room") })
        assertEquals(listOf("coin (2).paradox", "coin.paradox"), games.list()!!.sorted())
        assertTrue(Arrivals.newer("1.37.0-android.19", "1.37.0-android.18") && Arrivals.newer("1.10", "1.9") && !Arrivals.newer("1.2", "1.2.0") && !Arrivals.newer("", "1"))
    }
}
