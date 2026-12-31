// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.look

import android.net.Uri
import android.view.KeyEvent
import com.paradox.launcher.LauncherEvent
import com.paradox.launcher.account.ParadoxId
import com.paradox.launcher.bring.Source
import com.paradox.launcher.home.HomeDo
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GpackProfileKind
import com.paradox.launcher.model.LookSource
import com.paradox.launcher.play.PlayStore
import com.paradox.launcher.saves.CloudDoor
import com.paradox.launcher.saves.CloudGame
import com.paradox.launcher.saves.CloudMark
import com.paradox.launcher.saves.CloudSaves
import com.paradox.launcher.saves.RunnerSaves
import com.paradox.launcher.saves.SaveKey
import com.paradox.launcher.saves.SaveVault
import com.paradox.launcher.sheet.Sheet
import com.paradox.launcher.social.NetAddress
import com.paradox.launcher.update.Catalog
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/** The saves in the whole launcher: the cloud under the menu, its windows, a file to take along, and the cloud. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SavesLook {
    @get:Rule val tmp = TemporaryFolder()
    private val wrong = ArrayList<String>()
    private fun game(id: String, title: String) = GameEntry(id, title, "", "", "", "a", "b", "", "$id.paradox", GpackProfileKind.LOSSLESS, 0, 432L shl 20, 0, 0, 0, 0, "", "", 2026, 90, 9, false, false, 0, 0)
    private val tower = game("tower_keeper_of_the_sea", "Tower 9: Keeper of the Sea").copy(looks = listOf(LookSource("app:tower_keeper_of_the_sea", "1")))

    private fun Studio.App.file(id: String) = File(vm.saveVault().saveDir(id), "slot/one.sav")
    private fun Studio.App.play(id: String, text: String, at: Long) = file(id).run { parentFile!!.mkdirs(); writeText(text); setLastModified(at) }
    private fun Studio.App.mark(id: String) = vm.uiState.value.cloud[id]?.mark
    private fun Studio.App.look(name: String, screen: Screen, only: Boolean = true) { play(300); val b = if (only) save("saves_${screen.name}_$name") else picture(); wrong += check(b, top.look).filter { "small letters" !in it }.map { "${screen.name} $name: $it" } }
    private val Studio.App.top get() = vm.shell.places.top!!
    private fun Studio.App.sheet(): Sheet = vm.sheets.top!!
    private fun Studio.App.answer(id: String) { val i = sheet().rows.indexOfFirst { it.id == id }; assertTrue("$id in ${sheet().rows.map { it.id }}", i >= 0); vm.sheets.tap(i); play(100) }
    private fun Studio.App.says(what: String) { until("it says $what, not ${vm.uiState.value.statusBanner}") { vm.uiState.value.statusBanner?.contains(what) == true }; }

    private fun start(screen: Screen, vararg games: GameEntry): Studio.App {
        val a = Studio.app(screen)
        File(a.activity.filesDir, "saves").deleteRecursively(); a.vm.saveVault().root.deleteRecursively(); File(a.activity.filesDir, "cloud").deleteRecursively()
        a.state { it.copy(allGames = games.toList()) }
        a.until("the start picture is over") { a.vm.shell.start == null }
        return a
    }

    /** Before there is a server: the button says so, and everything on the device works. */
    @Test fun withoutACloud() {
        for (screen in listOf(Screen.TV, Screen.PHONE, Screen.SQUARE)) {
            val a = start(screen, tower, game("world", "A World").copy(cloud = "off")); val id = tower.id
            a.vm.people.ready(ParadoxId.create("mira"))
            a.until("nothing is saved") { a.mark(id) == CloudMark.NOTHING }
            a.play(id, "level 1", 1_700_000_000_000); a.vm.onGameSessionEnded(id)
            a.until("it is saved here") { a.mark(id) == CloudMark.HERE && a.vm.saveVault().snapshots(id).size == 1 }
            // Down to the square one, and in.
            a.until("the game is in front") { a.vm.shell.home.bring(id); !a.vm.shell.home.moving && a.vm.shell.home.page?.id == id }
            repeat(a.vm.shell.home.page!!.buttons.size - 1) { a.key(KeyEvent.KEYCODE_DPAD_DOWN) }
            assertEquals(HomeDo.CLOUD, a.vm.shell.home.run { page!!.buttons[item].what })
            a.look("page", screen); a.key(KeyEvent.KEYCODE_BUTTON_A)
            assertEquals("Saved on this device. The cloud isn't open yet.", a.sheet().text); a.look("window", screen)
            assertEquals("no switch without a cloud", listOf("now", "older", "file"), a.sheet().rows.map { it.id })

            a.answer("older"); a.until("the backup is listed") { a.sheet().rows.single().id != "none" }; a.look("older", screen, screen == Screen.TV)
            a.play(id, "level 2", 1_700_000_900_000)
            a.vm.sheets.tap(0); a.vm.sheets.tap(0); a.says("You are back at")
            assertEquals("level 1", a.file(id).readText()); assertTrue(a.vm.saveVault().snapshots(id).any { it.reason == SaveVault.REASON_BEFORE_RESTORE })
        }
        assertEquals("", wrong.distinct().joinToString("\n"))
    }

    /** A game for big devices says so before it starts on a small one. Once, and it never forbids it. */
    @Test fun aGameThatWantsMoreMemory() {
        for (screen in listOf(Screen.TV, Screen.PHONE, Screen.SQUARE)) {
            val big = game("world", "A World").copy(cloud = "off", needsMemoryGb = 12)
            val a = start(screen, tower, big); var started = 0
            a.state { it.copy(capabilities = it.capabilities.copy(totalRamGb = 7.4)) }
            assertTrue("a small game just starts", !a.vm.tooSmall(tower) { started++ })
            assertTrue(a.vm.tooSmall(big) { started++ })
            a.until("it asks") { a.vm.sheets.top != null }; a.look("memory", screen)
            assertEquals(listOf("no", "yes"), a.sheet().rows.map { it.id })
            assertTrue(a.sheet().text, "This one has 8\u00a0GB" in a.sheet().text)
            a.play(1200); a.answer("no"); a.until("it is gone") { a.vm.sheets.top == null }; assertEquals(0, started)
            assertTrue(a.vm.tooSmall(big) { started++ }); a.until("it asks again") { a.vm.sheets.top != null }
            a.play(1200); a.answer("yes"); a.until("it starts") { started == 1 }
            assertTrue("not asked twice", !a.vm.tooSmall(big) { started++ })
            a.activity.getSharedPreferences("paradox_prefs", 0).edit().remove("small:world").apply()
            a.vm.sheets.closeAll()
        }
        assertEquals("", wrong.distinct().joinToString("\n"))
    }

    /** One file takes everything to another device. */
    @Test fun aFileToTakeAlong() {
        val screen = Screen.HANDHELD; val id = tower.id
        val a = start(screen, tower, game("world", "A World").copy(cloud = "off"))
        val me = ParadoxId.create("mira"); a.vm.people.ready(me)
        a.play(id, "level 5", 1_700_000_000_000); a.play("world", "a castle", 1_700_000_000_000)
        PlayStore(a.activity.filesDir).learn(id, JSONObject().put("first", JSONObject().put("title", "First").put("points", 5).put("at", 5)))
        val file = tmp.newFile(); val to = Uri.parse("content://files/one")
        shadowOf(a.activity.contentResolver).run { registerOutputStreamSupplier(to) { file.outputStream() }; registerInputStreamSupplier(to) { file.inputStream() } }

        a.vm.sheets.open { a.vm.saves.moving() }; a.look("move", screen)
        a.answer("all"); a.until("it asks where") { true }
        val named = tmpEvent(a); assertEquals("mira.paradox-move", named)
        a.vm.saves.placePicked(to); a.says("Open this file on the other device")
        assertTrue(file.length() > 200)

        // The other device: another account, and a save of its own.
        a.vm.people.ready(ParadoxId.create("tom")); a.play(id, "level 1", 1_700_000_500_000); File(a.vm.saveVault().saveDir("world").path).deleteRecursively()
        CoroutineScope(Dispatchers.IO).launch { a.vm.bring.open(Source("mira.paradox-move", 0, null) { file.inputStream() }) }
        a.until("it asks") { a.vm.sheets.top != null }
        assertEquals("Go on as @mira?", a.sheet().title); a.look("arrives", screen)
        a.play(1200); a.answer("yes"); a.says("Welcome back, @mira")
        assertEquals("level 5" to "a castle", a.file(id).readText() to a.file("world").readText()); assertEquals(me.publicKey, a.vm.people.id?.publicKey)
        assertTrue("what was there is kept", a.vm.saveVault().snapshots(id).any { it.reason == SaveVault.REASON_BEFORE_RESTORE })
        assertTrue(a.vm.goalsOf(id).has("first"))

        // A brand new one: whoever has the file picks it where the ID file is asked for.
        a.vm.saveVault().run { saveDir(id).deleteRecursively(); saveDir("world").deleteRecursively() }
        var text: String? = null
        a.vm.people.openFile { text = it }; a.vm.people.filePicked(to)
        a.until("the account comes first") { text != null }; assertEquals(me.publicKey, ParadoxId.of(text!!)?.publicKey)
        a.until("then the saves") { a.file("world").isFile && a.file(id).isFile }
        assertEquals("", wrong.distinct().joinToString("\n"))
    }

    private fun tmpEvent(a: Studio.App): String? { var n: String? = null; a.until("a name for the file") { shadowOf(a.activity).peekNextStartedActivityForResult()?.intent?.let { n = it.getStringExtra(android.content.Intent.EXTRA_TITLE) }; n != null || (a.vm.events.value as? LauncherEvent.SaveSaves)?.let { n = it.fileName } != null }; return n }

    /** The game is still open on another device, asleep or not. Also with the real server program. */
    @Test fun openElsewhere() {
        val to = NetAddress.of(System.getenv("PARADOX_NET")); assumeTrue(to != null)
        val screen = Screen.HANDHELD; val id = tower.id
        val a = start(screen, tower)
        val me = ParadoxId.create("open" + System.nanoTime() % 100_000); a.vm.people.ready(me)
        a.state { it.copy(updates = it.updates.copy(catalog = Catalog(1, emptyList(), emptyList(), emptyList(), to))) }
        a.vm.inFront = true; a.vm.people.screen(true)
        a.play(id, "level 1", 1_700_000_000_000)
        a.until("it is in the cloud") { a.mark(id) == CloudMark.SAVED }
        fun <T> does(what: suspend () -> T): T { val job = CoroutineScope(Dispatchers.IO).async { what() }; a.until("the tablet is done") { job.isCompleted }; return job.getCompleted() }
        fun look() { val job = a.vm.saves.cloud.look(id); a.until("it has looked") { job.isCompleted } }

        val there = tmp.newFolder("tablet"); val save = File(SaveVault(there, there).saveDir(id), "slot/one.sav")
        val tablet = RunnerSaves(there, id, "tablet", { 120 }, me, { JSONObject() }, CoroutineScope(Dispatchers.IO), { a.vm.people.shelf() })
        does { tablet.online() }; look()
        a.until("the page says it") { a.vm.uiState.value.cloud[id]?.elsewhere != 0L }; assertEquals("Open elsewhere", a.vm.savesText(a.vm.uiState.value, tower))
        a.until("the game is in front") { a.vm.shell.home.bring(id); !a.vm.shell.home.moving && a.vm.shell.home.page?.id == id }
        repeat(a.vm.shell.home.page!!.buttons.size - 1) { a.key(KeyEvent.KEYCODE_DPAD_DOWN) }; a.look("elsewhere_page", screen)
        var started = 0; a.vm.saves.ask(id) { started++ }
        assertEquals("Still open on another device", a.sheet().title); assertEquals(listOf("wait", "go"), a.sheet().rows.map { it.id }); a.look("elsewhere", screen)
        a.play(1200); a.answer("go"); a.until("it starts anyway") { started == 1 }

        // They wait, and the tablet falls asleep with a new save.
        save.run { parentFile!!.mkdirs(); writeText("level 1"); setLastModified(1_700_000_000_000) }; does { tablet.rest() }; does { tablet.online() }
        save.run { writeText("level 4"); setLastModified(1_700_003_000_000) }; does { tablet.rest() }
        a.vm.saves.ask(id) { started++ }; a.play(1200); a.answer("wait")
        a.says("Your save from the other device is here."); assertEquals("level 4", a.file(id).readText()); assertEquals(1, started); assertEquals(CloudMark.SAVED, a.mark(id))
        assertEquals("", wrong.distinct().joinToString("\n"))
    }

    /** A save from another device comes by itself, and the launcher says so. (The server counts the visits of a player, so this is one of its own.) */
    @Test fun comesByItself() {
        val to = NetAddress.of(System.getenv("PARADOX_NET")); assumeTrue(to != null)
        val id = tower.id; val a = start(Screen.HANDHELD, tower)
        val me = ParadoxId.create("comes" + System.nanoTime() % 100_000); a.vm.people.ready(me)
        a.state { it.copy(updates = it.updates.copy(catalog = Catalog(1, emptyList(), emptyList(), emptyList(), to))) }
        a.vm.inFront = true; a.vm.people.screen(true); a.play(id, "level 1", 1_700_000_000_000)
        a.until("it is in the cloud") { a.mark(id) == CloudMark.SAVED }
        val there = tmp.newFolder("tablet"); val save = File(SaveVault(there, there).saveDir(id), "slot/one.sav")
        val tablet = RunnerSaves(there, id, "tablet", { 120 }, me, { JSONObject() }, CoroutineScope(Dispatchers.IO), { a.vm.people.shelf() })
        for ((text, at) in listOf("level 1" to 1_700_000_000_000, "level 5" to 1_700_004_000_000)) {
            save.run { parentFile!!.mkdirs(); writeText(text); setLastModified(at) }
            val job = CoroutineScope(Dispatchers.IO).async { tablet.rest() }; a.until("the tablet is done") { job.isCompleted }
        }
        a.vm.saves.cloud.look(id); a.says("Tower 9: Keeper of the Sea: your save from another device is here, from Nov")
        assertEquals("level 5", a.file(id).readText())
    }

    /** With a real server beside the test (its address in PARADOX_NET): up, down, and what happens when two devices went on. */
    @Test fun withACloud() {
        val to = NetAddress.of(System.getenv("PARADOX_NET")); assumeTrue(to != null)
        val screen = Screen.HANDHELD; val id = tower.id
        val a = start(screen, tower)
        val me = ParadoxId.create("saves" + System.nanoTime() % 100_000); a.vm.people.ready(me)
        a.state { it.copy(updates = it.updates.copy(catalog = Catalog(1, emptyList(), emptyList(), emptyList(), to))) }
        a.vm.inFront = true; a.vm.people.screen(true)
        a.play(id, "level 1", 1_700_000_000_000)
        a.until("it is online") { a.vm.uiState.value.social.open }
        a.until("it is in the cloud") { a.mark(id) == CloudMark.SAVED }
        a.vm.saves.open(id); assertTrue(a.sheet().text, a.sheet().text.startsWith("Saved in the cloud.")); a.look("cloud", screen); a.vm.sheets.closeAll()

        a.play(id, "level 2", 1_700_000_900_000); a.vm.onGameSessionEnded(id)
        runCatching { a.until("the second one, too") { a.vm.saves.cloud.state.value[id]?.mark == CloudMark.SAVED && a.vm.uiState.value.saveInfo[id]?.backups == 1 && a.vm.saves.room.first > 0 } }.onFailure { error("${a.vm.saves.cloud.state.value[id]} ${a.vm.uiState.value.saveInfo[id]} ${a.vm.saves.room} ${a.vm.uiState.value.social.open}") }
        a.vm.saves.older(id); a.until("both versions are listed") { a.sheet().rows.count { it.value == "Cloud" } == 2 }; a.look("versions", screen)
        val first = a.sheet().rows.last { it.value == "Cloud" }.id; repeat(2) { a.answer(first) }; a.says("You are back at"); assertEquals("level 1", a.file(id).readText())
        a.until("and that is the newest now") { a.mark(id) == CloudMark.SAVED }

        // Another device of the same player goes on, and this one, too.
        val there = tmp.newFolder("tablet"); val vault = SaveVault(there, File(there, "ParadoxSaves"))
        val tablet = CloudSaves(CoroutineScope(SupervisorJob() + Dispatchers.IO), { vault }, File(there, "cloud"), object : CloudDoor {
            override val device = "tablet"; override fun games() = listOf(CloudGame(id, 200)); override fun closed() = null; override fun key() = SaveKey(me.keyFor("saves")); override fun who() = me.publicKey
            override suspend fun open() = a.vm.people.shelf(); override fun playing() = false; override fun goals(id: String) = JSONObject(); override fun learn(id: String, goals: JSONObject, minutes: Int) = Unit
        })
        fun sync() { val job = tablet.look(); a.until("the tablet has looked") { job.isCompleted } }
        sync(); assertEquals("level 1", File(vault.saveDir(id), "slot/one.sav").readText())
        File(vault.saveDir(id), "slot/one.sav").run { writeText("level 9"); setLastModified(1_700_009_000_000) }; sync(); assertEquals(CloudMark.SAVED, tablet.state.value[id]?.mark)
        a.play(id, "level 3", 1_700_005_000_000)
        val job = a.vm.saves.cloud.look(id); a.until("it has looked") { job.isCompleted }; a.until("it has to ask") { a.mark(id) == CloudMark.ASKS }
        // What a press on Play does then. (Without the native library no game starts in a test.)
        var started = 0; assertTrue(a.vm.saves.asks(id)); a.vm.saves.ask(id) { started++ }
        assertEquals("Which save counts?", a.sheet().title); assertEquals(listOf("theirs", "mine", "later"), a.sheet().rows.map { it.id }); a.look("two", screen)
        a.vm.sheets.back(); assertEquals("nothing happened", "level 3" to 0, a.file(id).readText() to started)
        a.vm.saves.ask(id) { started++ }; a.play(1200); a.answer("later"); a.until("it starts without an answer") { started == 1 }; assertEquals("level 3", a.file(id).readText())
        a.vm.saves.open(id); a.play(1200); a.answer("theirs"); a.says("You go on from the cloud."); assertEquals("level 9", a.file(id).readText()); assertEquals(CloudMark.SAVED, a.mark(id))
        assertEquals("", wrong.distinct().joinToString("\n"))
    }

    /** Worlds that are too big for the cloud: online, with an account, and the server still gets nothing. */
    @Test fun aGameThatStaysHere() {
        val to = NetAddress.of(System.getenv("PARADOX_NET")); assumeTrue(to != null)
        val g = tower.copy(cloud = """{"folder":"instance/cloud","each":"worlds","card":"world.json","off":true}"""); val id = g.id; val a = start(Screen.HANDHELD, g)
        a.vm.people.ready(ParadoxId.create("stays" + System.nanoTime() % 100_000))
        val dir = a.vm.saveVault().saveDir(id)
        File(dir, "instance/saves/Home/region.bin").run { parentFile!!.mkdirs(); writeBytes(ByteArray(200_000)) }
        File(dir, "instance/cloud/worlds/a/land.bin").run { parentFile!!.mkdirs(); writeText("one"); File(parentFile, "world.json").writeText("""{"name":"Home"}""") }
        a.state { it.copy(updates = it.updates.copy(catalog = Catalog(1, emptyList(), emptyList(), emptyList(), to))) }
        a.vm.inFront = true; a.vm.people.screen(true); a.until("it is online") { a.vm.uiState.value.social.open }
        a.vm.onGameSessionEnded(id); a.until("the small backup is made here") { a.vm.uiState.value.saveInfo[id]?.backups == 1 }
        runBlocking { a.vm.saves.cloud.go(id) }; a.vm.saves.cloud.look(id); a.play(3000)
        assertEquals("the server holds nothing", emptyList<String>(), runBlocking { a.vm.people.shelf()!!.use { s -> s.all().map { it.game } } })
        assertEquals("nor is the game told where the cloud is", "", a.vm.saves.forRunner(id))
        a.vm.saves.open(id); assertEquals("They stay on this device. Its worlds are too big for the cloud.", a.sheet().text)
        assertEquals(listOf("now", "older", "file"), a.sheet().rows.map { it.id }); a.look("stays_here", Screen.HANDHELD)
    }

    /** A game whose big worlds stay here, and small copies of the new ones go up: what its windows say, and that the question names the world. */
    @Test fun aGameWithWorlds() {
        val to = NetAddress.of(System.getenv("PARADOX_NET")); assumeTrue(to != null)
        val note = "Worlds you make from now on go to the cloud. Older ones stay on this device."
        val cloud = """{"folder":"instance/cloud","each":"worlds","card":"world.json","note":"$note"}"""
        for (screen in listOf(Screen.HANDHELD, Screen.PHONE, Screen.SQUARE, Screen.BIG_LETTERS)) {
            val g = tower.copy(cloud = cloud); val id = g.id; val a = start(screen, g)
            val me = ParadoxId.create("worlds" + System.nanoTime() % 100_000); a.vm.people.ready(me)
            fun File.world(id: String, name: String, text: String, at: Long) { File(this, "instance/cloud/worlds/$id").run { mkdirs(); File(this, "world.json").writeText("""{"name":"$name"}"""); File(this, "things.bin").run { writeText(text); setLastModified(at) } } }
            val dir = a.vm.saveVault().saveDir(id)
            File(dir, "instance/saves/Old/region.bin").run { parentFile!!.mkdirs(); writeBytes(ByteArray(200_000)) }
            a.state { it.copy(updates = it.updates.copy(catalog = Catalog(1, emptyList(), emptyList(), emptyList(), to))) }
            a.vm.inFront = true; a.vm.people.screen(true); a.until("it is online") { a.vm.uiState.value.social.open }
            a.until("it stays here") { a.mark(id) == CloudMark.HERE }
            a.vm.saves.open(id); assertEquals("Saved on this device. $note", a.sheet().text); a.look("old_worlds", screen, only = screen == Screen.BIG_LETTERS); a.vm.sheets.closeAll()

            dir.world("a", "Home", "one", 1_700_000_000_000); a.vm.onGameSessionEnded(id)
            a.until("the new one goes up") { a.vm.saves.cloud.state.value[id]?.mark == CloudMark.SAVED && a.vm.uiState.value.saveInfo[id]?.backups == 1 }
            assertTrue(a.vm.saveVault().snapshots(id).single().bytes < 2_000)
            a.vm.saves.open(id); assertTrue(a.sheet().text, a.sheet().text.startsWith("Saved in the cloud.") && a.sheet().text.endsWith(note)); a.look("new_world", screen, only = false); a.vm.sheets.closeAll()

            // The same world on a tablet, and both go on.
            val there = tmp.newFolder("tablet${screen.name}"); val vault = SaveVault(there, File(there, "ParadoxSaves")) { g.cloudIn }
            val tablet = CloudSaves(CoroutineScope(SupervisorJob() + Dispatchers.IO), { vault }, File(there, "cloud"), object : CloudDoor {
                override val device = "tablet"; override fun games() = listOf(CloudGame(id, 200)); override fun closed() = null; override fun key() = SaveKey(me.keyFor("saves")); override fun who() = me.publicKey
                override suspend fun open() = a.vm.people.shelf(); override fun playing() = false; override fun goals(id: String) = JSONObject(); override fun learn(id: String, goals: JSONObject, minutes: Int) = Unit
            })
            fun sync() { val job = tablet.look(); a.until("the tablet has looked") { job.isCompleted }; assertEquals(CloudMark.SAVED, tablet.state.value[id]?.mark) }
            sync(); vault.saveDir(id).world("a", "Home", "two there", 1_700_000_900_000); sync()
            dir.world("a", "Home", "two here", 1_700_000_800_000)
            val job = a.vm.saves.cloud.look(id); a.until("it has looked") { job.isCompleted }; a.until("it has to ask") { a.mark(id) == CloudMark.ASKS }
            a.vm.saves.open(id); assertEquals("This device and the cloud each went on in Home.", a.sheet().text); a.look("which_world", screen, only = false); a.vm.sheets.closeAll()
        }
        assertEquals("", wrong.distinct().joinToString("\n"))
    }
}
