// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

import com.paradox.launcher.play.PlayFiles
import java.io.File
import kotlin.math.roundToInt
import org.json.JSONObject

/** Where a touch control lies, in dp from the top left of the screen. */
data class Spot(val x: Float, val y: Float, val w: Float, val h: Float)

/** What the player did to one control: moved by a part of the screen (so it fits another phone too), other size, or gone. */
data class TouchPlace(val dx: Float = 0f, val dy: Float = 0f, val scale: Float = 1f, val hidden: Boolean = false) {
    val changed get() = this != TouchPlace()
}

/** The player's own places for one game's touch controls. Anything not in it is where the game or the launcher put it. */
data class TouchPlaces(val of: Map<String, TouchPlace> = emptyMap()) {

    /** Where [key] is now. It never leaves the screen, whatever was saved on another one. */
    fun spot(key: String, from: Spot, width: Float, height: Float): Spot {
        val p = of[key] ?: return from
        val scale = p.scale.coerceIn(MIN, largest(from, width, height))
        val w = from.w * scale
        val h = from.h * scale
        return Spot(
            (from.x + p.dx * width - (w - from.w) / 2).coerceIn(0f, (width - w).coerceAtLeast(0f)),
            (from.y + p.dy * height - (h - from.h) / 2).coerceIn(0f, (height - h).coerceAtLeast(0f)), w, h
        )
    }

    fun hidden(key: String) = of[key]?.hidden == true

    fun with(key: String, place: TouchPlace) = TouchPlaces(if (place.changed) of + (key to place) else of - key)

    fun toJson() = JSONObject().apply {
        of.forEach { (k, p) -> put(k, JSONObject().put("x", p.dx.toDouble()).put("y", p.dy.toDouble()).put("s", p.scale.toDouble()).put("off", p.hidden)) }
    }

    companion object {
        const val MIN = 0.6f
        const val MAX = 2.5f

        /** Not wider or higher than the screen. */
        fun largest(from: Spot, width: Float, height: Float) = minOf(MAX, width / from.w.coerceAtLeast(1f), height / from.h.coerceAtLeast(1f)).coerceAtLeast(MIN)

        fun of(o: JSONObject): TouchPlaces = TouchPlaces(buildMap {
            for (k in o.keys()) {
                val p = o.optJSONObject(k) ?: continue
                fun n(name: String, else_: Double, most: Double) = p.optDouble(name, else_).takeIf { it.isFinite() }?.coerceIn(-most, most)?.toFloat() ?: else_.toFloat()
                val place = TouchPlace(n("x", 0.0, 1.0), n("y", 0.0, 1.0), n("s", 1.0, MAX.toDouble()).coerceAtLeast(MIN), p.optBoolean("off", false))
                if (place.changed) put(k, place)
            }
        })
    }
}

/** One file per game. Only the game's process touches it. */
class TouchPlaceStore(filesDir: File, gameId: String) {
    private val file = File(filesDir, "touch/" + gameId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(80) + "-" + Integer.toHexString(gameId.hashCode()) + ".json")
    fun load(): TouchPlaces = PlayFiles.readJson(file)?.let(TouchPlaces::of) ?: TouchPlaces()
    fun save(places: TouchPlaces) { runCatching { if (places.of.isEmpty()) file.delete() else PlayFiles.writeWhole(file, places.toJson().toString()) } }
}

/** One control of a pad: its name for the player and where it belongs. */
data class TouchControl(val key: String, val name: String, val spot: Spot, /** It opens our menu: it can be moved, but it never goes away. */ val menu: Boolean = false)

/** A pad the game brings itself. A control keeps its place on every screen of the game where it lies in the same spot. */
internal fun PortTouchLayout.controlsFor(width: Float, height: Float): List<TouchControl> {
    fun key(what: String, x: Float, y: Float) = "$what@${(x / width * 50).roundToInt()},${(y / height * 50).roundToInt()}"
    return buildList {
        controls.forEach { c -> add(TouchControl(key("${c.picture ?: c.label}:${c.bits}", c.x, c.y), c.label.ifBlank { if (c.guide) "Menu" else "Button" }, Spot(c.x, c.y, c.w, c.h), c.guide)) }
        stick?.let { add(TouchControl(key("stick", it.x, it.y), "Left stick", Spot(it.x, it.y, it.w, it.w))) }
        if (pointer == null) aim?.let { add(TouchControl(key("aim", it.x, it.y), "Right stick", Spot(it.x, it.y, it.w, it.w))) }
    }
}

/** The same pad with the player's places. [all]: what is hidden is there too, but pale. Only the player who moves them sees that. */
internal fun PortTouchLayout.placed(places: TouchPlaces, width: Float, height: Float, all: Boolean = false): PortTouchLayout {
    if (own) return this
    if (places.of.isEmpty() || width < 1f || height < 1f) return this
    val known = controlsFor(width, height)
    fun now(c: TouchControl) = places.spot(c.key, c.spot, width, height)
    fun gone(c: TouchControl) = !c.menu && places.hidden(c.key)
    val moved = controls.mapIndexedNotNull { i, c -> known[i].takeIf { all || !gone(it) }?.let { now(it).run { c.copy(x = x, y = y, w = w, h = h, pale = gone(it)) } } }
    fun stick(s: PortTouchLayout.Stick?, name: String): PortTouchLayout.Stick? {
        val c = known.firstOrNull { it.key.startsWith("$name@") } ?: return s
        if (s == null || gone(c) && !all) return null
        return now(c).run { PortTouchLayout.Stick(x, y, w, h, s.knob * w / s.w, pale = gone(c)) }
    }
    return copy(controls = moved, stick = stick(stick, "stick"), aim = stick(aim, "aim"))
}
