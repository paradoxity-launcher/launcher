// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import android.view.KeyEvent
import com.paradox.launcher.feel.Feel
import com.paradox.launcher.feel.Speaker
import com.paradox.launcher.feel.Tick
import com.paradox.launcher.gpack.GpackReader
import com.paradox.launcher.hardware.DeviceTier
import com.paradox.launcher.ingame.GameMenu
import com.paradox.launcher.ingame.GameMenuHost
import com.paradox.launcher.ingame.MenuStart
import com.paradox.launcher.ingame.QuickDo
import com.paradox.launcher.ingame.QuickPlace
import com.paradox.launcher.input.Layers
import com.paradox.launcher.keyboard.TextKind
import com.paradox.launcher.keyboard.TextRequest
import com.paradox.launcher.model.AchievementItem
import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.model.DisplayFit
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GameProfile
import com.paradox.launcher.model.GpackProfileKind
import com.paradox.launcher.model.GpuDriverEntry
import com.paradox.launcher.model.PowerProfile
import com.paradox.launcher.model.ProfileKeys
import com.paradox.launcher.model.TouchMode
import com.paradox.launcher.places.LinesPage
import com.paradox.launcher.play.PlayEvent
import com.paradox.launcher.play.PlayLog
import com.paradox.launcher.play.PlayStore
import com.paradox.launcher.runner.GameButtons
import com.paradox.launcher.runner.GameText
import com.paradox.launcher.runner.StartProblem
import com.paradox.launcher.settings.ActionRow
import com.paradox.launcher.settings.ChoiceRow
import com.paradox.launcher.settings.DeviceContext
import com.paradox.launcher.settings.GameTuner
import com.paradox.launcher.settings.Restart
import com.paradox.launcher.settings.SectionId
import com.paradox.launcher.settings.Tune
import com.paradox.launcher.settings.TuneContext
import com.paradox.launcher.settings.Tuned
import com.paradox.launcher.settings.tuningSections
import com.paradox.launcher.sheet.SheetController
import com.paradox.launcher.shell.Said
import com.paradox.launcher.skin.SignNames
import com.paradox.launcher.social.Being
import com.paradox.launcher.social.GameRef
import com.paradox.launcher.social.Invite
import com.paradox.launcher.social.NetworkService
import com.paradox.launcher.social.NoNetwork
import com.paradox.launcher.social.Person
import com.paradox.launcher.social.Social
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The menu over a running game: which button, which page, what a change needs, how to leave. */
class GameMenuTest {
    @get:Rule val tmp = TemporaryFolder()

    private val quiet = Feel(object : Speaker {
        override fun say(sound: String, left: Float, right: Float) = Unit
        override fun tick(how: Tick) = Unit
    })
    private class Net(first: Social) : NetworkService by NoNetwork() { override val state = MutableStateFlow(first) }
    private class Host : GameMenuHost {
        val kept = mutableListOf<Tune>(); val own = mutableListOf<Pair<String, String>>(); val done = mutableListOf<String>()
        var profile: GameProfile? = null
        override fun opened() { done += "open" }
        override fun closed() { done += "close" }
        override fun use(before: GameProfile, now: GameProfile) { profile = now }
        override fun useOwn(key: String, value: String) { own += key to value }
        override fun keep(change: Tune) { kept += change }
        override fun quit() { done += "quit" }
        override fun next(gameId: String, visit: String) { done += "next $gameId $visit".trim() }
        override var with = ""
        override var visit = false
        override var goHome: (() -> Unit)? = null
        override var behind = emptySet<String>()
        override fun moveTouch() { done += "touch" }
        override fun type(request: TextRequest, result: (String?) -> Unit) = result(null)
        override fun say(said: Said) { done += "said ${said.title}" }
        override var minutes = 0
        override var movesTouch = true
    }

    private val device = DeviceContext(DeviceTier.MID, 120, 8.0, "GPU", 1920, 1080)
    private val drivers = listOf(GpuDriverEntry("stock_vulkan", "System driver", "1", "", "", "", false, true), GpuDriverEntry("cat_a", "Turnip", "25", "", "", "", true))
    private val start = MenuStart(GameTuner(GameProfile(fpsCap = 90), device, 50, 40), TuneContext(device, drivers, ButtonGlyphStyle.XBOX), "System driver")
    private val json = JSONObject("""{"settings":[
        {"key":"shadow","label":"Shadow quality","group":"Light","default":"0","options":[{"value":"0","label":"Off"},{"value":"1","label":"Low"},{"value":"2","label":"High"}]},
        {"key":"volume","label":"Music","group":"Sound","default":"2","options":[{"value":"0","label":"Off"},{"value":"1","label":"Quiet"},{"value":"2","label":"Loud"}]}]}""")
    private val game = GameEntry("g", "Game", "", "", "", "a", "b", "", null, GpackProfileKind.LOSSLESS, 0, 0, 0, 0, 0, 0, "", "", 2026, 0, 0, false, false, 0, 0,
        portSettings = GpackReader.readPortSettings(json))
    private val mika = Person("mika", "FOX", Being.PLAYING, GameRef("o", "Other"), places = 3)
    private var clock = 0L

    private inner class Rig(social: Social = Social(), live: Set<String> = emptySet(), val won: MutableList<AchievementItem> = mutableListOf(), games: List<GameEntry> = emptyList()) {
        val host = Host(); val layers = Layers(); val net = Net(social)
        val sheets = SheetController(quiet, layers) { clock }
        val menu = GameMenu(game, MenuStart(start.tuner, start.context, start.defaultDriver, games), Tuned(start.tuner.defaults), live, { won }, net, quiet, layers, sheets, CoroutineScope(Dispatchers.Unconfined), host)
        val place get() = menu.places.top.name
        /** What the button under the cursor does. */
        val on get() = (menu.places.top as QuickPlace).let { it.all[it.at].what }
        fun buttons() = (menu.places.top as QuickPlace).all.map { it.words + it.note.ifEmpty { "" }.let { n -> if (n.isEmpty()) "" else " $n" } }
        fun goTo(what: QuickDo) { while (on != what) press(KeyEvent.KEYCODE_DPAD_DOWN); press(KeyEvent.KEYCODE_BUTTON_A) }
        fun press(vararg keys: Int) = keys.forEach { clock += 1000; layers.down(it); menu.release(it); layers.up(it) }
        fun row(id: String) = menu.sections().flatMap { it.rows }.first { it.id == id } as ChoiceRow
    }
    private val a = KeyEvent.KEYCODE_BUTTON_A; private val b = KeyEvent.KEYCODE_BUTTON_B; private val x = KeyEvent.KEYCODE_BUTTON_X; private val y = KeyEvent.KEYCODE_BUTTON_Y
    private val l1 = KeyEvent.KEYCODE_BUTTON_L1; private val r1 = KeyEvent.KEYCODE_BUTTON_R1
    private val down = KeyEvent.KEYCODE_DPAD_DOWN; private val up = KeyEvent.KEYCODE_DPAD_UP; private val right = KeyEvent.KEYCODE_DPAD_RIGHT

    // ---- the newest version --------------------------------------------------------------------

    /** An update that waits: friends stay in sight and can be written to, but nobody comes in, and there is no way to the update from here. */
    @Test fun anOldGameIsNotPlayedWithOthers() {
        val r = Rig(Social(open = true, friends = listOf(mika)), games = listOf(MenuStart.card("o", "Other")))
        r.menu.open(); r.host.behind = setOf("o")
        fun rows() = r.sheets.top!!.rows
        r.menu.multiplayer.person("mika")
        assertEquals("Update Other first.", rows().first { it.id == "join" }.text); assertFalse(rows().first { it.id == "join" }.enabled)
        assertTrue(rows().any { it.id == "message" }); assertFalse(rows().any { it.id == "update" })
        r.sheets.closeAll(); r.host.behind = setOf("something else")
        r.menu.multiplayer.person("mika"); assertTrue(rows().first { it.id == "join" }.enabled)
    }

    @Test fun theGameIsToldNothingAboutOtherGames() {
        val c = com.paradox.launcher.runner.LaunchConfig(behind = setOf("o", "launcher"), network = "here:443")
        assertEquals(c.behind, com.paradox.launcher.runner.LaunchConfig.fromJson(c.toJson()).behind)
        assertFalse(c.forGame().contains("launcher\""))
    }

    // ---- what the launcher hands over --------------------------------------------------------

    @Test fun nothingIsLostOnTheWay() {
        val g = game.copy(id = "o", title = "Other", coverImagePath = "/x.jpg", coverRatio = 0.7f, logoImagePath = "/sign.png")
        val from = MenuStart(GameTuner(GameProfile(fpsCap = 90, powerMode = PowerProfile.PERFORMANCE, displayFit = DisplayFit.STRETCH, touchMode = TouchMode.ON), device, 50, 40),
            TuneContext(device, drivers, ButtonGlyphStyle.NINTENDO), "Turnip", listOf(g), plain = true)
        val to = MenuStart.of(JSONObject(from.toJson().toString()))
        assertEquals(from.tuner.defaults.copy(gpuTurbo = to.tuner.defaults.gpuTurbo, adpfEnabled = to.tuner.defaults.adpfEnabled), to.tuner.defaults)
        assertEquals(from.tuner.device, to.tuner.device)
        assertEquals(50 to 40, to.tuner.gpuScore to to.tuner.cpuScore)
        assertEquals(ButtonGlyphStyle.NINTENDO, to.context.glyphStyle)
        assertEquals("Turnip", to.defaultDriver)
        assertTrue(to.plain)
        assertEquals(listOf("Other", "/x.jpg", "/sign.png"), to.games.single().let { listOf(it.title, it.coverImagePath, it.logoImagePath) })
        fun list(s: MenuStart) = tuningSections(game, Tuned(s.tuner.defaults), s.tuner, s.context, s.defaultDriver, {}).flatMap { it.rows }
            .map { r -> (r as ChoiceRow).let { listOf(it.id, it.label, it.desc, it.options.map { o -> o.label + o.text }, it.index) } }
        assertEquals("the same list in the game as in the launcher", list(from), list(to))
    }

    @Test fun withoutTheLaunchersFileTheMenuStillWorks() {
        val s = MenuStart.of(JSONObject())
        assertTrue(tuningSections(game, MenuStart.tunedOf(JSONObject(), s), s.tuner, s.context, s.defaultDriver, {}).isNotEmpty())
    }

    // ---- the few buttons ---------------------------------------------------------------------

    /** Always in the same order, and none that leads nowhere. */
    @Test fun aButtonIsThereWhenThereIsSomethingBehindIt() {
        assertEquals(listOf("Resume", "Friends", "Settings", "Leave game"), Rig().buttons())
        val r = Rig(Social(open = true, friends = listOf(mika), invites = listOf(Invite("mika", GameRef("o", "Other"), 1))), won = mutableListOf(AchievementItem("a", "A", "", 5)))
        assertEquals(listOf("Resume", "Friends 1", "Achievements", "Settings", "Leave game"), r.buttons())
        r.menu.tune(Tune.Set(ProfileKeys.SCALE, 0.5f))
        assertEquals("Leave or restart", r.buttons().last())
    }

    @Test fun itOpensOnTheWayBackAndOnceOnANewInvite() {
        val r = Rig(Social(open = true, friends = listOf(mika)))
        r.menu.open(); assertEquals(QuickDo.RESUME, r.on)
        r.goTo(QuickDo.SETTINGS); assertEquals("settings", r.place)
        r.menu.close(); r.menu.open(); assertEquals("always the same place, whatever was open last", "quick" to QuickDo.RESUME, r.place to r.on)
        r.menu.close()
        r.net.state.value = r.net.state.value.copy(invites = listOf(Invite("mika", GameRef("o", "Other"), 1)))
        r.menu.open(); assertEquals("the question itself, nothing to look for", listOf("come", "notnow"), r.sheets.top!!.rows.take(2).map { it.id })
        r.sheets.back(); assertEquals("quick" to QuickDo.TOGETHER, r.place to r.on)
        r.press(a); assertEquals("together", r.place)
        r.menu.close(); r.menu.open(); assertEquals("the same invite does not pull back", QuickDo.RESUME, r.on)
    }

    @Test fun backGoesOneStepAndStartLeavesFromAnywhere() {
        val r = Rig(won = mutableListOf(AchievementItem("a", "A", "", 5)))
        r.menu.open(); r.press(b); assertFalse(r.menu.open)
        r.menu.open(); r.goTo(QuickDo.GOALS); assertEquals("goals", r.place)
        r.press(b); assertTrue("first back to the buttons", r.menu.open); assertEquals("quick" to QuickDo.GOALS, r.place to r.on)
        r.press(b); assertFalse(r.menu.open)
        r.menu.open(); r.goTo(QuickDo.SETTINGS); r.press(down, KeyEvent.KEYCODE_BUTTON_START); assertFalse("Start leaves from anywhere", r.menu.open)
        r.menu.open(); r.press(a); assertFalse("the first button is the way back", r.menu.open)
        assertEquals(List(4) { listOf("open", "close") }.flatten(), r.host.done)
        assertFalse(r.layers.any)
    }

    /** X is only taken from a page while there is an invite to answer. */
    @Test fun anInviteThatStandsThereIsAnsweredUnderFriends() {
        val r = Rig(Social(open = true, friends = listOf(mika)))
        r.menu.open(); r.press(x); assertEquals("quick", r.place)
        r.menu.asked = true; r.press(x); assertEquals("together", r.place)
        r.press(x); assertEquals("asked again it is there already", "together", r.place)
    }

    @Test fun theButtonsThatOpenedItDoNothingInIt() {
        val r = Rig()
        r.layers.down(KeyEvent.KEYCODE_BUTTON_SELECT); r.layers.down(KeyEvent.KEYCODE_BUTTON_START)
        r.menu.open()
        assertTrue(r.layers.down(KeyEvent.KEYCODE_BUTTON_START)); assertTrue(r.menu.open)
        assertTrue(r.layers.up(KeyEvent.KEYCODE_BUTTON_SELECT)); assertTrue(r.layers.up(KeyEvent.KEYCODE_BUTTON_START))
        r.layers.down(b); assertFalse(r.menu.open)
        assertTrue("the game does not hear the button that closed it", r.layers.up(b))
        assertFalse(r.layers.down(b))
    }

    // ---- settings ----------------------------------------------------------------------------

    @Test fun someChangesWorkAtOnceTheRestWaits() {
        val r = Rig()
        r.menu.open()
        for (k in listOf(ProfileKeys.HUD, ProfileKeys.FIT, ProfileKeys.DEADZONE, ProfileKeys.LAYOUT, ProfileKeys.POWER, ProfileKeys.TOUCH)) {
            val row = (r.menu.sections().flatMap { it.rows }.firstOrNull { it.id == "set:$k" } ?: continue) as ChoiceRow
            assertNull("$k works at once", row.restart)
        }
        assertEquals(Restart.NEEDED, r.row("set:${ProfileKeys.SCALE}").restart)
        r.menu.tune(Tune.Set(ProfileKeys.HUD, true))
        assertTrue(r.host.profile!!.showPerfHud)
        assertTrue(r.menu.waiting().isEmpty())
        r.menu.tune(Tune.Set(ProfileKeys.SCALE, 0.5f))
        r.menu.tune(Tune.SetOwn("shadow", "2"))
        assertEquals(setOf("set:${ProfileKeys.SCALE}", "port:shadow"), r.menu.waiting())
        assertEquals(Restart.WAITING, r.row("port:shadow").restart)
        assertEquals(Restart.NEEDED, r.row("port:volume").restart)
        assertEquals("all of it goes to the launcher", 3, r.host.kept.size)
        r.menu.tune(Tune.SetOwn("shadow", "0")); r.menu.tune(Tune.Reset(ProfileKeys.SCALE))
        assertTrue("back to what runs: nothing waits", r.menu.waiting().isEmpty())
    }

    @Test fun aGameCanTakeItsOwnSettingsAtOnce() {
        val r = Rig(live = setOf("volume"))
        assertNull(r.row("port:volume").restart)
        r.menu.tune(Tune.SetOwn("volume", "1")); r.menu.tune(Tune.SetOwn("shadow", "1"))
        assertEquals(listOf("volume" to "1"), r.host.own)
        assertEquals(setOf("port:shadow"), r.menu.waiting())
        r.menu.tune(Tune.ResetAll)
        assertEquals("volume" to "2", r.host.own.last())
    }

    @Test fun aPresetWaitsAsOneRow() {
        val r = Rig()
        r.menu.tune(Tune.Quick("battery"))
        val ids = r.menu.waiting()
        if (ids.isNotEmpty()) assertTrue("preset" in ids)
        r.menu.tune(Tune.Quick(null)); assertTrue(r.menu.waiting().isEmpty())
    }

    @Test fun theLauncherEndsUpWithTheSameSettings() {
        val r = Rig()
        listOf(Tune.Set(ProfileKeys.SCALE, 0.75f), Tune.SetOwn("shadow", "2"), Tune.Set(ProfileKeys.TOUCH, "OFF"), Tune.Reset(ProfileKeys.SCALE)).forEach(r.menu::tune)
        val replayed = r.host.kept.map { Tune.of(JSONObject(it.toJson().toString()))!! }.fold(Tuned(start.tuner.defaults)) { t, c -> start.tuner.apply(game, t, c) }
        assertEquals(r.menu.at, replayed)
        assertEquals(TouchMode.OFF, replayed.profile.touchMode)
    }

    @Test fun oneButtonPutsALineBackAndOneShowsTheGameWhileItIsHeld() {
        val r = Rig(); r.menu.open(); r.goTo(QuickDo.SETTINGS)
        val page = r.menu.places.top as LinesPage
        val fps = "set:${ProfileKeys.FPS}"
        fun here() = (0 until page.count).indexOfFirst { page.keyOf(it) == fps }
        r.menu.tune(Tune.Set(ProfileKeys.FPS, 60))
        while (here() < 0) r.press(r1)
        page.choose(here())
        r.layers.down(y); assertTrue(page.peek)
        r.press(b); assertTrue("looking at the game, other buttons rest", r.menu.open && r.place == "settings")
        r.menu.release(y); r.layers.up(y)
        assertFalse(page.peek); assertEquals("looking changes nothing", 60, r.menu.at.profile.fpsCap)
        r.press(x); assertEquals(fps to 90, page.keyOf(page.at) to r.menu.at.profile.fpsCap)
    }

    @Test fun resetAllIsInTheListAndWorks() {
        val r = Rig(); r.menu.tune(Tune.Set(ProfileKeys.FPS, 60))
        val row = r.menu.sections().first { it.id == SectionId.ADVANCED }.rows.first { it.id == "reset" } as ActionRow
        assertTrue(row.enabled); row.run()
        assertEquals(0, r.menu.at.changes)
    }

    // ---- leaving -----------------------------------------------------------------------------

    @Test fun leavingAsksAndASecondPressRightAwayDoesNotCount() {
        val r = Rig(); r.host.minutes = 34; r.menu.open()
        while (r.on != QuickDo.LEAVE) r.press(down)
        r.layers.down(a); r.layers.up(a); r.layers.down(a); r.layers.up(a)
        assertEquals("34 minutes played", r.sheets.top!!.title); assertFalse("quit" in r.host.done)
        r.press(b); assertNull(r.sheets.top); assertTrue("back is no answer", r.menu.open)
        r.press(a, down, a); assertFalse("keep playing", r.menu.open); assertFalse("quit" in r.host.done)
        r.menu.open(); r.goTo(QuickDo.LEAVE); clock += 1000; r.press(a)
        assertEquals("quit", r.host.done.last())
    }

    /** What was earned in this session, three at most, and what comes next. Nothing secret. */
    @Test fun theEndSaysWhatWasEarnedAndWhatComesNext() {
        val won = mutableListOf(AchievementItem("old", "Old one", "", 5, unlockedAtMs = 1), AchievementItem("s", "Secret", "", 5, hidden = true), AchievementItem("n", "Next one", "Do it.", 5))
        val r = Rig(won = won); r.menu.open(); r.menu.askToLeave()
        assertEquals("1 minute played", r.sheets.top!!.title)
        assertEquals(listOf("Next: Next one. Do it."), r.sheets.top!!.lines.map { it.words })
        r.sheets.back(); won += (1..5).map { AchievementItem("$it", "Goal $it", "", 5, unlockedAtMs = 1) }
        r.menu.askToLeave()
        assertEquals(listOf("Goal 1: done", "Goal 2: done", "Goal 3: done", "And 2 more", "Next: Next one. Do it."), r.sheets.top!!.lines.map { it.words })
    }

    @Test fun aRestartAsksOnceMoreAndLaterChangesNothing() {
        val r = Rig(); r.menu.open()
        r.menu.askToLeave(); val again = r.sheets.top!!.rows.single { it.id == "again" }
        assertEquals("nothing waits for it", "", again.text); r.sheets.back()
        r.menu.tune(Tune.Set(ProfileKeys.SCALE, 0.5f)); r.menu.askToLeave()
        assertTrue(r.sheets.top!!.rows.single { it.id == "again" }.text.isNotEmpty())
        r.press(down, down, a); assertEquals("later", r.sheets.top!!.rows.first().id)
        r.press(a); assertEquals("one step back, not into the game", "again", r.sheets.top!!.rows.last().id)
        assertFalse(r.host.done.any { it.startsWith("next") })
        r.press(a, down, a); assertEquals("next g", r.host.done.last())
    }

    @Test fun theLauncherHearsWhatComesNextOnce() {
        val store = PlayStore(tmp.root)
        store.begin("g", 7, "b", "k", Tuned(GameProfile()))
        PlayLog(store.files.log("g", 7)).add(PlayEvent.Next("o", plain = true, at = 9, visit = "mika"))
        assertEquals(PlayEvent.Next("o", true, 9, "mika"), store.collect("g", alive = true).next)
        assertNull(store.collect("g", alive = false).next)
    }

    // ---- invites while playing ---------------------------------------------------------------

    @Test fun anInviteIsOnlyNews() {
        val r = Rig(Social(open = true, friends = listOf(mika), invites = listOf(Invite("old", GameRef("o", "Other"), 0))))
        assertNull("one that was there before is not news", r.menu.hails.showing.value)
        val new = Invite("mika", GameRef("o", "Other"), 5)
        r.net.state.value = r.net.state.value.let { it.copy(invites = it.invites + new) }
        assertEquals("mika" to "Open the menu to answer", r.menu.hails.showing.value!!.let { it.who to it.text })
        assertFalse(r.menu.open); assertFalse("no button goes to it", r.layers.down(a)); r.layers.up(a)
        r.net.state.value = r.net.state.value.copy(invites = emptyList()); assertNull("taken back", r.menu.hails.showing.value)
        r.net.state.value = r.net.state.value.copy(invites = listOf(new.copy(atMs = 6))); r.menu.open()
        assertNull("the menu shows it already", r.menu.hails.showing.value); assertEquals("@mika", r.sheets.top!!.title)
    }

    /** Somebody said yes to an invite. A game that runs is never closed for it, and says when they can come. */
    @Test fun aYesWhileAGameRuns() {
        val r = Rig(Social(open = true, friends = listOf(mika), coming = listOf(Invite("mika", GameRef("o", "Other"), 5))))
        assertEquals("@mika said yes" to "Other starts when you leave this game", r.menu.hails.showing.value!!.let { it.title to it.text })
        r.menu.hails.done(); r.net.state.value = r.net.state.value.copy(open = true, friends = listOf(mika, mika.copy(name = "zed"))); assertNull("once", r.menu.hails.showing.value)
        assertEquals(emptyList<String>(), r.host.done)
        r.net.state.value = r.net.state.value.let { it.copy(coming = it.coming + Invite("zed", r.menu.running, 9)) }
        assertEquals("@zed is coming" to "They join by themselves", r.menu.hails.showing.value!!.let { it.title to it.text })
    }

    @Test fun leavingSaysWhatItMeansForTheFriend() {
        val r = Rig(); r.menu.open(); r.host.with = "mika"
        r.menu.askToLeave(); assertTrue(r.sheets.top!!.text.contains("@mika")); r.sheets.back()
        r.host.visit = true; r.menu.askToLeave()
        assertEquals("a visitor can't restart the other one's game", listOf("leave", "stay"), r.sheets.top!!.rows.map { it.id })
        assertTrue(r.sheets.top!!.title.contains("@mika"))
        // A game that comes back by itself: leaving the friend and closing the game are two things.
        r.sheets.back(); r.host.goHome = { r.host.done += "home" }; r.menu.askToLeave(); clock += 1000
        assertEquals(listOf("leave", "stay", "quit"), r.sheets.top!!.rows.map { it.id }); r.sheets.tap(0)
        assertEquals("home", r.host.done.last())
    }

    @Test fun aGamesOwnButtonLeadsToTheFriends() {
        val r = Rig(Social(open = true, friends = listOf(mika)))
        r.menu.open(friends = true)
        assertTrue(r.menu.open); assertEquals("together", r.place); assertEquals("one press, one sound", 1, r.host.done.count { it == "open" })
    }

    @Test fun joiningFromAGameSaysThatItCloses() {
        val r = Rig(Social(open = true, friends = listOf(mika)), games = listOf(MenuStart.card("o", "Other")))
        r.menu.open(); r.menu.multiplayer.person("mika"); clock += 1000
        r.sheets.tap(r.sheets.top!!.rows.indexOfFirst { it.id == "join" })
        val s = r.sheets.top!!
        assertTrue(s.text, s.text.startsWith("Game will close"))
        assertEquals("stay", s.rows[s.start].id)
    }

    // ---- the game talks back (SDK v6) --------------------------------------------------------

    @Test fun aSettingChangedInTheGameIsKeptAndNeedsNoRestart() {
        val r = Rig()
        r.menu.reported("volume", "1")
        assertEquals(listOf<Tune>(Tune.SetOwn("volume", "1")), r.host.kept)
        assertTrue(r.menu.waiting().isEmpty()); assertTrue("the game has it already", r.host.own.isEmpty())
        r.menu.reported("volume", "1"); assertEquals("said twice, kept once", 1, r.host.kept.size)
        r.menu.tune(Tune.SetOwn("volume", "2")); assertEquals("back to the start's value is a change now", setOf("port:volume"), r.menu.waiting())
        for ((k, v) in listOf("volume" to "9", "volume" to "", "nothing" to "1", "shadow" to "NaN")) r.menu.reported(k, v)
        assertEquals("nonsense from a game is ignored", 2, r.host.kept.size)
    }

    @Test fun aLiveSettingGoesBothWays() {
        val r = Rig(live = setOf("volume"))
        r.menu.reported("volume", "0"); r.menu.tune(Tune.SetOwn("volume", "2"))
        assertEquals(listOf("volume" to "2"), r.host.own)
        assertTrue(r.menu.waiting().isEmpty())
    }

    @Test fun theTouchButtonsAreMovedOverTheGame() {
        val r = Rig()
        fun row() = r.menu.sections().first { it.id == SectionId.CONTROLS }.rows.filterIsInstance<ActionRow>().firstOrNull { it.id == "touch:move" }
        r.menu.open(); row()!!.run()
        assertEquals("the menu is out of the way first", listOf("open", "close", "touch"), r.host.done)
        r.menu.tune(Tune.Set(ProfileKeys.TOUCH, "OFF")); assertNull("no touch buttons, nothing to move", row())
        r.menu.tune(Tune.Set(ProfileKeys.TOUCH, "ON")); assertNotNull(row())
        r.host.movesTouch = false; assertNull("a game that brings none has none to move", row())
    }

    @Test fun buttonsAreNamedAsThePlayerSeesThem() {
        fun n(bits: Int, s: ButtonGlyphStyle, swapped: Boolean = false) = GameButtons.name(bits, s, swapped)
        assertEquals("A", n(0x1000, ButtonGlyphStyle.XBOX))
        assertEquals("Cross", n(0x1000, ButtonGlyphStyle.PLAYSTATION))
        assertEquals("B", n(0x1000, ButtonGlyphStyle.NINTENDO))
        assertEquals("the launcher swapped it, so confirm is the button on the right", "A", n(0x1000, ButtonGlyphStyle.NINTENDO, swapped = true))
        assertEquals("X", n(0x4000, ButtonGlyphStyle.NINTENDO, swapped = true))
        assertEquals("ZL", n(0x10000, ButtonGlyphStyle.NINTENDO))
        assertEquals("Up", n(1, ButtonGlyphStyle.XBOX)); assertEquals("D-pad", n(12, ButtonGlyphStyle.XBOX)); assertEquals("", n(0x400, ButtonGlyphStyle.XBOX))
        assertEquals("", n(0, ButtonGlyphStyle.XBOX)); assertNull(GameButtons.directions(0x1001))
    }

    /** The signs a game gets for its own texts are those of its look: every button has one, and what the launcher swapped is swapped here too. */
    @Test fun aGameGetsTheSignsOfItsLook() {
        fun s(bits: Int, s: ButtonGlyphStyle = ButtonGlyphStyle.XBOX, swapped: Boolean = false, shapes: Boolean = false) = GameButtons.sign(bits, s, swapped, shapes)
        assertEquals("x_BOTTOM", s(0x1000)); assertEquals("n_RIGHT", s(0x1000, ButtonGlyphStyle.NINTENDO, swapped = true)); assertEquals("n_BOTTOM", s(0x1000, ButtonGlyphStyle.NINTENDO))
        assertEquals("p_R2", s(0x20000, ButtonGlyphStyle.PLAYSTATION)); assertEquals("x_R3", s(0x80))
        assertEquals(listOf("UP", "DOWN", "LEFT", "RIGHT", "CROSS", "SIDE", "UPDOWN"), listOf(1, 2, 4, 8, 15, 12, 3).map { s(it) })
        assertEquals("n_START", s(0x10, ButtonGlyphStyle.NINTENDO)); assertEquals("what is printed on it", "START_SHAPE", s(0x10, ButtonGlyphStyle.NINTENDO, shapes = true))
        assertEquals("SELECT_SHAPE", s(0x20, shapes = true)); assertEquals("only those two", "x_L1", s(0x100, shapes = true))
        assertNull("two directions at once", s(5)); assertNull(s(0)); assertNull(s(0x400))
        val made = SignNames.all + SignNames.more
        for (style in ButtonGlyphStyle.entries) for (shapes in listOf(false, true)) for (bits in listOf(1, 2, 4, 8, 15, 0x10, 0x20, 0x40, 0x80, 0x100, 0x200, 0x1000, 0x2000, 0x4000, 0x8000, 0x10000, 0x20000))
            assertTrue("$style $bits", s(bits, style, shapes = shapes) in made)
    }

    @Test fun whatAGameAsksForIsMadeSafe() {
        val q = GameText.request(1, 0, "  Hero\nname ", "Al ex!", "", "")
        assertEquals("Heroname", q.title); assertEquals("Alex", q.text); assertEquals(32, q.max); assertEquals("Done", q.done); assertEquals(TextKind.NAME, q.kind)
        assertEquals(200, GameText.request(0, 99999, "", "", "", "").max); assertEquals("Text", GameText.request(0, 5, "", "", "", "").title)
        assertEquals("42", GameText.request(2, 5, "Age", "4a2", "", "").text)
    }

    @Test fun liveIsReadFromThePack() {
        val s = GpackReader.readPortSettings(JSONObject("""{"settings":[{"key":"a","live":true,"options":[{"value":"1"}]},{"key":"b","options":[{"value":"1"}]}]}"""))
        assertEquals(listOf(true, false), s.map { it.live })
    }

    // ---- words -------------------------------------------------------------------------------

    @Test fun aFailedStartIsSaidInPlainWords() {
        val all = listOf("ERROR: Another port session is still mounted", "ERROR: The launcher did not say whose games may run",
            "ERROR: Not started: this game's code was changed or is damaged, or storage is full. Get the original from Updates",
            "ERROR: A save directory is required to run ports", "Missing entry symbol: SDL_main", "missing file: /data/x", "native host not loaded")
        for (s in all) {
            val p = StartProblem.of(s)
            assertTrue(p.text, p.text.endsWith(".") && p.text.first().isUpperCase())
            for (w in listOf("port", "mount", "symbol", "native", "ERROR", "/data", "VFS")) assertFalse("$w in: ${p.text}", p.text.contains(w))
            assertNotNull(p.details)
        }
    }
}
