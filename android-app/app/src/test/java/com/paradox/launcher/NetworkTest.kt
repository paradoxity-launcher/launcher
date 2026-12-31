// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.account.NameAnswer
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
import kotlinx.coroutines.delay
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
    /** A server that is away is asked less and less often, but soon while somebody looks at their friends. */
    @Test fun whoLooksDoesNotWaitLong() {
        val tries = java.util.concurrent.atomic.AtomicInteger(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val phone = ParadoxNetwork(scope, { null }, {}, { names }, { _, _ -> }, pipe = { tries.incrementAndGet(); throw java.io.IOException("nobody is there") }, beat = 20)
            runBlocking {
                phone.be(NetAddress("127.0.0.1", 1, "ab".repeat(32)), NetPlayer(ParadoxId.create("Mika"), "FOX", false)); delay(2_000)
                assertEquals(NetTrouble.NO_CONNECTION, phone.state.value.trouble); val away = tries.get(); assertTrue("$away tries", away in 4..8)
                phone.looks(1); delay(1_000); val looked = tries.get() - away; assertTrue("$looked tries", looked in 10..26)
                phone.looks(-1); delay(1_000); val after = tries.get() - away - looked; assertTrue("$after tries", after in 0..2)
            }
        } finally { scope.cancel() }
    }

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
                assertTrue(no.code, Regex("[0-9a-f]{12}").matches(no.code))
                assertEquals("the cloud says why", "The cloud needs another name: @Paradox is kept back.", no.noCloud("Paradox")); assertNull(phone.shelf())
                server.outputStream.apply { write("keep @Paradox ${no.code}\n".toByteArray()); flush() }
                withTimeout(45_000) { phone.state.first { it.open } }
                assertNull(phone.state.value.noCloud("Paradox"))
                phone.shelf().let { s -> assertNotNull("the cloud is open too", s); s!!.close() }
                // Somebody who chooses a name hears it before there is an account, also when it only looks the same.
                val new = ParadoxNetwork(scope, { null }, {}, { names }, { _, _ -> })
                assertEquals(NameAnswer.FREE, new.free(to, "Mika"))
                val mika = ParadoxNetwork(scope, { null }, {}, { names }, { _, _ -> }); val first = ParadoxId.create("Mika"); mika.be(to, NetPlayer(first, "FOX", false)); withTimeout(15_000) { mika.state.first { it.open } }
                for (n in listOf("mika", "M1ka", "mi_ka", "Mikaa", "paradox")) assertEquals(n, NameAnswer.TAKEN, new.free(to, n))
                assertEquals(NameAnswer.KEPT, new.free(to, "admin")); assertEquals(NameAnswer.FREE, new.free(to, "Mike"))
                val copy = ParadoxNetwork(scope, { null }, {}, { names }, { _, _ -> }); copy.be(to, NetPlayer(ParadoxId.create("M1ka"), "FOX", false))
                assertEquals("and the network itself refuses it, whatever the launcher asked", NetTrouble.NAME_TAKEN, withTimeout(15_000) { copy.state.first { it.trouble != NetTrouble.CONNECTING && it.trouble != NetTrouble.CLOSED } }.trouble)
                // Another name is the same account. A friend sees who it was, and the other device hears it although its file is older.
                val friend = ParadoxNetwork(scope, { null }, {}, { names }, { _, _ -> }); friend.be(to, NetPlayer(ParadoxId.create("Friend_1"), "FOX", false)); withTimeout(15_000) { friend.state.first { it.open } }
                assertEquals("Request sent to @Mika.", friend.add("Mika")); withTimeout(15_000) { mika.state.first { it.requests.size == 1 } }; mika.accept("Friend_1")
                withTimeout(15_000) { friend.state.first { it.friends.size == 1 } }
                assertEquals(NameAnswer.TAKEN, mika.rename("friend1")); assertEquals("their own look", NameAnswer.FREE, mika.free(to, "Mika_")); assertEquals(NameAnswer.FREE, mika.rename("Luna"))
                assertEquals("Mika", withTimeout(15_000) { friend.state.first { it.friends.singleOrNull()?.name == "Luna" } }.friends[0].was)
                val called = kotlinx.coroutines.CompletableDeferred<String>()
                ParadoxNetwork(scope, { null }, {}, { names }, { _, _ -> }, called = { called.complete(it) }).be(to, NetPlayer(first, "FOX", false)); assertEquals("Luna", withTimeout(15_000) { called.await() })
                assertEquals("without a connection nothing changes", NameAnswer.UNKNOWN, new.rename("Stella"))
                assertEquals("nobody is there: it can't be said, and nobody is held up", NameAnswer.UNKNOWN, new.free(to.copy(mark = "00".repeat(32)), "Mika"))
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
