// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.look

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.res.ResourcesCompat
import com.paradox.launcher.R
import com.paradox.launcher.home.HomeArt
import com.paradox.launcher.home.HomeDo
import com.paradox.launcher.home.HomePages
import com.paradox.launcher.home.HomePlace
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.SignButton
import com.paradox.launcher.skin.SignNames
import com.paradox.launcher.saves.CloudMark
import com.paradox.launcher.saves.CloudState
import com.paradox.launcher.shell.Stage
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.Look
import com.paradox.launcher.skin.SkinFolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import java.io.File

/** The cloud under the menu: in every look there is, in all its states, and how somebody gets to it. */
class CloudLook : HomeLookBase() {
    /** Those built into the app are not part of the source, so they are looked at where they are there. */
    private val looks: List<Look> by lazy {
        val reader = SkinFolder(File(temp.root, "letters2"), requireNotNull(ResourcesCompat.getFont(RuntimeEnvironment.getApplication(), R.font.archivo_regular)))
        (listOf(sample) + File("src/looksPrivate/assets/looks").listFiles().orEmpty().filter { File(it, "skin.json").isFile }).map { requireNotNull(reader.read(it.name, it)) } + Look.HOUSE
    }

    @Test fun everyState() {
        val marks = Studio.show(Screen.TV) {
            Stage(touch = false) {
                Column(Modifier.padding(start = 40.dp, top = 10.dp), Arrangement.spacedBy(8.dp)) {
                    for (look in looks) CompositionLocalProvider(LocalSkin provides look) {
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            for (on in listOf(false, true)) for (m in CloudMark.entries) SignButton(SignNames.cloud(m), "Saves", on, {})
                        }
                    }
                }
            }
        }
        marks.pass(400); marks.save("cloud_marks")
    }

    @Test fun onItsPage() {
        val wrong = ArrayList<String>()
        for (screen in listOf(Screen.TV, Screen.PHONE, Screen.SQUARE)) for ((n, look) in looks.withIndex()) {
            val g = state.allGames.first().copy(id = look.id)
            val pages = HomePages.of(state.copy(allGames = listOf(g), cloud = mapOf(g.id to CloudState(CloudMark.entries[(n + 2) % 6], 1_798_000_000_000))))
            val home = home(pages, look)
            val shown = show(home, screen)
            if (screen == Screen.TV) { shown.play(400); shown.save("cloud_rest_${look.id}") }
            repeat(4) { home.press(Act.DOWN, false) }
            assertEquals("down from the last button leads to it", HomeDo.CLOUD, home.page!!.buttons[home.item].what)
            shown.play(400)
            val name = "cloud_${screen.name}_${look.id}"
            // How big the letters of a game are is not this test's business.
            wrong += shown.check(shown.save(name), look).filter { "small letters" !in it }.map { "$name: $it" }
            assertTrue(shown.said(home.page!!.buttons.last().line!!.first))
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** While a save is on its way there are words beside the cloud. A moment after it has arrived they go, and what was there before comes back. */
    @Test fun theWordsComeAndGo() {
        val g = state.allGames.first()
        fun pages(m: CloudMark, why: String = "") = HomePages.of(state.copy(allGames = listOf(g), cloud = mapOf(g.id to CloudState(m, 1_798_000_000_000, why))))
        val home = home(pages(CloudMark.WAITS), looks.first()); val shown = show(home, Screen.TV); val next = home.page!!.next!!.first
        assertTrue(next.startsWith("Next: ") && shown.said(next) && !shown.said("Not in the cloud yet."))
        home.show(pages(CloudMark.MOVING, "Saving to the cloud.")); shown.play(400); assertTrue(shown.said("Saving to the cloud.") && !shown.said(next))
        home.show(pages(CloudMark.SAVED)); shown.play(400); assertTrue(shown.said("Saved in the cloud.") && !shown.said(next))
        shown.play(3_000); assertTrue(shown.said(next) && !shown.said("Saved in the cloud."))
        // Two saves: the words stay until somebody has chosen.
        home.show(pages(CloudMark.ASKS)); shown.play(4_000); assertTrue(shown.said("There are two different saves."))
        // It was saved before anybody looked: nothing is said.
        home.show(pages(CloudMark.HERE)); shown.play(400); home.show(pages(CloudMark.SAVED)); shown.play(400); assertTrue(shown.said(next))
    }

    private fun home(pages: List<com.paradox.launcher.home.HomePage>, look: Look) =
        HomePlace(work, feel, HomeArt(RuntimeEnvironment.getApplication(), CoroutineScope(SupervisorJob() + Dispatchers.Main), Dispatchers.Main), { if (it.own) Look.HOUSE else look }, true).also { it.show(pages) }
}
