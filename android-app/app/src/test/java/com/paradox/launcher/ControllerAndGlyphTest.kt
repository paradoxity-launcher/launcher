// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import android.view.KeyEvent
import com.paradox.launcher.input.ControllerCheck
import com.paradox.launcher.input.ControllerDetector
import com.paradox.launcher.input.HoldRepeater
import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.model.ConfirmButton
import com.paradox.launcher.model.LauncherSettings
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.signOf
import com.paradox.launcher.skin.SignNames
import com.paradox.launcher.skin.SignSet
import com.paradox.launcher.ui.buttons.PadButton
import com.paradox.launcher.ui.buttons.padLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerAndGlyphTest {

    private fun classify(vendor: Int = 0, name: String = "", external: Boolean = true, mf: String = "", model: String = "") =
        ControllerDetector.classify(vendor, name, external, mf, model)

    @Test fun vendorIdsWin() {
        assertEquals(ButtonGlyphStyle.XBOX, classify(0x045E, "Some Pad").style)
        assertEquals(ButtonGlyphStyle.PLAYSTATION, classify(0x054C, "Xbox-ish name").style)
        assertEquals(ButtonGlyphStyle.NINTENDO, classify(0x057E).style)
        assertEquals(ButtonGlyphStyle.NINTENDO, classify(0x2DC8).style)
        assertTrue(classify(0x054C).confirmed)
    }

    @Test fun namesWhenVendorUnknown() {
        assertEquals(ButtonGlyphStyle.PLAYSTATION, classify(name = "DualSense Wireless Controller").style)
        assertEquals(ButtonGlyphStyle.PLAYSTATION, classify(name = "Wireless Controller").style)
        assertEquals(ButtonGlyphStyle.NINTENDO, classify(name = "Pro Controller").style)
        assertEquals(ButtonGlyphStyle.XBOX, classify(name = "Xbox Wireless Controller").style)
    }

    @Test fun retroidBuiltInPadIsNintendo() {
        val r = classify(name = "gpio-keys", external = false, mf = "Retroid", model = "Retroid Pocket 5")
        assertEquals(ButtonGlyphStyle.NINTENDO, r.style)
        assertTrue(r.confirmed)
        assertEquals("device", r.source)
    }

    @Test fun otherPadsWithRetroidIdsAreNotTheBuiltInPad() {
        // Retroid firmware stamps 0x2022:0x3001 onto other pads plugged into the handheld.
        val usb = ControllerDetector.classify(0x2022, "USB Gamepad", true, "Retroid", "Retroid Pocket 5", 0x3001)
        assertFalse(usb.confirmed)
        assertEquals("default", usb.source)
        assertFalse(usb.osSwapped)
        val ds = ControllerDetector.classify(0x2022, "DualSense Wireless Controller", true, "Retroid", "Retroid Pocket 5", 0x3001)
        assertEquals(ButtonGlyphStyle.PLAYSTATION, ds.style)
        // Seen on a handheld: a real Xbox pad beside the built-in one, with the built-in one's ids.
        val xbox = ControllerDetector.classify(0x2022, "Xbox Wireless Controller", true, "Retroid", "Retroid Pocket 5", 0x3001)
        assertEquals(ButtonGlyphStyle.XBOX, xbox.style)
        assertFalse(xbox.osSwapped)
        val own = ControllerDetector.Pad(14, 0x2022, "Retroid Pocket Controller")
        assertEquals(14, ControllerDetector.firstOwn(listOf(ControllerDetector.Pad(12, 0x2022, "Xbox Wireless Controller"), own)))
    }

    @Test fun retroidPadIsNintendoInBothFirmwareModes() {
        // Default "Retroid Pocket" style: codes by label (the right button, printed A, sends BUTTON_A).
        val retro = ControllerDetector.classify(0x2022, "Retroid Pocket Controller", false, "Retroid", "Retroid Pocket 5", 0x3001)
        assertEquals(ButtonGlyphStyle.NINTENDO, retro.style)
        assertEquals("vendor", retro.source)
        assertTrue(retro.osSwapped)
        // "XBox" style: renamed, product 0x3002, codes by position. Labels on the pad stay Nintendo.
        val xbox = ControllerDetector.classify(0x2022, "Xbox Wireless Controller", false, "Retroid", "Retroid Pocket 5", 0x3002)
        assertEquals(ButtonGlyphStyle.NINTENDO, xbox.style)
        assertFalse(xbox.osSwapped)
        // Either Xbox signal alone means Xbox mode (firmware may keep the product id or the name).
        assertEquals(false, ControllerDetector.knownSwap(0x2022, 0x3001, "Xbox Wireless Controller"))
        assertEquals(false, ControllerDetector.knownSwap(0x2022, 0x3002, "Retroid Pocket Controller"))
        // Pads we don't know, and other pads Retroid stamps its ids onto, are left to the check.
        assertNull(ControllerDetector.knownSwap(0x045E, 0x3002, "Xbox Wireless Controller"))
        assertNull(ControllerDetector.knownSwap(0x2022, 0x3001, "USB Gamepad"))
        assertFalse(ControllerDetector.systemSwaps(0x045E, 0x3002, "Xbox Wireless Controller"))
        assertEquals(ButtonGlyphStyle.XBOX, classify(0x045E, "Xbox Wireless Controller").style)
    }

    /** What a Retroid sends for its printed A (right) and B (bottom), per RetroArch's two configs for it. */
    private fun retroidKey(printed: String, xboxMode: Boolean): Int = when (printed) {
        "A" -> if (xboxMode) KeyEvent.KEYCODE_BUTTON_B else KeyEvent.KEYCODE_BUTTON_A
        "B" -> if (xboxMode) KeyEvent.KEYCODE_BUTTON_A else KeyEvent.KEYCODE_BUTTON_B
        else -> error(printed)
    }

    /** The launcher's path for one press: undo the firmware, then the layout's Confirm swap. */
    private fun launcherCode(raw: Int, xboxMode: Boolean, layout: ButtonGlyphStyle): Int {
        val name = if (xboxMode) "Xbox Wireless Controller" else "Retroid Pocket Controller"
        val swapped = ControllerDetector.knownSwap(0x2022, if (xboxMode) 0x3002 else 0x3001, name)!!
        val s = LauncherSettings(glyphStyle = layout)
        return s.glyphStyle.launcherKeyCode(ControllerCheck.positional(raw, swapped), s.swapConfirm)
    }

    @Test fun retroidPrintedAConfirmsInBothSystemModes() {
        for (xboxMode in listOf(false, true)) {
            // Nintendo layout (Auto on a Retroid): the printed A confirms, the printed B goes back.
            assertEquals("A confirms, xboxMode=$xboxMode", KeyEvent.KEYCODE_BUTTON_A,
                launcherCode(retroidKey("A", xboxMode), xboxMode, ButtonGlyphStyle.NINTENDO))
            assertEquals("B backs, xboxMode=$xboxMode", KeyEvent.KEYCODE_BUTTON_B,
                launcherCode(retroidKey("B", xboxMode), xboxMode, ButtonGlyphStyle.NINTENDO))
            // Xbox layout on the same pad: the bottom button (shown as A) confirms.
            assertEquals(KeyEvent.KEYCODE_BUTTON_A, launcherCode(retroidKey("B", xboxMode), xboxMode, ButtonGlyphStyle.XBOX))
        }
        // The sign the launcher draws for Choose is the printed A: the right button of that controller.
        val signs = SignSet.of(ButtonGlyphStyle.NINTENDO)
        assertEquals(SignNames.of(signs, PadButton.RIGHT), signOf(Act.YES, signs)); assertEquals("A", padLabel(ButtonGlyphStyle.NINTENDO, PadButton.RIGHT))
    }

    @Test fun handheldsByWhatIsPrintedOnThem() {
        fun of(maker: String, model: String) = com.paradox.launcher.input.Handhelds.labels(maker, "", model)
        for ((maker, model) in listOf("AYN" to "Odin2", "AYN" to "Odin2 Portal", "AYN" to "Odin3", "Moorechip" to "Retroid Pocket 5", "ANBERNIC" to "RG556", "Unisoc" to "RG406H",
            "AYANEO" to "Pocket ACE", "AYANEO" to "Pocket DMG", "AYANEO" to "Pocket AIR Mini", "MANGMI" to "AIR X", "MagicX" to "One 35")) assertEquals(model, ButtonGlyphStyle.NINTENDO, of(maker, model))
        for ((maker, model) in listOf("AYN" to "Odin2 Mini", "AYN" to "Odin3 Portal", "AYANEO" to "Pocket S", "AYANEO" to "Pocket S2", "AYANEO" to "Pocket EVO", "AYANEO" to "Pocket AIR",
            "KONKR" to "Pocket FIT", "MANGMI" to "Pocket Max", "Logitech" to "GR0006", "Razer" to "Razer Edge 5G", "Powkiddy" to "X28")) assertEquals(model, ButtonGlyphStyle.XBOX, of(maker, model))
        assertEquals(ButtonGlyphStyle.PLAYSTATION, of("ONEXSUGAR", "SUGAR 1"))
        for ((maker, model) in listOf("samsung" to "SM-S918B", "Google" to "Pixel 8", "Ruggear" to "RG540", "Razer" to "Phone 2", "TCL" to "9081X", "AYANEO" to "Pocket DS")) assertNull(model, of(maker, model))
    }

    @Test fun aBuiltInPadThatPosesAsAnotherOne() {
        // By position or by label: only the check can tell, and "device" is what makes it ask.
        val a = classify(0x045E, "Xbox Wireless Controller", external = false, mf = "ANBERNIC", model = "RG556")
        assertEquals(ButtonGlyphStyle.NINTENDO, a.style); assertEquals("device", a.source)
        val odin = ControllerDetector.classify(0x2020, "Odin Controller", true, "AYN", "Odin2", 0x0111)
        assertEquals(ButtonGlyphStyle.NINTENDO, odin.style); assertTrue(odin.osSwapped)
        assertFalse(ControllerDetector.classify(0x2020, "Xbox Wireless Controller", true, "AYN", "Odin2", 0x0112).osSwapped)
        assertNull(ControllerDetector.aynSwap(0x2020, 0x0111, "Odin Controller", ButtonGlyphStyle.XBOX))
        // A real pad next to the built-in one stays what it is.
        fun pad(id: Int, vendor: Int, name: String) = ControllerDetector.Pad(id, vendor, name)
        assertEquals(5, ControllerDetector.firstOwn(listOf(pad(3, 0x054C, "DualSense"), pad(5, 0x045E, "Xbox Wireless Controller"), pad(8, 0x045E, "Xbox Wireless Controller"))))
    }

    @Test fun externalUnknownPadIsUnconfirmedXbox() {
        val r = classify(name = "Generic USB Gamepad", external = true, mf = "Retroid", model = "Retroid Pocket 5")
        assertEquals(ButtonGlyphStyle.XBOX, r.style)
        assertFalse(r.confirmed)
    }

    @Test fun layoutDecidesConfirm() {
        // Xbox / PlayStation: the bottom button (A / ✕) confirms, no swap.
        for (style in listOf(ButtonGlyphStyle.XBOX, ButtonGlyphStyle.PLAYSTATION)) {
            val s = LauncherSettings(glyphStyle = style)
            assertFalse(s.swapConfirm)
            assertEquals(SignNames.of(SignSet.of(style), PadButton.BOTTOM), signOf(Act.YES, SignSet.of(style)))
            assertEquals(if (style == ButtonGlyphStyle.XBOX) "A" else "cross", padLabel(style, PadButton.BOTTOM))
        }
        // Nintendo: A is printed on the right, so the right button (positional BUTTON_B) confirms.
        val s = LauncherSettings(glyphStyle = ButtonGlyphStyle.NINTENDO)
        assertTrue(s.swapConfirm)
        assertEquals(KeyEvent.KEYCODE_BUTTON_A, ButtonGlyphStyle.NINTENDO.launcherKeyCode(KeyEvent.KEYCODE_BUTTON_B, s.swapConfirm))
        assertEquals(KeyEvent.KEYCODE_BUTTON_X, ButtonGlyphStyle.NINTENDO.launcherKeyCode(KeyEvent.KEYCODE_BUTTON_Y, s.swapConfirm))
        // The old Confirm pref no longer matters: either value gives the same Nintendo behaviour.
        for (old in ConfirmButton.entries) assertTrue(s.copy(confirmButton = old).swapConfirm)
    }

    @Test fun controllerCheckSeesTheSystemSwap() {
        // Xbox / PlayStation: the A (✕) button is at the bottom, positional BUTTON_A.
        assertEquals(false, ControllerCheck.osSwapped(ButtonGlyphStyle.XBOX, KeyEvent.KEYCODE_BUTTON_A))
        assertEquals(true, ControllerCheck.osSwapped(ButtonGlyphStyle.PLAYSTATION, KeyEvent.KEYCODE_BUTTON_B))
        // Nintendo: A is on the right, positional BUTTON_B. A Retroid with "swap A/B" on sends BUTTON_A.
        assertEquals(false, ControllerCheck.osSwapped(ButtonGlyphStyle.NINTENDO, KeyEvent.KEYCODE_BUTTON_B))
        assertEquals(true, ControllerCheck.osSwapped(ButtonGlyphStyle.NINTENDO, KeyEvent.KEYCODE_BUTTON_A))
        // X / Y presses don't answer the question.
        assertNull(ControllerCheck.osSwapped(ButtonGlyphStyle.NINTENDO, KeyEvent.KEYCODE_BUTTON_X))
        // A swapped system's codes are made positional again; others pass through.
        assertEquals(KeyEvent.KEYCODE_BUTTON_A, ControllerCheck.positional(KeyEvent.KEYCODE_BUTTON_B, true))
        assertEquals(KeyEvent.KEYCODE_BUTTON_Y, ControllerCheck.positional(KeyEvent.KEYCODE_BUTTON_X, true))
        assertEquals(KeyEvent.KEYCODE_BUTTON_B, ControllerCheck.positional(KeyEvent.KEYCODE_BUTTON_B, false))
        assertEquals(KeyEvent.KEYCODE_DPAD_UP, ControllerCheck.positional(KeyEvent.KEYCODE_DPAD_UP, true))
    }

    @Test fun holdRepeatAcceleratesTo70ms() {
        val seq = generateSequence(290L) { HoldRepeater.nextInterval(it) }.take(10).toList()
        assertEquals(listOf(290L, 232L, 185L, 148L, 118L, 94L, 75L, 70L, 70L, 70L), seq)
    }
}
