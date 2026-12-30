// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import android.view.KeyEvent
import com.paradox.launcher.audio.Sfx
import com.paradox.launcher.audio.UiSounds
import com.paradox.launcher.runner.PortTouchLayout
import com.paradox.launcher.runner.Spot
import com.paradox.launcher.runner.TouchControl
import com.paradox.launcher.runner.TouchEditor
import com.paradox.launcher.runner.TouchPlace
import com.paradox.launcher.runner.TouchPlaceStore
import com.paradox.launcher.runner.TouchPlaces
import com.paradox.launcher.runner.controlsFor
import com.paradox.launcher.runner.placed
import kotlin.random.Random
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TouchEditorTest {
    @get:Rule val folder = TemporaryFolder()

    private object Quiet : UiSounds {
        override fun play(s: Sfx) = Unit
        override fun playNavigate() = Unit
    }

    private class Rig(val w: Float = 914f, val h: Float = 411f, places: TouchPlaces = TouchPlaces()) {
        var kept: TouchPlaces? = null
        val editor = TouchEditor(Quiet) { kept = it }.also { it.open(SamplePad.controls(w, h), w, h, places) }
        val st get() = editor.state.value!!
        fun spot(key: String) = st.spot(st.controls.first { it.key == key })
        fun press(vararg codes: Int) = codes.forEach { editor.press(it) }
    }

    private fun inside(s: Spot, w: Float, h: Float) = s.x >= -0.01f && s.y >= -0.01f && s.x + s.w <= w + 0.01f && s.y + s.h <= h + 0.01f

    @Test fun theSampleFitsEveryScreenAndNothingOverlaps() {
        for ((w, h) in listOf(914f to 411f, 640f to 360f, 853f to 480f, 1024f to 768f, 800f to 360f)) {
            val all = SamplePad.controls(w, h)
            assertEquals(16, all.map { it.key }.toSet().size)
            all.forEach { assertTrue("${it.key} on $w x $h", inside(it.spot, w, h)) }
            if (w >= 800f) for (a in all) for (b in all) if (a.key < b.key && (a.key !in ROW && b.key !in ROW)) {
                val x = a.spot; val y = b.spot
                assertFalse("${a.key} and ${b.key} on $w x $h", x.x + x.w > y.x + 1 && y.x + y.w > x.x + 1 && x.y + x.h > y.y + 1 && y.y + y.h > x.y + 1)
            }
        }
    }

    @Test fun draggingMovesOnlyThatOneAndUndoTakesTheWholeDragBack() {
        val r = Rig()
        val was = r.spot("aim"); val other = r.spot("stick")
        r.editor.pick("aim"); r.editor.dragStart()
        repeat(10) { r.editor.drag(-10f, -4f) }
        r.editor.dragEnd()
        val now = r.spot("aim")
        assertEquals(was.x - 100, now.x, 0.1f); assertEquals(was.y - 40, now.y, 0.1f)
        assertEquals(other, r.spot("stick"))
        r.editor.undo(); assertEquals(was, r.spot("aim")); assertFalse(r.st.canUndo)
    }

    /** Without it a finger could not get back into the menu, where it is put back. */
    @Test fun theOneThatOpensTheMenuIsNeverHidden() {
        var said = 0
        val e = TouchEditor(Quiet, { said++ }) {}
        e.open(listOf(TouchControl("m", "Menu", Spot(10f, 10f, 60f, 60f), menu = true), TouchControl("a", "A", Spot(100f, 100f, 60f, 60f))), 914f, 411f, TouchPlaces())
        e.hide(); assertEquals(1, said); assertFalse(e.state.value!!.places.hidden("m"))
        e.pick("a"); e.hide(); assertEquals(1, said); assertTrue(e.state.value!!.places.hidden("a"))
    }

    @Test fun whoMovesTheButtonsSeesTheHiddenOnesToo() {
        val l = PortTouchLayout.parse("""{"controls":[{"x":10,"y":10,"w":60,"h":60,"bits":16,"label":"Go"},{"x":200,"y":10,"w":60,"h":60,"label":"Menu","guide":true}]}""")!!
        val (go, menu) = l.controlsFor(914f, 411f).map { it.key }
        val places = TouchPlaces(mapOf(go to TouchPlace(hidden = true), menu to TouchPlace(hidden = true)))
        assertEquals("a file from before may hide the menu: it stays", listOf("Menu"), l.placed(places, 914f, 411f).controls.map { it.label })
        assertEquals(listOf("Go" to true, "Menu" to false), l.placed(places, 914f, 411f, all = true).controls.map { it.label to it.pale })
    }

    @Test fun aTapThatMovesNothingIsNoStep() {
        val r = Rig(); r.editor.dragStart(); r.editor.dragEnd()
        assertFalse(r.st.canUndo)
    }

    @Test fun nothingLeavesTheScreenAndTheWayBackIsNotDead() {
        val r = Rig()
        r.editor.pick("stick"); r.editor.dragStart()
        repeat(20) { r.editor.drag(-300f, 300f) }
        assertTrue(inside(r.spot("stick"), r.w, r.h)); assertEquals(0f, r.spot("stick").x, 0.1f)
        r.editor.drag(30f, 0f); assertEquals("moves at once", 30f, r.spot("stick").x, 0.1f)
        repeat(60) { r.editor.size(0.1f) }
        assertTrue(r.spot("stick").w <= r.h + 0.1f); assertTrue(inside(r.spot("stick"), r.w, r.h))
        repeat(60) { r.editor.size(-0.1f) }
        assertEquals(SamplePad.controls(r.w, r.h).first { it.key == "stick" }.spot.w * TouchPlaces.MIN, r.spot("stick").w, 0.1f)
    }

    @Test fun everythingWorksWithAController() {
        val r = Rig()
        val was = r.spot("l1")
        r.press(KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_BUTTON_R2)
        assertEquals("l1", r.st.picked)
        assertEquals(was.w * (1 + TouchEditor.SIZE), r.spot("l1").w, 0.1f)
        assertEquals(was.x + was.w / 2 + 6, r.spot("l1").let { it.x + it.w / 2 }, 0.1f)
        r.press(KeyEvent.KEYCODE_BUTTON_X); assertTrue(r.st.places.hidden("l1"))
        r.press(KeyEvent.KEYCODE_BUTTON_Y); assertFalse(r.st.places.hidden("l1"))
        r.press(KeyEvent.KEYCODE_BUTTON_L1); assertEquals("l2", r.st.picked)
        r.press(KeyEvent.KEYCODE_BUTTON_B); assertNull(r.editor.state.value)
        assertEquals(setOf("l1"), r.kept!!.of.keys)
    }

    @Test fun resetAllForgetsEverythingAndCanBeUndone() {
        val r = Rig(); r.editor.size(0.2f); r.editor.next(1); r.editor.hide()
        r.editor.allBack(); assertTrue(r.st.places.of.isEmpty())
        r.editor.undo(); assertEquals(2, r.st.places.of.size)
        r.editor.next(-1); r.editor.putBack(); assertEquals(1, r.st.places.of.size)
    }

    @Test fun placesAreKeptPerGameAndFitAnotherScreen() {
        val a = TouchPlaceStore(folder.root, "game:a"); val b = TouchPlaceStore(folder.root, "game_a")
        val places = TouchPlaces(mapOf("aim" to TouchPlace(-0.2f, 0.1f, 1.5f), "l3" to TouchPlace(hidden = true)))
        a.save(places)
        assertEquals(places, TouchPlaceStore(folder.root, "game:a").load()); assertTrue(b.load().of.isEmpty())
        for ((w, h) in listOf(640f to 360f, 1024f to 768f)) SamplePad.controls(w, h).forEach { assertTrue(inside(places.spot(it.key, it.spot, w, h), w, h)) }
        a.save(TouchPlaces()); assertTrue("nothing changed, nothing kept", folder.root.resolve("touch").listFiles()!!.isEmpty())
    }

    @Test fun aDamagedFileChangesNothing() {
        assertTrue(TouchPlaces.of(JSONObject("""{"aim":5,"l1":{"x":"far"},"r1":{}}""")).of.isEmpty())
        val wild = TouchPlaces.of(JSONObject("""{"aim":{"x":99999,"y":-99999,"s":1e30}}"""))
        SamplePad.controls(914f, 411f).forEach { assertTrue(inside(wild.spot(it.key, it.spot, 914f, 411f), 914f, 411f)) }
    }

    @Test fun aGamesOwnControlsMoveTooAndKeepTheirPlaceOnEveryScreenOfTheGame() {
        fun layout(extra: String) = PortTouchLayout.parse("""{"controls":[{"x":700,"y":300,"w":60,"h":60,"bits":4096,"label":"Jump"}$extra],"stick":{"x":40,"y":260,"w":120}}""")!!
        val play = layout(""); val menu = layout(""",{"x":20,"y":20,"w":60,"h":60,"bits":8192,"label":"Back"}""")
        val jump = play.controlsFor(914f, 411f).first()
        assertEquals("Jump", jump.name)
        val places = TouchPlaces(mapOf(jump.key to TouchPlace(-0.1f, 0f, 1.5f), menu.controlsFor(914f, 411f).last().key to TouchPlace(hidden = true)))
        for (l in listOf(play, menu)) {
            val moved = l.placed(places, 914f, 411f)
            assertEquals(90f, moved.controls.first().w, 0.1f); assertEquals(700 - 91.4f - 15, moved.controls.first().x, 0.2f)
            assertNull("the stick is gone", moved.stick)
        }
        assertEquals(play, play.placed(TouchPlaces(), 914f, 411f))
    }

    @Test fun anythingPressedInAnyOrderKeepsEveryButtonOnTheScreen() {
        val codes = listOf(KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)
        val r = Rig(); val dice = Random(7)
        repeat(4000) {
            when (dice.nextInt(4)) {
                0 -> { r.editor.dragStart(); r.editor.drag(dice.nextFloat() * 400 - 200, dice.nextFloat() * 400 - 200, 0.5f + dice.nextFloat()); r.editor.dragEnd() }
                else -> r.press(codes.random(dice))
            }
            r.st.controls.forEach { c -> assertTrue(c.key, inside(r.st.spot(c), r.w, r.h)) }
        }
    }

    @Test fun aGameThatMovesItsButtonsItselfKeepsItsPlaces() {
        val json = """{"controls":[{"x":430,"y":6,"w":44,"h":44,"guide":true}],"touch":true%s}"""
        val ours = PortTouchLayout.parse(json.format(""))!!; val its = PortTouchLayout.parse(json.format(""","own":true"""))!!
        val key = ours.controlsFor(800f, 450f).single().key
        val moved = TouchPlaces(mapOf(key to TouchPlace(0.2f, 0.3f, 1.5f)))
        assertFalse("the player's place counts", ours.placed(moved, 800f, 450f).controls.single() == ours.controls.single())
        assertEquals("the picture is where the game drew it, so the touch has to be there, too", its, its.placed(moved, 800f, 450f))
        assertTrue(its.own && its.touch && its.covers(440f, 20f)); assertFalse(ours.own)
    }

    private companion object { val ROW = setOf("l3", "r3", "select", "start") }
}

/** A pad to try it on, laid out for a 400 dp high screen and scaled to the real one. */
private object SamplePad {
    fun scale(height: Float) = (height / 400f).coerceIn(0.8f, 1.35f)

    fun controls(width: Float, height: Float): List<TouchControl> {
        val k = scale(height)
        fun at(key: String, name: String, x: Float, y: Float, w: Int, h: Int) = TouchControl(key, name, Spot(x, y, w * k, h * k))
        fun left(v: Int) = v * k
        fun right(v: Int, w: Int) = width - (v + w) * k
        fun top(v: Int) = v * k
        fun bottom(v: Int, h: Int) = height - (v + h) * k
        val faceX = right(22, 156); val faceY = bottom(14, 156)
        val row = (width - 252 * k) / 2; val rowY = bottom(10, 26)
        return listOf(
            at("l2", "L2", left(20), top(54), 76, 32), at("l1", "L1", left(20), top(94), 76, 32),
            at("r2", "R2", right(20, 76), top(54), 76, 32), at("r1", "R1", right(20, 76), top(94), 76, 32),
            at("guide", "Menu", right(20, 56), top(12), 56, 30),
            at("dpad", "D-pad", left(26), top(134), 126, 126),
            at("stick", "Left stick", left(24), bottom(12, 112), 112, 112), at("aim", "Right stick", right(182, 88), bottom(56, 88), 88, 88),
            at("north", "Top button", faceX + 52 * k, faceY, 52, 52), at("west", "Left button", faceX, faceY + 52 * k, 52, 52),
            at("east", "Right button", faceX + 104 * k, faceY + 52 * k, 52, 52), at("south", "Bottom button", faceX + 52 * k, faceY + 104 * k, 52, 52),
            at("l3", "L3", row, rowY, 42, 26), at("select", "Select", row + 54 * k, rowY, 66, 26),
            at("start", "Start", row + 132 * k, rowY, 66, 26), at("r3", "R3", row + 210 * k, rowY, 42, 26)
        )
    }
}
