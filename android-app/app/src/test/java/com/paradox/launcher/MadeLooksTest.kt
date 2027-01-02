// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GpackProfileKind
import com.paradox.launcher.model.LookSource
import com.paradox.launcher.skin.LookFiles
import com.paradox.launcher.skin.MadeLooks
import com.paradox.launcher.skin.PackParts
import com.paradox.launcher.skin.PackedMusic
import com.paradox.launcher.skin.SignNames
import com.paradox.launcher.skin.SkinMaker.Made
import com.paradox.launcher.skin.SkinPlace
import com.paradox.launcher.skin.SkinReader
import com.paradox.launcher.skin.SkinQueue
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The looks that games make themselves, on every device, without anybody asking for it. */
@RunWith(RobolectricTestRunner::class)
class MadeLooksTest {
    @get:Rule val dir = TemporaryFolder()
    private val root by lazy { File(dir.root, "skins") }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @After fun over() = scope.cancel()

    private fun looks(launcher: Long = 11) = MadeLooks(root, File(dir.root, "tries.json"), launcher)
    private fun fill(into: File, text: String = """{"format": 1}""") { into.mkdirs(); File(into, "skin.json").writeText(text); File(into, "back.png").writeText("picture") }
    private fun work(text: String = """{"format": 1}""") = File(dir.root, "work").also { it.deleteRecursively(); fill(it, text) }
    private fun game(id: String, build: String, makes: Boolean = true) =
        GameEntry(id, id, "", "", "", "a", "b", "", "$id.paradox", GpackProfileKind.LOSSLESS, 0, 0, 0, 0, 0, 0, "", "", 2026, 0, 0, false, false, 0, 0, build = build, makesSkin = makes)

    @Test fun aNewVersionWearsTheOldOneUntilItsOwnIsThere() {
        val l = looks()
        assertNull(l.worn("g", "1")); assertTrue(l.wants("g", "1"))
        assertNull(l.take("g", "1", work()))
        val first = l.worn("g", "1")!!
        assertTrue(MadeLooks.isMade(first)); assertFalse(l.wants("g", "1")); assertNotNull(SkinPlace.of(root, "g", first.build, making = false))
        assertTrue("the update has none yet", l.wants("g", "2")); assertEquals("so it wears the one from before", first, l.worn("g", "2"))
        assertNull(l.take("g", "2", work())); assertTrue(l.worn("g", "2")!!.build != first.build)
    }

    @Test fun itIsTriedThreeTimesAndByANewLauncherAgain() {
        repeat(3) { val l = looks(); assertTrue(l.wants("g", "1")); l.begins("g", "1") }
        assertFalse(looks().wants("g", "1")); assertTrue("its next version is another matter", looks().wants("g", "2"))
        assertTrue(looks(launcher = 12).wants("g", "1"))
        val l = looks(); l.stopped("g", "1"); assertTrue("one that was stopped doesn't count", l.wants("g", "1"))
    }

    @Test fun whatIsNoLookNeverGetsThere() {
        val l = looks()
        assertNotNull(l.take("g", "1", work("no description")))
        assertNotNull(l.take("g", "1", work().also { File(it, "run.sh.x-y").writeText("x") }))
        assertNotNull(l.take("g", "1", work().also { File(it, "folder").mkdirs() }))
        assertNotNull(l.take("g", "1", work().also { w -> repeat(70) { File(w, "p$it.png").writeText("x") } }))
        assertNotNull(l.take("g", "1", File(dir.root, "nothing")))
        assertNull(l.worn("g", "1"))
    }

    /** A look file wins, and the one the game made stays behind it. Else it would be made again each time somebody looks at the games. */
    @Test fun itStaysBehindALookFile() {
        val l = looks(); l.take("g", "1", work())
        val files = LookFiles(root) { _, into -> fill(File(into)); null }
        fun bring(vararg from: LookSource) = files.bring(mapOf("g" to from.toList()))["g"]
        val made = l.worn("g", "1")!!
        repeat(3) { assertEquals("9", bring(LookSource("file.paradox", "9"), made)?.build) }
        assertFalse(l.wants("g", "1")); assertEquals(made, bring(made))
        repeat(2) { bring(LookSource("app:g", "5")) }
        assertTrue("without the game nobody needs it", l.wants("g", "1"))
    }

    /** Runs a queue whose games answer when the test says so. */
    private inner class Bench(private val able: (GameEntry) -> Boolean = { true }) {
        @Volatile var copy = "old copy"
        val begun = ArrayList<String>(); val open = HashMap<String, CompletableDeferred<Made>>(); var done = 0; var ends = 0; val plain = ArrayList<String>()
        val looks = looks()
        val queue = SkinQueue(scope, looks, File(dir.root, "room"), { copy }, { g, into ->
            fill(into); val answer = CompletableDeferred<Made>()
            synchronized(begun) { begun += g.id; open[g.id] = answer }
            answer.await()
        }, { ends++ }, able, { g, c -> plain += "${g.id} $c" }) { done++ }
        fun wait(what: String, isSo: () -> Boolean) { val until = System.currentTimeMillis() + 5_000; while (!isSo()) { assertTrue(what, System.currentTimeMillis() < until); Thread.sleep(5) } }
        fun begins(id: String, times: Int = 1) = wait("$id begins") { synchronized(begun) { begun.count { it == id } == times && open.containsKey(id) } }
        fun says(id: String, m: Made) = synchronized(begun) { open.remove(id)!! }.complete(m)
    }

    @Test fun everyGameWithoutOneMakesItOneAfterTheOther() {
        val b = Bench()
        b.queue.look(listOf(game("plain", "1", makes = false), game("a", "1"), game("b", "1")))
        b.begins("a"); Thread.sleep(50); assertEquals(listOf("a"), b.begun)
        b.says("a", Made.Done); b.begins("b"); assertNotNull(b.looks.worn("a", "1"))
        b.says("b", Made.No("its disc is missing")); b.wait("it ends") { !File(dir.root, "room").exists() }
        repeat(3) { b.queue.look(listOf(game("a", "1"), game("b", "1"))) }
        Thread.sleep(80); assertEquals("nothing is made twice, and no game is asked again and again", listOf("a", "b"), b.begun); assertEquals(1, b.done)
        b.queue.look(listOf(game("a", "2"), game("b", "1"))); b.begins("a", 2); b.says("a", Made.Done); b.wait("the update has its own") { !b.looks.wants("a", "2") }
    }

    /** A copy that was made before the game asked for its pictures can't give them. The next one can, and nobody has to know about it. */
    @Test fun anotherCopyOfTheGameIsAskedAnew() {
        repeat(3) { looks().begins("a", "1", "old copy") }; repeat(2) { looks().begins("a", "1", "new copy") }
        val b = Bench()
        b.queue.look(listOf(game("a", "1"))); Thread.sleep(50); assertEquals("this one was asked often enough", 0, b.begun.size)
        b.copy = "new copy"; b.queue.look(listOf(game("a", "1"))); b.begins("a"); b.says("a", Made.No("not yet")); b.wait("it ends") { !File(dir.root, "room").exists() }
        b.wait("the player can hear why") { b.plain == listOf("a new copy") }
        b.copy = "one more"; b.queue.look(listOf(game("a", "1"))); b.begins("a", 2); b.says("a", Made.No("no memory now")); b.wait("it ends") { !File(dir.root, "room").exists() }
        b.copy = "newer copy"; b.queue.look(listOf(game("a", "1"))); b.begins("a", 3); b.says("a", Made.Done); b.wait("it is there") { b.done == 1 }
        assertEquals("nothing to say about one that came, or that is tried again", 1, b.plain.size)
    }

    @Test fun aGameThatStartsStopsItAndItBeginsAgainLater() {
        val b = Bench()
        b.queue.look(listOf(game("a", "1"))); b.begins("a")
        b.queue.hold(); assertEquals(1, b.ends); b.wait("it stops") { !File(dir.root, "room").exists() }
        b.queue.look(listOf(game("a", "1"))); Thread.sleep(50); assertEquals("nothing is made while somebody plays", 1, b.begun.size)
        repeat(4) { b.queue.go(); b.begins("a", it + 2); b.queue.hold(); b.wait("it stops") { !File(dir.root, "room").exists() } }
        b.queue.go(); b.begins("a", 6); b.says("a", Made.Done); b.wait("it is there") { b.done == 1 }
        assertNotNull(b.looks.worn("a", "1"))
    }

    @Test fun aGameThatCantBePlayedIsLeftAlone() {
        var disc = false
        val b = Bench { disc }
        b.queue.look(listOf(game("a", "1"))); Thread.sleep(50); assertEquals(0, b.begun.size)
        disc = true; b.queue.look(listOf(game("a", "1"))); b.begins("a")
    }

    /** Our own signs travel with the pack. They were left out as soon as a game had made its own look (seen on 2026-12-31). */
    @Test fun whatOnlyThePackHasGoesIntoTheMadeLook() {
        val signs = """{"file": "signs.png", "high": 15, "at": {${SignNames.all.joinToString { "\"$it\": [0, 0, 15]" }}}}"""
        val ours = File(dir.root, "ours").also { fill(it, """{"format": 1, "partial": true, "pixel": true, "counter": "left", "colours": {"ink": "#111111"}, "home": {"back": "back.png"}, "panel": {"file": "gone.png"}, "signs": $signs}""") }
        File(ours, "signs.png").writeText("our signs")
        val made = work("""{"format": 1, "colours": {"ink": "#222222"}}""")
        PackParts.add(ours, made)
        val skin = SkinReader.read("g", File(made, "skin.json").readText())!!
        assertEquals("signs.png", skin.signs!!.file); assertTrue("they stay pixel art, the page doesn't become it", skin.signs!!.dots && !skin.pixel)
        assertEquals("our signs", File(made, "signs.png").readText()); assertFalse(skin.partial); assertEquals("left", skin.counter)
        val text = File(made, "skin.json").readText()
        assertTrue("its own colours stay", "#222222" in text && "#111111" !in text)
        assertEquals("its own picture isn't written over", "picture", File(made, "back.png").readText()); assertFalse("home" in text || "gone.png" in text)
        PackParts.add(ours, made); assertEquals(text, File(made, "skin.json").readText())
    }

    @Test fun theHeadOfAWavIsReadWhereverItsSoundLies() {
        fun wav(bits: Int, more: Boolean): File = File(dir.root, "a$bits$more.wav").apply {
            val extra = if (more) 8 + 6 else 0
            writeBytes(ByteBuffer.allocate(44 + extra + 400).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()).putInt(36 + extra + 400).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(32_000).putInt(128_000).putShort(4).putShort(bits.toShort())
                if (more) put("LIST".toByteArray()).putInt(5).put(ByteArray(6))
                put("data".toByteArray()).putInt(400)
            }.array())
        }
        fun read(f: File) = RandomAccessFile(f, "r").use(PackedMusic::read)
        val plain = read(wav(16, false))!!; assertEquals(listOf(2L, 32_000L, 44L, 400L), listOf(plain.channels.toLong(), plain.rate.toLong(), plain.at, plain.size))
        assertEquals(58L, read(wav(16, true))!!.at)
        assertNull(read(wav(8, false))); assertNull(read(File(dir.root, "t").apply { writeText("this is no sound at all, and long enough to look at") }))
    }
}
