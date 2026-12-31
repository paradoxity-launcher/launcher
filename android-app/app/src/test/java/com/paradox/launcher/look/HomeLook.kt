// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.look

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.content.res.ResourcesCompat
import com.paradox.launcher.ParadoxUiState
import com.paradox.launcher.R
import com.paradox.launcher.account.PlayerProfile
import com.paradox.launcher.feel.Feel
import com.paradox.launcher.feel.Speaker
import com.paradox.launcher.feel.Tick
import com.paradox.launcher.home.CornerInfo
import com.paradox.launcher.home.HomeArt
import com.paradox.launcher.home.HomeDo
import com.paradox.launcher.home.HomeLine
import com.paradox.launcher.home.HomePage
import com.paradox.launcher.home.HomePages
import com.paradox.launcher.home.HomePlace
import com.paradox.launcher.home.HomeWork
import com.paradox.launcher.model.AchievementItem
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GpackProfileKind
import com.paradox.launcher.model.LookSource
import com.paradox.launcher.model.MultiplayerInfo
import com.paradox.launcher.parts.Act
import com.paradox.launcher.shell.LocalCalm
import com.paradox.launcher.shell.Stage
import com.paradox.launcher.skin.Look
import com.paradox.launcher.skin.SkinFolder
import com.paradox.launcher.update.UpdatePhase
import com.paradox.launcher.update.UpdateProgress
import com.paradox.launcher.update.UpdatesState
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Home with games of our own: one that brings a look, and four that lack something. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
abstract class HomeLookBase {
    @get:Rule val temp = TemporaryFolder()
    protected val sample = File("../../tools/skin/samples/lighthouse")
    private val look by lazy { requireNotNull(SkinFolder(File(temp.root, "letters"), requireNotNull(ResourcesCompat.getFont(RuntimeEnvironment.getApplication(), R.font.archivo_regular))).read("lighthouse", sample)) }

    private fun game(id: String, title: String, back: String? = null, cover: String? = null, logo: String? = null) =
        GameEntry(id, title, "", "", "", "a", "b", "", "$id.paradox", GpackProfileKind.LOSSLESS, 0, 432L shl 20, 0, 0, 0, 0, "", "", 2026, 0, 0, false, false, 0, 0,
            fanartImagePath = back?.let { File(sample, it).path }, coverImagePath = cover?.let { File(sample, it).path }, logoImagePath = logo?.let { File(sample, it).path })

    private val goals = listOf(AchievementItem("a", "First light", "Light the lamp for the first time.", 5, unlockedAtMs = 1), AchievementItem("b", "Keeper", "Stay awake for a whole night.", 5), AchievementItem("c", "Storm", "", 5))
    protected val state = ParadoxUiState(
        allGames = listOf(
            game("lighthouse", "Lighthouse").copy(playtimeMinutes = 125, lastPlayedEpochMs = 50, multiplayer = MultiplayerInfo(4, emptyList()), achievements = goals),
            game("pack", "A Pack with its own Pictures", back = "play.webp", logo = "logo.webp").copy(playtimeMinutes = 12, lastPlayedEpochMs = 40, achievements = goals),
            game("cover", "Only a Cover", cover = "goals.webp").copy(lastPlayedEpochMs = 30),
            game("nothing", "The Extraordinarily Long Name of a Game Nobody Drew Anything for").copy(lastPlayedEpochMs = 20),
            game("loading", "Still on its Way").copy(remote = true, archivePath = null, entryLib = "", entrySymbol = "", lastPlayedEpochMs = 10)
        ),
        updates = UpdatesState(running = "loading", progress = UpdateProgress(UpdatePhase.DOWNLOADING, 173L shl 20, 412L shl 20, 8L shl 20))
    )

    protected class Work : HomeWork {
        val asked = ArrayList<String>()
        override fun does(what: HomeDo, id: String) { asked += "$what $id" }
        override fun options(id: String) { asked += "options $id" }
        override fun allGames() { asked += "all games" }
        override fun friends() { asked += "friends" }
        override fun me() { asked += "me" }
        override fun updates() { asked += "updates" }
        override fun turned() { asked += "turned" }
    }
    protected val work = Work()
    protected val heard = ArrayList<String>()
    protected val feel = Feel(object : Speaker { override fun say(sound: String, left: Float, right: Float) { heard += sound }; override fun tick(how: Tick) {} })

    protected fun home(pages: List<HomePage> = HomePages.of(state), turned: Boolean = false) =
        HomePlace(work, feel, HomeArt(RuntimeEnvironment.getApplication(), CoroutineScope(SupervisorJob() + Dispatchers.Main), Dispatchers.Main), { if (it.id == "lighthouse") look else Look.HOUSE }, turned).also {
            it.show(pages); it.corner = CornerInfo(PlayerProfile("Marina", account = true), 2, "42\u00a0%", 79, false)
        }

    /** Without the first lines: there is a clock in them. */
    protected fun Bitmap.below(y: Int): Bitmap = Bitmap.createBitmap(this, 0, y, width, height - y)

    protected fun show(home: HomePlace, screen: Screen, calm: Boolean = false) = Studio.show(screen) { Stage(touch = screen.touch) { CompositionLocalProvider(LocalCalm provides calm) { home.Draw() } } }.also { it.pass(1200) }

}

class HomeLook : HomeLookBase() {
    /** What somebody sees who has just got the launcher: the games of the list, one that comes soon, and nothing on the device. No game has a picture yet. */
    @Test fun theFirstStart() {
        val wrong = ArrayList<String>()
        val away = state.allGames.last()
        val first = ParadoxUiState(allGames = listOf(away.copy(id = "first", title = "Harbour", colour = 0xFF6BD43A.toInt()), away.copy(id = "second", title = "Lighthouse: Keeper of the Coast", requiresCopy = "The Coast 1.2", colour = 0xFFE0823D.toInt()),
            away.copy(id = "soon", title = "Fog over the Bay", soon = true, synopsis = "Three nights, then the storm.", colour = 0xFF7C97E0.toInt())))
        for (screen in listOf(Screen.HANDHELD, Screen.PHONE, Screen.SQUARE)) {
            val home = home(HomePages.of(first))
            val shown = show(home, screen)
            for (page in home.pages) {
                val name = "home_${screen.name}_new_${page.id}"
                wrong += shown.check(shown.save(name), home.look).map { "$name: $it" }
                home.press(Act.RIGHT, false); home.released(Act.RIGHT)
                shown.play(700)
            }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test fun everyPage() {
        val wrong = ArrayList<String>()
        for (screen in listOf(Screen.TV, Screen.PHONE, Screen.SQUARE)) {
            val home = home()
            val shown = show(home, screen)
            for (page in home.pages) {
                assertEquals(page.id, home.page?.id)
                val name = "home_${screen.name}_${page.id}"
                wrong += shown.check(shown.save(name), home.look).map { "$name: $it" }
                home.press(Act.RIGHT, false); home.released(Act.RIGHT)
                shown.play(700)
                assertTrue("it stands still", !home.moving)
            }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** Pages in the look of a game that can't be played: without any game, without access to the files, while it loads, and while it waits for a disc. */
    @Test fun dressedBeforeItCanBePlayed() {
        val wrong = ArrayList<String>()
        val away = state.allGames.first().copy(remote = true, archivePath = null, entryLib = "", entrySymbol = "", playtimeMinutes = 0, lastPlayedEpochMs = 0, looks = listOf(LookSource("app:lighthouse", "1")))
        val none = ParadoxUiState(showcase = listOf(away))
        val states = mapOf("first" to none, "shut" to none.copy(storageMissing = true), "loading" to state.copy(allGames = listOf(away), updates = state.updates.copy(running = "lighthouse")),
            "disc" to ParadoxUiState(allGames = listOf(state.allGames.first().copy(requiresDisc = "{}", looks = away.looks))),
            "copy" to ParadoxUiState(allGames = listOf(state.allGames.first().copy(requiresCopy = """{"title":"A Modpack 1.37.0"}""", looks = away.looks))),
            "misfit" to ParadoxUiState(allGames = listOf(state.allGames.first().copy(requiresCopy = """{"title":"A Modpack 1.37.0"}""", looks = away.looks)), copyTroubles = mapOf("lighthouse" to "12 files are missing or different, such as mods/lamps.jar.")),
            "offered" to ParadoxUiState(showcase = listOf(away), allGames = listOf(away.copy(requiresCopy = """{"title":"A Modpack 1.37.0"}"""))))
        for (screen in listOf(Screen.TV, Screen.PHONE, Screen.SQUARE)) for ((what, st) in states) {
            val home = home(HomePages.of(st)); val shown = show(home, screen); val name = "home_${what}_${screen.name}"
            assertEquals("lighthouse", home.page?.id); assertEquals("lighthouse", home.look.id)
            wrong += shown.check(shown.save(name), home.look).map { "$name: $it" }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** One turn, picture by picture. */
    @Test fun aTurn() {
        val home = home()
        val shown = show(home, Screen.TV)
        val before = shown.picture()
        home.press(Act.RIGHT, false); home.released(Act.RIGHT)
        val pictures = (0..11).map { shown.play(if (it == 0) 33 else 32); shown.picture() }
        for (i in listOf(0, 1, 2, 3, 4, 6, 9)) shown.save("turn_$i", pictures[i])
        assertTrue("two pictures after the press it is on its way", !pictures[0].sameAs(before))
        assertEquals("pack", home.page?.id)
        assertEquals(listOf("pass1", "land1"), heard)
        shown.play(100)
        assertTrue("half a second after the press it stands still", !home.moving)
        assertEquals(listOf("turned"), work.asked)
    }

    /** A press in the very moment in which the row comes to rest: it goes on, whatever comes first. */
    @Test fun aPressAsItLands() {
        val home = home()
        val shown = show(home, Screen.TV)
        for (n in 1..8) {
            home.press(Act.RIGHT, false); home.released(Act.RIGHT)
            var pictures = 0
            while (home.moving) { shown.pass(16, whole = false); assertTrue("press $n: it never comes to rest", ++pictures < 200) }
        }
        assertEquals("three rounds later", home.pages[8 % home.pages.size].id, home.page?.id)
    }

    /** A finger can do everything a controller can. */
    @Test fun aFinger() {
        for (screen in listOf(Screen.PHONE, Screen.SQUARE)) {
            val home = home(); val units = screen.units
            val shown = show(home, screen)
            work.asked.clear(); heard.clear()
            val high = units.tall(80).toFloat()
            fun button(n: Int) = units.left + 200f to units.high - 80 - (home.page!!.buttons.count { it.cloud == null } - n - 0.5f) * high
            fun next() = home.row!!.let { r -> r.x[(home.at + 1) % r.count] to r.y[(home.at + 1) % r.count] }

            button(1).let { (x, y) -> shown.tap(x, y) }
            assertEquals("the second button", listOf("TOGETHER lighthouse"), work.asked); assertEquals(1, home.item)
            work.asked.clear()

            next().let { (x, y) -> shown.tap(x, y) }
            assertEquals("a tap on the small logo goes there", "pack", home.page?.id)
            button(0).let { (x, y) -> shown.tap(x, y, 16) }
            assertEquals("the new buttons can't be pressed before one sees them", listOf("turned"), work.asked); work.asked.clear()
            shown.play(700)

            shown.push(700f, 300f, 500f); shown.play(700)
            assertEquals("pushed to the left: the next one", "cover", home.page?.id)
            shown.push(500f, 300f, 700f); shown.play(700)
            assertEquals("pushed to the right: the one before", "pack", home.page?.id)
            shown.push(500f, 300f, 540f, ms = 320); shown.play(700)
            assertEquals("a little push goes back", "pack", home.page?.id)
            shown.push(500f, 200f, 520f, 420f); shown.play(300)
            assertEquals("up and down is no push", "pack", home.page?.id)

            button(0).let { (x, y) -> shown.push(x, y, x - 180) }; shown.play(700)
            assertEquals("a push may begin on a button", "cover", home.page?.id)
            assertEquals("and does not press it", emptyList<String>(), work.asked)

            val z = home.row!!.logos[home.at]
            shown.tap(z.openX, z.openY, 700)
            assertEquals("holding the title", listOf("options cover"), work.asked); work.asked.clear()
            button(1).let { (x, y) -> shown.tap(x, y, 700) }
            assertEquals("holding a button", listOf("options cover"), work.asked); work.asked.clear()
            shown.tap(z.openX, z.openY)
            assertEquals("a short tap on the title does nothing", emptyList<String>(), work.asked)

            shown.tap(units.wide - 64f - 20, 58f); shown.tap(units.wide - 64f - 20, units.high - 40f)
            assertEquals("the word Options", listOf("options cover"), work.asked)
        }
    }

    /** The page beside this one is ready and can't be seen. Its words lie elsewhere when it can't be played: a finger on Options opened All games (2026-12-31). */
    @Test fun thePageBesideItTakesNoTap() {
        val pages = HomePages.of(state).mapIndexed { i, p -> if (i == 0) p else p.copy(why = HomeLine("It can't start.")) }
        for (screen in listOf(Screen.PHONE, Screen.SQUARE)) {
            val home = home(pages, turned = true); val units = screen.units; val shown = show(home, screen); work.asked.clear()
            assertTrue("the one in front has the word, the next one hasn't", home.page!!.ready && !home.pages[1].ready)
            shown.tap(units.wide - 64f - 20, units.high - 40f)
            assertEquals("the word Options on ${screen.name}", listOf("options lighthouse"), work.asked)
        }
    }

    /** While a finger holds the row, it stays where the finger is. Another push takes over at once. */
    @Test fun aFingerHoldsTheRow() {
        val home = home(); val shown = show(home, Screen.PHONE)
        shown.push(900f, 300f, 750f, letGo = false)
        val held = home.motion.place
        assertTrue("half a game: $held", held in 0.35f..0.6f)
        shown.play(400)
        assertEquals("nothing moves while it is held", held, home.motion.place, 0.01f)
        shown.save("home_held")
        shown.finger(android.view.MotionEvent.ACTION_UP, 750f, 300f); shown.play(80)
        assertTrue("less than half a game: it is on its way back", home.motion.place in 0.01f..held - 0.05f)
        shown.push(900f, 300f, 700f); shown.play(800)
        assertEquals("the next push did not wait for that", "pack", home.page?.id)
        assertTrue(!home.moving)
    }

    /** Nothing slides for somebody who does not want it. */
    @Test fun calm() {
        val home = home(); val shown = show(home, Screen.TV, calm = true)
        home.press(Act.RIGHT, false); home.released(Act.RIGHT)
        val seen = HashSet<Float>()
        repeat(12) { shown.play(16); seen += home.row!!.x[1] }
        shown.play(300)
        assertEquals("pack", home.page?.id)
        assertTrue("it is in the row or open, and nowhere between: $seen", seen.size <= 2)
    }
}
