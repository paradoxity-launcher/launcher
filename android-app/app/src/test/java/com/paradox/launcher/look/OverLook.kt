// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.look

import android.content.Intent
import android.os.BatteryManager
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.content.res.ResourcesCompat
import com.paradox.launcher.R
import com.paradox.launcher.account.PlayerProfile
import com.paradox.launcher.feel.Feel
import com.paradox.launcher.feel.Speaker
import com.paradox.launcher.feel.Tick
import com.paradox.launcher.gpack.GpackReader
import com.paradox.launcher.hardware.DeviceTier
import com.paradox.launcher.ingame.Control
import com.paradox.launcher.ingame.GameMenu
import com.paradox.launcher.ingame.GameMenuHost
import com.paradox.launcher.ingame.Leaving
import com.paradox.launcher.ingame.MenuStart
import com.paradox.launcher.ingame.QuickDo
import com.paradox.launcher.ingame.QuickPlace
import com.paradox.launcher.ingame.Table
import com.paradox.launcher.input.Layers
import com.paradox.launcher.keyboard.KeyLayout
import com.paradox.launcher.keyboard.KeyboardController
import com.paradox.launcher.keyboard.KeyboardMemory
import com.paradox.launcher.keyboard.TextRequest
import com.paradox.launcher.model.AchievementItem
import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GameProfile
import com.paradox.launcher.model.GpackProfileKind
import com.paradox.launcher.model.GpuDriverEntry
import com.paradox.launcher.model.MultiplayerInfo
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.Hands
import com.paradox.launcher.parts.LocalHands
import com.paradox.launcher.play.Expect
import com.paradox.launcher.runner.OnlineView
import com.paradox.launcher.runner.OpenScreen
import com.paradox.launcher.runner.OverGame
import com.paradox.launcher.runner.OverGameView
import com.paradox.launcher.runner.PortTouchControls
import com.paradox.launcher.runner.PortTouchLayout
import com.paradox.launcher.runner.RawTouches
import com.paradox.launcher.runner.StartProblem
import com.paradox.launcher.runner.TouchEditor
import com.paradox.launcher.runner.TouchEditorScreen
import com.paradox.launcher.runner.TouchPlaces
import com.paradox.launcher.runner.TouchSkin
import com.paradox.launcher.runner.controlsFor
import com.paradox.launcher.runner.placed
import com.paradox.launcher.settings.DeviceContext
import com.paradox.launcher.settings.GameTuner
import com.paradox.launcher.settings.Tune
import com.paradox.launcher.settings.TuneContext
import com.paradox.launcher.settings.Tuned
import com.paradox.launcher.sheet.Sheet
import com.paradox.launcher.sheet.SheetController
import com.paradox.launcher.sheet.SheetRow
import com.paradox.launcher.shell.Said
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.Look
import com.paradox.launcher.skin.SignSet
import com.paradox.launcher.skin.SkinFolder
import com.paradox.launcher.social.Being
import com.paradox.launcher.social.GameRef
import com.paradox.launcher.social.Hailed
import com.paradox.launcher.social.Invite
import com.paradox.launcher.social.NetworkService
import com.paradox.launcher.social.NoNetwork
import com.paradox.launcher.social.Person
import com.paradox.launcher.social.Social
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.RuntimeEnvironment

/**
 * Everything the launcher draws over a running game. In the place of the game is the brightest picture there can be: whatever can be
 * read on that can be read on every game.
 */
class OverLook : PagesLookBase() {
    /** The longest line there can be over a game: a full battery that charges. */
    @Before fun charging() = @Suppress("DEPRECATION") RuntimeEnvironment.getApplication().sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED)
        .putExtra(BatteryManager.EXTRA_LEVEL, 100).putExtra(BatteryManager.EXTRA_SCALE, 100).putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_CHARGING))

    private class Net(first: Social) : NetworkService by NoNetwork() { override val state = MutableStateFlow(first) }

    /** Two seats at one device, and a friend can come to the second one. */
    private class Seats(override val seats: Int = 2) : Table {
        var guest: String? = null
        var second = false
        override fun controls() = listOf(Control(1, "Xbox Wireless Controller", 0)) + if (second) listOf(Control(2, "DualSense Wireless Controller", 1)) else emptyList()
        override fun taken(player: Int) = player == 0 || player == 1 && (second || guest != null)
        override fun give(control: Control, player: Int) = Unit
        override fun leave(player: Int) = Unit
        override fun away(player: Int) = guest.takeIf { player == 1 }
    }

    private companion object { const val Bright = 0xFFF4F1E6 }

    private val mika = Person("mika", "FOX", Being.PLAYING, GameRef("o", "Other"), places = 3)
    private val won = AchievementItem("a", "Keeper", "Climb to the top without a stop.", 20, unlockedAtMs = 1_700_000_000_000)
    private val next = AchievementItem("b", "Safe harbour", "Bring 12 boats home.", 20)

    private inner class Game(val screen: Screen, val look: Look = worn, social: Social = Social(open = true, friends = listOf(mika, Person("junis", "OWL", Being.ONLINE)))) : GameMenuHost {
        val done = ArrayList<String>()
        val sounds = ArrayList<String>()
        val feel = Feel(object : Speaker { override fun say(sound: String, left: Float, right: Float) { sounds += sound }; override fun tick(how: Tick) {} })
        val layers = Layers()
        val sheets = SheetController(feel, layers, SystemClock::uptimeMillis)
        val keys = KeyboardController(feel, object : KeyboardMemory { override var layout = KeyLayout.values().first(); override var place = 0.5f to 1f })
        val table = Seats()
        val net = Net(social)
        val goals = mutableListOf(next, AchievementItem("c", "First light", "Light the lamp for the first time.", 10))
        val over = OverGame("Lighthouse", feel, sheets, keys)
        private val device = DeviceContext(DeviceTier.MID, 120, 8.0, "GPU", 1920, 1080)
        private val start = MenuStart(GameTuner(GameProfile(fpsCap = 90), device, 50, 40), TuneContext(device, listOf(GpuDriverEntry("stock_vulkan", "System driver", "1", "", "", "", false, true)), ButtonGlyphStyle.XBOX), "System driver")
        private val game = GameEntry("lighthouse", "Lighthouse", "", "", "", "a", "b", "", null, GpackProfileKind.LOSSLESS, 0, 0, 0, 0, 0, 0, "", "", 2026, 0, 0, false, false, 0, 0,
            multiplayer = MultiplayerInfo(2, emptyList()), portSettings = GpackReader.readPortSettings(JSONObject("""{"settings":[{"key":"shadow","label":"Shadow quality","group":"Light","default":"0","options":[{"value":"0","label":"Off"},{"value":"1","label":"Low"}]}]}""")))
        val menu = GameMenu(game, start, Tuned(start.tuner.defaults), emptySet(), { goals }, net, feel, layers, sheets, CoroutineScope(Dispatchers.Unconfined), this,
            table, me = { PlayerProfile("robin", account = true) }, look = { over.look })
        override var with = ""
        override var visit = false
        override val minutes get() = 74
        override val speed get() = Expect(58, true)
        override fun opened() { done += "open" }
        override fun closed() { done += "close" }
        override fun use(before: GameProfile, now: GameProfile) = Unit
        override fun useOwn(key: String, value: String) = Unit
        override fun keep(change: Tune) = Unit
        override fun quit() { done += "quit" }
        override fun next(gameId: String, visit: String) { done += "next" }
        override fun moveTouch() { done += "touch" }
        override fun type(request: TextRequest, result: (String?) -> Unit) = result(null)
        override fun say(said: Said) { over.said = said }

        val shown: Studio.Shown
        init {
            over.look = look; over.menu = menu; over.playing = true; over.handle = screen.touch
            over.stop = { sheets.open { Leaving.stop(null, over.began, sheets::back) { done += "stop" } } }
            val hands = Hands(SignSet.XBOX, screen.touch)
            shown = Studio.show(screen) { Box(Modifier.fillMaxSize().background(Color(Bright))) { OverGameView(over, hands, calm = false) } }
        }
        fun press(vararg codes: Int) = codes.forEach { layers.down(it); shown.play(48); menu.release(it); layers.up(it); shown.play(48) }
        /** Opens the menu and the page behind one of its buttons. */
        fun page(what: QuickDo) { menu.open(); shown.play(260); while ((menu.places.top as QuickPlace).let { it.all[it.at].what } != what) press(KeyEvent.KEYCODE_DPAD_DOWN); press(KeyEvent.KEYCODE_BUTTON_A); shown.play(260); shown.settle() }
        fun look(name: String): List<String> { shown.play(320); shown.settle(); return "${name}_${screen.name}".let { n -> shown.check(shown.save(n), look).map { "$n: $it" } } }
    }

    private val worn by lazy {
        val reader = SkinFolder(File(temp.root, "letters"), requireNotNull(ResourcesCompat.getFont(RuntimeEnvironment.getApplication(), R.font.archivo_regular)))
        dressed.also { look -> look.walls = reader.walls(look) { it == look.skin.loading.back } }
    }

    private fun all(name: String, what: Game.() -> List<String>) = assertEquals("", Screen.all.flatMap { Game(it).what() }.joinToString("\n"))

    // ---- Before the first picture

    @Test fun loading() = all("loading") {
        over.playing = false; over.loads = { 0.4f }
        val wrong = look("over_loading").toMutableList()
        assertTrue("how to come to the menu later", shown.said(if (screen.touch) OverGame.Way.HANDLE.words else "Menu while you play"))
        shown.words("Back").let { (x, y) -> if (screen.touch) shown.tap(x, y) else over.stop() }
        wrong += look("over_stop")
        assertEquals("Stop loading?", sheets.top?.title)
        // The game is ready before the answer: the question goes by itself, and the picture fades.
        sheets.closeAll(); over.playing = true; shown.play(320)
        assertFalse(shown.said("Back"))
        wrong
    }

    @Test fun joining() = all("joining") {
        over.playing = false; over.online = OnlineView(with = "mika", visit = true, cover = "Getting the game ready", percent = 42); over.loads = { 0.42f }
        look("over_joining").also { assertTrue(shown.said("Joining @mika")) }
    }

    // ---- While somebody plays

    @Test fun newsOverTheGame() = all("news") {
        over.counter = true; over.fps = 60
        val wrong = look("over_playing").toMutableList()
        assertTrue(shown.said("60"))
        // A game with something in that corner names a free place, or says that there is none.
        over.speed = PortTouchLayout.parse("""{"speed":{"x":136,"y":44},"own":true}""")?.speed; shown.play(100)
        shown.words("60").let { (x, y) -> assertTrue("right of 136 dp: $x", x > 136 / screen.units.scale); assertEquals(44 / screen.units.scale, y, 2f) }
        over.speed = PortTouchLayout.parse("""{"speed":false,"own":true}""")?.speed; shown.play(100)
        assertFalse(shown.said("60")); over.speed = null
        menu.hails.say(Hailed(seat = 1, title = "Player 2 is in", text = "DualSense Wireless Controller"))
        wrong += look("over_seat")
        assertFalse("the counter makes room", shown.said("60"))
        menu.hails.clear(); shown.play(400)
        net.state.value = net.state.value.copy(invites = listOf(Invite("mika", GameRef("o", "The Long Voyage"), 5)))
        shown.play(600)
        wrong += look("over_invite")
        assertTrue(shown.said("Open the menu to answer"))
        net.state.value = net.state.value.copy(invites = emptyList()); shown.play(400)
        over.said = Said("The controller is gone", "Connect it again to go on.")
        wrong += look("over_said")
        over.said = null; over.online = OnlineView(with = "mika", line = "@mika is choosing", later = true); shown.play(1_500)
        assertFalse("most hosts go on at once", shown.said("@mika is choosing")); shown.play(3_000); assertTrue(shown.said("@mika is choosing"))
        over.online = OnlineView(with = "mika", line = "@mika is in a menu"); shown.play(300)
        wrong += look("over_line")
        wrong
    }

    @Test fun theHandleOpensTheMenu() {
        val g = Game(Screen.PHONE)
        val u = g.screen.units
        g.shown.tap(u.wide - 20f, u.high / 2f); assertTrue(g.menu.open)
        g.menu.close(); g.shown.play(300)
        g.over.handle = false; g.shown.play(32); g.shown.tap(u.wide - 20f, u.high / 2f); assertFalse("a game with its own button for it needs no handle", g.menu.open)
    }

    // ---- The menu

    @Test fun theMenu() = all("menu") {
        menu.open()
        val wrong = look("over_menu").toMutableList()
        assertTrue(shown.said("Resume") && shown.said("Play together"))
        if (screen.touch) { val (x, y) = shown.words("Settings"); shown.tap(x, y); assertEquals("settings", menu.places.top.name); menu.act(Act.BACK) }
        net.state.value = net.state.value.copy(invites = listOf(Invite("mika", GameRef("o", "The Long Voyage"), 5)))
        menu.tune(Tune.SetOwn("shadow", "1"))
        wrong += look("over_menu_invite")
        assertTrue(shown.said("Leave or restart") && shown.said("Some changes need a restart"))
        // Opened after an invite, the question stands there at once.
        menu.close(); net.state.value = net.state.value.copy(takes = true); menu.open()
        wrong += look("over_menu_question")
        assertTrue(shown.said("Accept") && shown.said("Not now")); sheets.back(); assertTrue(menu.open)
        wrong
    }

    @Test fun itsPages() = all("pages") {
        page(QuickDo.SETTINGS)
        val wrong = look("over_settings").toMutableList()
        layers.down(KeyEvent.KEYCODE_BUTTON_Y); shown.play(200)
        val seen = shown.save("over_peek_${screen.name}")
        for ((x, y) in listOf(0.1f to 0.1f, 0.3f to 0.4f, 0.8f to 0.4f, 0.05f to 0.95f)) assertEquals("only the words at the bottom stay", Bright.toInt(), seen.getPixel((seen.width * x).toInt(), (seen.height * y).toInt()))
        assertTrue("and they stay where they were", seen.getPixel(seen.width - 4, seen.height - 4) != Bright.toInt())
        menu.release(KeyEvent.KEYCODE_BUTTON_Y); layers.up(KeyEvent.KEYCODE_BUTTON_Y); menu.close(); shown.play(300)
        page(QuickDo.TOGETHER); wrong += look("over_together")
        menu.close(); shown.play(300)
        table.guest = "mika"; with = "mika"; menu.look(); page(QuickDo.TOGETHER); wrong += look("over_guest")
        menu.close(); shown.play(300)
        page(QuickDo.GOALS); wrong += look("over_goals")
        wrong
    }

    // ---- Questions

    @Test fun leaving() = all("leaving") {
        goals += won; goals += won.copy(id = "d", title = "Safe harbour"); with = "mika"
        menu.open(); shown.play(260); menu.askToLeave()
        val wrong = look("over_leave").toMutableList()
        sheets.back(); menu.askToRestart(); wrong += look("over_restart")
        sheets.closeAll(); visit = true; menu.askToLeave(); wrong += look("over_visit")
        wrong
    }

    @Test fun itDidNotWork() = all("failed") {
        over.playing = false
        sheets.open { Leaving.failed("Lighthouse", StartProblem.of("ERROR: Not started: this game's code was changed or is damaged, or storage is full. Get the original from Updates").text, {}, {}, {}, listOf("Java: SIGSEGV (0xb) in C [libdriver.so+0x1f3a] vkQueueSubmit+0x10, thread \"Render thread\"", "Android: native-crash 11, used by the system itself",
            "Last step: Loading the wheels (wheels)", "Memory: 11.3 GB, 3.1 GB free at the start, 5.8 GB used by the game",
            "Lighthouse 1.4, Quality, view_preset high", "Maker Model, Android 15, Chip, 16 KB pages, launcher 9.9.9")) }
        val wrong = look("over_failed").toMutableList()
        sheets.closeAll(); sheets.open { Leaving.out("mika", "The connection was lost.", {}, {}) }
        wrong += look("over_out")
        over.playing = true; sheets.closeAll(); sheets.open { Leaving.wentOn("Tower 9: Keeper of the Sea", "yesterday at 22:41", {}, {}) }
        wrong += look("over_went_on")
        // Two saves, as it stands over a game's page: wide letters must leave room for both times.
        sheets.closeAll(); sheets.open { Sheet("Which save counts?", "This device and the cloud each went on in Tower 9: Keeper of the Sea.", listOf(
            SheetRow("theirs", "The cloud", "The newer one, 3 h 20 min in all. The other one stays under Earlier versions.", value = "Yesterday, 22:41") {},
            SheetRow("mine", "This device", value = "Dec 20, 18:00") {}, SheetRow("later", "Play without deciding") {}), question = true) }
        wrong += look("over_which")
        wrong
    }

    /** Something in the game takes long, like opening a world: the same picture again, and what is loading in the game's own words. */
    @Test fun aLongLoad() {
        val wrong = ArrayList<String>()
        for (screen in Screen.all) {
            val g = Game(screen, worn); g.over.began = true; g.over.words = "Opening your world"; g.over.loads = { 0.62f }; g.over.playing = false
            wrong += g.look("over_load")
            assertTrue("it says what loads", g.shown.said("Opening your world"))
            assertFalse("nobody plays, so there is no speed", g.shown.said("60"))
            g.over.stop(); wrong += g.look("over_load_stop"); g.sheets.closeAll()
            g.over.playing = true; g.shown.play(400); assertFalse("it goes when the game says so", g.shown.said("Opening your world"))
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** A game without a look of its own gets the launcher's. */
    @Test fun inTheLaunchersOwnLook() {
        val g = Game(Screen.PHONE, Look.HOUSE); g.over.playing = false; g.over.loads = { 0.4f }
        val wrong = g.look("over_house_loading").toMutableList()
        g.over.playing = true; g.menu.open(); wrong += g.look("over_house_menu")
        g.menu.askToLeave(); wrong += g.look("over_house_leave")
        assertEquals("", wrong.joinToString("\n"))
    }

    // ---- What the game brings itself, in dp

    private fun pad(w: Float, h: Float) = requireNotNull(PortTouchLayout.parse("""{"stick":{"x":20,"y":${h - 150},"w":130},"controls":[
        {"x":${w - 90},"y":${h - 90},"w":70,"h":70,"bits":4096,"label":"Jump"},{"x":${w - 170},"y":${h - 90},"w":70,"h":70,"bits":16384,"label":"Hit"},
        {"x":${w / 2 - 30},"y":${h * 0.3f},"w":60,"h":48,"label":"Menu","guide":true}]}"""))

    /** The bar never lies on the button that is chosen, and what is hidden can still be found. */
    @Test fun movingTheTouchButtons() {
        val wrong = ArrayList<String>()
        for (screen in Screen.all) {
            val (w, h) = screen.wide.toFloat() to screen.high.toFloat()
            val own = pad(w, h)
            var stays = 0
            var kept: TouchPlaces? = null
            val editor = TouchEditor(Feel(object : Speaker { override fun say(sound: String, left: Float, right: Float) = Unit; override fun tick(how: Tick) = Unit }), { stays++ }) { kept = it }
            editor.open(own.controlsFor(w, h), w, h, TouchPlaces())
            val shown = Studio.show(screen) {
                Box(Modifier.fillMaxSize().background(Color(Bright))) {
                    TouchEditorScreen(editor, Hands(SignSet.XBOX, screen.touch), calm = false, dressed) { PortTouchControls(own.placed(it, w, h, all = true), null, true, false, {}, { _, _ -> }, { _, _ -> }, {}) }
                }
            }
            // Words of the game itself are its own business. The bar may lie on its buttons, only never on the chosen one.
            fun look(name: String) = "${name}_${screen.name}".let { n -> shown.check(shown.save(n), dressed).filterNot { "\"Jump\"" in it || "\"Hit\"" in it || "\"Menu\"" in it && ("small letters" in it || name == "move") }.map { "$n: $it" } }
            editor.hide(); shown.play(300); wrong += look("move")
            editor.pick(editor.state.value!!.controls.first { it.menu }.key); shown.play(300)
            wrong += look("move_menu"); editor.hide(); assertEquals(1, stays)
            if (screen.touch) { shown.words("Done").let { (x, y) -> shown.tap(x, y) }; assertEquals(1, kept!!.of.size); assertNull(editor.state.value) }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** A game that reads the fingers itself: it gets those on the open screen until they lift, and never one that began on a button. */
    @Test fun theOpenScreen() {
        val screen = Screen.PHONE
        val (w, h) = screen.wide.toFloat() to screen.high.toFloat()
        val got = ArrayList<String>()
        fun heard(vararg lines: String) { assertEquals(lines.toList(), got.toList()); got.clear() }
        val raw = RawTouches { finger, what, x, y, _ -> got += "$finger $what ${x.roundToInt()} ${y.roundToInt()}" }
        var there by mutableStateOf(true)
        var own by mutableStateOf(pad(w, h))
        var skin by mutableStateOf<TouchSkin?>(null)
        var held = 0
        var guide = 0
        val shown = Studio.show(screen) {
            Box(Modifier.fillMaxSize()) { if (there) OpenScreen(raw); PortTouchControls(own, skin, true, false, { held = it }, { _, _ -> }, { _, _ -> }, { guide++ }) }
        }
        fun finger(what: Int, x: Float, y: Float) { val k = screen.units.scale; shown.finger(what, x / k, y / k); shown.play(32) }
        val (jx, jy) = w - 55 to h - 55
        finger(MotionEvent.ACTION_DOWN, 300f, 90f); finger(MotionEvent.ACTION_UP, 300f, 90f); heard("0 1 300 90", "0 3 300 90")
        finger(MotionEvent.ACTION_DOWN, jx, jy); assertEquals(4096, held); finger(MotionEvent.ACTION_MOVE, 300f, 90f); finger(MotionEvent.ACTION_UP, 300f, 90f); heard(); assertEquals(0, held)
        // A finger beside a button is the game's, however small the button is. The launcher's own one is only 36 dp.
        val before = own
        own = PortTouchLayout.parse("""{"touch":true,"controls":[{"x":200,"y":60,"w":36,"h":36,"guide":true,"label":"Menu"}]}""")!!; shown.play(64)
        for ((x, y) in listOf(197f to 78f, 239f to 78f, 218f to 57f, 218f to 99f)) { finger(MotionEvent.ACTION_DOWN, x, y); finger(MotionEvent.ACTION_UP, x, y); heard("0 1 ${x.roundToInt()} ${y.roundToInt()}", "0 3 ${x.roundToInt()} ${y.roundToInt()}") }
        // A round one has no corners, whatever box it stands in. (218, 78) is its middle, (204, 64) lies in the box but not on the picture.
        val art = java.io.File.createTempFile("round", ".png")
        android.graphics.Bitmap.createBitmap(100, 100, android.graphics.Bitmap.Config.ARGB_8888).let { b ->
            android.graphics.Canvas(b).drawCircle(50f, 50f, 50f, android.graphics.Paint().apply { color = -1; isAntiAlias = true })
            art.outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
        skin = TouchSkin.load("""{"scale":1,"margin":0,"pictures":{"disc":[0,0,100,100]}}""") { art.readBytes() }!!
        own = PortTouchLayout.parse("""{"touch":true,"controls":[{"x":200,"y":60,"w":36,"h":36,"bits":4096,"picture":"disc"}]}""")!!; shown.play(64)
        finger(MotionEvent.ACTION_DOWN, 218f, 78f); assertEquals(4096, held); finger(MotionEvent.ACTION_UP, 218f, 78f); assertEquals(0, held); heard()
        finger(MotionEvent.ACTION_DOWN, 203f, 63f); assertEquals(0, held); finger(MotionEvent.ACTION_UP, 203f, 63f); heard("0 1 203 63", "0 3 203 63")
        own = before; skin = null; shown.play(64); assertEquals(0, guide)
        // It began on the open screen: over a button and with other buttons it is still the game's.
        finger(MotionEvent.ACTION_DOWN, 300f, 90f); finger(MotionEvent.ACTION_MOVE, jx, jy); assertEquals(0, held)
        own = own.copy(controls = own.controls.take(1)); shown.play(64)
        finger(MotionEvent.ACTION_MOVE, 310f, 95f); finger(MotionEvent.ACTION_UP, 310f, 95f)
        heard("0 1 300 90", "0 2 ${jx.roundToInt()} ${jy.roundToInt()}", "0 2 310 95", "0 3 310 95")
        // Android takes it away. And the menu opens.
        finger(MotionEvent.ACTION_DOWN, 300f, 90f); finger(MotionEvent.ACTION_CANCEL, 300f, 90f); heard("0 1 300 90", "0 4 300 90")
        finger(MotionEvent.ACTION_DOWN, 300f, 90f); there = false; shown.play(64); there = true; shown.play(64)
        finger(MotionEvent.ACTION_MOVE, 320f, 90f); finger(MotionEvent.ACTION_UP, 320f, 90f); heard("0 1 300 90", "0 4 300 90")
    }

    @Test fun aPageAndALineOfTheGame() {
        val page = """"page":{"title":"How to play","tabs":[{"label":"Touch","bits":1},{"label":"Controller","bits":2}],"done":{"label":"Done","bits":4096},"focus":1,"footer":"All of this can be read again in the game's own menu.",
            "sections":[{"title":"Moving","rows":[{"title":"Walk","text":"Push the stick at the left.","pad_text":"Left stick."},{"title":"Jump","text":"Press Jump. In the air, press it once more to reach the ledges above the rocks."}]},
            {"title":"The lamp","rows":[{"title":"Light it","text":"Hold Hit next to it."},{"title":"Turn it","text":"Move a finger to the side."}]}]}"""
        val wrong = ArrayList<String>()
        for (screen in Screen.all) for ((name, json) in listOf("page" to "{$page}", "cue" to """{"cue":{"x":${screen.wide * 0.1f},"y":${screen.high * 0.1f},"w":${screen.wide * 0.8f},"h":80,"text":"Tap fast to hold the door"}}""")) {
            val layout = requireNotNull(PortTouchLayout.parse(json))
            val shown = Studio.show(screen) {
                Box(Modifier.fillMaxSize().background(Color(Bright))) {
                    CompositionLocalProvider(LocalSkin provides worn, LocalHands provides Hands(SignSet.XBOX, screen.touch)) { PortTouchControls(layout, null, screen.touch, false, {}, { _, _ -> }, { _, _ -> }, {}) }
                }
            }
            shown.play(200); wrong += "game_${name}_${screen.name}".let { n -> shown.check(shown.save(n), worn).map { "$n: $it" } }
        }
        assertEquals("", wrong.joinToString("\n"))
    }
}
