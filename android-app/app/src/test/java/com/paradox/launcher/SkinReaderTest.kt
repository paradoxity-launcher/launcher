// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import androidx.compose.ui.graphics.Color
import com.paradox.launcher.parts.placed
import com.paradox.launcher.saves.CloudMark
import com.paradox.launcher.skin.HouseSkin
import com.paradox.launcher.skin.Shade
import com.paradox.launcher.skin.SignNames
import com.paradox.launcher.skin.SignSet
import com.paradox.launcher.skin.SkinReader
import com.paradox.launcher.skin.Word
import com.paradox.launcher.ui.buttons.PadButton
import com.paradox.launcher.ui.theme.ParadoxTokens.House
import java.io.File
import kotlin.math.max
import kotlin.math.min
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a `skin.json` may say, and what happens when it says something wrong: the kit's docs/SKINS.md. */
class SkinReaderTest {
    private val samples = File("../../tools/skin/samples")
    private val whole = File(samples, "lighthouse/skin.json").readText()
    private val house = HouseSkin.skin

    private fun with(change: JSONObject.() -> Unit) = requireNotNull(SkinReader.read("lighthouse", JSONObject(whole).apply(change).toString()))

    @Test fun ourOwnSample() {
        val s = requireNotNull(SkinReader.read("lighthouse", whole))
        assertEquals(Word.CHALLENGES, s.word)
        assertEquals(Color(0xFFFFCE8A), s.colours.mark)
        assertEquals(21f, s.letters.size)
        assertEquals("back.webp", s.home.back)
        assertEquals(26f, s.button.on.cut?.most)
        assertEquals("plate_on.webp", s.button.on.file)
        assertEquals(24, s.loading.turn?.steps)
        assertEquals(3, s.goals?.states)
        assertEquals("the signs of the controllers, those for the texts of a game and the six clouds", SignNames.all.size + SignNames.more.size + CloudMark.entries.size, s.signs?.at?.size)
        assertEquals("move.wav", s.sounds["move"])
        assertEquals("letters.woff", s.letters.text)
        assertEquals("music.mp3", s.home.music)
        assertEquals(setOf("plate.webp", "plate_on.webp", "lens.webp", "goals.webp", "signs.webp"), s.pictures())
    }

    @Test fun aSkinThatSaysNothingIsTheHouse() {
        val s = requireNotNull(SkinReader.read("bare", File(samples, "bare/skin.json").readText()))
        assertEquals(house.button, s.button)
        assertEquals(house.panel, s.panel)
        assertNull(s.signs)
        assertTrue(s.pictures().isEmpty())
    }

    @Test fun notOneOfOurs() {
        for (text in listOf("", "no", "[]", "{}", """{"format": 2}""", """{"format": "one"}""")) assertNull(text, SkinReader.read("x", text))
    }

    @Test fun aBrokenPartIsTheHousesAndTheRestStays() {
        assertEquals(house.button, with { put("button", JSONObject("""{"plain": {"fill": "#112233"}}""")) }.button)
        assertEquals(house.panel, with { put("panel", JSONObject()) }.panel)
        assertEquals(house.popup, with { put("popup", JSONObject("""{"at": [1]}""")) }.popup)
        assertNull(with { put("goals", JSONObject("""{"file": "goals.webp", "columns": 0, "rows": 3}""")) }.goals)
        assertNull(with { put("goals", JSONObject("""{"columns": 5, "rows": 3}""")) }.goals)
        assertEquals(house.row, with { put("row", JSONObject("""{"on": {"cut": [1, 2]}}""")) }.row)
        assertEquals(house.button, with { put("button", JSONObject("""{"on": {"fill": "red"}}""")) }.button)
        // Something nobody knows is passed over.
        assertEquals("back.webp", with { put("shine", JSONObject("""{"on": 1}""")); getJSONObject("home").put("sparkle", 7) }.home.back)
    }

    @Test fun aSetOfSignsIsWholeOrTheHouses() {
        for (name in listOf("x_BOTTOM", "n_L2", "UPDOWN", "k_SIDE")) assertNull(name, with { getJSONObject("signs").getJSONObject("at").remove(name) }.signs)
        assertEquals(45, SignNames.all.toSet().size)
        // Every button of every controller has a name in the set.
        for (set in SignSet.entries) if (set != SignSet.KEYS) for (b in PadButton.entries) assertTrue("$set $b", SignNames.of(set, b) in SignNames.all)
    }

    @Test fun aFileIsANameAndNothingElse() {
        for (bad in listOf("../logo.webp", "a/logo.webp", "C:logo.webp", "logo", "logo.webp.exe", "logo.svg", "", "lo go.webp", "/logo.webp"))
            assertNull(bad, with { getJSONObject("home").put("logo", bad) }.home.logo)
        assertEquals("Logo_2-b.png", with { getJSONObject("home").put("logo", "Logo_2-b.png") }.home.logo)
    }

    @Test fun colours() {
        assertEquals(Color(0x40010203), SkinReader.colour("#01020340"))
        assertEquals(Color(0xFF0A0B0C), SkinReader.colour("#0a0B0c"))
        for (bad in listOf(null, "", "#fff", "red", "#12345", "#1234567", "#gggggg", "112233")) assertNull(bad, SkinReader.colour(bad))
    }

    @Test fun numbersOutsideTheirLimitsAreBroughtBack() {
        val s = with { getJSONObject("letters").put("size", 400).put("line", 0); getJSONObject("home").put("shade", 9); put("button", JSONObject("""{"on": {"fill": "ink", "dot": 0}}""")) }
        assertEquals(40f, s.letters.size)
        assertEquals(1f, s.letters.line)
        assertEquals(1f, s.home.shade)
        assertEquals(1f, s.button.on.dot)
    }

    @Test fun theColoursOfAFillStandInOrder() {
        fun at(vararg places: Float?) = placed(places.map { Shade(Color.Red, it) }).map { it.at }
        assertEquals(listOf(0f, 1f), at(null, null))
        assertEquals(listOf(0f, 0.5f, 1f), at(null, null, null))
        assertEquals(listOf(0f, 0.45f, 0.725f, 1f), at(null, 0.45f, null, null))
        // A place before the one in front of it moves there, as in a browser.
        assertEquals(listOf(0.6f, 0.6f, 1f), at(0.6f, 0.2f, null))
        assertEquals(listOf<Float?>(null), at(null))
    }

    @Test fun theHouseCanBeRead() {
        fun light(c: Color): Double {
            fun part(v: Float) = v.toDouble().let { if (it <= 0.03928) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
            return 0.2126 * part(c.red) + 0.7152 * part(c.green) + 0.0722 * part(c.blue)
        }
        fun over(c: Color, ground: Color) = Color(c.red * c.alpha + ground.red * (1 - c.alpha), c.green * c.alpha + ground.green * (1 - c.alpha), c.blue * c.alpha + ground.blue * (1 - c.alpha))
        fun contrast(a: Color, b: Color): Double { val (x, y) = light(a) to light(b); return (max(x, y) + 0.05) / (min(x, y) + 0.05) }
        // What a plate lies on: the room, and at worst a white picture of a game.
        val grounds = listOf("room" to House.room, "panel" to over(House.panel, House.room), "row" to over(House.row, House.room), "plate" to over(House.plate, House.room), "row in a window" to over(House.windowRow, over(House.panel, House.room)))
        for ((name, ground) in grounds) for ((what, ink) in listOf("ink" to House.ink, "dim" to House.dim)) assertTrue("$what on $name: ${contrast(ink, ground)}", contrast(ink, ground) >= 4.5)
        assertTrue(contrast(House.chosenInk, House.chosen) >= 4.5 && contrast(House.chosenNote, House.chosen) >= 4.5 && contrast(House.popupNote, House.chosen) >= 4.5)
        assertTrue(contrast(Color.White, House.sure) >= 4.5 && contrast(House.bad, House.room) >= 4.5 && contrast(House.low, House.room) >= 4.5)
        for (c in listOf(House.faceGreen, House.faceOrange, House.faceBlue, House.facePurple, House.facePink, House.faceYellow, House.faceRed, House.faceSilver, House.seatOne, House.seatTwo, House.seatThree, House.seatFour)) assertTrue("$c", contrast(Color.White, c) >= 4.5)
        assertNotNull(house.panel.fill.firstOrNull())
    }
}
