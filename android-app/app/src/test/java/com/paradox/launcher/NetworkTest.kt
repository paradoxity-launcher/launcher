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
import com.paradox.launcher.social.NetPipe
import com.paradox.launcher.social.NetRoom
import com.paradox.launcher.social.NearPipe
import com.paradox.launcher.social.NearWay
import com.paradox.launcher.social.PlayLink
import com.paradox.launcher.social.PlayWay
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

    /** A game that writes down what it hears. */
    private class Game(val me: Byte) : com.paradox.launcher.social.PlayPort {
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

    /** Two devices in one home, without any server: straight from one to the other, healed after a break, and closed for everybody else. */
    @Test fun theShortWayAtHome() {
        val home = java.net.InetAddress.getLoopbackAddress(); val secret = "ab".repeat(24); val nowhere = NetAddress("127.0.0.1", 1, "ab".repeat(32))
        fun room(host: Boolean, key: String = secret) = NetRoom(if (host) "guest" else "host", host, "0".repeat(48), nowhere, key)
        var door = emptyList<String>(); val ga = Game(1); val gb = Game(2); val pipes = CopyOnWriteArrayList<PlayWay>()
        fun wait(why: String, ms: Int = 6_000, what: () -> Boolean) { repeat(ms / 10) { if (what()) return; Thread.sleep(10) }; org.junit.Assert.fail(why) }
        val na = NearWay(room(true), { door = it }, { emptyList() }, ga::listens, { listOf(home) }, home); val nb = NearWay(room(false), {}, { door }, gb::listens)
        val a = PlayLink(room(true), ga, na); val b = PlayLink(room(false), gb, nb)
        try {
            wait("no way") { ga.now != 0 && gb.now != 0 }; assertTrue(a.short && b.short)
            for (n in listOf(1, 300, 65_535, 2)) { ga.out += n; gb.out += n }
            wait("lost ${ga.heard} ${gb.heard}") { ga.heard.size == 4 && gb.heard.size == 4 }
            assertEquals(listOf(1, 300, 65_535, 2), ga.heard.toList()); assertEquals(ga.heard.toList(), gb.heard.toList())
            // Somebody else in this home comes to the door without the secret: they hear nothing, and the two don't notice.
            val at = door[0].let { java.net.InetSocketAddress(home, it.substringAfterLast(':').toInt()) }; val was = ga.now
            assertTrue(runCatching { NearPipe.greet(java.net.Socket().apply { connect(at, 500) }, "cd".repeat(24), host = false) }.isFailure)
            assertTrue(runCatching { java.net.Socket().use { s -> s.connect(at, 500); s.soTimeout = 3_000; s.getOutputStream().write(ByteArray(400) { 7 }); val i = s.getInputStream(); var n = 0; while (i.read() >= 0) n++; n } }.getOrDefault(0) <= 16 + 19)
            ga.out += 5; wait("disturbed") { gb.heard.lastOrNull() == 5 }; assertEquals(was, ga.now)
        } finally { a.close(); b.close() }
        wait("the door stays open") { runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress(home, door[0].substringAfterLast(':').toInt()), 300) } }.isFailure }
    }

    /** A device has several addresses at home, and all of them lead to the same door: the two still take one way, and nothing replaces it. */
    @Test fun severalAddressesOneWay() {
        val home = java.net.InetAddress.getLoopbackAddress(); val nowhere = NetAddress("127.0.0.1", 1, "ab".repeat(32))
        fun room(host: Boolean) = NetRoom(if (host) "guest" else "host", host, "0".repeat(48), nowhere, "ab".repeat(24))
        repeat(5) {
            var door = emptyList<String>(); val ga = Game(1); val gb = Game(2)
            val na = NearWay(room(true), { door = it }, { emptyList() }, ga::listens, { List(4) { home } }, home); val nb = NearWay(room(false), {}, { door }, gb::listens)
            val a = PlayLink(room(true), ga, na); val b = PlayLink(room(false), gb, nb)
            try {
                repeat(300) { if (ga.now == 0 || gb.now == 0) Thread.sleep(10) }
                Thread.sleep(400)
                ga.out += 7; gb.out += 9
                repeat(300) { if (ga.heard.isEmpty() || gb.heard.isEmpty()) Thread.sleep(10) }
                assertEquals(listOf(9), ga.heard.toList()); assertEquals(listOf(7), gb.heard.toList())
                assertEquals("begun again", 1, ga.links.size); assertEquals("begun again", 1, gb.links.size)
            } finally { a.close(); b.close() }
        }
    }

    /** What one says can't be changed, repeated or read by somebody in between. */
    @Test fun theShortWayIsSealed() {
        val home = java.net.InetAddress.getLoopbackAddress(); val secret = "ef".repeat(24)
        fun pair(between: (ByteArray) -> ByteArray?): Pair<NearPipe, NearPipe> {
            val door = java.net.ServerSocket(0, 2, home); val relay = java.net.ServerSocket(0, 2, home)
            var host: NearPipe? = null
            val h = kotlin.concurrent.thread { host = NearPipe.greet(door.accept(), secret, host = true) }
            kotlin.concurrent.thread(isDaemon = true) { runCatching {
                val g = relay.accept(); val up = java.net.Socket(home, door.localPort)
                kotlin.concurrent.thread(isDaemon = true) { runCatching { up.getInputStream().copyTo(g.getOutputStream()) } }
                val b = ByteArray(70_000); while (true) { val n = g.getInputStream().read(b); if (n < 0) break; between(b.copyOf(n))?.let { up.getOutputStream().write(it) } }
            } }
            val guest = NearPipe.greet(java.net.Socket(home, relay.localPort), secret, host = false); h.join(3_000); door.close(); relay.close()
            return host!! to guest
        }
        val text = "my secret buttons".toByteArray(); val b = ByteArray(NetPipe.MOST); val passed = java.io.ByteArrayOutputStream()
        pair { passed.write(it); it }.let { (h, g) -> g.write(text, text.size); assertEquals(text.size, h.readInto(b)); assertEquals(String(text), String(b, 0, text.size)); h.close(); g.close() }
        assertFalse(String(passed.toByteArray(), Charsets.ISO_8859_1).contains("secret"))
        var bad = 0
        for (how in listOf<(ByteArray) -> ByteArray?>({ it.also { x -> x[x.size - 1] = (x[x.size - 1] + 1).toByte() } }, { it + it }, { it.copyOf(it.size - 1) + byteArrayOf(0) })) {
            var on = false
            val (h, g) = pair { if (on) how(it) else it }; on = true
            runCatching { g.write(text, text.size); if (h.readInto(b) == text.size) h.readInto(b) }.onFailure { bad++ }; h.close(); g.close()
        }
        assertEquals(3, bad)
    }

    /** Only addresses inside a home are told, and only such are gone to. */
    @Test fun onlyAddressesOfAHome() {
        fun a(s: String) = java.net.InetAddress.getByName(s)
        fun of(vararg n: Int) = java.net.InetAddress.getByAddress(ByteArray(n.size) { n[it].toByte() })
        for (home in listOf(of(192, 168, 1, 5), of(10, 0, 0, 7), of(172, 20, 1, 1), a("fd00::5"))) assertTrue("$home", NearWay.inside(home))
        for (far in listOf(of(8, 8, 8, 8), of(127, 0, 0, 1), of(169, 254, 3, 3), a("2001:db8::1"), a("fe80::1"), a("::1"))) assertFalse("$far", NearWay.inside(far))
    }

    /** Two phones, one room, over the real server: messages go both ways, a break heals, leaving ends it for both. */
    @Test fun aRoomWithTheRealServer() {
        val to = NetAddress.of(System.getenv("PARADOX_NET"))
        assumeTrue(to != null)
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
                ways += PlayLink(ra, ga, pipe = make); ways += PlayLink(rb, gb, pipe = make)
                wait("no connection") { ga.now != 0 && gb.now != 0 }
                for (n in listOf(1, 300, 65_535)) { ga.out += n; gb.out += n }
                wait("lost ${ga.heard} ${gb.heard}") { ga.heard.size == 3 && gb.heard.size == 3 }
                assertEquals(listOf(1, 300, 65_535), ga.heard.toList())
                // One side breaks: both come back, with new numbers.
                val old = ga.now to gb.now
                pipes.first().close()
                wait("did not heal") { ga.now > old.first && gb.now > old.second }
                ga.out += 7; wait("silent after the break") { gb.heard.lastOrNull() == 7 }
                // Both come from one place, so they get a secret of their own, and each hears where the other one is.
                assertTrue(ra.near.length == 48 && ra.near == rb.near); a.near(listOf("[fd00::6]:40000", "[fd00::5]:40000"))
                wait("no address") { b.theirs == listOf("[fd00::6]:40000", "[fd00::5]:40000") }
                ways.forEach { it.close() }; ways.clear(); wait("still there") { ga.now == 0 && gb.now == 0 }
                // The short way opens late: until then the long one is used, then both change over. When the short one is shut for good, the long one is back.
                val home = java.net.InetAddress.getLoopbackAddress(); var door = emptyList<String>(); var ajar = false
                val na = NearWay(ra, { door = it }, { emptyList() }, ga::listens, { listOf(home) }, home); val nb = NearWay(rb, {}, { if (ajar) door else emptyList() }, gb::listens)
                ways += PlayLink(ra, ga, na, make); ways += PlayLink(rb, gb, nb, make)
                wait("no connection without the short way") { ga.now != 0 && gb.now != 0 }; assertFalse(ways[0].short || ways[1].short)
                ga.out += 11; wait("lost on the long way") { gb.heard.lastOrNull() == 11 }
                ajar = true; wait("does not change over") { ways[0].short && ways[1].short && ga.now != 0 && gb.now != 0 }
                ga.out += 12; gb.out += 13; wait("lost on the short way") { gb.heard.lastOrNull() == 12 && ga.heard.lastOrNull() == 13 }
                na.close(); nb.close(); ga.now = 0
                wait("not back on the long way") { !ways[0].short && !ways[1].short && ga.now != 0 && gb.now != 0 }
                ga.out += 14; wait("lost after going back") { gb.heard.lastOrNull() == 14 }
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

    /** A yes while nobody plays yet: the host hears it, the visitor's game waits for theirs, and the two sit together as soon as it is there. */
    @Test fun aYesBeforeTheGameRuns() {
        val to = NetAddress.of(System.getenv("PARADOX_NET"))
        assumeTrue(to != null)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val tag = (System.nanoTime() % 100000).toString(); val told = CopyOnWriteArrayList<String>()
        fun line(what: String = "") = ParadoxNetwork(scope, { null }, {}, { names }, { from, text -> told += "$what $from $text" })
        fun player(name: String) = NetPlayer(ParadoxId.create("$name$tag"), "FOX", false)
        val host = player("Host"); val guest = player("Guest"); val a = line("host"); val b = line("guest"); val ga = line("game"); val gb = line()
        suspend fun <T> soon(why: String, f: kotlinx.coroutines.flow.Flow<T>, ok: (T) -> Boolean): T = (kotlinx.coroutines.withTimeoutOrNull(6_000) { listOf(f.first { ok(it) }) } ?: throw AssertionError(why))[0]
        try {
            runBlocking {
                a.be(to, host); b.be(to, guest)
                soon("offline", a.state) { it.open }; soon("offline", b.state) { it.open }
                a.add(guest.id.name); b.accept(host.id.name)
                soon("friends", a.state) { it.friends.isNotEmpty() }
                assertEquals("That invite is over. Invite @${host.id.name} yourself.", b.come(host.id.name))
                assertTrue(a.invite(guest.id.name, tower).endsWith("starts by itself when they say yes."))
                assertTrue(soon("no invite", b.state) { it.invites.size == 1 }.takes)
                assertNull(b.come(host.id.name))
                assertEquals(tower, soon("the host hears nothing", a.state) { it.coming.isNotEmpty() }.isComing(guest.id.name)!!.game)
                soon("still a question", b.state) { it.invites.isEmpty() && it.goesTo(host.id.name) }
                // The visitor's game is quicker. It waits, also while the host's has no place to give yet.
                gb.be(to, guest); gb.visit(host.id.name); gb.play("tower", 0, "one")
                soon("does not wait", gb.waits) { it }
                assertEquals("Their game is starting", gb.state.value.waitsFor(host.id.name, "tower"))
                ga.be(to, host); ga.play("tower", 0, "one"); delay(400)
                assertNull(gb.room.value); assertEquals("", gb.refused.value); assertTrue(gb.waits.value)
                ga.play("tower", 2, "one")
                assertEquals(host.id.name, soon("no seat", gb.room) { it != null }!!.with); soon("no visitor", ga.room) { it != null }
                assertFalse(gb.waits.value); soon("still coming", a.state) { it.coming.isEmpty() }
                // Leaving before the other one was there is a no. They hear it.
                gb.leaveRoom(); ga.play(null); soon("left", ga.room) { it == null }
                a.invite(guest.id.name, tower); soon("second invite", b.state) { it.invites.size == 1 }; assertNull(b.come(host.id.name))
                gb.visit(host.id.name); soon("waits again", gb.waits) { it }
                gb.leaveRoom(); soon("not told", a.state) { it.coming.isEmpty() }; assertTrue("$told", told.contains("host ${guest.id.name} Not now"))
                // The host takes it back: nobody waits for ever.
                a.invite(guest.id.name, tower); soon("third invite", b.state) { it.invites.size == 1 }; assertNull(b.come(host.id.name))
                gb.visit(host.id.name); soon("waits once more", gb.waits) { it }
                a.takeBack(guest.id.name)
                assertEquals("@${host.id.name} did not start the game.", soon("waits for ever", gb.refused) { it.isNotEmpty() }); assertFalse(gb.waits.value)
            }
        } finally { runBlocking { a.forget(); b.forget() }; scope.cancel() }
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
