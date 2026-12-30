// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.look

import android.view.KeyEvent.*
import com.paradox.launcher.gpack.GpackReader
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.ModEntry
import com.paradox.launcher.places.LinesPage
import com.paradox.launcher.places.OpenSource
import com.paradox.launcher.skin.Look
import com.paradox.launcher.update.SaveInfo
import java.io.File
import com.paradox.launcher.model.CreditsSource
import com.paradox.launcher.settings.SectionId
import org.json.JSONArray
import com.paradox.launcher.driver.Chip
import com.paradox.launcher.driver.DriverCatalog
import com.paradox.launcher.driver.DriverFinder
import com.paradox.launcher.driver.Tried
import com.paradox.launcher.hardware.GpuKind
import com.paradox.launcher.settings.driverSheet
import com.paradox.launcher.settings.finderSheet
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertFalse
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The settings with all their real words: every tab of a game and of the launcher, every line, and every list that opens. */
class SettingsLook : ShellLookBase() {
    /** A game that has everything a game can have here. */
    private fun rich(g: GameEntry): GameEntry {
        val port = JSONObject("""{"tuning":{"presets":[
            {"id":"best","label":"Best picture","min_gpu":95,"min_cpu":10,"settings":{"shadow":"2","render_scale":"1440","trees":"far"}},
            {"id":"good","label":"Balanced","min_gpu":1,"min_cpu":1,"settings":{"shadow":"1","render_scale":"1080","trees":"near"}}]},
            "settings":[
            {"key":"render_scale","label":"Resolution","group":"Picture","default":"1080","options":[{"value":"720","label":"720p"},{"value":"1080","label":"1080p"},{"value":"1440","label":"1440p"}]},
            {"key":"shadow","label":"Shadow quality","desc":"How sharp and how far away shadows are drawn. Off looks flat.","group":"Light","default":"0","options":[{"value":"0","label":"Off"},{"value":"1","label":"Low"},{"value":"2","label":"High"}]},
            {"key":"glow","label":"Glow of the lamp in the fog","desc":"The light spreads in fog and rain. It is most of what a winter night looks like, and it costs very little.","group":"Light","default":"1","options":[{"value":"0","label":"Off"},{"value":"1","label":"On"}]},
            {"key":"trees","label":"View distance","group":"World","default":"near","options":[{"value":"near","label":"Near"},{"value":"far","label":"Far, as in the original game"}]},
            {"key":"shake","label":"Camera shake","desc":"The picture moves when a wave hits the rocks.","group":"Camera","default":"1","options":[{"value":"0","label":"Off"},{"value":"1","label":"On"}]},
            {"key":"smaa","label":"Anti-aliasing","group":"Picture","default":"2","options":[{"value":"0","label":"Off"},{"value":"2","label":"2x"},{"value":"4","label":"4x"}]},
            {"key":"voice","label":"Voices","desc":"What people say.","group":"Sound","default":"1","options":[{"value":"0","label":"Off"},{"value":"1","label":"On"}]},
            {"key":"music","label":"Music volume","desc":"Only the music.","group":"Sound","default":"80","options":[{"value":"0","label":"Silent"},{"value":"40","label":"Quiet"},{"value":"80","label":"Normal"}]},
            {"key":"speed","label":"Game speed","group":"Game","default":"1","options":[{"value":"1","label":"Normal"},{"value":"2","label":"Fast"}]}]}""")
        fun mod(id: String, name: String, on: Boolean, vararg files: String) = ModEntry(id, name, "1.2", "Somebody with a name", "$id.zip", on, files.size, 7_400_000, files.toList())
        val disc = File(temp.root, "disc.bin").apply { writeBytes(ByteArray(4096)) }
        return g.copy(portSettings = GpackReader.readPortSettings(port), tuningPresets = GpackReader.readTuning(port), nativeWidth = 1920, nativeHeight = 1080,
            dataPackPath = disc.path, dataPackOld = true, requiresDisc = "The disc",
            mods = listOf(mod("a", "Warmer Lamps", true, "lamp.png", "fog.bin"), mod("b", "The Whole Harbour in the Colours of an Old Photograph", true, "lamp.png"), mod("c", "Quiet Gulls", false)))
    }

    private fun app(screen: Screen): Studio.App = app(screen) { all -> all.map { if (it.id == "lighthouse") rich(it) else it } }.also { a ->
        a.state { it.copy(saveInfo = mapOf("lighthouse" to SaveInfo(true, 5, 1_700_000_000_000)), controllerName = "Xbox Wireless Controller", controllerDescriptor = "pad", controllerConfirmed = false,
            // As they are called on a phone, not on this computer.
            settings = it.settings.copy(contentPaths = listOf("/storage/emulated/0/ParadoxGames", "/storage/emulated/0/Android/data/com.paradox.launcher/files/ports"), extraContentPaths = listOf("/storage/1A2B-3C4D/My games and other things"))) }
    }

    /** The ground of a chosen line comes in within a tenth of a second. Only what is still wrong after that counts. */
    private fun Studio.App.lasting(): List<String> = check(look = top.look).ifEmpty { return emptyList() }.let { play(120); check(look = top.look) }

    /** Each tab as it opens, then each line with its text, then each list. */
    private fun walk(a: Studio.App, screen: Screen, name: String): List<String> {
        val page = a.top as LinesPage
        val wrong = ArrayList<String>()
        for (t in page.tabs.indices) {
            if (t > 0) { a.key(KEYCODE_BUTTON_R1); a.play(260) }
            val tab = "${name}_${screen.name}_${page.section?.name?.lowercase()}"
            wrong += a.check(a.save(tab), a.top.look).map { "$tab: $it" }
            for (i in 0 until page.count) {
                page.choose(i); a.play(32)
                wrong += a.lasting().map { "${tab}_$i: $it" }
            }
        }
        return wrong
    }

    /** Every list of every tab, opened with the button. */
    private fun lists(a: Studio.App, screen: Screen, name: String): List<String> {
        val page = a.top as LinesPage
        val wrong = ArrayList<String>()
        for (t in page.tabs.indices) {
            page.flip(t); a.play(32)
            for (i in 0 until page.count) {
                page.choose(i); a.play(32)
                if (!page.opensList) continue
                a.key(KEYCODE_BUTTON_A); a.play(32)
                val list = a.vm.sheets.top ?: continue
                val what = "${name}_${screen.name}_${page.section?.name?.lowercase()}_list$i"
                wrong += a.check(if (i % 3 == 0) a.save(what) else a.picture(), if (list.house) Look.HOUSE else a.top.look).map { "$what: $it" }
                a.vm.sheets.closeAll(); a.play(32)
            }
        }
        return wrong
    }

    /** A modpack: its list lies where the launcher copies it to. [real]: a list made from a real one, only on the owner's computer. */
    private fun makers(screen: Screen): Studio.App {
        val real = System.getenv("PARADOX_CREDITS")?.let(::File)
        val from = CreditsSource("harbour.paradox", "b1", false, "mod", "mods", "The Lighthouse needs every one of its mods, so they are always on.")
        val a = app(screen) { all -> all.map { if (it.id == "lighthouse") rich(it).copy(credits = from, mods = emptyList()) else it } }
        val place = File(a.activity.filesDir, "credits/lighthouse/b1").apply { mkdirs() }
        if (real != null) real.listFiles()!!.forEach { it.copyTo(File(place, it.name), true) }
        else {
            val names = listOf("Cogs", "A Very Long Name for a Small Thing That Rings a Bell", "Ale & Beer", "Fog", "Nets")
            File(place, "list.json").writeText(JSONObject().put("v", 1).put("things", JSONArray(List(60) { i ->
                JSONObject().put("id", "m$i").put("name", listOf(1, 2, 0, 3, 4).map(names::get)[i / 12] + if (i % 12 == 0) "" else " $i").put("by", if (i % 7 == 3) "" else if (i % 5 == 0) "Benimatic, AtomicBlom, Drullkus, quadraxis, Tamaized" else "Ada")
                    .put("version", "1.$i").put("license", if (i % 2 == 0) "MIT" else "").put("link", if (i % 3 == 0) "" else "https://example.org/$i") })).toString())
        }
        a.shell.settings("lighthouse", SectionId.CREDITS)
        a.until("the makers are there") { a.vm.credits.of("lighthouse") != null }
        a.play(400); a.still()
        return a
    }

    /** The page of a real game, from its own port.json: PARADOX_PORT_JSON=<file>. Every line, every list, every shape. */
    @Test fun aRealGamesPage() {
        val real = System.getenv("PARADOX_PORT_JSON")?.let(::File); org.junit.Assume.assumeTrue(real != null)
        val port = JSONObject(real!!.readText()); val wrong = ArrayList<String>()
        for (screen in listOf(Screen.TV, Screen.PHONE, Screen.SQUARE)) {
            val a = app(screen) { all -> all.map { if (it.id == "lighthouse") it.copy(title = port.getString("title"), portSettings = GpackReader.readPortSettings(port), tuningPresets = GpackReader.readTuning(port), nativeWidth = 0, nativeHeight = 0) else it } }
            a.shell.settings("lighthouse"); a.play(400)
            wrong += walk(a, screen, "real"); wrong += lists(a, screen, "real")
        }
        assertEquals("", wrong.distinct().joinToString("\n"))
    }

    /** Everyone who made a part of it, with picture, name and maker, in the game's look. Nothing there can be switched. */
    @Test fun whoMadeAModpack() {
        val wrong = ArrayList<String>()
        for (screen in listOf(Screen.TV, Screen.PHONE, Screen.SQUARE)) {
            val a = makers(screen)
            val page = a.top as LinesPage
            assertEquals(SectionId.CREDITS, page.section)
            assertEquals(a.vm.credits.of("lighthouse")!!.all.size, page.count)
            assertEquals(listOf("Mods"), page.tabs.map { it.words }.filter { it.contains("ods") })
            for (i in 0 until 6) { page.choose(i); a.play(120); wrong += a.check(look = a.top.look).map { "${screen.name} $i: $it" } }
            page.choose(1); a.still(); a.save("makers_${screen.name}")
            // The triggers go from letter to letter, back first to the beginning of this one.
            fun first() = a.vm.credits.of("lighthouse")!!.all[page.at].name.first()
            val was = first()
            a.key(KEYCODE_BUTTON_R2); a.play(300); assertTrue(first() != was)
            val there = page.at
            page.choose(there + 3); a.key(KEYCODE_BUTTON_L2); a.play(60); assertEquals(there, page.at)
            a.key(KEYCODE_BUTTON_L2); a.play(60); assertEquals(was, first())
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** Whose work is inside the launcher: everyone is named, and every licence can be read to its end. */
    @Test fun whoseWorkIsInside() {
        val wrong = ArrayList<String>()
        for (screen in listOf(Screen.TV, Screen.PHONE, Screen.SQUARE)) {
            val a = app(screen); a.shell.launcher(SectionId.ABOUT); a.play(300); a.shell.sources(); a.play(300)
            val all = a.vm.sources.all
            assertEquals("sources", a.top.name)
            assertTrue(all.size > 50)
            assertEquals(emptyList<String>(), all.filter { it.by.isEmpty() || it.license.isEmpty() || a.vm.licence(it).length < 300 }.map { it.name })
            for (i in 0 until 6) { (a.top as OpenSource).choose(i); a.play(120); wrong += a.check(look = a.top.look).map { "${screen.name} $i: $it" } }
            a.still(); a.save("sources_${screen.name}")
            a.key(KEYCODE_BUTTON_A); a.play(300); assertEquals("text", a.top.name)
            wrong += a.check(a.save("sources_text_${screen.name}"), a.top.look).map { "${screen.name} text: $it" }
            a.key(KEYCODE_BUTTON_R2); a.play(300); wrong += a.check(look = a.top.look).map { "${screen.name} further: $it" }
            a.key(KEYCODE_BUTTON_B); a.play(300); assertEquals("sources", a.top.name)
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** The drivers of this device, and finding the best one: while it runs, and what it says at the end. */
    @Test fun theBestDriver() {
        val wrong = ArrayList<String>()
        for (screen in listOf(Screen.TV, Screen.PHONE, Screen.SQUARE)) {
            val a = app(screen)
            DriverCatalog.take(JSONObject(File("src/main/assets/drivers.json").readText()))
            val offered = DriverCatalog.forChip(Chip(GpuKind.ADRENO, "Adreno (TM) 650", "Nobody", 33, false))
            val wait = CompletableDeferred<Unit>()
            val f = DriverFinder(CoroutineScope(Dispatchers.Unconfined), { listOf(a.vm.resolvedGlobalDriver()) }, { offered }, { d, share -> share(0.4f); a.vm.resolvedGlobalDriver().copy(id = d.id, name = d.name, vendor = d.by, isStock = false) },
                { d, _ -> if (d.id == offered[2].id) wait.await(); if (d.id == offered[3].id) Tried(false, why = "crash") else if (d.id == offered[4].id) Tried(false, 90.0) else Tried(true, 100.0 + d.name.length, 90.0, grid = "102030") }, { })
            fun look(what: String) { a.play(250); a.still(); wrong += a.check(look = a.top.look).map { "${screen.name} $what: $it" }; if (screen == Screen.TV) a.save("driver_$what") }
            a.vm.sheets.open { driverSheet(a.vm) }; look("list"); a.vm.sheets.back()
            a.vm.sheets.open { finderSheet(a.vm, null, f) }; look("before")
            f.start(); assertTrue(f.running); look("runs")
            wait.complete(Unit); assertFalse(f.running); look("best")
            assertEquals(offered.maxByOrNull { if (it.id in listOf(offered[3].id, offered[4].id)) 0 else it.name.length }!!.id, f.best)
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    private fun game(screen: Screen) = app(screen).also { it.shell.settings("lighthouse"); it.play(400); assertEquals("settings", it.top.name) }
    private fun own(screen: Screen) = app(screen).also { it.shell.launcher(); it.play(400); assertEquals("launcher", it.top.name) }

    @Test fun aGameOnATelevision() = assertEquals("", walk(game(Screen.TV), Screen.TV, "set").joinToString("\n"))
    @Test fun aGameOnAPhone() = assertEquals("", game(Screen.PHONE).let { walk(it, Screen.PHONE, "set") + lists(it, Screen.PHONE, "set") }.joinToString("\n"))
    @Test fun aGameOnASquareScreen() = assertEquals("", game(Screen.SQUARE).let { walk(it, Screen.SQUARE, "set") + lists(it, Screen.SQUARE, "set") }.joinToString("\n"))
    @Test fun theLauncherOnATelevision() = assertEquals("", walk(own(Screen.TV), Screen.TV, "own").joinToString("\n"))
    @Test fun theLauncherOnAPhone() = assertEquals("", own(Screen.PHONE).let { walk(it, Screen.PHONE, "own") + lists(it, Screen.PHONE, "own") }.joinToString("\n"))
    @Test fun theLauncherOnASquareScreen() = assertEquals("", own(Screen.SQUARE).let { walk(it, Screen.SQUARE, "own") + lists(it, Screen.SQUARE, "own") }.joinToString("\n"))
}
