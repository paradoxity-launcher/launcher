// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.look

import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GpackProfileKind
import com.paradox.launcher.play.Pace
import com.paradox.launcher.play.Session
import com.paradox.launcher.settings.launcherPages
import com.paradox.launcher.social.NetAddress
import com.paradox.launcher.update.Catalog
import com.paradox.launcher.update.CatalogEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** Numbers about how games ran: asked once, off until then, and the player sees what went out. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NumbersLook {
    private val Studio.App.top get() = vm.shell.places.top!!
    private fun game(id: String, title: String) = GameEntry(id, title, "", "", "", "a", "b", "", "$id.paradox", GpackProfileKind.LOSSLESS, 0, 432L shl 20, 0, 0, 0, 0, "", "", 2026, 90, 9, false, false, 0, 0)

    @Test fun onAPhone() = askedOnce(Screen.PHONE)
    @Test fun onASquare() = askedOnce(Screen.SQUARE)

    private fun askedOnce(screen: Screen) {
        val wrong = ArrayList<String>()
        run {
            val a = Studio.app(screen); val tower = game("tower_keeper_of_the_sea", "Tower 9: Keeper of the Sea"); val mine = game("mine", "My Own")
            a.state { it.copy(allGames = listOf(tower, mine)) }
            a.until("the start picture is over") { a.vm.shell.start == null }
            fun rows() = launcherPages(a.vm.uiState.value, a.vm).flatMap { it.rows }.map { it.id }
            val long = Session(1, "b", "stock_vulkan", 1500, Pace(3000.0, 60.0, 44), true)
            a.vm.numbers.played(tower, long); a.play(200)
            assertTrue("without a server nobody is asked", a.vm.sheets.top == null && rows().none { it.startsWith("numbers") })

            val e = CatalogEntry(tower.id, "game", tower.title, "1", "b", 1, "", "", "", 0, "", "", "", emptyMap())
            a.state { it.copy(updates = it.updates.copy(catalog = Catalog(1, emptyList(), listOf(e), network = NetAddress("127.0.0.1", 1, "ab".repeat(32))))) }
            a.vm.numbers.played(tower, long.copy(seconds = 300)); a.vm.numbers.played(mine, long); a.vm.numbers.played(tower, long.copy(left = false)); a.play(200)
            assertNull("too short, not in the list, crashed", a.vm.sheets.top)
            a.vm.numbers.played(tower, long); a.until("it asks") { a.vm.sheets.top != null }; a.play(300)
            assertEquals(listOf("no", "yes"), a.vm.sheets.top!!.rows.map { it.id }); wrong += a.check(a.save("numbers_${screen.name}_ask"), a.top.look)
            a.vm.sheets.back(); a.play(200); assertFalse(a.vm.numbers.on); assertNull(a.vm.numbers.last)
            a.vm.numbers.played(tower, long); a.play(200); assertNull("and never again", a.vm.sheets.top)

            assertTrue("numbers" in rows() && "numbers:last" !in rows())
            a.vm.numbers.turn(true); a.vm.numbers.played(mine, long); assertNull(a.vm.numbers.last)
            a.vm.numbers.played(tower, long); assertNotNull(a.vm.numbers.last); assertTrue("numbers:last" in rows())
            a.vm.sheets.open(a.vm.numbers::sent); a.play(300); wrong += a.check(a.save("numbers_${screen.name}_sent"), a.top.look); a.vm.sheets.closeAll()
            a.vm.numbers.turn(false); assertNull("what was kept goes with it", a.vm.numbers.last)
        }
        assertEquals("", wrong.joinToString("\n"))
    }
}
