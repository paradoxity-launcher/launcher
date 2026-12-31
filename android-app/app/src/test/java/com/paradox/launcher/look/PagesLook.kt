// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.look

import android.app.Application
import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.res.ResourcesCompat
import com.paradox.launcher.R
import com.paradox.launcher.feel.Feel
import com.paradox.launcher.feel.Speaker
import com.paradox.launcher.feel.Tick
import com.paradox.launcher.input.Layers
import com.paradox.launcher.model.AchievementItem
import com.paradox.launcher.moments.Moment
import com.paradox.launcher.parts.Act
import com.paradox.launcher.places.Around
import com.paradox.launcher.places.GoalsPage
import com.paradox.launcher.places.PictureView
import com.paradox.launcher.sheet.SheetController
import com.paradox.launcher.shell.LocalCalm
import com.paradox.launcher.shell.Place
import com.paradox.launcher.shell.Stage
import com.paradox.launcher.shell.WhatButtonsDo
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.Look
import com.paradox.launcher.skin.SkinFolder
import com.paradox.launcher.skin.Soft
import java.io.File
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

/** The pages of a game and of the launcher, each alone on the screen: as they open, with something else chosen, and with nothing on them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
abstract class PagesLookBase {
    @get:Rule val temp = TemporaryFolder()
    protected val sample = File("../../tools/skin/samples/lighthouse")
    protected val dressed by lazy { requireNotNull(SkinFolder(File(temp.root, "letters"), requireNotNull(ResourcesCompat.getFont(RuntimeEnvironment.getApplication(), R.font.archivo_regular))).read("lighthouse", Studio.sample)) }
    protected val heard = ArrayList<String>()
    protected val went = ArrayList<Place>()
    protected var closed = 0

    private val feel = Feel(object : Speaker { override fun say(sound: String, left: Float, right: Float) { heard += sound }; override fun tick(how: Tick) {} })
    protected val lists = SheetController(feel, Layers()) { 1_000_000 }
    /** What a page wears that nobody said anything about. */
    protected val plain: Look get() = if (Studio.worn != null) dressed else Look.HOUSE
    protected fun around(look: Look = plain, over: Boolean = false, soft: String? = null): Around {
        val picture = soft?.let { Soft.of(BitmapFactory.decodeFile(File(sample, it).path), 160, 1).asImageBitmap() }
        return Around(feel, lists, { went += it }, { closed++ }, { look }, { picture }, over)
    }

    /** One page with the line at the lower right, as the launcher draws it. */
    protected fun show(place: Place, screen: Screen): Studio.Shown = Studio.show(screen) {
        Stage(Modifier.background(Color.Black), touch = screen.touch) {
            CompositionLocalProvider(LocalSkin provides place.look, LocalCalm provides false) {
                place.Draw()
                Box(Modifier.fillMaxSize(), Alignment.BottomEnd) { WhatButtonsDo(place.hints, bright = place.bright) {} }
            }
        }
    }.also { it.play(260); it.settle() }

    /** Pictures are read on other threads. */
    protected fun Studio.Shown.settle() { repeat(12) { Thread.sleep(12); pass(16) } }

    protected fun Studio.Shown.look(name: String, page: Place): List<String> = "${name}_${screen.name}".let { n -> check(save(n), page.look).map { "$n: $it" } }
}

/** What can be earned in a game, and the pictures of the moments. */
class GoalsLook : PagesLookBase() {
    private fun goals(n: Int = 18) = (0 until n).map { i ->
        val words = listOf("First light" to "Light the lamp for the first time.", "Keeper" to "Climb to the top without a stop.", "Safe harbour" to "Bring 12 boats home.",
            "The Extraordinarily Long Name of Something That Is Hard" to "Finish every night of the long winter without a single boat on the rocks, and with the lamp never once going out.")[i % 4]
        AchievementItem("g$i", words.first, words.second, if (i % 5 == 4) 1 else 10 * (i % 4 + 1), hidden = i == 5 || i == 9, icon = "", unlockedAtMs = if (i in listOf(0, 1, 3, 6)) 1_700_000_000_000 + i * 90_000_000L else 0)
    }
    private val moments = listOf(Moment("g6", "Safe harbour", File(sample, "play.webp")), Moment("g0", "First light", File(sample, "p1.webp")), Moment("g1", "Keeper", File(sample, "back.webp")))

    @Test fun everyScreen() {
        val wrong = ArrayList<String>()
        for (screen in Screen.all) for ((which, look, soft) in listOf(Triple("house", Look.HOUSE, "back.webp"), Triple("lighthouse", dressed, "back.webp"))) {
            val all = goals()
            val page = GoalsPage(around(look, soft = soft), { all }, { moments })
            val shown = show(page, screen)
            assertEquals("the next one is chosen", 2, page.at)
            wrong += shown.look("goals_$which", page)
            // One that was earned has the picture of its moment.
            page.choose(6); shown.play(300); shown.settle()
            wrong += shown.look("goals_${which}_earned", page)
            page.choose(5); shown.play(300)
            wrong += shown.look("goals_${which}_hidden", page)
            page.flip(1); shown.play(300); shown.settle()
            wrong += shown.look("goals_${which}_pictures", page)
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test fun nothingYet() {
        val page = GoalsPage(around(dressed, over = true), { goals(3).map { it.copy(unlockedAtMs = 0) } }, { emptyList() })
        val shown = show(page, Screen.PHONE)
        val wrong = shown.look("goals_over", page).toMutableList()
        page.flip(1); shown.play(300)
        assertTrue(shown.said("No pictures yet"))
        wrong += shown.look("goals_over_none", page)
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test fun onePicture() {
        val page = GoalsPage(around(dressed), { goals() }, { moments })
        page.flip(1); page.press(Act.YES, false)
        val view = went.single() as PictureView
        val shown = show(view, Screen.PHONE)
        val wrong = shown.look("picture", view).toMutableList()
        view.press(Act.RIGHT, false); shown.settle()
        assertEquals("the page behind goes along", 1, page.at)
        shown.push(600f, 300f, 200f)
        assertEquals("a push goes on", 2, view.at)
        view.press(Act.RIGHT, false)
        assertEquals("the last one is the last one", 2, view.at)
        shown.push(200f, 300f, 700f)
        assertEquals(1, view.at)
        shown.tap(600f, 300f)
        assertEquals("a tap closes it", 1, closed)
        assertEquals("", wrong.joinToString("\n"))
    }

    /** Everything a controller can do, a finger can do. */
    @Test fun aFinger() {
        val all = goals(40)
        val page = GoalsPage(around(dressed), { all }, { moments })
        val shown = show(page, Screen.PHONE)
        val columns = (Screen.PHONE.units.wide - Screen.PHONE.units.side - 168 + 16) / 120
        // The second one of the first row.
        shown.tap(64 + 120 + 52f, 124 + 52f)
        assertEquals(1, page.at)
        shown.push(300f, 500f, 300f, 200f)
        assertEquals("looking further down chooses nothing", 1, page.at)
        shown.words("Pictures").let { (x, y) -> shown.tap(x, y) }
        assertEquals(1, page.tab)
        page.flip(0); shown.play(300)
        repeat(3) { page.press(Act.DOWN, false); shown.play(240) }
        assertEquals(1 + 3 * columns, page.at)
        assertEquals("", shown.look("goals_far", page).joinToString("\n"))
    }
}
