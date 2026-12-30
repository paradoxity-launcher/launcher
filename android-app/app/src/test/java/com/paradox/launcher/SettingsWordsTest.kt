// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import android.view.KeyEvent
import com.paradox.launcher.gpack.GpackReader
import com.paradox.launcher.hardware.DeviceTier
import com.paradox.launcher.model.GameProfile
import com.paradox.launcher.model.PortSetting
import com.paradox.launcher.model.ProfileKeys
import com.paradox.launcher.settings.ChoiceRow
import com.paradox.launcher.settings.DeviceContext
import com.paradox.launcher.settings.NumberPad
import com.paradox.launcher.settings.NumberSpec
import com.paradox.launcher.settings.Option
import com.paradox.launcher.settings.PlainWords
import com.paradox.launcher.settings.SectionId
import com.paradox.launcher.settings.SettingsCatalog
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Names, places, numbers and presets: what the kit's docs/SETTINGS.md promises. */
class SettingsWordsTest {
    private fun ctx(tier: DeviceTier, hz: Int = 60) = DeviceContext(tier, hz, 6.0, "GPU", 1920, 1080)

    private fun setting(label: String, group: String, desc: String, vararg options: Pair<String, String>, extra: String = ""): PortSetting {
        val opts = options.joinToString(",") { (v, l) -> """{"value":"$v","label":"$l","impact":{"gpu":"low"}}""" }
        val json = """{"settings":[{"key":"k_${label.filter { it.isLetter() }}","label":"$label","group":"$group","desc":"$desc","options":[$opts]$extra}]}"""
        return GpackReader.readPortSettings(JSONObject(json)).single()
    }

    private val render = setting("Internal resolution", "Display", "How many times 480p the game renders at.",
        "0" to "Auto (match screen)", "1" to "1x (480p)", "2" to "2x (960p)", "3" to "3x (1440p)")
    private val limit = setting("Frame rate limit", "Picture", "30 saves battery.", "auto" to "60", "30" to "30")

    @Test fun sameThingSameNameInEveryGame() {
        fun name(l: String) = PlainWords.shown(setting(l, "Quality", "x", "0" to "Off", "1" to "On")).label
        assertEquals("Resolution", name("Internal resolution"))
        assertEquals("Anti-aliasing", name("Anti-aliasing (MSAA)"))
        assertEquals("Anti-aliasing", name("Edge smoothing"))
        assertEquals("Dynamic resolution", name("Lowest 3D detail"))
        assertEquals("Sharpness", name("Sharpening"))
        assertEquals("Reflections", name("Reflections"))     // a good name stays
        assertTrue(PlainWords.isPreset(setting("Picture mode", "Picture", "x", "a" to "A")))
    }

    @Test fun everySettingHasOneHome() {
        assertEquals(SectionId.PERFORMANCE, PlainWords.shown(render).section)
        assertEquals(SectionId.CONTROLS, PlainWords.shown(setting("Keyboard layout", "Keyboard", "x", "a" to "A")).section)
        assertEquals("World", PlainWords.shown(setting("Grass distance", "World", "x", "a" to "A")).group)
        assertEquals(SectionId.SOUND, PlainWords.shown(setting("Music", "World", "x", "a" to "A", extra = ""","section":"sound"""")).section)
        // The launcher's own copy of these is not shown for such a game.
        assertEquals(setOf(ProfileKeys.SCALE, ProfileKeys.FPS), PlainWords.ownedBy(listOf(render, limit)))
    }

    @Test fun textsHaveNoConsolesOrDeveloperWords() {
        fun desc(d: String) = PlainWords.shown(setting("Something", "World", d, "a" to "A")).desc
        assertEquals("Smears fast movements.", desc("Smears fast movements, as on the PS4."))
        assertEquals("Character shadows.", desc("Character shadows (an extra render pass each frame)."))
        assertEquals("Particles of magic, fire and weather.", desc("Particles of magic, fire and weather. Far: beyond the PS4."))
        assertEquals("", PlainWords.shown(setting("Something", "World", "Particles of magic. Far: beyond the PS4.", "a" to "A")).note)
        assertEquals("High", PlainWords.option(render, "High (PS4)"))
        assertEquals("Original", PlainWords.option(render, "PS4 original"))
        assertEquals("From preset", PlainWords.option(render, "As picture mode"))
        assertEquals("60 FPS", PlainWords.option(limit, "60"))
        assertEquals("70%", PlainWords.option(render, "70 % (PS4)"))
        assertEquals("Auto", PlainWords.option(render, "Automatic"))
        fun note(d: String) = PlainWords.shown(setting("Something", "World", d, "a" to "A")).note
        assertEquals("Solid: they stay. Clear: they fade.", note("Things in the way. Solid: they stay. Clear: they fade."))
        assertEquals("one choice's text was left out", "", note("Things in the way. Solid: they stay. Clear: as the PS4 has it."))
        assertEquals("480p", PlainWords.option(render, "1x (480p)"))
        assertEquals(PlainWords.Choice("Off", "30 FPS"), PlainWords.split("Off (30 fps)"))
        assertEquals(PlainWords.Choice("Low", "Less memory"), PlainWords.split("Low (less GPU memory)"))
        assertEquals(PlainWords.Choice("Low", "Soft edges"), PlainWords.split("Low (x)", "Soft edges"))
        assertEquals("Smooth", PlainWords.option(setting("VSync", "Performance", "x", "1" to "On", "0" to "Off"), "On"))
    }

    @Test fun numbersOnlyWhereTheGameTakesThem() {
        val n = PlainWords.number(render)!!
        assertEquals(480, n.step)
        assertEquals("4", n.value(1920))
        assertEquals(960, n.shown("2"))
        assertNull("the game knows only the listed values", PlainWords.number(limit))
        assertNull(PlainWords.number(setting("Resolution", "Picture", "x", "0.5" to "540p", "1" to "1080p")))
        val declared = setting("Sharpness", "Picture", "x", "0" to "Off", "0.35" to "Medium",
            extra = ""","number":{"unit":"%","step":5,"usual":[0,100],"per":100}""").let { PlainWords.number(it)!! }
        assertEquals("0.35", declared.value(35))
        assertEquals("1", declared.value(100))
        assertEquals(35, declared.shown("0.35"))
        assertNull("nonsense is ignored", PlainWords.number(setting("X", "Picture", "x", "0" to "Off", extra = ""","number":{"usual":[5,5]}""")))
    }

    @Test fun aChosenNumberIsNotCappedByThePreset() {
        val preset = mapOf("render_scale" to "0", "max_render_scale" to "2")
        assertEquals("2", SettingsCatalog.launchTweaks(preset, emptyMap())["max_render_scale"])
        assertEquals("2", SettingsCatalog.launchTweaks(preset, mapOf("render_scale" to "0"))["max_render_scale"])
        assertEquals("3", SettingsCatalog.launchTweaks(preset, mapOf("render_scale" to "3"))["max_render_scale"])
        assertEquals("5", SettingsCatalog.launchTweaks(emptyMap(), mapOf("render_scale" to "5"))["max_render_scale"])
        assertNull(SettingsCatalog.launchTweaks(emptyMap(), mapOf("render_scale" to "2"))["max_render_scale"])
        assertNull(SettingsCatalog.launchTweaks(emptyMap(), mapOf("anisotropy" to "16"))["max_anisotropy"])
    }

    @Test fun theGamesOwnSettingDecides() {
        val global = GameProfile(resolutionScale = 0.5f, fpsCap = 30)
        val p = SettingsCatalog.launchProfile(global, listOf(render, limit), emptyMap(), 120)
        assertEquals(1f, p.resolutionScale)
        assertEquals(60, p.fpsCap)
        assertEquals(30, SettingsCatalog.launchProfile(global, listOf(limit), mapOf(limit.key to "30"), 120).fpsCap)
        // Set for this very game: kept, and its page shows it.
        val own = global.copy(overrides = setOf(ProfileKeys.FPS, ProfileKeys.SCALE))
        assertEquals(30, SettingsCatalog.launchProfile(own, listOf(render, limit), emptyMap(), 120).fpsCap)
        assertEquals(0.5f, SettingsCatalog.launchProfile(own, listOf(render, limit), emptyMap(), 120).resolutionScale)
        // A game without its own settings follows the launcher.
        assertEquals(global, SettingsCatalog.launchProfile(global, emptyList(), emptyMap(), 120))
    }

    @Test fun presetsTurnToCustom() {
        for (tier in DeviceTier.entries) for (hz in listOf(60, 90, 120, 144)) {
            val c = ctx(tier, hz)
            val all = SettingsCatalog.quickPresets(c)
            for (p in all) assertEquals("$tier $hz ${p.id}", p.id, SettingsCatalog.matchPreset(all, p.id) { p.values[it] }?.id)
            // Every value a preset sets is one the lists offer, so the rows below never look odd.
            for (p in all) for ((k, v) in p.values)
                assertTrue("$k $v", SettingsCatalog.def(k).options(c, emptyList(), com.paradox.launcher.settings.Scope.GLOBAL).any { SettingsCatalog.same(it.value, v) })
            assertNull(SettingsCatalog.matchPreset(all, "auto") { k -> if (k == ProfileKeys.FPS) 47 else all[0].values[k] })
        }
    }

    @Test fun anyNumberIsAnswered() {
        val c = ctx(DeviceTier.MID)
        for (key in listOf(ProfileKeys.SCALE, ProfileKeys.FPS, ProfileKeys.DEADZONE)) {
            val d = SettingsCatalog.def(key).number!!(c)
            val s = NumberSpec(d.unit, 50, d.lo, d.hi, d.step, {}, d.fix, d.note, d.impact)
            for (n in 0..9999) {
                val used = s.fix(n)
                assertEquals("$key $n", used, s.fix(used))
                assertEquals("$key $n", used, d.read(d.write(used)))
                if (used != n) assertNotNull("$key $n is changed without saying so", s.advice(n))
            }
        }
        val fps = SettingsCatalog.def(ProfileKeys.FPS).number!!(c)
        assertEquals(1, fps.fix(0))
        assertEquals(500, fps.fix(500))
        assertNotNull(fps.note(61))
        assertNull(fps.note(60))
    }

    @Test fun stepsAreExplained() {
        val s = NumberSpec("p", 960, 480, 3840, 480, {}, fix = { n -> (Math.round(n / 480f) * 480).coerceAtLeast(480) })
        assertEquals("This works in steps of 480p. It will use 960p.", s.advice(1000))
        assertNull(s.advice(1440))
        assertEquals("The least that works here is 480p.", s.advice(0))
    }

    @Test fun theListEndsWithCustom() {
        val n = NumberSpec("%", 72, 30, 100, 1, {})
        val named = listOf(Option("50%", 0.5f), Option("100%", 1f))
        val typed = ChoiceRow("a", "A", "", named + Option("72%", 0.72f), 2, {}, number = n, levels = 2)
        assertEquals(3, typed.entries)
        assertEquals("the mark sits on Custom", typed.levels, typed.index)
        val plain = ChoiceRow("b", "B", "", named, 0, {})
        assertEquals(2, plain.entries)
        assertFalse(ChoiceRow("c", "C", "", listOf(Option("Off", 0), Option("On", 1)), 0, {}, number = n).isSwitch)
    }

    @Test fun everyKeyOfThePadCanBeReached() {
        val dirs = listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)
        val seen = mutableSetOf(NumberPad.VALUE)
        val todo = ArrayDeque(seen)
        while (todo.isNotEmpty()) { val at = todo.removeFirst(); for (d in dirs) NumberPad.move(at, d).let { if (seen.add(it)) todo.add(it) } }
        assertEquals((0..13).toSet(), seen)
        for (k in NumberPad.KEYS) assertEquals(k, NumberPad.keyAt(NumberPad.placeOf(k)))
        assertNull(NumberPad.keyAt(NumberPad.USE))
    }
}
