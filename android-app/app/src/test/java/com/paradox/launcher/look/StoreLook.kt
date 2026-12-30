// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.look

import android.app.Application
import android.graphics.Typeface
import com.paradox.launcher.skin.HouseSkin
import com.paradox.launcher.skin.Look
import com.paradox.launcher.skin.SkinFolder
import com.paradox.launcher.skin.SkinStore
import com.paradox.launcher.skin.Wearer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Which look a game gets, and how many of them stay in memory. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class StoreLook {
    @get:Rule val temp = TemporaryFolder()
    private val sample = File("../../tools/skin/samples/lighthouse")
    private val root by lazy { File(temp.root, "skins") }
    private val came = ArrayList<String>()
    private val left = ArrayList<String>()

    private fun store(making: Boolean = false) = SkinStore(root, { SkinFolder(File(temp.root, "letters"), Typeface.DEFAULT) }, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined, making, object : SkinStore.Hear {
        override fun came(look: Look) { came += look.id }
        override fun left(look: String) { left += look }
        override fun changed() {}
    })
    private fun put(place: String, change: (String) -> String = { it }) = File(root, place).let { f -> sample.copyRecursively(f, true); File(f, "skin.json").run { writeText(change(readText())) } }

    @Test fun everyBuildHasItsOwn() {
        put("a/1.0"); put("a/2.0") { it.replaceFirst("back.webp", "gone.webp") }
        val s = store(); val (one, two, three) = listOf(Wearer("a", "1.0"), Wearer("a", "2.0"), Wearer("a", "3.0"))
        s.want(listOf(one, two, three), listOf(one))
        assertEquals("a", s.of(one).id); assertTrue(s.ready(one)); assertNotNull(s.of(one).skin.home.back)
        assertTrue("its buttons are in memory", s.of(one).skin.button.on.file.let { s.of(one).picture(it) } != null)
        // Far away: only what its page needs.
        assertFalse(s.ready(two)); assertEquals("a", s.of(two).id); assertEquals(HouseSkin.skin.button, s.of(two).skin.button)
        assertNull("a picture that isn't there", s.of(two).skin.home.back); assertNotNull(s.of(two).skin.home.logo)
        assertTrue("a build without a look", s.ready(three)); assertEquals(HouseSkin.ID, s.of(three).id)
    }

    @Test fun aBrokenOneIsTheHouse() {
        put("a/1") { "{ this is not" }; put("b/1") { "x".repeat(300_000) }
        val s = store(); val all = listOf(Wearer("a", "1"), Wearer("b", "1"), Wearer("c", ""))
        s.want(all, all)
        for (w in all) { assertTrue(w.id, s.ready(w)); assertEquals(w.id, HouseSkin.ID, s.of(w).id) }
        assertEquals(emptyList<String>(), came)
    }

    /** A game may call itself what it wants: its look comes from its own folder or not at all. */
    @Test fun aNameIsOnlyAName() {
        put("../outside/1"); put("a/1"); put("_/1")
        val s = store(); val bad = listOf(Wearer("../outside", "1"), Wearer("a/1", ".."), Wearer("..", "1"), Wearer("a", "../a/1"), Wearer("a", ".."))
        s.want(bad, bad)
        assertEquals(listOf(HouseSkin.ID, HouseSkin.ID, "..", HouseSkin.ID, HouseSkin.ID), bad.map { s.of(it).id })
        assertEquals("the folder _ stands for a name of dots", File(root, "_/1").path, s.of(bad[2]).folder?.path)
    }

    @Test fun onlySoManyStay() {
        val all = (1..12).map { put("g$it/1"); Wearer("g$it", "1") }
        val s = store().apply { most = 4 }
        for (i in all.indices) s.want(all, listOf(all[i], all[(i + 1) % 12], all[(i + 11) % 12]))
        assertEquals(4, s.whole.size)
        assertTrue("the ones beside the front stay", listOf(11, 0, 10).all { s.ready(all[it]) })
        assertEquals("every one that left had come", 4, came.size - left.size)
        s.want(all, listOf(all[5])); assertTrue("one that left comes again", s.ready(all[5]))
        s.trim(); assertEquals("memory is short", listOf("g6"), s.whole.map { it.id })
    }

    /** Three pictures as big as the screen for every look would fill the memory. */
    @Test fun onlyTheGameInFrontKeepsItsBigPictures() {
        val pages = """"pages": {"achievements": "back.webp", "settings": "back.webp"},"""
        val all = (1..3).map { n -> put("g$n/1") { it.replaceFirst("\"button\"", "$pages \"button\"") }; Wearer("g$n", "1") }
        val s = store()
        fun big(n: Int) = s.of(all[n]).let { it.picture(it.skin.pages.settings) != null }
        fun rest() { val end = System.nanoTime() + 5_000_000_000; while (s.busy && System.nanoTime() < end) Thread.sleep(5) }
        s.want(all, listOf(all[0], all[1], all[2]))
        assertNotNull("known from the start", s.of(all[0]).skin.pages.settings); assertFalse("not before the row rests", big(0))
        rest(); assertTrue(big(0)); assertFalse(big(1)); assertFalse(big(2))
        s.want(all, listOf(all[1], all[2], all[0]))
        assertFalse("the one that left the front lets go at once", big(0))
        rest(); assertTrue(big(1))
        s.trim(front = true); assertEquals("somebody plays", listOf("g2"), s.whole.map { it.id }); assertFalse(big(1))
        s.want(all, listOf(all[1], all[2], all[0])); rest(); assertTrue("and comes back", big(1)); assertEquals(3, s.whole.size)
    }

    /** What is being worked on goes first, in developer builds. In the others that folder means nothing. */
    @Test fun aLookInTheMaking() {
        put("a/1"); put("a/dev") { it.replaceFirst("back.webp", "gone.webp") }
        val game = Wearer("a", "1")
        assertNull(store(making = true).apply { want(listOf(game), listOf(game)) }.of(game).skin.home.back)
        assertNotNull(store().apply { want(listOf(game), listOf(game)) }.of(game).skin.home.back)
    }
}
