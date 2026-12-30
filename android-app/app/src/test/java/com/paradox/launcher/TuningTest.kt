// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.paradox.launcher.feel.Feel
import com.paradox.launcher.feel.Speaker
import com.paradox.launcher.feel.Tick
import com.paradox.launcher.gpack.GpackReader
import com.paradox.launcher.hardware.DeviceTier
import com.paradox.launcher.input.Layers
import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GameProfile
import com.paradox.launcher.model.GpackProfileKind
import com.paradox.launcher.model.PowerProfile
import com.paradox.launcher.model.ProfileKeys
import com.paradox.launcher.parts.Act
import com.paradox.launcher.places.Around
import com.paradox.launcher.places.LinesPage
import com.paradox.launcher.settings.DeviceContext
import com.paradox.launcher.settings.GameTuner
import com.paradox.launcher.settings.SectionId
import com.paradox.launcher.settings.Tune
import com.paradox.launcher.settings.TuneContext
import com.paradox.launcher.settings.Tuned
import com.paradox.launcher.settings.tuningSections
import com.paradox.launcher.sheet.SheetController
import com.paradox.launcher.skin.Look
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules of a game's settings and the list that shows them, as the launcher and the game menu both use them. */
class TuningTest {

    private val device = DeviceContext(DeviceTier.MID, 120, 8.0, "GPU", 1920, 1080)
    private val defaults = GameProfile()
    private val tuner = GameTuner(defaults, device, gpuScore = 50, cpuScore = 50)

    private fun game(json: String) = JSONObject(json).let { o ->
        GameEntry("g", "G", "", "", "", "a", "b", "", null, GpackProfileKind.LOSSLESS, 0, 0, 0, 0, 0, 0, "", "", 2026, 0, 0, false, false, 0, 0,
            portSettings = GpackReader.readPortSettings(o), tuningPresets = GpackReader.readTuning(o))
    }

    private val withPresets = game("""{"tuning":{"presets":[
        {"id":"high","label":"High","min_gpu":80,"min_cpu":10,"settings":{"shadow":"2","render_scale":"3"}},
        {"id":"mid","label":"Mid","min_gpu":40,"min_cpu":10,"settings":{"shadow":"1","render_scale":"2"}}]},
        "settings":[{"key":"shadow","label":"Shadow quality","group":"Light","default":"0","options":[{"value":"0","label":"Off"},{"value":"1","label":"Low"},{"value":"2","label":"High"}]},
        {"key":"voice","label":"Voices","group":"Sound","default":"1","options":[{"value":"0","label":"Off"},{"value":"1","label":"On"}]}]}""")

    private fun Tuned.then(vararg t: Tune, g: GameEntry = withPresets) = t.fold(this) { a, x -> tuner.apply(g, a, x) }

    @Test fun aValueEqualToTheDefaultIsNoChange() {
        val a = Tuned(defaults).then(Tune.Set(ProfileKeys.FPS, 90))
        assertEquals(setOf(ProfileKeys.FPS), a.profile.overrides)
        assertEquals(90, a.profile.fpsCap)
        val back = a.then(Tune.Set(ProfileKeys.FPS, defaults.fpsCap))
        assertTrue(back.profile.overrides.isEmpty())
        assertEquals(0, back.changes)
    }

    @Test fun theGamesOwnSettingsStartFromThePreset() {
        val start = Tuned(defaults)
        assertEquals("mid", tuner.activePreset(withPresets, start)?.id)
        assertEquals("1", tuner.launchTweaks(withPresets, start)["shadow"])
        val a = start.then(Tune.SetOwn("shadow", "2"), Tune.SetOwn("voice", "0"))
        assertEquals(mapOf("shadow" to "2", "voice" to "0"), a.own)
        // The preset's own value is not a change.
        assertEquals(mapOf("voice" to "0"), a.then(Tune.SetOwn("shadow", "1")).own)
        // A preset sets the whole picture and leaves the rest alone.
        val b = a.then(Tune.Preset("high"))
        assertEquals("high", b.preset)
        assertEquals(mapOf("voice" to "0"), b.own)
        assertEquals("2", tuner.launchTweaks(withPresets, b)["shadow"])
        assertEquals(Tuned(defaults), b.then(Tune.ResetAll))
    }

    @Test fun aQuickPresetStaysWhenTheDefaultsChange() {
        val a = Tuned(defaults).then(Tune.Quick("quality"))
        assertEquals("quality", a.quick)
        assertTrue(a.profile.overrides.containsAll(listOf(ProfileKeys.SCALE, ProfileKeys.FPS, ProfileKeys.POWER)))
        val b = a.then(Tune.Quick(null))
        assertNull(b.quick)
        assertTrue(b.profile.overrides.isEmpty())
    }

    @Test fun changesSurviveAFile() {
        val all = listOf(Tune.Set(ProfileKeys.FPS, 45), Tune.Set(ProfileKeys.SCALE, 0.8f), Tune.Set(ProfileKeys.LAYOUT, null), Tune.Set(ProfileKeys.HUD, true),
            Tune.Set(ProfileKeys.POWER, PowerProfile.PERFORMANCE.name), Tune.Reset(ProfileKeys.FPS), Tune.SetOwn("shadow", "2"), Tune.ResetOwn("shadow"),
            Tune.Preset("high"), Tune.Preset(null), Tune.Quick("auto"), Tune.Quick(null), Tune.ResetAll)
        val back = all.map { Tune.of(JSONObject(it.toJson().toString()))!! }
        // The same steps give the same settings, whichever side of the file they come from.
        for (n in 1..all.size) assertEquals(Tuned(defaults).then(*all.take(n).toTypedArray()), Tuned(defaults).then(*back.take(n).toTypedArray()))
        assertNull(Tune.of(JSONObject("""{"do":"set","key":"somethingElse","value":1}""")))
        assertNull(Tune.of(JSONObject("""{"do":"format"}""")))
    }

    // ---- The list ----------------------------------------------------------------------------

    /** The settings page as the player uses it: its lines, and the list over them. */
    private inner class Screen {
        var at by mutableStateOf(Tuned(defaults))
        var left = 0
        val heard = ArrayList<String>()
        private var clock = 0L
        private val feel = Feel(object : Speaker { override fun say(sound: String, left: Float, right: Float) { heard += sound }; override fun tick(how: Tick) = Unit })
        val lists = SheetController(feel, Layers()) { clock += 1000; clock }
        val page = LinesPage(Around(feel, lists, {}, { left++ }, { Look.HOUSE }, { null }), "Settings") {
            tuningSections(withPresets, at, tuner, TuneContext(device, emptyList(), ButtonGlyphStyle.XBOX), "System driver", { at = tuner.apply(withPresets, at, it) }).filter { it.rows.isNotEmpty() }
        }
        val list get() = lists.state.value.lastOrNull()
        fun press(vararg codes: Int) = codes.forEach { c -> if (list != null) lists.press(c) else Act.of(c)?.let { if (!page.press(it, false) && it == Act.BACK) left++ } }
        fun goTo(id: SectionId, row: String) { page.show(id); page.choose((0 until page.count).first { page.keyOf(it) == row }) }
        fun shadow() = tuner.launchTweaks(withPresets, at)["shadow"]
    }

    private val down = KeyEvent.KEYCODE_DPAD_DOWN
    private val a = KeyEvent.KEYCODE_BUTTON_A; private val b = KeyEvent.KEYCODE_BUTTON_B; private val x = KeyEvent.KEYCODE_BUTTON_X

    @Test fun nothingChangesUntilPicked() = Screen().run {
        goTo(SectionId.GRAPHICS, "port:shadow")
        press(a); assertNotNull(list)
        press(down); assertEquals("1", shadow())
        press(b); assertNull(list); assertEquals("1", shadow()); assertEquals("Back only closed the list", 0, left)
        press(a, down, a); assertEquals("2", shadow()); assertNull(list)
        press(x); assertTrue("X takes the change back", at.own.isEmpty())
    }

    @Test fun oneTapForASwitch() = Screen().run {
        goTo(SectionId.SOUND, "port:voice")
        press(a); assertEquals("0", at.own["voice"]); assertNull(list)
        press(a); assertTrue(at.own.isEmpty())
        press(KeyEvent.KEYCODE_DPAD_LEFT); assertEquals("left is off", "0", at.own["voice"])
        press(KeyEvent.KEYCODE_DPAD_RIGHT); assertTrue("right is on", at.own.isEmpty())
    }

    @Test fun anyNumberCanBeTyped() = Screen().run {
        goTo(SectionId.PERFORMANCE, "set:${ProfileKeys.FPS}")
        press(a); repeat(30) { press(down) }; press(a)
        assertNotNull("Custom is the last line", list?.typing)
        press(KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_7); assertEquals(47, list?.typing?.number)
        press(KeyEvent.KEYCODE_DEL); assertEquals(4, list?.typing?.number)
        press(KeyEvent.KEYCODE_7, b); assertNull("Back leaves only the number", list?.typing); assertNotNull(list); assertNull(at.profile.fpsCap.takeIf { it == 47 })
        press(a, KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_7, a); assertEquals(47, at.profile.fpsCap); assertNull(list)
    }

    /** An older pack still lets the player choose the launcher's pad. There is none any more, and without the game's own nobody could play by touch. */
    @Test fun aGameNeverGetsThePadThatIsGone() {
        val old = GpackReader.readPortSettings(JSONObject("""{"settings":[{"key":"touch_layout","label":"Touch buttons","default":"game","options":[{"value":"game","label":"Made for it"},{"value":"standard","label":"Standard"}]}]}"""))
        val game = withPresets.copy(portSettings = withPresets.portSettings + old)
        assertEquals("game", tuner.launchTweaks(game, tuner.apply(game, Tuned(tuner.defaults), Tune.SetOwn("touch_layout", "standard")))["touch_layout"])
        assertNull("a game without that choice is told nothing", tuner.launchTweaks(withPresets, Tuned(tuner.defaults))["touch_layout"])
    }
}
