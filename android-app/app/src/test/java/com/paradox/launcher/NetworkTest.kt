// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import org.junit.Assert.assertNotNull
import java.nio.file.Files
import java.io.File
import com.paradox.launcher.account.ParadoxId
import com.paradox.launcher.social.Being
import com.paradox.launcher.social.GameRef
import com.paradox.launcher.social.NetAddress
import com.paradox.launcher.social.NetNames
import com.paradox.launcher.social.NetPlayer
import com.paradox.launcher.social.NetTrouble
import com.paradox.launcher.social.ParadoxNetwork
import com.paradox.launcher.social.ReadyMessage
import com.paradox.launcher.social.Social
import com.paradox.launcher.social.sha256
import com.paradox.launcher.update.FeedClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList

class NetworkTest {
    private val tower = GameRef("tower", "Tower 9")
    private val names = NetNames(listOf(tower), mapOf("tower" to listOf("first" to "First spark")))
    private val code = NetNames.gameCode("tower")

    @Test fun onlyAWholeAddressCounts() {
        val mark = "ab".repeat(32)
        assertEquals(NetAddress("play.example", 443, mark), NetAddress.of("play.example:443 $mark"))
        for (bad in listOf(null, "", "play.example:443", "play.example:0 $mark", "play.example:70000 $mark", "a b:1 $mark", "https://x:1 $mark", "x:1 ${mark.uppercase()}", "x:1 $mark "))
            assertNull(bad, NetAddress.of(bad))
        assertNull(FeedClient.parseCatalog(JSONObject("""{"serial":1,"games":[]}""")).network)
        assertEquals("x.y:9 $mark", FeedClient.parseCatalog(JSONObject("""{"serial":1,"games":[],"network":"x.y:9 $mark"}""")).network.toString())
    }

    /** Two phones, one room, over the real server: messages go both ways, a break heals, leaving ends it for both. */
    @Test fun aRoomWithTheRealServer() {
        val to = NetAddress.of(System.getenv("PARADOX_NET"))
        assumeTrue(to != null)
        class Game(val me: Byte) : com.paradox.launcher.social.PlayPort {
            val heard = CopyOnWriteArrayList<Int>(); val links = CopyOnWriteArrayList<Int>(); val out = java.util.concurrent.LinkedBlockingQueue<Int>()
            @Volatile var now = 0
            override fun listens() = true
            @Synchronized override fun link(number: Int) { now = number; links += number }
            @Synchronized override fun unlink(number: Int) { if (now == number) now = 0 }
            override fun take(link: Int, into: ByteArray): Int {
                if (link != now) return -1
                val n = out.poll(20, java.util.concurrent.TimeUnit.MILLISECONDS) ?: return 0
                into.fill(me, 0, n); return n
            }
            override fun heard(link: Int, from: ByteArray, size: Int): Boolean { if (link != now) return false; assertTrue(from.take(size).all { it != me }); heard += size; return true }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val tag = (System.nanoTime() % 100000).toString()
        fun phone(name: String) = ParadoxNetwork(scope, { null }, {}, { names }, { _, _ -> }) to NetPlayer(ParadoxId.create(name), "FOX", false)
        val (a, host) = phone("Host$tag"); val (b, guest) = phone("Guest$tag")
        val pipes = CopyOnWriteArrayList<com.paradox.launcher.social.NetPipe>()
        val ga = Game(1); val gb = Game(2); val ways = mutableListOf<com.paradox.launcher.social.PlayLink>()
        suspend fun wait(why: String, what: () -> Boolean) { repeat(600) { if (what()) return; kotlinx.coroutines.delay(20) }; org.junit.Assert.fail(why) }
        try {
            runBlocking {
                a.be(to, host); b.be(to, guest)
                withTimeout(15_000) { a.state.first { it.open }; b.state.first { it.open } }
                a.add(guest.id.name); b.accept(host.id.name)
                a.play("tower", 2, "one")
                withTimeout(5_000) { b.state.first { s -> s.friends.any { it.free == 1 && it.build == NetNames.buildCode("one") } } }
                assertNull(b.join(host.id.name))
                // The game's own process knows whom it visits before it knows its game: no seat is asked for until then.
                b.visit(host.id.name); kotlinx.coroutines.delay(300)
                assertEquals("", b.refused.value)
                b.play("tower", 0, "one")
                val ra = withTimeout(5_000) { a.room.first { it != null }!! }; val rb = withTimeout(5_000) { b.room.first { it != null }!! }
                assertTrue(ra.host); assertFalse(rb.host); assertEquals(guest.id.name, ra.with); assertEquals(host.id.name, rb.with)
                // The guest's own place stays free for them: they could come back to it from another start.
                assertEquals(1, b.state.value.friends[0].free)
                val make = { x: NetAddress -> com.paradox.launcher.social.NetPipe(x).also { pipes += it } }
                ways += com.paradox.launcher.social.PlayLink(ra, ga, make); ways += com.paradox.launcher.social.PlayLink(rb, gb, make)
                wait("no connection") { ga.now != 0 && gb.now != 0 }
                for (n in listOf(1, 300, 65_535)) { ga.out += n; gb.out += n }
                wait("lost ${ga.heard} ${gb.heard}") { ga.heard.size == 3 && gb.heard.size == 3 }
                assertEquals(listOf(1, 300, 65_535), ga.heard.toList())
                // One side breaks: both come back, with new numbers.
                val old = ga.now to gb.now
                pipes.first().close()
                wait("did not heal") { ga.now > old.first && gb.now > old.second }
                ga.out += 7; wait("silent after the break") { gb.heard.lastOrNull() == 7 }
                // The whole connection of the guest goes and comes: the same room, the same key.
                b.be(null, null); b.be(to, guest)
                kotlinx.coroutines.delay(2_500)
                assertEquals(rb, b.room.value)
                a.stand()
                withTimeout(5_000) { b.room.first { it == null }; a.room.first { it == null } }
                a.play("tower", 2, "two")
                withTimeout(5_000) { b.state.first { s -> s.friends[0].build == NetNames.buildCode("two") } }
                b.visit(host.id.name)
                assertTrue(withTimeout(5_000) { b.refused.first { it.isNotEmpty() } }.contains("another version"))
            }
        } finally { ways.forEach { it.close() }; scope.cancel() }
    }

    @Test fun pageBecomesFriends() {
        val now = 10_000_000L
        val page = JSONObject("""{"t":"all","friends":[
            {"name":"Mika","face":"fox","being":2,"game":"$code","minutes":24,"places":3,"taken":1,"done":3,"newest":"${NetNames.doneCode("tower", "first")}"},
            {"name":"Zed","being":0,"days":1},{"name":"Rook","being":2,"game":"feedfeed"},{"name":"<b>evil</b>","being":1},{"being":1}],
            "requests":[{"name":"Luna","being":1}],"invites":[{"from":"Mika","game":"$code","left":890},{"from":"Zed","game":"unknown","left":5}],"invited":["Zed"],"blocked":["Pest"]}""")
        val s = ParadoxNetwork.read(page, Social(), names, now)
        assertTrue(s.open)
        assertEquals(listOf("Mika", "Rook", "Zed"), s.friends.map { it.name })
        val mika = s.friends[0]
        assertEquals(Being.PLAYING to tower, mika.being to mika.game)
        assertEquals("FOX", mika.face); assertEquals("First spark", mika.newest); assertEquals(1, mika.free); assertEquals(listOf(tower), mika.shared)
        assertEquals("another game", s.friends[1].game!!.title)
        assertEquals(0, s.friends[1].free)
        assertEquals("yesterday", s.friends[2].seen)
        assertEquals(listOf("Pest"), s.blocked)
        // An invite for a game that isn't here can't be started, so it doesn't show.
        assertEquals(listOf("Mika"), s.invites.map { it.from })
        // The next page is a moment later: the same invite, not a new one.
        val again = ParadoxNetwork.read(page.apply { getJSONArray("invites").getJSONObject(0).put("left", 888) }, s, names, now + 2_400)
        assertTrue(again.invites[0] === s.invites[0])
    }

    @Test fun workIsWhatTheServerAsksFor() = runBlocking {
        val raw = ByteArray(65) { it.toByte() }
        val w = ParadoxNetwork.count(raw)
        val d = sha256("paradox network, work, 1\n".toByteArray() + raw + ByteBuffer.allocate(8).putLong(w).array())
        assertEquals(0, d[0].toInt()); assertEquals(0, d[1].toInt()); assertEquals(0, d[2].toInt() and 0xC0)
    }

    /** The owner's own device: its name is kept back until the owner gives it. PARADOX_HUB: the server program for this PC. */
    @Test fun aKeptNameIsGivenAndEverythingOpens() {
        val hub = System.getenv("PARADOX_HUB")?.let(::File)?.takeIf { it.isFile }
        assumeTrue(hub != null)
        val folder = Files.createTempDirectory("kept").toFile()
        val server = ProcessBuilder(hub!!.path, "solo", folder.path, "127.0.0.1:0").start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val to = NetAddress.of(server.inputStream.bufferedReader().readLine().removePrefix("ready ").trim())!!
            val phone = ParadoxNetwork(scope, { null }, {}, { names }, { _, _ -> })
            runBlocking {
                phone.be(to, NetPlayer(ParadoxId.create("Paradox"), "FOX", false))
                val no = withTimeout(15_000) { phone.state.first { it.trouble == NetTrouble.NAME_KEPT } }
                assertTrue(no.why, Regex(".* Your code: [0-9a-f]{12}\\.").matches(no.why))
                assertEquals("the cloud says why", "The cloud needs another name: @Paradox is kept back.", no.noCloud("Paradox")); assertNull(phone.shelf())
                server.outputStream.apply { write("keep @Paradox ${no.code}\n".toByteArray()); flush() }
                withTimeout(45_000) { phone.state.first { it.open } }
                assertNull(phone.state.value.noCloud("Paradox"))
                phone.shelf().let { s -> assertNotNull("the cloud is open too", s); s!!.close() }
            }
        } finally { scope.cancel(); server.destroyForcibly().waitFor(); folder.deleteRecursively() }
    }

    /** Against the real server program: PARADOX_NET="127.0.0.1:port mark". */
    @Test fun withTheRealServer() {
        val to = NetAddress.of(System.getenv("PARADOX_NET"))
        assumeTrue(to != null)
        com.paradox.launcher.social.NetPipe(to!!).use { p ->
            p.open(); assertTrue(p.read().contains("hello"))
            // Closing ends a read that waits, at once.
            val reader = Thread { runCatching { p.read() } }.apply { start() }
            Thread.sleep(200); p.close(); reader.join(2_000)
            assertFalse("still reading", reader.isAlive)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val heard = CopyOnWriteArrayList<String>()
        fun phone(name: String, id: ParadoxId = ParadoxId.create(name)) = ParadoxNetwork(scope, { null }, {}, { names }, { from, text -> heard += "@$from: $text" }) to NetPlayer(id, "FOX", false)
        val tag = (System.nanoTime() % 100000).toString()
        val (a, nova) = phone("Nova$tag"); val (b, mika) = phone("Mika$tag"); val (c, thief) = phone("NOVA$tag"); val (d, lost) = phone("Lost$tag")
        suspend fun ParadoxNetwork.until(what: (Social) -> Boolean) = withTimeout(15_000) { state.first(what) }
        try {
            runBlocking {
                a.be(to, nova); b.be(to, mika)
                a.until { it.open }; b.until { it.open }
                assertEquals("Request sent to @${mika.id.name}.", a.add(mika.id.name))
                b.until { s -> s.requests.any { it.name == nova.id.name && it.face == "FOX" } }
                assertEquals("@${nova.id.name} is your friend now.", b.accept(nova.id.name))
                a.until { it.friends.size == 1 }
                b.play("tower", 2)
                a.until { it.friends[0].game == tower && it.friends[0].free == 1 }
                assertNull(a.join(mika.id.name))
                assertEquals("@${nova.id.name} got your invite to Tower 9.", b.invite(nova.id.name, tower))
                a.until { it.invites.size == 1 }
                a.message(mika.id.name, ReadyMessage.THANKS)
                withTimeout(5_000) { while (heard.isEmpty()) kotlinx.coroutines.delay(20) }
                assertEquals("@${nova.id.name}: Thanks", heard[0])
                assertEquals("Nobody is called @ghost$tag.", a.add("ghost$tag"))
                c.be(to, thief)
                assertEquals(NetTrouble.NAME_TAKEN, c.until { it.trouble != NetTrouble.CONNECTING && it.trouble != NetTrouble.CLOSED }.trouble)
                // A server with another key gets nothing, not even the name.
                d.be(to.copy(mark = "00".repeat(32)), lost)
                assertEquals(NetTrouble.NO_CONNECTION, d.until { it.trouble == NetTrouble.NO_CONNECTION }.trouble)
                a.be(null, null)
                b.until { it.friends[0].being == Being.OFFLINE }
                assertFalse(a.state.value.open)
                assertTrue(b.forget())
            }
        } finally { scope.cancel() }
    }
}
