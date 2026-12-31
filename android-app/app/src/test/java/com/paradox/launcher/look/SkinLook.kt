// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.look

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Typeface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.content.res.ResourcesCompat
import com.paradox.launcher.R
import com.paradox.launcher.places.PartsPage
import com.paradox.launcher.places.PartsSheet
import com.paradox.launcher.shell.Stage
import com.paradox.launcher.skin.HouseSkin
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.SignNames
import com.paradox.launcher.skin.Look
import com.paradox.launcher.skin.SkinFolder
import com.paradox.launcher.skin.signPicture
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.hypot
import kotlin.math.roundToInt
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The same page of parts, dressed. First as our own sample game, then in looks that are broken in every way we could think of. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class SkinLook {
    @get:Rule val temp = TemporaryFolder()
    private val sample = File("../../tools/skin/samples/lighthouse")

    private fun read(folder: File) = SkinFolder(File(temp.root, "letters"), requireNotNull(ResourcesCompat.getFont(RuntimeEnvironment.getApplication(), R.font.archivo_regular))).read("lighthouse", folder)

    private fun wrong(look: Look, name: String, screen: Screen, sheets: List<PartsSheet> = PartsSheet.entries, long: Boolean = false): List<String> = sheets.flatMap { sheet ->
        val shown = Studio.show(screen) { Stage(touch = screen.touch) { CompositionLocalProvider(LocalSkin provides look) { PartsPage(sheet, long) } } }
        val file = "${name}_${screen.name}_${if (long) "long_" else ""}${sheet.name.lowercase()}"
        shown.check(shown.save(file), look).map { "$file: $it" }
    }

    @Test fun lighthouse() {
        val look = requireNotNull(read(sample))
        assertNotNull(look.text)
        assertNotNull(look.skin.signs)
        assertEquals("", (Screen.all.flatMap { wrong(look, "lighthouse", it) } + wrong(look, "lighthouse", Screen.TV, long = true) + wrong(look, "lighthouse", Screen.SQUARE, long = true)).joinToString("\n"))
    }

    /** What a game writes into its own texts: the same signs, as high as it asks, with air above and below. */
    @Test fun aGameGetsTheSignsAsPictures() {
        val look = requireNotNull(read(sample))
        for (name in SignNames.all + SignNames.more) for (high in listOf(20, 48, 128, 300)) {
            val p = requireNotNull(look.signPicture(name, high)) { name }
            assertEquals(name, high, p.height)
            val dots = IntArray(p.width * p.height).also { p.getPixels(it, 0, p.width, 0, 0, p.width, p.height) }
            fun seen(from: Int, until: Int) = (from * p.width until until * p.width).count { dots[it] ushr 24 > 40 }
            val air = (high * 0.05f).toInt()
            assertEquals("$name $high: nothing touches the edge", 0, seen(0, air) + seen(high - air, high))
            assertTrue("$name $high: there is something on it", seen(high / 4, high * 3 / 4) > p.width * high / 6)
        }
        assertNull("the house has its own", Look.HOUSE.signPicture("x_BOTTOM", 64))
        val lacks = look.with(look.skin.copy(signs = look.skin.signs!!.let { it.copy(at = it.at - "UP") }))
        assertNull("a look without all of them gives none: never two styles in one text", lacks.signPicture("x_BOTTOM", 64))
        assertNull(look.signPicture("x_NOTHING", 64))
        // A pixel game: every dot becomes a square of whole dots.
        val p = requireNotNull(look.with(look.skin.copy(signs = look.skin.signs!!.copy(dots = true))).signPicture("n_START", 300))
        val top = (300 - 2 * look.skin.signs.high) / 2
        assertTrue((0 until 96 * 2 step 2).all { y -> (0 until p.width - 1 step 2).all { x -> p.getPixel(x, top + y).let { it == p.getPixel(x + 1, top + y) && it == p.getPixel(x, top + y + 1) } } })
    }

    /** A copy of the sample with something broken in it. */
    private fun broken(name: String, change: File.(JSONObject) -> Unit): Look? {
        val f = temp.newFolder(name)
        sample.listFiles()!!.filter { it.extension != "mp3" && it.extension != "wav" }.forEach { it.copyTo(File(f, it.name)) }
        val said = JSONObject(File(f, "skin.json").readText())
        f.change(said)
        if (File(f, "skin.json").isFile) File(f, "skin.json").writeText(said.toString())
        return read(f)
    }

    @Test fun whateverIsBrokenItCanBeRead() {
        val house = HouseSkin.skin
        fun JSONObject.piece(part: String, text: String) = put(part, JSONObject(text))
        val looks = listOf(
            "no_picture" to broken("a") { File(this, "plate.webp").delete() }!!.also { assertEquals(house.button.on.fill, it.skin.button.on.fill); assertNull(it.skin.button.plain?.file); assertNull(it.skin.panel.file); assertNotEquals(house.row.on.fill, it.skin.row.on.fill) },
            "no_letters" to broken("b") { File(this, "letters.woff").writeText("no letters") }!!.also { assertNull(it.text) },
            "cut_too_big" to broken("c") { it.getJSONObject("button").getJSONObject("on").put("cut", 900) }!!.also { assertEquals(house.button.on.fill, it.skin.button.on.fill) },
            "signs_outside" to broken("d") { it.getJSONObject("signs").put("high", 700) }!!.also { assertNull(it.skin.signs) },
            "goals_outside" to broken("e") { it.getJSONObject("goals").put("rows", 7) }!!.also { assertNull(it.skin.goals) },
            "white_on_white" to broken("f") { it.piece("button", """{"plain": {"fill": "#ffffff"}, "on": {"fill": "#ffffee", "ink": "#ffffff"}}"""); it.piece("row", """{"plain": {"fill": "#f0f0f0"}, "on": {"fill": "#fff0a0", "ink": "#ffffff"}}"""); it.piece("panel", """{"fill": "#eeeeee"}"""); it.piece("popup", """{"fill": "#ffffff", "note": "#eeeeee"}""") }!!,
            "black_on_black" to broken("g") { it.piece("colours", """{"ink": "#0a0a0a", "dim": "#111111", "mark": "#000000", "floor": "#000000"}""") }!!,
            "grey_on_grey" to broken("h") { it.piece("button", """{"plain": {"fill": "#777777"}, "on": {"fill": "#808080", "ink": "#7a7a7a"}}"""); it.piece("panel", """{"fill": ["#606060", "#9a9a9a"]}""") }!!,
            "a_photo_as_a_button" to broken("i") { it.piece("button", """{"plain": {"file": "back.webp"}, "on": {"file": "play.webp"}}"""); it.piece("row", """{"plain": {"file": "goals.webp"}, "on": {"file": "signs.webp"}}"""); it.piece("panel", """{"file": "goals.webp"}""") }!!,
            "huge_letters" to broken("j") { it.getJSONObject("letters").put("size", 900).put("big", 900).put("line", 90) }!!
        )
        val sheets = listOf(PartsSheet.BUTTONS, PartsSheet.LINES, PartsSheet.SIDE, PartsSheet.MESSAGES, PartsSheet.WINDOW)
        assertEquals("", looks.flatMap { (name, look) -> wrong(look, name, Screen.TV, if (name == "huge_letters") listOf(PartsSheet.PEOPLE) else sheets) }.filter { "hard to read" in it || name(it) != "huge_letters" }.joinToString("\n"))
    }
    private fun name(line: String) = line.substringBefore("_16x9")

    /** The house letters, [k] times as tall in the same size. A font says in its head how many of its own steps make up one size. */
    private fun tall(k: Float): ByteArray {
        val font = File("src/main/res/font/archivo_semibold.ttf").readBytes()
        val b = ByteBuffer.wrap(font)
        val head = b.getInt((0 until b.getShort(4)).map { 12 + it * 16 }.first { String(font, it, 4) == "head" } + 8)
        b.putShort(head + 18, (b.getShort(head + 18) / k).roundToInt().toShort())
        return font
    }

    /** Small letters for text, and tall ones for titles that fill their button already. The small ones grow until they can be read, the tall ones stay. */
    @Test fun twoFonts() {
        fun look(name: String, text: Float, title: Float) = broken(name) { File(this, "letters.woff").writeBytes(tall(text)); File(this, "title.woff").writeBytes(tall(title)); it.getJSONObject("letters").put("title", "title.woff").put("size", 23).put("big", 30) }!!
        val tall = look("o", 0.72f, 1.26f)
        assertEquals(24 / 0.72f, tall.skin.letters.size, 0.8f)
        assertEquals(30f, tall.skin.letters.big!!, 0f)
        val small = look("p", 1.26f, 0.72f)
        assertEquals(23f, small.skin.letters.size, 0f)
        assertEquals(30 / 0.72f, small.skin.letters.big!!, 1f)
        assertEquals("", (wrong(tall, "tall_titles", Screen.TV) + wrong(tall, "tall_titles", Screen.TV, listOf(PartsSheet.BUTTONS), long = true)).joinToString("\n"))
    }

    @Test fun whatIsNoLook() {
        assertNull(broken("k") { File(this, "skin.json").delete() })
        assertNull(broken("l") { it.put("format", 9) })
        assertNull(broken("m") { repeat(80) { i -> File(this, "x$i.webp").writeText("x") } })
        assertNull(broken("n") { File(this, "big.webp").writeBytes(ByteArray(17 shl 20)) })
        assertNull(read(File(temp.root, "nothing")))
    }

    /** The picture of a page out of focus, when the look wants it. The one of the loading stays sharp. */
    @Test fun aSoftPage() {
        val folder = temp.newFolder("soft"); sample.copyRecursively(folder, overwrite = true)
        val file = File(folder, "skin.json"); val all = JSONObject(file.readText())
        fun wide(blur: Boolean): Map<String, Int> {
            file.writeText(all.put("pages", JSONObject().put("achievements", "back.webp").put("settings", "play.webp").put("blur", blur)).apply { getJSONObject("loading").put("back", "play.webp") }.toString())
            val reader = SkinFolder(File(temp.root, "letters"), Typeface.DEFAULT)
            return reader.walls(requireNotNull(reader.read("lighthouse", folder))).mapValues { it.value.width }
        }
        val sharp = wide(false); val soft = wide(true)
        assertTrue("$sharp", sharp.getValue("back.webp") > 400)
        assertEquals(160, soft["back.webp"]); assertEquals(sharp["play.webp"], soft["play.webp"])
    }

    /** The sign lies in the part of the icon that no launcher cuts off, and it is the same one in one colour. */
    @Test fun theIcon() {
        val app = RuntimeEnvironment.getApplication()
        val all = Bitmap.createBitmap(1080, 300, Bitmap.Config.ARGB_8888); val canvas = Canvas(all); canvas.drawColor(0xFF5A6070.toInt())
        for ((n, id) in listOf(R.drawable.ic_launcher_foreground, R.drawable.ic_launcher_monochrome).withIndex()) {
            val one = Bitmap.createBitmap(216, 216, Bitmap.Config.ARGB_8888)
            requireNotNull(app.getDrawable(id)).apply { setBounds(0, 0, 216, 216) }.draw(Canvas(one))
            var dots = 0
            for (y in 0 until 216) for (x in 0 until 216) if (one.getPixel(x, y) ushr 24 > 8) { dots++; assertTrue("$x, $y", hypot(x - 107.5, y - 107.5) <= 66) }
            assertTrue("$dots", dots > 2_000)
            canvas.save(); canvas.translate(30f + n * 250, 42f); canvas.clipPath(Path().apply { addCircle(108f, 108f, 72f, Path.Direction.CW) })
            requireNotNull(app.getDrawable(R.drawable.ic_launcher_background)).apply { setBounds(0, 0, 216, 216) }.draw(canvas); canvas.drawBitmap(one, 0f, 0f, null); canvas.restore()
        }
        canvas.translate(540f, 6f); requireNotNull(app.getDrawable(R.drawable.tv_banner)).apply { setBounds(0, 0, 512, 288) }.draw(canvas)
        File(Studio.out, "icon.png").outputStream().use { all.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
