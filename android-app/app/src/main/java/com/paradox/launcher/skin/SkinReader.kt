// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.skin

import androidx.compose.ui.graphics.Color
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reads a `skin.json`. Nothing in it can stop the launcher: a field nobody knows is passed over, and a part that can't
 * be understood looks like the house instead. Only the part, never the whole skin.
 */
object SkinReader {
    /** What this launcher understands. A skin with another number gets the house look. */
    const val FORMAT = 1

    /** Null when it isn't a skin for this launcher. */
    fun read(id: String, text: String): Skin? {
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return null
        if (o.optInt("format") != FORMAT) return null
        val house = HouseSkin.skin
        return house.copy(
            id = id,
            word = Word.entries.firstOrNull { it.key == o.optString("word") } ?: house.word,
            pixel = o.optBoolean("pixel") && !o.optBoolean("partial"),
            colours = o.part("colours", house.colours) { colours(it, house.colours) },
            letters = o.part("letters", house.letters, ::letters),
            home = o.part("home", house.home, ::home),
            pages = o.part("pages", house.pages) { p ->
                PageArt(p.file("achievements"), p.file("settings"), p.tone("shade"), p.optBoolean("blur"), p.file("line"))
            },
            button = o.part("button", house.button, ::pieces),
            row = o.part("row", house.row, ::pieces),
            tab = o.part("tab", house.tab, ::pieces),
            panel = o.part("panel", house.panel) { p -> piece(p).also { require(!it.bare) } },
            cell = o.part("cell", house.cell) { p -> pieces(p, house.cell.on) },
            photo = o.part("photo", house.photo, ::photo),
            slider = o.part("slider", house.slider) { p ->
                SliderArt(p.piece("track") ?: Piece(), p.piece("fill"), p.piece("knob"))
            },
            popup = o.part("popup", house.popup, ::popup),
            loading = o.part("loading", house.loading, ::loading),
            goals = o.part("goals", null) { p ->
                GoalSheet(p.need("file"), p.count("columns", 1), p.count("rows", 1), p.optInt("states", 1).coerceIn(1, 3), p.number("room") ?: 0f,
                    p.optJSONArray("full")?.let { a -> (0 until a.length()).map { a.getInt(it) }.toSet() }.orEmpty())
            },
            signs = o.part("signs", null) { signs(it, dots = it.optBoolean("pixel", o.optBoolean("pixel"))) },
            sounds = o.part("sounds", emptyMap()) { p -> p.keys().asSequence().mapNotNull { k -> p.file(k)?.let { k to it } }.toMap() },
            counter = o.optString("counter").takeIf { it == "left" || it == "right" },
            square = o.part("square", null, ::pieces),
            partial = o.optBoolean("partial")
        )
    }

    private inline fun <T> JSONObject.part(name: String, house: T, read: (JSONObject) -> T): T =
        optJSONObject(name)?.let { runCatching { read(it) }.getOrNull() } ?: house

    private fun colours(p: JSONObject, house: Colours) = Colours(
        p.tone("ink") ?: house.ink, p.tone("dim") ?: house.dim, p.tone("mark") ?: house.mark, p.tone("floor") ?: house.floor, p.tone("next"))

    private fun letters(p: JSONObject): Letters {
        val plain = Letters()
        return Letters(
            text = p.file("text"), title = p.file("title"), size = p.number("size")?.coerceIn(16f, 40f) ?: plain.size, big = p.number("big")?.coerceIn(20f, 48f),
            line = p.number("line")?.coerceIn(1f, 1.8f) ?: plain.line, shadow = p.tone("shadow"), glow = p.tone("glow"), down = p.number("down") ?: 0f)
    }

    private fun home(p: JSONObject) = HomeArt(
        back = p.file("back"), keep = when (p.optString("keep")) { "left" -> 0f; "right" -> 1f; else -> 0.5f }, shade = (p.number("shade") ?: 0f).coerceIn(0f, 1f),
        figure = p.optJSONObject("figure")?.let { f -> f.sides("at")?.let { Figure(f.need("file"), it.a, it.b, it.c, it.d) } },
        logo = p.file("logo"), logoInBack = p.sides("logo_in_back"), music = p.file("music"))

    private fun pieces(p: JSONObject): Pieces = pieces(p, null)

    private fun pieces(p: JSONObject, on: Piece?): Pieces =
        Pieces(p.piece("plain"), p.piece("on") ?: requireNotNull(on), left = p.optString("align") == "left")

    private fun photo(p: JSONObject) = p.optJSONObject("words").let { w ->
        Photo(piece(p), p.sides("hole"), p.number("shape")?.coerceIn(0.4f, 3f) ?: 1.6f, p.optInt("columns", 2).coerceIn(2, 4),
            w?.sides("at"), w?.tone("fill"), w?.tone("ink"))
    }

    private fun popup(p: JSONObject): PopupArt {
        val house = HouseSkin.skin.popup
        val at = p.optJSONArray("at")
        return PopupArt(piece(p).also { require(!it.bare) }, at?.getDouble(0)?.toFloat() ?: house.right, at?.getDouble(1)?.toFloat() ?: house.top,
            p.number("high") ?: house.high, p.number("wide") ?: 0f, p.number("gap") ?: 16f, p.number("picture"))
    }

    private fun loading(p: JSONObject) = LoadingArt(
        back = p.file("back"), shade = p.tone("shade"),
        strip = p.optJSONObject("strip")?.let { Strip(it.need("file"), it.count("pictures", 1), (it.number("seconds") ?: 1f).coerceAtLeast(0.2f), it.number("size") ?: 96f) },
        turn = p.optJSONObject("turn")?.let { Turn(it.need("file"), it.number("size") ?: 300f, it.optInt("steps", 0).coerceAtLeast(0), (it.number("seconds") ?: 1f).coerceAtLeast(0.2f)) },
        bar = p.piece("bar"), flash = p.tone("flash"))

    private fun signs(p: JSONObject, dots: Boolean): SignSheet {
        val at = p.getJSONObject("at")
        val boxes = at.keys().asSequence().associateWith { k -> at.getJSONArray(k).let { SignBox(it.getInt(0), it.getInt(1), it.getInt(2)) } }
        // A set is whole, or all of it is the house's. Never two styles beside each other.
        require(SignNames.all.all { it in boxes })
        return SignSheet(p.need("file"), p.count("high", 1), boxes, dots)
    }

    private fun JSONObject.piece(name: String): Piece? = optJSONObject(name)?.let(::piece)

    private fun piece(p: JSONObject): Piece {
        val under = p.optString("under")
        val pad = p.optJSONArray("pad")
        val size = p.optJSONArray("size")
        val cut = p.sides("cut")
        return Piece(
            file = p.file("file"), cut = cut?.takeIf { it.most > 0f }, edge = p.number("edge") ?: 24f,
            wide = size?.getDouble(0)?.toFloat(), tall = size?.getDouble(1)?.toFloat(),
            fill = fill(p.opt("fill")), across = p.optBoolean("across"),
            line = p.tone("line"), outline = p.tone("outline"),
            under = colour(under), underFile = under.takeIf { it.isFile() },
            corner = p.sides("corner"), out = p.sides("out") ?: Sides.NONE, ink = p.tone("ink"), note = p.tone("note"),
            padLeft = pad?.getDouble(0)?.toFloat(), padRight = pad?.getDouble(1)?.toFloat(),
            dot = (p.number("dot") ?: 3f).coerceIn(1f, 12f), inside = p.sides("inside"), high = p.number("high"))
    }

    /** `"#rrggbb"`, `"ink"`, or a list of them. Each may name its place: `"#277a18 45%"`. */
    private fun fill(value: Any?): List<Shade> = when (value) {
        is String -> listOf(shade(value))
        is JSONArray -> (0 until value.length()).map { shade(value.getString(it)) }
        else -> emptyList()
    }

    private fun shade(text: String): Shade {
        val at = text.substringAfter(' ', "").removeSuffix("%").toFloatOrNull()?.div(100)?.coerceIn(0f, 1f)
        val word = text.substringBefore(' ')
        return if (word == "ink") Shade(null, at) else Shade(requireNotNull(colour(word)), at)
    }

    private val hex = Regex("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?")
    private val fileName = Regex("[A-Za-z0-9_-]+\\.(webp|png|jpg|wav|mp3|ogg|m4a|woff|ttf|otf)")

    /** `#rrggbb` or `#rrggbbaa`. */
    fun colour(text: String?): Color? {
        if (text == null || !hex.matches(text)) return null
        val rgb = text.substring(1, 7).toLong(16)
        val alpha = if (text.length == 9) text.substring(7).toLong(16) else 0xFF
        return Color((alpha shl 24) or rgb)
    }

    /** A name without a folder, of a kind the launcher can read. Anything else is no file. */
    fun String.isFile(): Boolean = fileName.matches(this)

    // Not called colour: inside it that name would mean itself.
    private fun JSONObject.tone(name: String): Color? = colour(optString(name))
    private fun JSONObject.file(name: String): String? = optString(name).takeIf { it.isFile() }
    private fun JSONObject.need(name: String): String = requireNotNull(file(name))
    private fun JSONObject.count(name: String, least: Int): Int = getInt(name).also { require(it >= least) }
    private fun JSONObject.number(name: String): Float? = if (has(name)) optDouble(name).toFloat().takeIf { it.isFinite() } else null

    /** One number for all four sides, or a list of four. */
    private fun JSONObject.sides(name: String): Sides? {
        val all = opt(name)
        if (all is Number) return Sides(all.toFloat())
        val four = all as? JSONArray ?: return null
        require(four.length() == 4)
        fun side(n: Int) = four.getDouble(n).toFloat()
        return Sides(side(0), side(1), side(2), side(3))
    }
}
