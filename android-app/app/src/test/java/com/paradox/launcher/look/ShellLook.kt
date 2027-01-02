// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.look

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.media.MediaPlayer
import android.view.KeyEvent.*
import android.view.KeyEvent.KEYCODE_7
import android.view.KeyEvent.KEYCODE_BUTTON_B
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_NUMPAD_5
import com.paradox.launcher.bring.Arrivals
import com.paradox.launcher.bring.Brought
import com.paradox.launcher.gpack.GpackReader
import com.paradox.launcher.update.UpdatesState
import com.paradox.launcher.settings.SectionId
import com.paradox.launcher.TestPacks
import com.paradox.launcher.account.PlayerProfile
import com.paradox.launcher.bring.BringDesk
import com.paradox.launcher.bring.Bringer
import com.paradox.launcher.bring.Source
import com.paradox.launcher.data.ProfileStore
import com.paradox.launcher.driver.DriverManager
import com.paradox.launcher.gpack.WholeFiles
import com.paradox.launcher.hardware.DeviceTier
import com.paradox.launcher.home.HomeDo
import com.paradox.launcher.model.Broken
import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.model.ConfirmButton
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GameProfile
import com.paradox.launcher.model.LauncherSettings
import com.paradox.launcher.model.LibrarySort
import com.paradox.launcher.model.MultiplayerInfo
import com.paradox.launcher.model.NintendoColors
import com.paradox.launcher.model.UiMotion
import com.paradox.launcher.settings.NumberSpec
import com.paradox.launcher.settings.launcherPages
import com.paradox.launcher.sheet.Sheet
import com.paradox.launcher.sheet.SheetRow
import com.paradox.launcher.social.GameRef
import com.paradox.launcher.social.Invite
import com.paradox.launcher.social.Being
import com.paradox.launcher.social.LauncherPeople
import com.paradox.launcher.social.ParadoxNetwork
import com.paradox.launcher.social.Person
import com.paradox.launcher.social.Social
import kotlinx.coroutines.flow.MutableStateFlow
import com.paradox.launcher.update.FeedClient
import com.paradox.launcher.update.GameUpdate
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.ShadowActivityManager

/** The whole launcher with games of our own, on the page of the first one. */
abstract class ShellLookBase : HomeLookBase() {
    /** [games]: what the test makes of them before the launcher sees them. */
    protected fun app(screen: Screen, games: (List<GameEntry>) -> List<GameEntry> = { it }): Studio.App {
        Studio.sample.copyRecursively(File(RuntimeEnvironment.getApplication().filesDir, "skins/lighthouse/dev"), true)
        val a = Studio.app(screen) { putBoolean("developer_options", true) }
        val all = games(state.allGames)
        a.state { it.copy(allGames = all, filteredGames = all, updates = it.updates.copy(running = "loading", progress = state.updates.progress), profile = PlayerProfile("Marina", account = true)) }
        a.play(600); a.still()
        // The library was empty when it started, so the launcher's own page is in front. The first game is one step to the right.
        a.key(KEYCODE_DPAD_RIGHT); a.play(600); a.still(); assertEquals("lighthouse", a.front)
        return a
    }
    protected val Studio.App.shell get() = vm.shell
    protected val Studio.App.front get() = shell.home.page?.id
    /** The page on top. */
    protected val Studio.App.top get() = shell.places.top
}

/** The whole launcher: what opens, who gets the buttons, and what lies on top. */
class ShellLook : ShellLookBase() {

    /** Somebody had chosen the look from the beginning, or an older build had its switch off: the launcher is this one, and no line leads back. */
    @Test fun noWayBack() {
        val a = Studio.app(Screen.TV) { putString("look", "ORIGINAL").putBoolean("new_launcher", false).putBoolean("developer_options", true) }
        assertEquals("home" to "paradox", a.top.name to a.front)
        val rows = launcherPages(a.vm.uiState.value, a.vm).flatMap { it.rows }.map { it.id }
        assertTrue("music" in rows); assertEquals(emptyList<String>(), rows.filter { it in listOf("look", "newlauncher") })
    }

    /** A file from outside: one question, and after a yes the game stands in the row. Nothing happens before. */
    @Test fun bringingFiles() {
        val wrong = ArrayList<String>()
        for (screen in listOf(Screen.TV, Screen.PHONE, Screen.SQUARE)) {
            val a = Studio.app(screen)
            val from = File(a.activity.cacheDir, "Download").apply { deleteRecursively(); mkdirs() }
            // Without the native library nothing can check a signature, and then the launcher takes nothing: so this desk doesn't ask it.
            val desk = BringDesk(a.activity.application, CoroutineScope(Dispatchers.Main), a.vm.sheets, Bringer({ a.vm.uiState.value.allGames }, { null }, { "" }), a.vm.bringWork)
            fun file(name: String, meta: JSONObject) = TestPacks.write(File(from, name), meta)
            fun bring(f: File, seen: Boolean = true, asked: String? = null) { CoroutineScope(Dispatchers.IO).launch { desk.open(Source(f.name, f.length(), if (seen) f else null) { f.inputStream() }, asked) }; a.until("a question about ${f.name}, not: ${a.vm.uiState.value.statusBanner}") { a.vm.sheets.top != null }; a.still() }
            fun asks(what: String): Sheet { val s = a.vm.sheets.top!!; assertTrue(s.question); wrong += a.check(look = a.top.look).map { "${screen.name} $what: $it" }; if (screen == Screen.TV) a.save("bring_$what"); return s }
            fun answer(id: String) { val s = a.vm.sheets.top!!; val row = s.rows.first { it.id == id }; a.vm.sheets.back(); row.run() }

            val game = file("harbour.paradox", JSONObject().put("id", "harbour").put("title", "Harbour Lights").put("version", "1.2").put("content_hash", "aaaa"))
            bring(game); assertEquals("Add Harbour Lights?", asks("game").title)
            answer("no"); a.play(200); assertTrue("nothing happened", game.isFile && a.vm.uiState.value.allGames.none { it.id == "harbour" })
            bring(game); answer("yes"); a.until("it is here") { a.vm.uiState.value.allGames.any { it.id == "harbour" } }
            assertFalse("it moved", game.exists())
            bring(file("harbour 2.paradox", JSONObject().put("id", "harbour").put("title", "Harbour Lights").put("version", "1.3").put("content_hash", "bbbb")))
            assertEquals("You have 1.2, this is 1.3.", asks("newer").lines.single().words)
            answer("yes"); a.until("the newer one is here") { a.vm.uiState.value.allGames.first { it.id == "harbour" }.version == "1.3" }
            assertEquals("one file per game", 1, File(a.vm.uiState.value.allGames.first { it.id == "harbour" }.archivePath!!).parentFile!!.listFiles()!!.count { it.name.startsWith("harbour") })

            bring(file("lamp.paradox", JSONObject().put("kind", "mod").put("id", "lamp").put("name", "Brighter Lamp").put("target_game", "harbour")))
            assertEquals("Add Brighter Lamp?", asks("mod").title); answer("yes")
            a.until("the mod is there") { a.vm.uiState.value.allGames.first { it.id == "harbour" }.mods.any { it.id == "lamp" } }
            assertTrue("a mod is copied", File(from, "lamp.paradox").isFile)
            // Only a stream, as from a browser: copied first, then looked at.
            bring(file("kelp.paradox", JSONObject().put("id", "kelp").put("title", "Kelp").put("version", "1")), seen = false)
            assertEquals("Add kelp.paradox?", asks("stream").title); answer("yes")
            a.until("it is here too") { a.vm.uiState.value.allGames.any { it.id == "kelp" } }
            assertTrue("nothing is left behind", File(a.vm.uiState.value.allGames.first { it.id == "kelp" }.archivePath!!).parentFile!!.list()!!.none { it.contains("part") || it == ".brought" })
            // One that is made of the player's own copy: a window says what that is and where it comes from.
            val needs = JSONObject().put("title", "Craft 1.37.0").put("list", "needs.json").put("bytes", 1_100_000_000L).put("page", "https://example.org/packer")
            bring(file("craft.paradox", JSONObject().put("id", "craft").put("title", "Craft").put("version", "1").put("requires_copy", needs))); answer("yes")
            a.until("it waits for the copy") { a.vm.uiState.value.allGames.any { it.id == "craft" && it.needsCopy } }
            a.vm.addDisc(a.vm.uiState.value.allGames.first { it.id == "craft" }); a.play(300)
            val copy = a.vm.sheets.top!!
            assertEquals("Craft needs your own copy" to listOf("file", "look", "page", "back"), copy.title to copy.rows.map { it.id })
            wrong += a.check(look = a.top.look).map { "${screen.name} copy: $it" }
            if (screen == Screen.TV) a.save("bring_copy")
            answer("back")
            // The next screen starts without them.
            a.vm.uiState.value.allGames.filter { it.id == "harbour" || it.id == "kelp" || it.id == "craft" }.forEach { File(it.archivePath!!).delete() }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** A file that holds a game and can't be taken: a window says why, which a photo can show. And a complete game isn't given up by accident. */
    @Test fun aFileThatCantComeIn() {
        val wrong = ArrayList<String>(); val why = "Not added: this pack is not signed by this launcher's publisher, or was changed afterwards."
        val feed = FeedClient.parseCatalog(JSONObject("""{"format":1,"serial":3,"games":[{"id":"harbour","kind":"game","title":"Harbour Lights: Protector of the Coast","version":"1.37.0-android.20","build":"cccccccccccccccccccc",
            "size":49774740,"sha256":"00","pack":"a","index":"b","index_size":1,"index_sha256":"00","notes":"n","copy":"Harbour Lights 1.37.0"}]}"""))
        for (screen in listOf(Screen.TV, Screen.PHONE, Screen.SQUARE, Screen.HANDHELD)) {
            val a = app(screen); val from = File(a.activity.cacheDir, "Download").apply { deleteRecursively(); mkdirs() }
            fun look(what: String): Sheet { a.until("the window") { a.vm.sheets.top != null }; a.play(300); wrong += a.check(if (screen == Screen.TV || screen == Screen.SQUARE) a.save("cant_${what}_${screen.name}") else a.picture(), a.top.look).map { "${screen.name} $what: $it" }; return a.vm.sheets.top!! }
            val desk = BringDesk(a.activity.application, CoroutineScope(Dispatchers.Main), a.vm.sheets, Bringer({ a.vm.uiState.value.allGames }, { null }, { if ("strange" in it.name) why else "" }), a.vm.bringWork)
            fun bring(f: File) = CoroutineScope(Dispatchers.IO).launch { desk.open(Source(f.name, f.length(), f) { f.inputStream() }) }
            val title = "Harbour Lights: Protector of the Coast"
            val strange = TestPacks.write(File(from, "harbour_lights_protector_of_the_coast strange.paradox"), JSONObject().put("id", "harbour").put("title", title).put("version", "1.37.0-android.14"))
            a.state { it.copy(updates = it.updates.copy(catalog = feed, available = UpdatesState.offers(feed, emptyList()))) }

            bring(strange); val s = look("game")
            assertEquals("$title can't be added" to listOf("get", "ok"), s.title to s.rows.map { it.id })
            assertTrue(s.text, s.text.endsWith("It stays where it is. You can get the one from Paradox. It uses the game in this file."))
            assertTrue(s.exact.single(), "strange.paradox" in s.exact.single() && "in Download: This pack is not signed" in s.exact.single())
            s.rows.last().run(); a.vm.sheets.back(); a.play(200); assertTrue("it stays", strange.isFile)

            // Two of them at once, found by itself.
            val both = listOf(strange, File(from, "lamp strange.paradox").also { TestPacks.write(it, JSONObject().put("id", "lamp").put("title", "Lamp")) })
            CoroutineScope(Dispatchers.IO).launch { desk.refuse(both.map { f -> Arrivals.Refused(f, why, Brought.Game(GpackReader.inspectArchive(f)!!, null), true) }) }
            look("two").let { assertEquals("2 files can't be added" to 3, it.title to it.exact.size); assertEquals(listOf("ok"), it.rows.map { r -> r.id }) }
            a.vm.sheets.back(); a.play(200)

            // The one that is here is complete and runs. Ours needs a copy, so the question says so.
            val whole = GpackReader.inspectArchive(strange)!!
            a.state { it.copy(allGames = it.allGames + whole, updates = it.updates.copy(available = UpdatesState.offers(feed, listOf(whole)))) }
            bring(TestPacks.write(File(from, "small.paradox"), JSONObject().put("id", "harbour").put("title", title).put("version", "1.37.0-android.20").put("requires_copy", JSONObject().put("title", "Harbour Lights 1.37.0"))))
            look("replace").let { assertEquals("Replace $title?", it.title); assertEquals("Your saves stay. It uses the game in the file you have.", it.text) }
            a.vm.sheets.back(); a.play(200)
            CoroutineScope(Dispatchers.IO).launch { desk.unfit(title, strange, "3 of 2100 files of Harbour Lights 1.37.0 are missing or others, such as instance/mods/harbour-lights-2.4.1.jar", true) }
            look("unfit").let { assertEquals("$title can't use this file", it.title); assertTrue(it.text, it.text.endsWith("you can go on playing it.")); assertTrue(it.exact[0], "such as instance/mods" in it.exact[0]) }
            a.vm.sheets.back(); a.play(200)
            a.vm.shell.launcher(SectionId.UPDATES); a.play(500)
            wrong += a.check(if (screen == Screen.TV || screen == Screen.SQUARE) a.save("cant_updates_${screen.name}") else a.picture(), a.top.look).map { "${screen.name} updates: $it" }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** An installation from before the new look gets this launcher: everything somebody chose is still there, also on a weak phone. Only what no longer exists goes. */
    @Test fun anOldInstall() {
        val app = RuntimeEnvironment.getApplication(); val driver = "cat_turnip_r8"
        File(app.filesDir, "gpu_drivers/$driver").apply { mkdirs(); File(this, "vulkan.so").writeText("code"); File(this, "meta.json").writeText("""{"name":"Mesa Turnip","libraryName":"vulkan.so"}""") }
        val gone = listOf("reduce_motion", "theme", "scanlines", "look", "trailers", "trailers_new", "new_launcher")
        val profile = ProfileStore.encodeProfile(GameProfile(fpsCap = 40, resolutionScale = 0.75f)).toString()
        val a = Studio.app(Screen.HANDHELD) {
            remove("motion").putBoolean("reduce_motion", true).putString("theme", "AMBER").putString("scanlines", "ON").putString("look", "ORIGINAL").putBoolean("trailers", true).putBoolean("new_launcher", false)
            putBoolean("trailers_new", true).putString("device_class", "LOW").putString("global_driver", driver).putBoolean("glyph_auto", false).putString("glyph_style", "PLAYSTATION")
            putString("confirm_button", ConfirmButton.entries.last().name).putString("nintendo_colors", NintendoColors.entries.last().name).putBoolean("oled_black", true).putBoolean("ui_sounds", false)
            putBoolean("debug_log", true).putInt("vfs_cache_mb", 256).putInt("repeat_initial_ms", 350).putBoolean("developer_options", true).putBoolean("demo_entries", false).putBoolean("auto_update_games", false)
            putString("extra_paths", "/storage/1234-5678/Games\n/storage/emulated/0/Ports").putString("global_profile", profile)
        }
        fun check(s: LauncherSettings) {
            assertEquals(listOf(UiMotion.OFF, DeviceTier.LOW, driver, ButtonGlyphStyle.PLAYSTATION, ConfirmButton.entries.last(), NintendoColors.entries.last()),
                listOf(s.motion, s.deviceClass, s.globalDriverId, s.glyphStyle, s.confirmButton, s.nintendoColors))
            assertEquals(listOf(false, false, true, false, true, true, false, false), listOf(s.autoUpdateGames, s.glyphAuto, s.oledPureBlack, s.uiSoundsEnabled, s.debugLog, s.developerOptions, s.showDemoEntries, s.autoUpdateCheck))
            assertEquals(listOf(256, 350, 40, 0.75f), listOf(s.vfsCacheBudgetMb, s.repeatInitialMs, s.globalProfile.fpsCap, s.globalProfile.resolutionScale))
            assertEquals(listOf("/storage/1234-5678/Games", "/storage/emulated/0/Ports"), s.extraContentPaths)
        }
        check(a.vm.uiState.value.settings)
        // It writes them down again with the first change.
        a.vm.updateSettings(a.vm.uiState.value.settings.copy(ticks = false)); a.play(200)
        val prefs = app.getSharedPreferences("paradox_prefs", Context.MODE_PRIVATE)
        assertEquals(emptyList<String>(), gone.filter(prefs::contains)); assertFalse(prefs.getBoolean("ticks", true))
        val saved = prefs.all.toMap()
        val again = Studio.app(Screen.HANDHELD) { clear(); saved.forEach { (k, v) -> when (v) { is Boolean -> putBoolean(k, v); is Int -> putInt(k, v); is String -> putString(k, v) } } }
        check(again.vm.uiState.value.settings); assertFalse(again.vm.uiState.value.settings.ticks)
    }

    /** The very first start: nothing to log into, no keyboard, no list. The launcher's own page, and the first button brings a game. */
    @Test fun theVeryFirstStart() {
        val wrong = ArrayList<String>()
        for (screen in Screen.all) {
            val a = Studio.app(screen); a.play(600); a.still()
            assertEquals("home" to "paradox", a.top.name to a.front)
            assertFalse("a list or the keyboard", a.vm.layers.any); assertNull(a.vm.uiState.value.statusBanner)
            assertEquals(listOf("Add a game", "Friends", "Settings"), a.shell.home.page!!.buttons.map { it.words })
            a.words("No games yet."); wrong += a.check(a.save("first_${screen.name}"))
            a.key(KEYCODE_BUTTON_A); a.play(400); assertEquals("add", a.top.name)
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** From the press on Play the game's own loading picture is there, and nothing can be pressed. Back from the game, everything is as it was. */
    @Test fun aGameStarts() {
        val a = app(Screen.TV)
        val game = a.vm.uiState.value.allGames.first { it.id == "lighthouse" }
        a.shell.goes(game); a.play(300); a.save("shell_going")
        a.key(KEYCODE_DPAD_RIGHT, KEYCODE_BUTTON_A); a.play(300)
        assertEquals("nothing moved behind it", "home" to "lighthouse", a.top.name to a.front)
        a.shell.leaves(); a.play(7_000); assertNotNull(a.shell.going)
        a.play(1_500); assertNull("no window came: nobody looks at a picture that leads nowhere", a.shell.going)
        a.shell.goes(game); a.play(100); a.shell.front(); a.play(100); assertNull(a.shell.going)
        a.key(KEYCODE_DPAD_RIGHT); a.play(600); assertTrue("the buttons are back", a.front != "lighthouse")
    }

    /** A start that ended before its first picture is told, with the next try. Whoever knows it already is not told again. */
    @Test fun itClosedTooEarly() {
        val a = app(Screen.TV)
        val drivers = DriverManager(RuntimeEnvironment.getApplication())
        drivers.markBooting("lighthouse", "stock_vulkan"); a.vm.afterPlay()
        a.until("the window") { a.vm.sheets.top != null }; a.play(300)
        assertEquals("Lighthouse closed too early" to listOf("again", "report", "copy", "back"), a.vm.sheets.top!!.let { it.title to it.rows.map { r -> r.id } })
        assertTrue("what exactly, and on what device", a.vm.sheets.top!!.exact.let { l -> l.size >= 3 && "Android" in l.last() })
        val wrong = a.check(a.save("shell_early"), a.top.look)
        // A game that can do with less memory is told after it ran out, every other one hears nothing.
        val game = a.vm.uiState.value.allGames.first { it.id == "lighthouse" }
        RuntimeEnvironment.getApplication().getSharedPreferences("paradox_prefs", 0).edit().putInt("memory_ends:lighthouse", 1).commit()
        assertEquals("1" to null, a.vm.launchTweaks(game.copy(lessMemory = true))["memory_ends"] to a.vm.launchTweaks(game)["memory_ends"])
        a.key(KEYCODE_BUTTON_B); a.play(200); assertNull(a.vm.sheets.top)
        drivers.markBooting("lighthouse", "stock_vulkan"); drivers.toldWhy(); a.vm.afterPlay()
        repeat(20) { Thread.sleep(10); a.play(32) }; assertNull(a.vm.sheets.top)
        assertEquals("", wrong.joinToString("\n"))
    }

    /** What a game says last stays, even when its process is gone a moment later and takes its own page with it. */
    @Test fun itSaidWhyAndWasGone() {
        val a = app(Screen.TV); val ctx = RuntimeEnvironment.getApplication(); val drivers = DriverManager(ctx)
        fun ended(words: String, told: Boolean = false): Pair<String, String> {
            drivers.markBooting("lighthouse", "stock_vulkan"); if (told) drivers.toldWhy()
            java.io.File(com.paradox.launcher.library.Unpacked(ctx).of("lighthouse"), "last_words.txt").writeText(words)
            shadowOf(ctx.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(
                ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder().setProcessName("com.paradox.launcher:port_runner").setReason(ApplicationExitInfo.REASON_CRASH_NATIVE).setTimestamp(System.currentTimeMillis() + 1000).build())
            a.vm.afterPlay(); a.until("the window") { a.vm.sheets.top != null }; a.play(200)
            return a.vm.sheets.top!!.let { it.text to it.exact.first() }.also { a.key(KEYCODE_BUTTON_B); a.play(200); assertNull(a.vm.sheets.top) }
        }
        assertEquals("There is no room left on this device. Free some storage and start it again." to "It said: os error 28, 3100 MB free of 11264",
            ended("Not started: there is no room left on this device. Free some storage and start it again\nos error 28, 3100 MB free of 11264"))
        assertEquals("the page was there, and died with the game", "It crashed while it was loading." to "It said: The wheels ended with 134: no such option", ended("The wheels ended with 134: no such option", told = true))
        assertTrue("too little memory is not a crash", ended("Not started: there is too little free memory\ncode -4").let { it.first.startsWith("Your device ran out of memory") && it.second == "It said: code -4" })
    }

    /** A game that disappears while somebody plays is told, too. Whoever left it, closed it or never heard why hears nothing. */
    @Test fun itClosedWhileSomebodyPlayed() {
        val a = app(Screen.HANDHELD)
        val ctx = RuntimeEnvironment.getApplication(); val drivers = DriverManager(ctx)
        fun died(reason: Int, ago: Long = 0) = shadowOf(ctx.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(
            ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder().setProcessName("com.paradox.launcher:port_runner").setReason(reason).setTimestamp(System.currentTimeMillis() + 1000 - ago).build())
        fun played(also: () -> Unit = {}) { drivers.markBooting("lighthouse", "stock_vulkan"); drivers.pictured(); also(); a.vm.afterPlay() }
        fun quiet(why: String) { repeat(20) { Thread.sleep(10); a.play(32) }; assertNull(why, a.vm.sheets.top) }

        played(); Thread.sleep(1300); quiet("nobody knows why: a phone that went off")
        died(ApplicationExitInfo.REASON_CRASH_NATIVE)
        played(drivers::endsInOrder); quiet("the player left")
        played { drivers.toldWhy() }; quiet("the game said it itself")
        played { drivers.away(true); drivers.away(false) }
        a.until("the window") { a.vm.sheets.top != null }; a.play(300)
        assertEquals(Triple("Lighthouse closed by itself", "It crashed. You go on from your last save.", listOf("again", "report", "copy", "back")), a.vm.sheets.top!!.let { Triple(it.title, it.text, it.rows.map { r -> r.id }) })
        val wrong = a.check(a.save("shell_gone"), a.top.look)
        a.key(KEYCODE_BUTTON_B); a.play(200); assertNull(a.vm.sheets.top)

        died(ApplicationExitInfo.REASON_USER_REQUESTED)
        played(); quiet("they closed it themselves")
        died(ApplicationExitInfo.REASON_LOW_MEMORY)
        played { drivers.away(true) }; quiet("a note is enough, they were somewhere else")
        assertEquals("", wrong.joinToString("\n"))
    }

    /** One of its files is damaged: that is the reason, and the first button helps with exactly that one. */
    @Test fun itsFileIsDamaged() {
        fun sheet(save: String? = null, change: (GameEntry) -> GameEntry): Triple<String, List<String>, List<String>> {
            val a = app(Screen.HANDHELD) { all -> all.map { if (it.id == "lighthouse") change(it) else it } }
            DriverManager(RuntimeEnvironment.getApplication()).markBooting("lighthouse", "stock_vulkan"); a.vm.afterPlay()
            a.until("the window") { a.vm.sheets.top != null }; a.play(300)
            return a.vm.sheets.top!!.let { Triple(it.text, it.rows.map { r -> r.label }, if (save == null) emptyList() else a.check(a.save(save), a.top.look)) }
        }
        val copy = sheet("shell_damaged") { it.copy(requiresCopy = """{"title":"A Modpack 1.4"}""", dataPackPath = "x", broken = Broken.DATA) }
        assertEquals("A part of your own file is damaged. Copy it onto this device again. Your saves stay." to listOf("Choose the file", "Report the problem", "Copy the details", "Back"), copy.first to copy.second)
        assertEquals("", copy.third.joinToString("\n"))
        assertEquals(listOf("Add disc", "Report the problem", "Copy the details", "Back"), sheet { it.copy(requiresDisc = "{}", dataPackPath = "x", broken = Broken.DATA) }.second)
        assertEquals("nobody has it to give", listOf("Report the problem", "Copy the details", "Back"), sheet { it.copy(refusal = WholeFiles.REFUSAL, broken = Broken.GAME) }.second)
    }

    /** Playing together: the seats of this device and friends, in the look of the game. Back leads home again. */
    @Test fun playingTogether() {
        val a = app(Screen.TV) { all -> all.map { if (it.id == "lighthouse") it.copy(multiplayer = MultiplayerInfo(4, listOf(MultiplayerInfo.LOCAL, "online"))) else it } }
        a.key(KEYCODE_DPAD_DOWN, KEYCODE_BUTTON_A); a.play(400); assertEquals("together", a.top.name); assertTrue("Start takes a seat here", a.shell.seats)
        a.still(); a.save("shell_together"); a.words("2 to 4 players"); a.words("@Marina")
        // The list of a seat. While it is open, nobody sits down by accident.
        a.key(KEYCODE_DPAD_RIGHT, KEYCODE_BUTTON_A)
        a.play(200); assertEquals("Player 2", a.vm.sheets.top!!.title); assertFalse(a.shell.seats); a.key(KEYCODE_BUTTON_B)
        a.vm.people.players.came(1); a.play(900); a.words("Player 2 is in"); a.save("shell_guest"); a.play(6000)
        // The network isn't there, so inviting leads to the page that says why.
        a.key(KEYCODE_DPAD_DOWN, KEYCODE_BUTTON_A); a.play(300); assertFalse(a.shell.seats); assertEquals("Not open yet", a.words("Not open yet").let { "Not open yet" }); a.save("shell_together_closed")
        a.key(KEYCODE_BUTTON_B); a.play(400); assertEquals("the same game", "home" to "lighthouse", a.top.name to a.front)
        // The launcher's own page.
        a.key(KEYCODE_DPAD_LEFT); a.play(600); assertEquals("paradox", a.front); a.save("shell_own")
    }

    /** Friends, and the player themselves: from Home with one button, and an account that is only there when its file is. */
    @Test fun people() {
        val a = app(Screen.TV); a.state { it.copy(profile = PlayerProfile()) }; a.play(100)
        // X is only for somebody who waits. Without that, Friends is on the launcher's own page.
        a.key(KEYCODE_BUTTON_X); a.play(300); assertEquals("home", a.top.name)
        a.key(KEYCODE_DPAD_LEFT); a.play(600); a.key(KEYCODE_DPAD_DOWN, KEYCODE_BUTTON_A); a.play(400); assertEquals("people", a.top.name); a.words("Not open yet")
        a.key(KEYCODE_BUTTON_R1); a.play(300); a.words("No account yet"); a.still(); a.save("shell_you")
        a.key(KEYCODE_BUTTON_A); a.play(400); assertEquals("account", a.top.name); a.words("1 of 3"); a.save("shell_account")
        a.key(KEYCODE_BUTTON_A); a.play(200); assertTrue("the keyboard is open", a.vm.keyboard.state.value != null); a.key(KEYCODE_BUTTON_B); a.play(200)
        a.key(KEYCODE_BUTTON_B); a.play(300); assertEquals("people", a.top.name); a.words("No account yet")
        // From here to the achievements of a game, and back again.
        repeat(3) { a.key(KEYCODE_DPAD_DOWN) }; a.key(KEYCODE_BUTTON_A); a.play(400); assertEquals("goals", a.top.name); a.key(KEYCODE_BUTTON_B); a.play(300); assertEquals("people", a.top.name)
        a.key(KEYCODE_BUTTON_B); a.play(300); assertEquals("home", a.top.name)
    }

    /** What the network says, without one. */
    @Suppress("UNCHECKED_CAST") private fun Studio.App.hears(s: Social) = LauncherPeople::class.java.getDeclaredField("network").run { isAccessible = true; get(vm.people) }.let { n ->
        ParadoxNetwork::class.java.getDeclaredField("_state").run { isAccessible = true; get(n) as MutableStateFlow<Social> }.value = s
    }

    /** An invite: its button opens the question from every page. The button alone says yes to nobody, and an open list keeps the buttons. */
    @Test fun anInvite() {
        val a = app(Screen.TV); val hails = a.vm.people.hails; fun ask(at: Long) = hails.update(listOf(Invite("wanderer", GameRef("lighthouse", "Lighthouse"), at)))
        a.key(KEYCODE_BUTTON_Y); a.play(400); assertEquals("library", a.top.name)
        ask(1); a.play(900); a.words("@wanderer invites you"); assertTrue(a.shell.asked); a.save("shell_invite")
        a.key(KEYCODE_BUTTON_X); a.play(500); assertEquals("people", a.top.name); assertNull("it was answered by going there", hails.showing.value); assertFalse(a.shell.asked)
        a.key(KEYCODE_BUTTON_B); a.play(300); assertEquals("library", a.top.name)
        // Over a list it only stands beside it.
        a.key(KEYCODE_BUTTON_START); a.play(300); ask(2); a.play(900); assertFalse(a.shell.asked); a.save("shell_invite_list"); a.key(KEYCODE_BUTTON_X); a.play(100); assertEquals("library", a.top.name); assertTrue(a.vm.layers.any)
        assertEquals("", a.check(look = a.shell.home.look).joinToString("\n"))
        a.key(KEYCODE_BUTTON_B); a.play(100); assertTrue("the list is closed, now it can be pressed", a.shell.asked)
        a.play(11_000); assertNull("it leaves by itself", hails.showing.value); assertFalse(a.shell.asked)
        // From a friend: yes and no stand there at once. The rest of a double press says nothing yet.
        a.vm.people.start(); val game = GameRef("lighthouse", "Lighthouse"); val who = Person("wanderer", "BLUE", Being.ONLINE)
        a.hears(Social(open = true, takes = true, friends = listOf(who), invites = listOf(Invite("wanderer", game, 3)))); a.play(900); a.words("@wanderer invites you")
        a.key(KEYCODE_BUTTON_X); a.play(100); a.key(KEYCODE_BUTTON_A); a.play(500)
        assertEquals("@wanderer", a.vm.sheets.top!!.title); assertEquals(listOf("Accept", "Not now", "Message"), a.vm.sheets.top!!.rows.take(3).map { it.label }); assertEquals("library", a.top.name); a.save("shell_invite_question")
        assertEquals("", a.check(look = a.shell.home.look).joinToString("\n"))
        a.key(KEYCODE_BUTTON_B); a.play(300)
        // The other way round: they said yes, and the game starts by itself.
        a.vm.people.screen(true); a.hears(Social(open = true, takes = true, friends = listOf(who), coming = listOf(Invite("wanderer", game, 9))))
        a.play(500); a.words("@wanderer is coming"); a.words("Lighthouse starts"); a.save("shell_coming"); assertNull(a.vm.events.value)
        a.play(3_000); a.still(); assertEquals("lighthouse", a.front)
    }

    /** The new pages open over Home, get the buttons, and one press on Back leads home. */
    @Test fun thePages() {
        val a = app(Screen.TV)
        fun open(name: String, vararg keys: Int) { a.key(*keys); a.play(400); assertEquals(name, a.top.name); a.key(KEYCODE_BUTTON_B); a.play(400); assertEquals("$name: Home is back", "home", a.top.name) }
        open("goals", KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN, KEYCODE_BUTTON_A)
        open("settings", KEYCODE_DPAD_DOWN, KEYCODE_BUTTON_A)
        assertEquals("lighthouse", a.front); assertEquals("the button that was pressed is still chosen", 3, a.shell.home.item)
        open("library", KEYCODE_BUTTON_Y)
        open("launcher", KEYCODE_DPAD_LEFT, KEYCODE_BUTTON_START)
    }

    /** All games: to another game, its options from its cover, in another order, and a search that ends before the page does. */
    @Test fun allGames() {
        val a = app(Screen.TV)
        fun ids() = a.vm.sheets.top!!.rows.map { it.id }
        a.key(KEYCODE_BUTTON_Y); a.play(400); assertEquals("library", a.top.name); a.still(); assertEquals(emptyList<String>(), a.check(a.save("shell_library")))
        // The game that was in front is chosen, so the next one is one step away.
        a.key(KEYCODE_DPAD_RIGHT, KEYCODE_BUTTON_A); a.play(500); assertEquals("home", a.top.name); assertEquals("pack", a.front)
        a.key(KEYCODE_BUTTON_Y); a.play(400); a.key(KEYCODE_BUTTON_START); a.play(300); assertEquals(listOf("main", "settings", "favorite"), ids().take(3)); a.save("shell_library_options")
        a.key(KEYCODE_DPAD_DOWN, KEYCODE_BUTTON_A); a.play(400); assertEquals("settings", a.top.name); a.key(KEYCODE_BUTTON_B); a.play(300); assertEquals("library", a.top.name)
        // In another order, chosen in a list over the list.
        a.key(KEYCODE_BUTTON_Y); a.play(200); a.key(KEYCODE_DPAD_DOWN, KEYCODE_BUTTON_A); a.play(200); assertEquals("Sort", a.vm.sheets.top!!.title)
        a.key(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN, KEYCODE_BUTTON_A); a.play(200); assertEquals(LibrarySort.PLAYTIME, a.vm.uiState.value.activeSort); assertFalse("all lists are closed", a.vm.layers.any)
        a.words("5 games, Most played")
        // A search.
        a.vm.setSearchQuery("cover"); a.play(200); a.words("\u201Ccover\u201D: 1 game, Most played"); a.save("shell_library_search")
        a.key(KEYCODE_BUTTON_B); a.play(200); assertEquals("the search ends first", "library" to "", a.top.name to a.vm.uiState.value.searchQuery)
        a.vm.setSearchQuery("cover"); a.play(100); a.key(KEYCODE_BUTTON_A); a.play(500); assertEquals("home" to "cover", a.top.name to a.front)
        a.key(KEYCODE_BUTTON_Y); a.play(300); assertEquals("a search from the last time isn't in the way", "", a.vm.uiState.value.searchQuery); a.key(KEYCODE_BUTTON_B); a.play(300); assertEquals("home", a.top.name)
    }

    /** A game from the games list: it stands in the row at once, and waits there until the other one is done. */
    @Test fun aNewGame() {
        val feed = FeedClient.parseCatalog(JSONObject("""{"format":1,"serial":3,"games":[{"id":"away","kind":"game","title":"The New One","version":"1","build":"cccccccccccccccccccc","size":100,"sha256":"00","pack":"a","index":"b","index_size":1,"index_sha256":"00","notes":"n"}]}"""))
        val a = app(Screen.TV) { all -> all + all.last().copy(id = "away", title = "The New One") }
        a.state { it.copy(updates = it.updates.copy(catalog = feed, available = listOf(GameUpdate(feed.entries.single(), null, 100)))) }; a.play(200)
        fun offered() = a.shell.home.pages.single { it.id == "away" }.buttons.first().what == HomeDo.DOWNLOAD
        assertTrue("it is only offered, nobody asked for it yet", offered()); assertEquals(emptyList<String>(), a.vm.uiState.value.updates.waiting)
        a.key(KEYCODE_BUTTON_Y); a.play(400); a.key(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_RIGHT, KEYCODE_BUTTON_A); a.play(400); assertEquals("add", a.top.name); a.save("shell_add")
        a.key(KEYCODE_BUTTON_A); a.play(400); assertEquals("catalog", a.top.name); a.still(); a.save("shell_catalog")
        a.key(KEYCODE_BUTTON_A); a.play(600); assertEquals("home" to "away", a.top.name to a.front); assertEquals(listOf("away"), a.vm.uiState.value.updates.waiting); a.still(); a.save("shell_waiting")
        // Not wanted any more.
        a.key(KEYCODE_BUTTON_START); a.play(200); assertEquals(listOf("about", "drop"), a.vm.sheets.top!!.rows.map { it.id })
        a.key(KEYCODE_DPAD_DOWN, KEYCODE_BUTTON_A); a.play(100); assertEquals("it asks once more", listOf("away"), a.vm.uiState.value.updates.waiting)
        a.key(KEYCODE_BUTTON_A); a.play(400); assertEquals(emptyList<String>(), a.vm.uiState.value.updates.waiting); assertTrue("offered again", offered())
    }

    /** What is new: the window comes by itself when somebody rests on Home, once, and never catches a press that was meant for the game. */
    @Test fun whatIsNew() {
        val feed = FeedClient.parseCatalog(JSONObject("""{"format":1,"serial":3,"games":[{"id":"lighthouse","kind":"game","title":"Lighthouse","version":"1.1","build":"cccccccccccccccccccc","size":100,"sha256":"00","pack":"a","index":"b","index_size":1,"index_sha256":"00",
            "notes":"- The lamp turns more smoothly.","version_code":2}]}"""))
        val a = app(Screen.TV)
        a.state { it.copy(newsWaiting = true, updates = it.updates.copy(running = null, progress = null, catalog = feed, available = listOf(GameUpdate(feed.entries.single(), it.allGames.first(), 45L shl 20)))) }
        a.play(1000); assertEquals("not at once", "home", a.top.name); a.play(900); assertEquals("news", a.top.name)
        a.key(KEYCODE_BUTTON_A); a.play(100); assertEquals("a press right then does nothing", "news" to null, a.top.name to a.vm.uiState.value.updates.running)
        a.still(); a.save("shell_news"); assertFalse(a.vm.uiState.value.newsWaiting)
        assertEquals("only the window can be heard", "", a.check().joinToString("\n"))
        a.key(KEYCODE_BUTTON_B); a.play(3000); assertEquals("once is enough", "home", a.top.name)
        // The sign in the corner opens it again.
        a.shell.home.corner.let { assertEquals("1", it.updates) }; a.shell.news(); a.play(300); assertEquals("news", a.top.name); a.key(KEYCODE_BUTTON_B); a.play(300)
        // Also from the settings, and from a game's options.
        a.vm.openMore("lighthouse"); a.play(200); assertTrue(a.vm.sheets.top!!.rows.map { it.id }.containsAll(listOf("update", "news")))
        a.key(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN, KEYCODE_BUTTON_A); a.play(300); assertEquals("news", a.top.name)
    }

    /** The switches for the look: the plain one for every game, and black. */
    @Test fun plainAndBlack() {
        val a = app(Screen.TV); assertEquals("lighthouse", a.shell.home.look.id)
        a.vm.updateSettings(a.vm.settings().copy(dress = false)); a.play(600); a.still(); assertEquals("px", a.shell.home.look.id); a.save("shell_plain")
        a.vm.updateSettings(a.vm.settings().copy(dress = true)); a.play(600); a.still(); assertEquals("lighthouse", a.shell.home.look.id)
        a.key(KEYCODE_DPAD_LEFT); a.play(600); a.still(); val dark = a.picture().getPixel(640, 60)
        a.vm.updateSettings(a.vm.settings().copy(oledPureBlack = true)); a.play(600); a.still(); val black = a.picture().getPixel(640, 60)
        assertTrue("${Integer.toHexString(dark)} and ${Integer.toHexString(black)}", dark != black && black and 0xFFFFFF == 0)
        a.key(KEYCODE_BUTTON_Y); a.play(500); a.still(); assertEquals("a page of the launcher", 0, a.picture().getPixel(20, 300) and 0xFFFFFF); a.save("shell_black")
    }

    /** A real keyboard types into the window for a number. */
    @Test fun aNumber() {
        val a = app(Screen.TV); var got = -1
        a.vm.sheets.open { Sheet("Frame rate", rows = listOf(SheetRow("custom", "Custom", number = NumberSpec(" FPS", 60, 30, 120, 5, { got = it })))) }
        a.play(100); a.key(KEYCODE_BUTTON_A); a.play(100); assertTrue(a.vm.sheets.counts)
        a.key(KEYCODE_7, KEYCODE_NUMPAD_5); a.play(50); a.key(KEYCODE_BUTTON_A); a.play(100); assertEquals(75, got)
    }

    /** A list over Home: it darkens the page, takes the buttons, and Back leaves everything as it was. */
    @Test fun aList() {
        val wrong = ArrayList<String>()
        for (screen in Screen.all) {
            val a = app(screen)
            a.key(KEYCODE_BUTTON_START); a.play(400)
            assertTrue("a list is open", a.vm.layers.any)
            a.key(KEYCODE_DPAD_DOWN); a.play(200)
            wrong += a.check(a.save("list_${screen.name}"), a.shell.home.look).map { "list_${screen.name}: $it" }
            assertEquals("Home stays where it is", "lighthouse" to 0, a.front to a.shell.home.item)
            a.key(KEYCODE_BUTTON_B); a.play(300)
            assertFalse("the list is gone", a.vm.layers.any); assertEquals("lighthouse", a.front)
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** An answer and an invite, at the upper right. */
    @Test fun whatComesIn() {
        val wrong = ArrayList<String>()
        for (screen in Screen.all) {
            val a = app(screen)
            a.vm.showBanner("Update stopped: no internet. Your download is kept.")
            a.vm.people.hails.update(listOf(Invite("wanderer", GameRef("lighthouse", "Lighthouse"), 1)))
            a.play(900)
            wrong += a.check(a.save("news_${screen.name}"), a.shell.home.look).map { "news_${screen.name}: $it" }
            // The answer to a press goes first, and the invite comes when it is gone.
            a.play(5600); assertNull(a.vm.uiState.value.statusBanner)
            wrong += a.check(a.save("news_${screen.name}_later"), a.shell.home.look).map { "news_${screen.name}_later: $it" }
            // A message that comes now pushes it down.
            a.vm.showBanner("Asked @somebody. They have to say yes."); a.play(400); wrong += a.check(a.save("news_${screen.name}_both"), a.shell.home.look).map { "news_${screen.name}_both: $it" }
            a.play(10_000); assertNull("an invite leaves by itself", a.vm.people.hails.showing.value)
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** A held button: a game every 150 ms, and it stops where it is let go. The shoulder keys at the bottom go further. */
    @Test fun aHeldButton() {
        val a = app(Screen.TV)
        fun steps(code: Int, ms: Long): Int { val seen = ArrayList<String?>(); a.down(code); var left = ms; while (left > 0) { a.play(16); left -= 16; if (seen.lastOrNull() != a.front) seen += a.front }; a.up(code); return seen.size }
        val far = steps(KEYCODE_DPAD_RIGHT, 1000)
        assertTrue("$far games in a second", far in 5..7)
        a.play(800); assertFalse(a.shell.home.moving)
        val front = a.front; a.play(500); assertEquals("it stands still afterwards", front, a.front)
        // A list that is open keeps the row where it is, however long somebody holds.
        a.key(KEYCODE_BUTTON_START); a.play(200); assertEquals("the page stays", 1, steps(KEYCODE_DPAD_RIGHT, 700)); assertEquals(front, a.front)
    }

    /** Only with the keys of a keyboard: G all games, Q options, Escape back, Enter chooses. Backspace goes back too. */
    @Test fun aKeyboard() {
        val a = app(Screen.TV)
        a.key(KEYCODE_G); assertEquals("library", a.top.name); a.key(KEYCODE_ESCAPE); a.play(300); assertEquals("home", a.top.name)
        a.key(KEYCODE_Q); assertTrue("Options", a.vm.layers.any); a.key(KEYCODE_ESCAPE); assertFalse(a.vm.layers.any)
        a.key(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN, KEYCODE_ENTER); assertEquals("settings", a.top.name)
        a.key(KEYCODE_ESCAPE); a.play(300); assertEquals("home", a.top.name)
        a.key(KEYCODE_G, KEYCODE_Q); assertTrue("the options of a cover", a.vm.layers.any)
    }

    /** Only with a finger, on a phone. */
    @Test fun aFinger() {
        val a = app(Screen.PHONE); val u = Screen.PHONE.units; val home = a.shell.home
        a.tap(1f, 1f); a.play(400)
        assertTrue("words instead of signs", a.vm.uiState.value.touchMode)
        fun row(n: Int): Pair<Float, Float> { val high = u.tall(80).toFloat(); return u.left + 200f to u.high - 80 - (home.page!!.buttons.count { it.cloud == null } - n - 0.5f) * high }
        fun words(what: String) = a.words(what)
        // A button, and the words that lead back.
        row(3).let { (x, y) -> a.tap(x, y) }; a.play(400); assertEquals("settings", a.top.name)
        words("Back").let { (x, y) -> a.tap(x, y) }; a.play(400); assertEquals("home", a.top.name)
        // The words at the lower right.
        words("Options").let { (x, y) -> a.tap(x, y) }; a.play(400); assertTrue(a.vm.layers.any); a.save("list_finger")
        words("Back").let { (x, y) -> a.tap(x, y) }; a.play(400); assertFalse(a.vm.layers.any)
        // A tap beside the list closes it, and presses nothing behind it.
        words("Options").let { (x, y) -> a.tap(x, y) }; a.play(400); row(3).let { (x, y) -> a.tap(x, y) }; a.play(400)
        assertFalse(a.vm.layers.any); assertEquals("home", a.top.name)
        words("All games").let { (x, y) -> a.tap(x, y) }; a.play(400); assertEquals("library", a.top.name); a.still(); a.save("library_finger")
        words("Back").let { (x, y) -> a.tap(x, y) }; a.play(400); assertEquals("home", a.top.name)
        // A push turns the page.
        a.push(u.wide * 0.7f, u.high * 0.4f, u.wide * 0.7f - 260); a.play(700); assertEquals("pack", a.front)
    }

    /** The title music, with Android's own player: it comes when somebody stays, and goes with every game, page and app that comes in front. */
    @Test fun theTitleMusic() {
        val all = ArrayList<ShadowMediaPlayer>(); val players = ArrayList<MediaPlayer>()
        ShadowMediaPlayer.setCreateListener { player, shadow -> players += player; all += shadow }
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(180_000, 0) }
        val a = app(Screen.TV)
        fun plays() = all.count { it.state == ShadowMediaPlayer.State.STARTED }
        a.play(1200); assertEquals("it began, although the settings came later than the first picture", 1, plays())
        assertTrue("it begins again as long as somebody stays", players.last().isLooping)
        assertTrue(all.last().dataSource.toString(), a.shell.home.look.skin.home.music.let { it != null && File(RuntimeEnvironment.getApplication().filesDir, "skins/lighthouse/dev/$it").exists() })
        a.key(KEYCODE_DPAD_RIGHT); a.play(2000); assertEquals("a game without music is silent", 0, plays())
        a.key(KEYCODE_DPAD_LEFT); a.play(2000); assertEquals(1, plays())
        a.vm.inFront = false; a.play(600); assertEquals("a game runs", 0, plays())
        a.vm.inFront = true; a.play(1200); assertEquals(1, plays())
        a.key(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN, KEYCODE_BUTTON_A); a.play(800); assertEquals("settings", a.top.name); assertEquals("its settings are still that game", 1, plays())
        a.key(KEYCODE_BUTTON_B); a.play(200); a.key(KEYCODE_BUTTON_Y); a.play(800); assertEquals("all games isn't", 0, plays())
        a.key(KEYCODE_BUTTON_B); a.play(1200); assertEquals(1, plays())
        a.vm.updateSettings(a.vm.settings().copy(titleMusic = false)); a.play(800); assertEquals("its switch", 0, plays())
        a.vm.updateSettings(a.vm.settings().copy(titleMusic = true)); a.play(1200); assertEquals(1, plays())
        a.vm.updateSettings(a.vm.settings().copy(uiSoundsEnabled = false)); a.play(800); assertEquals("the switch for all sounds", 0, plays())
        a.vm.updateSettings(a.vm.settings().copy(uiSoundsEnabled = true)); a.play(1200); assertEquals(1, plays())
    }
}
