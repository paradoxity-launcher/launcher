// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.account.ParadoxId
import com.paradox.launcher.saves.CloudDoor
import com.paradox.launcher.saves.CloudGame
import com.paradox.launcher.saves.CloudHead
import com.paradox.launcher.saves.CloudMark
import com.paradox.launcher.saves.CloudReady
import com.paradox.launcher.saves.CloudSaves
import com.paradox.launcher.saves.CloudShelf
import com.paradox.launcher.saves.RunnerSaves
import com.paradox.launcher.saves.SaveKey
import com.paradox.launcher.saves.SaveLid
import com.paradox.launcher.saves.SaveScope
import com.paradox.launcher.saves.SaveVault
import com.paradox.launcher.social.NetAddress
import com.paradox.launcher.social.NetNames
import com.paradox.launcher.social.NetPlayer
import com.paradox.launcher.social.ParadoxNetwork
import java.io.File
import java.io.IOException
import kotlin.random.Random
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Saves that travel between the devices of one player. */
class CloudTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The server, as far as a phone can tell. */
    private class Cloud {
        val pieces = HashMap<String, ByteArray>()
        val games = HashMap<String, ArrayDeque<CloudHead>>()
        var sent = 0; var there = true; var says = "ok"
        /** Runs once, right before the next version is taken in. */
        var meanwhile: (() -> Unit)? = null
        fun shelf(): CloudShelf? = if (!there) null else object : CloudShelf {
            override fun all() = games.values.mapNotNull { it.firstOrNull() }
            override fun versions(game: String) = games[game].orEmpty().toList()
            override fun lack(names: Collection<String>) = names.filterTo(HashSet()) { it !in pieces }
            override fun piece(name: String, box: ByteArray) { sent += box.size; pieces[name] = box }
            override fun put(game: String, after: Int, pieces: Collection<String>, lid: ByteArray): String {
                meanwhile?.let { meanwhile = null; it() }
                if (says != "ok") return says
                val all = games.getOrPut(game) { ArrayDeque() }
                if ((all.firstOrNull()?.n ?: 0) != after) return "newer"
                if (pieces.any { it !in this@Cloud.pieces }) return "lack"
                all.addFirst(CloudHead(game, after + 1, lid)); return "ok"
            }
            override fun get(name: String) = pieces[name] ?: throw IOException("nothing")
            override fun drop(game: String) { games.remove(game) }
            override val used = 0L; override val most = 0L
            override fun close() = Unit
        }
    }

    private inner class Device(val name: String, private val cloud: Cloud?, val id: ParadoxId, val net: ParadoxNetwork? = null, val part: SaveScope? = null) : CloudDoor {
        val files: File = tmp.newFolder(name)
        val vault = SaveVault(files, File(files, "ParadoxSaves")) { part }
        var runs = false; var why: String? = null; var signedOut = false; var refuses = ""; var minutes = 0
        val goals = JSONObject()
        override val device get() = name
        override fun games() = listOf(CloudGame(GAME, minutes, refuses, "Older worlds stay here."))
        override fun closed() = if (signedOut) "no account" else why
        override fun key() = if (signedOut) null else SaveKey(id.keyFor("saves"))
        override fun who() = if (signedOut) "" else id.publicKey
        override suspend fun open() = if (net != null) net.shelf() else cloud?.shelf()
        override fun playing() = runs
        override fun goals(id: String) = goals
        override fun learn(id: String, goals: JSONObject, minutes: Int) { goals.keys().forEach { this.goals.put(it, goals.get(it)) }; this.minutes = maxOf(this.minutes, minutes) }
        val saves = CloudSaves(scope, { vault }, File(files, "cloud"), this)
        val mark get() = saves.state.value[GAME]?.mark
        val elsewhere get() = saves.state.value.getValue(GAME).elsewhere > 0
        /** Whose saves were put in place here without a question. */
        val came = ArrayList<String>()
        override fun arrived(id: String, lid: SaveLid) { came += lid.device }
        /** The same game, as its own process sees the cloud. */
        fun running() = RunnerSaves(files, GAME, name, { minutes }, id, { goals }, scope, ::open, part)
        fun write(file: String, b: ByteArray) = File(vault.saveDir(GAME), file).run { parentFile!!.mkdirs(); writeBytes(b) }
        fun read(file: String) = File(vault.saveDir(GAME), file).takeIf { it.isFile }?.readBytes()?.toString(Charsets.UTF_8)
        /** Something is played: the time of the file is another one afterwards, as it is on a phone. */
        fun play(text: String) { write("slot/one.sav", text.toByteArray()); File(vault.saveDir(GAME), "slot/one.sav").setLastModified(System.nanoTime() / 1000) }
        suspend fun look() = saves.look().join()
    }

    private val me = ParadoxId.create("mira")

    @Test fun aSaveGoesAlongToTheNextDevice() = runBlocking {
        val cloud = Cloud()
        val phone = Device("Phone", cloud, me); val tablet = Device("Tablet", cloud, me)
        phone.look(); assertEquals(CloudMark.NOTHING, phone.mark)
        phone.play("level 3, and a secret word"); phone.write("empty.dat", ByteArray(0)); phone.write("big.bin", Random(1).nextBytes(200_000)); File(phone.vault.saveDir(GAME), "folder").mkdirs()
        File(phone.files, "saves/$GAME.whiteouts").writeText("gone.txt"); phone.goals.put("first", JSONObject().put("at", 5)); phone.minutes = 90
        phone.look(); assertEquals(CloudMark.SAVED, phone.mark)
        tablet.look(); assertEquals(CloudMark.SAVED, tablet.mark)
        for (f in listOf("slot/one.sav", "empty.dat", "big.bin")) assertTrue(f, File(phone.vault.saveDir(GAME), f).readBytes().contentEquals(File(tablet.vault.saveDir(GAME), f).readBytes()))
        assertTrue(File(tablet.vault.saveDir(GAME), "folder").isDirectory)
        assertEquals("gone.txt", File(tablet.files, "saves/$GAME.whiteouts").readText())
        assertTrue(tablet.goals.has("first")); assertEquals(90, tablet.minutes)
        // The other way, and only what is new travels.
        cloud.sent = 0
        tablet.play("level 4"); tablet.look()
        assertTrue("${cloud.sent}", cloud.sent < 4_000)
        phone.look(); assertEquals("level 4", phone.read("slot/one.sav"))
        // What it replaced is still there.
        assertTrue(phone.vault.snapshots(GAME).any { it.reason == SaveVault.REASON_BEFORE_RESTORE })
        // Nothing to do costs nothing.
        cloud.sent = 0; phone.look(); tablet.look(); assertEquals(0, cloud.sent); assertEquals(3 - 1, cloud.games.values.single().size)
    }

    @Test fun nobodyElseCanReadIt() = runBlocking {
        val cloud = Cloud()
        val phone = Device("Phone", cloud, me)
        phone.play("a secret word"); phone.look()
        val all = cloud.pieces.values + cloud.games.values.flatten().map { it.lid }
        for (word in listOf("secret", "slot", "Phone", GAME)) assertTrue(word, all.none { String(it, Charsets.ISO_8859_1).contains(word) } && cloud.games.keys.none { it.contains(word) } && cloud.pieces.keys.none { it.contains(word) })
        // Another player on the same server sees nothing of it, not even that it is the same game.
        val other = Device("Other", cloud, ParadoxId.create("tom"))
        other.look(); assertEquals(CloudMark.NOTHING, other.mark); assertNull(other.read("slot/one.sav"))
        assertFalse(SaveKey(me.keyFor("saves")).game(GAME) == SaveKey(other.id.keyFor("saves")).game(GAME))
        // The same file on another device is the same key, also under another name.
        assertTrue(ParadoxId.of(me.renamed("mira2").toFile())!!.keyFor("saves").contentEquals(me.keyFor("saves")))
        assertFalse(me.keyFor("saves").contentEquals(me.keyFor("else")))
        // Swapped or damaged pieces are noticed, and what is here stays.
        val tablet = Device("Tablet", cloud, me); tablet.play("mine"); tablet.vault.saveDir(GAME).deleteRecursively()
        val (a, b) = cloud.pieces.keys.toList().let { it.first() to it.last() }
        if (a != b) cloud.pieces[a] = cloud.pieces.getValue(b) else cloud.pieces[a]!![20] = 1
        tablet.look(); assertEquals(CloudMark.NOTHING, tablet.mark.takeIf { it != CloudMark.WAITS } ?: CloudMark.NOTHING); assertNull(tablet.read("slot/one.sav"))
    }

    /** Without an account for a while, for example on a new device that Android filled: no question when nothing was played here. */
    @Test fun theSameAccountComesBack() = runBlocking {
        val cloud = Cloud()
        val phone = Device("Phone", cloud, me); val tablet = Device("Tablet", cloud, me)
        phone.play("start"); phone.look(); tablet.look()
        tablet.signedOut = true; tablet.look(); assertEquals(CloudMark.HERE, tablet.mark)
        phone.play("later"); phone.look()
        tablet.signedOut = false; tablet.look()
        assertEquals(CloudMark.SAVED to "later", tablet.mark to tablet.read("slot/one.sav"))
    }

    @Test fun bothWentOn() = runBlocking {
        val cloud = Cloud()
        val phone = Device("Phone", cloud, me); val tablet = Device("Tablet", cloud, me)
        phone.play("start"); phone.look(); tablet.look()
        phone.play("phone"); tablet.play("tablet")
        phone.look(); tablet.look()
        assertEquals(CloudMark.SAVED, phone.mark); assertEquals(CloudMark.ASKS, tablet.mark)
        val s = tablet.saves.state.value[GAME]!!
        assertEquals("Phone", s.theirs!!.device); assertTrue(s.mine!!.at > 0)
        // Until somebody chooses, nothing moves and a start asks.
        assertEquals("tablet", tablet.read("slot/one.sav")); assertEquals(CloudReady.ASKS, tablet.saves.before(GAME))
        tablet.saves.choose(GAME, theirs = true).join()
        assertEquals("phone", tablet.read("slot/one.sav")); assertEquals(CloudMark.SAVED, tablet.mark)
        // The other answer: this device wins, and the one from the cloud stays as an older version.
        phone.play("phone 2"); tablet.play("tablet 2"); phone.look(); tablet.look(); assertEquals(CloudMark.ASKS, tablet.mark)
        tablet.saves.choose(GAME, theirs = false).join()
        phone.look(); assertEquals("tablet 2", phone.read("slot/one.sav"))
        val old = phone.saves.versions(GAME)!!
        assertEquals(listOf("Tablet", "Phone", "Phone", "Phone"), old.map { it.lid.device })
        // Going back makes it the newest one everywhere.
        assertTrue(phone.saves.goBack(GAME, old[1])); assertEquals("phone 2", phone.read("slot/one.sav")); assertEquals(CloudMark.SAVED, phone.mark)
        tablet.look(); assertEquals("phone 2", tablet.read("slot/one.sav"))
        // The same played twice is no question.
        phone.play("same"); tablet.play("same"); phone.look(); tablet.look(); assertEquals(CloudMark.SAVED, tablet.mark)
    }

    /** A new server, or one that was put back to an earlier day. */
    @Test fun theServerLostSomething() = runBlocking {
        val cloud = Cloud()
        val phone = Device("Phone", cloud, me); val tablet = Device("Tablet", cloud, me)
        phone.play("1"); phone.look(); tablet.look()
        val before = cloud.games.mapValues { ArrayDeque(it.value) }
        phone.play("2"); phone.look()
        // It knows nothing any more, and the device with the older save comes first.
        cloud.games.clear(); cloud.pieces.clear()
        tablet.look(); assertEquals(CloudMark.SAVED, tablet.mark)
        phone.look(); assertEquals(CloudMark.SAVED to "2", phone.mark to phone.read("slot/one.sav"))
        tablet.look(); assertEquals(CloudMark.SAVED to "2", tablet.mark to tablet.read("slot/one.sav"))
        // It is back at an earlier day.
        phone.play("3"); phone.look(); tablet.look(); assertEquals("3", tablet.read("slot/one.sav"))
        cloud.games.clear(); cloud.games.putAll(before)
        phone.look(); tablet.look(); assertEquals(listOf("3", "3"), listOf(phone, tablet).map { it.read("slot/one.sav") }); assertEquals(CloudMark.SAVED, phone.mark)
        // Empty again, and this time the older one was played on before the other one came: that is a real question.
        phone.play("4"); phone.look()
        cloud.games.clear(); cloud.pieces.clear()
        tablet.play("another way"); tablet.look(); phone.look()
        assertEquals(CloudMark.ASKS, phone.mark); assertEquals("4", phone.read("slot/one.sav"))
        phone.saves.choose(GAME, theirs = false).join(); tablet.look()
        assertEquals(CloudMark.SAVED to "4", tablet.mark to tablet.read("slot/one.sav"))
        // A device with an old copy of the save signs in for the first time. It doesn't have to ask.
        val third = Device("Third", cloud, me); third.play("2"); third.look()
        assertEquals(CloudMark.SAVED to "4", third.mark to third.read("slot/one.sav"))
    }

    /** One device was away for a long time. */
    @Test fun muchWasPlayedElsewhere() = runBlocking {
        val cloud = Cloud()
        val phone = Device("Phone", cloud, me); val tablet = Device("Tablet", cloud, me)
        phone.play("start"); phone.look(); tablet.look()
        for (i in 1..40) { phone.play("day $i"); phone.look() }
        tablet.look(); assertEquals(CloudMark.SAVED to "day 40", tablet.mark to tablet.read("slot/one.sav"))
    }

    @Test fun aRunningGameIsLeftAlone() = runBlocking {
        val cloud = Cloud()
        val phone = Device("Phone", cloud, me); val tablet = Device("Tablet", cloud, me)
        phone.play("1"); phone.look(); tablet.look()
        assertEquals(CloudReady.GO, tablet.saves.before(GAME))
        phone.play("2"); phone.look()
        tablet.look(); assertEquals("1", tablet.read("slot/one.sav"))
        // It ends without a change, and then the newer one comes.
        tablet.saves.ended(GAME).join(); assertEquals("2", tablet.read("slot/one.sav"))
        // A game of another process counts too.
        tablet.runs = true; phone.play("3"); phone.look(); tablet.look(); assertEquals("2", tablet.read("slot/one.sav"))
        tablet.runs = false; tablet.look(); assertEquals("3", tablet.read("slot/one.sav"))
        // Before a start the newest one is fetched, also right after another device sent it.
        phone.play("4"); phone.look()
        val later = CloudSaves(scope, { tablet.vault }, File(tablet.files, "cloud"), tablet)
        assertEquals(CloudReady.GO, later.before(GAME)); assertEquals("4", tablet.read("slot/one.sav"))
    }

    /** A phone sleeps in the middle of a game, and the player goes on with it on the tablet. */
    @Test fun aSleepingGameHandsItsSaveIn() = runBlocking {
        val cloud = Cloud()
        val phone = Device("Phone", cloud, me); val tablet = Device("Tablet", cloud, me)
        phone.play("1"); phone.look(); tablet.look()
        assertEquals(CloudReady.GO, phone.saves.before(GAME)); phone.runs = true
        val game = phone.running(); assertNull(game.online())
        // Nothing was handed in since it was opened: the tablet says so, on the page and before a start.
        phone.play("2"); tablet.look()
        assertTrue(tablet.elsewhere); assertEquals(CloudMark.WAITS, tablet.saves.state.value.getValue(GAME).sign)
        assertEquals(CloudReady.ELSEWHERE, tablet.saves.before(GAME)); assertEquals("1", tablet.read("slot/one.sav"))
        // The screen goes off. The tablet has everything now, and is told where it came from.
        game.rest(); tablet.look()
        assertEquals("2", tablet.read("slot/one.sav")); assertFalse(tablet.elsewhere); assertEquals(listOf("Phone", "Phone"), tablet.came)
        assertEquals(CloudReady.GO, tablet.saves.before(GAME)); tablet.runs = true
        val there = tablet.running(); there.online(); tablet.play("3"); there.rest()
        // Back at the phone, where the game still stands at 2.
        assertEquals("Tablet", game.online()?.device)
        // They stay, and it writes: at the end both went on, and they choose. This time nothing is put in place by itself.
        phone.play("2b"); phone.runs = false; phone.saves.ended(GAME).join()
        assertEquals(CloudMark.ASKS, phone.mark); assertEquals("2b", phone.read("slot/one.sav"))
    }

    /** The same, but they go on from there: whatever the game still writes while it closes, the other save is the one. */
    @Test fun goesOnFromTheOtherDevice() = runBlocking {
        val cloud = Cloud()
        val phone = Device("Phone", cloud, me); val tablet = Device("Tablet", cloud, me)
        phone.play("1"); phone.look(); tablet.look(); phone.saves.before(GAME); phone.runs = true
        val game = phone.running(); game.online(); game.rest()
        tablet.play("2"); tablet.look()
        assertNotNull(game.online()); game.take()
        phone.play("1 again"); phone.runs = false
        // The next start is asked for at once, and still gets the right one.
        val over = phone.saves.ended(GAME); assertEquals(CloudReady.GO, phone.saves.before(GAME)); over.join()
        assertEquals("2", phone.read("slot/one.sav"))
        assertTrue(phone.vault.snapshots(GAME).any { it.reason == SaveVault.REASON_BEFORE_RESTORE })
        // Said once, not at the next end again.
        phone.play("3"); tablet.play("4"); tablet.look(); phone.saves.ended(GAME).join(); assertEquals(CloudMark.ASKS, phone.mark)
    }

    /** Whose game is over, or never saved anything, holds nobody up. */
    @Test fun theNoteGoesAwayAgain() = runBlocking {
        val cloud = Cloud()
        val phone = Device("Phone", cloud, me); val tablet = Device("Tablet", cloud, me)
        phone.saves.before(GAME); phone.runs = true; val game = phone.running(); game.online()
        tablet.look(); assertTrue(tablet.elsewhere)
        phone.runs = false; phone.saves.ended(GAME).join(); tablet.look(); assertFalse(tablet.elsewhere)
        // It crashed with the connection gone. The next look of the phone clears it up.
        phone.running().online(); phone.play("1"); cloud.there = false; phone.saves.ended(GAME).join(); cloud.there = true
        tablet.look(); assertTrue(tablet.elsewhere)
        // Without a connection the tablet still knows what it saw last.
        cloud.there = false; assertEquals(CloudReady.ELSEWHERE, tablet.saves.before(GAME)); cloud.there = true
        phone.look(); assertEquals(CloudReady.GO, tablet.saves.before(GAME)); assertEquals("1", tablet.read("slot/one.sav"))
        // Nobody but the player reads which game is open where.
        assertTrue(cloud.games.values.flatten().none { String(it.lid, Charsets.ISO_8859_1).run { contains("Phone") || contains(GAME) } })
    }

    @Test fun withoutAConnectionItWaits() = runBlocking {
        val cloud = Cloud().apply { there = false }
        val phone = Device("Phone", cloud, me)
        phone.play("1"); phone.look(); assertEquals(CloudMark.WAITS, phone.mark)
        assertEquals(CloudReady.GO, phone.saves.before(GAME)); phone.saves.ended(GAME).join()
        cloud.there = true; phone.look(); assertEquals(CloudMark.SAVED, phone.mark)
        // Offline again and nothing new: still saved, and known after a restart.
        cloud.there = false
        val again = CloudSaves(scope, { phone.vault }, File(phone.files, "cloud"), phone)
        again.look().join(); assertEquals(CloudMark.SAVED, again.state.value[GAME]!!.mark)
        // Reasons to stay on the device.
        cloud.there = true
        for (re in listOf("no_room", "too_big")) { cloud.says = re; phone.play(re); phone.look(); assertEquals(CloudMark.HERE, phone.mark); assertTrue(phone.saves.state.value[GAME]!!.why.isNotEmpty()) }
        cloud.says = "full"; phone.play("x"); phone.look(); assertEquals(CloudMark.WAITS, phone.mark)
        cloud.says = "ok"; phone.look(); assertEquals(CloudMark.SAVED, phone.mark)
        phone.refuses = "Its worlds are big."; phone.look(); assertEquals(CloudMark.HERE to "Its worlds are big.", phone.saves.state.value[GAME]!!.let { it.mark to it.why })
        phone.refuses = ""; phone.why = "The cloud is off."; phone.look(); assertEquals(CloudMark.HERE, phone.mark)
        phone.write("huge.bin", Random(2).nextBytes(9 shl 20)); phone.why = null; phone.look(); assertEquals(CloudMark.HERE, phone.mark)
    }

    @Test fun anotherDeviceIsFaster() = runBlocking {
        val cloud = Cloud()
        val phone = Device("Phone", cloud, me); val tablet = Device("Tablet", cloud, me)
        phone.play("1"); phone.look(); tablet.look()
        phone.play("2"); tablet.play("3")
        // Both send at the same moment. The second one is asked, nothing is lost.
        cloud.meanwhile = { Thread { runBlocking { phone.look() } }.run { start(); join() } }
        tablet.look(); assertEquals(CloudMark.ASKS, tablet.mark); assertEquals(CloudMark.SAVED, phone.mark); assertEquals("3", tablet.read("slot/one.sav"))
        // Achievements of both come together without a question.
        tablet.saves.choose(GAME, true).join()
        phone.goals.put("a", 1); tablet.goals.put("b", 1)
        phone.look(); tablet.look(); phone.look()
        assertEquals(setOf("a", "b"), phone.goals.keys().asSequence().toSet()); assertEquals(setOf("a", "b"), tablet.goals.keys().asSequence().toSet())
        val before = cloud.games.values.single().first().n
        phone.look(); tablet.look(); assertEquals(before, cloud.games.values.single().first().n)
        // Another account on the same device begins with nothing of the first one.
    }

    @Test fun aBigFileOnlySendsWhatChanged() = runBlocking {
        val cloud = Cloud(); val phone = Device("Phone", cloud, me)
        val b = ByteArray(19_529_888) { (it / 997).toByte() }
        phone.write("memory0.bin", b); phone.look(); assertEquals(CloudMark.SAVED, phone.mark)
        val first = cloud.sent; cloud.sent = 0
        b[9_000_000] = 77; phone.write("memory0.bin", b); File(phone.vault.saveDir(GAME), "memory0.bin").setLastModified(1)
        phone.look(); assertEquals(CloudMark.SAVED, phone.mark)
        println("first $first bytes, then ${cloud.sent}")
        assertTrue(cloud.sent < 40_000)
    }

    /** Something new in the middle moves everything behind it, and still only that goes up. Nothing is packed twice, unless the cloud lost it. */
    @Test fun whatStaysTheSameKeepsItsPieces() = runBlocking {
        val cloud = Cloud(); val phone = Device("Phone", cloud, me); val tablet = Device("Tablet", cloud, me)
        // Hardly packable, in 150 small files, as the land of a world is.
        fun land(i: Int, n: Int = 9_000) = phone.write("land/${1000 + i}.bin", Random(i).nextBytes(n))
        for (i in 0 until 150) land(i)
        phone.look(); assertEquals(CloudMark.SAVED, phone.mark)
        val first = cloud.sent; cloud.sent = 0
        land(70, 9_500); phone.write("land/1070a.bin", Random(500).nextBytes(3_000)); phone.look()
        println("first $first bytes, then ${cloud.sent}")
        assertTrue("$first", first in 1_350_000..1_400_000); assertTrue("${cloud.sent}", cloud.sent < 420_000)
        // A piece the cloud no longer has is made again out of the files, also when it reaches over several of them.
        val lost = cloud.pieces.keys.toList(); cloud.pieces.clear(); cloud.games.clear(); cloud.sent = 0
        phone.look(); phone.write("land/9999.bin", ByteArray(3)); phone.look(); tablet.look()
        assertEquals(CloudMark.SAVED to CloudMark.SAVED, phone.mark to tablet.mark)
        assertTrue(cloud.pieces.keys.count { it in lost } > 10)
        for (i in 0 until 150) assertTrue("$i", File(tablet.vault.saveDir(GAME), "land/${1000 + i}.bin").readBytes().contentEquals(if (i == 70) Random(70).nextBytes(9_500) else Random(i).nextBytes(9_000)))
    }

    /** A game with big worlds makes small copies of them in a folder. Only that one travels, and each world is a save by itself. */
    @Test fun everyWorldByItself() = runBlocking {
        val cloud = Cloud(); val part = SaveScope.of("""{"folder":"instance/cloud","each":"worlds","card":"world.json"}""")!!
        val phone = Device("Phone", cloud, me, part = part); val tablet = Device("Tablet", cloud, me, part = part)
        fun Device.world(id: String, name: String, text: String) { write("instance/cloud/worlds/$id/world.json", """{"name":"$name"}""".toByteArray()); write("instance/cloud/worlds/$id/things.bin", text.toByteArray()) }
        fun Device.has(id: String) = read("instance/cloud/worlds/$id/things.bin")
        // A world from before: big, and nothing of it goes anywhere.
        phone.write("instance/saves/Old/region.bin", Random(4).nextBytes(9 shl 20)); phone.look()
        assertEquals(CloudMark.HERE to "Older worlds stay here.", phone.saves.state.value[GAME]!!.let { it.mark to it.why }); assertEquals(0, cloud.sent)
        assertNull(phone.vault.backup(GAME)); assertNotNull(phone.vault.backup(GAME, SaveVault.REASON_MANUAL))
        phone.world("a", "Home", "a1"); phone.look(); assertEquals(CloudMark.SAVED, phone.mark); assertTrue(cloud.sent < 5_000)
        tablet.write("instance/saves/Mine/region.bin", ByteArray(9)); tablet.look()
        assertEquals("a1", tablet.has("a")); assertNotNull(tablet.read("instance/saves/Mine/region.bin")); assertNull(tablet.read("instance/saves/Old/region.bin"))
        // Each made a world of its own, and one went on in the first: nobody has to choose.
        phone.world("b", "Sky", "b1"); tablet.world("c", "Sea", "c1"); tablet.world("a", "Home", "a2")
        phone.look(); tablet.look(); phone.look()
        for (d in listOf(phone, tablet)) { assertEquals(CloudMark.SAVED, d.mark); assertEquals(d.name, listOf("a2", "b1", "c1"), listOf("a", "b", "c").map { d.has(it) }) }
        assertEquals(listOf("Phone"), tablet.came.distinct()); assertEquals(listOf("Tablet"), phone.came.distinct())
        // The same world on both, and beside it one that only the tablet changed. The question is about the first alone.
        phone.world("a", "Home", "a3 phone"); tablet.world("a", "Home", "a3 tablet"); tablet.world("c", "Sea", "c2"); phone.world("b", "Sky", "b2")
        phone.look(); tablet.look(); assertEquals(CloudMark.ASKS, tablet.mark); assertEquals(listOf("Home"), tablet.saves.state.value[GAME]!!.about)
        assertEquals(listOf("a3 tablet", "b1", "c2"), listOf("a", "b", "c").map { tablet.has(it) })
        tablet.saves.choose(GAME, theirs = true).join(); phone.look()
        for (d in listOf(phone, tablet)) { assertEquals(CloudMark.SAVED, d.mark); assertEquals(d.name, listOf("a3 phone", "b2", "c2"), listOf("a", "b", "c").map { d.has(it) }) }
        phone.world("a", "Home", "a4 phone"); tablet.world("a", "Home", "a4 tablet"); phone.world("d", "New", "d1"); phone.look(); tablet.look()
        tablet.saves.choose(GAME, theirs = false).join(); phone.look()
        for (d in listOf(phone, tablet)) { assertEquals(CloudMark.SAVED, d.mark); assertEquals(d.name, listOf("a4 tablet", "b2", "c2", "d1"), listOf("a", "b", "c", "d").map { d.has(it) }) }
        // Going back to an earlier version leaves the big world alone, and what it replaces is kept without it.
        assertTrue(phone.saves.goBack(GAME, phone.saves.versions(GAME)!!.last())); assertNotNull(phone.read("instance/saves/Old/region.bin"))
        assertTrue(phone.vault.snapshots(GAME).first { it.reason == SaveVault.REASON_BEFORE_RESTORE }.bytes < 5_000)
        // A backup of everything brings everything back.
        File(phone.vault.saveDir(GAME), "instance/saves").deleteRecursively()
        phone.vault.restore(GAME, phone.vault.snapshots(GAME).first { it.reason == SaveVault.REASON_MANUAL }); assertNotNull(phone.read("instance/saves/Old/region.bin")); assertNull(phone.has("a"))
        assertNull(SaveScope.of("off")); assertNull(SaveScope.of("../x")); assertNull(SaveScope.of("""{"folder":"a","each":"../b"}""")); assertEquals(SaveScope("a/b"), SaveScope.of("a/b"))
    }

    /** The same over the real server, with the real encryption, when one stands beside the test: its address in PARADOX_NET. */
    @Test fun withTheRealServer() = runBlocking {
        val to = NetAddress.of(System.getenv("PARADOX_NET")); assumeTrue(to != null)
        val mine = ParadoxId.create("cloud" + (System.nanoTime() % 100_000))
        var work: String? = null
        fun net() = ParadoxNetwork(scope, { work }, { work = it }, { NetNames(emptyList()) }, { _, _ -> }).also { it.be(to, NetPlayer(mine, "", true)) }
        val (a, b) = net() to net()
        withTimeout(30_000) { a.state.first { it.open }; b.state.first { it.open } }
        val phone = Device("Phone", null, mine, a); val tablet = Device("Tablet", null, mine, b)
        phone.play("over the real thing"); phone.write("big.bin", Random(3).nextBytes(900_000)); phone.look(); assertEquals(CloudMark.SAVED, phone.mark)
        assertTrue(phone.saves.room.value.let { (used, most) -> used > 900_000 && most == 32L shl 20 })
        tablet.look(); assertEquals("over the real thing", tablet.read("slot/one.sav"))
        tablet.play("and back"); phone.play("at once"); tablet.look(); phone.look(); assertEquals(CloudMark.ASKS, phone.mark)
        phone.saves.choose(GAME, true).join(); assertEquals("and back", phone.read("slot/one.sav"))
        assertEquals(2, phone.saves.versions(GAME)!!.size)
        assertTrue(phone.saves.drop(GAME)); assertEquals(0, tablet.saves.versions(GAME)!!.size)
        assertTrue(a.forget())
        scope.cancel()
    }

    private companion object { const val GAME = "tower_test" }
}
