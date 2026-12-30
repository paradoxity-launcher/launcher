// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

import android.view.KeyEvent
import com.paradox.launcher.audio.Sfx
import com.paradox.launcher.audio.UiSounds
import com.paradox.launcher.input.Keys
import com.paradox.launcher.input.Layer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class TouchEditorState(
    val controls: List<TouchControl>,
    val width: Float,
    val height: Float,
    val places: TouchPlaces,
    val picked: String,
    /** A finger holds a control: the bar steps aside. */
    val dragging: Boolean = false,
    val canUndo: Boolean = false
) {
    val control: TouchControl get() = controls.firstOrNull { it.key == picked } ?: controls.first()
    fun spot(c: TouchControl) = places.spot(c.key, c.spot, width, height)
}

/**
 * The player moves the touch buttons of one game: drag, pinch or the buttons of the bar. With a
 * controller too (L1 and R1 pick, directions move, L2 and R2 size). Nothing needs a question, because
 * every step can be undone.
 */
class TouchEditor(private val sounds: UiSounds, /** Somebody wanted to hide the one that opens the menu. */ private val stays: () -> Unit = {}, private val done: (TouchPlaces) -> Unit) : Layer {
    private val _state = MutableStateFlow<TouchEditorState?>(null)
    val state: StateFlow<TouchEditorState?> = _state
    private val before = ArrayDeque<TouchPlaces>()

    fun open(controls: List<TouchControl>, width: Float, height: Float, places: TouchPlaces) {
        if (controls.isEmpty()) return
        before.clear()
        _state.value = TouchEditorState(controls, width, height, places, controls.first().key)
    }

    fun close() {
        val st = _state.value ?: return
        _state.value = null
        sounds.playConfirm()
        done(st.places)
    }

    /** Remembers how it was, for Undo. A whole drag is one step. */
    private fun step() {
        val st = _state.value ?: return
        if (before.lastOrNull() == st.places) return
        before.addLast(st.places)
        if (before.size > 50) before.removeFirst()
    }

    private fun put(key: String, change: (TouchPlace) -> TouchPlace) {
        val st = _state.value ?: return
        val c = st.controls.firstOrNull { it.key == key } ?: return
        var p = change(st.places.of[key] ?: TouchPlace())
        p = p.copy(scale = p.scale.coerceIn(TouchPlaces.MIN, TouchPlaces.largest(c.spot, st.width, st.height)))
        // What lies beyond the edge is not kept, or the next drag back would seem dead.
        val at = TouchPlaces(mapOf(key to p)).spot(key, c.spot, st.width, st.height)
        val still = p.dx == 0f && p.dy == 0f && p.scale == 1f
        if (!still) p = p.copy(dx = (at.x + at.w / 2 - c.spot.x - c.spot.w / 2) / st.width, dy = (at.y + at.h / 2 - c.spot.y - c.spot.h / 2) / st.height)
        _state.value = st.copy(places = st.places.with(key, p), canUndo = before.isNotEmpty())
    }

    fun pick(key: String) { _state.value = _state.value?.copy(picked = key) }

    /** The control under a finger: the smallest one, and a near miss counts. */
    fun at(x: Float, y: Float): String? {
        val st = _state.value ?: return null
        return st.controls.map { it to st.spot(it) }
            .filter { (_, s) -> x >= s.x - NEAR && x <= s.x + s.w + NEAR && y >= s.y - NEAR && y <= s.y + s.h + NEAR }
            .minWithOrNull(compareBy({ (_, s) -> !(x >= s.x && x <= s.x + s.w && y >= s.y && y <= s.y + s.h) }, { (_, s) -> s.w * s.h }))?.first?.key
    }

    fun next(by: Int) {
        val st = _state.value ?: return
        sounds.playNavigate()
        pick(st.controls[(st.controls.indexOf(st.control) + by).mod(st.controls.size)].key)
    }

    fun dragStart() { step(); _state.value = _state.value?.copy(dragging = true) }

    /** By [dx], [dy] in dp, and larger or smaller by [zoom]. */
    fun drag(dx: Float, dy: Float, zoom: Float = 1f) {
        val st = _state.value ?: return
        put(st.picked) { it.copy(dx = it.dx + dx / st.width, dy = it.dy + dy / st.height, scale = it.scale * zoom) }
    }

    fun dragEnd() {
        val st = _state.value ?: return
        if (before.lastOrNull() == st.places) before.removeLast()
        _state.value = st.copy(dragging = false, canUndo = before.isNotEmpty())
    }

    private fun once(change: (TouchPlace) -> TouchPlace) {
        val st = _state.value ?: return
        step()
        put(st.picked, change)
        val same = _state.value?.places == st.places
        if (same) before.removeLastOrNull()
        _state.value = _state.value?.copy(canUndo = before.isNotEmpty())
        if (same) sounds.play(Sfx.NO) else sounds.playNavigate()
    }

    fun size(by: Float) = once { it.copy(scale = it.scale + by) }
    fun hide() {
        if (_state.value?.control?.menu == true) { sounds.play(Sfx.NO); stays() } else once { it.copy(hidden = !it.hidden) }
    }
    fun putBack() = once { TouchPlace() }

    fun allBack() {
        val st = _state.value ?: return
        val clean = TouchPlaces(st.places.of - st.controls.map { it.key }.toSet())
        if (clean == st.places) { sounds.play(Sfx.NO); return }
        step()
        sounds.playConfirm()
        _state.value = st.copy(places = clean, canUndo = true)
    }

    fun undo() {
        val st = _state.value ?: return
        val last = before.removeLastOrNull() ?: run { sounds.play(Sfx.NO); return }
        sounds.playBack()
        _state.value = st.copy(places = last, canUndo = before.isNotEmpty())
    }

    override fun press(code: Int): Boolean {
        val st = _state.value ?: return false
        fun move(x: Int, y: Int) = once { it.copy(dx = it.dx + x * STEP / st.width, dy = it.dy + y * STEP / st.height) }
        when {
            Keys.isBack(code) || Keys.isStart(code) -> close()
            code == KeyEvent.KEYCODE_BUTTON_L1 -> next(-1)
            code == KeyEvent.KEYCODE_BUTTON_R1 -> next(+1)
            code == KeyEvent.KEYCODE_DPAD_LEFT -> move(-1, 0)
            code == KeyEvent.KEYCODE_DPAD_RIGHT -> move(1, 0)
            code == KeyEvent.KEYCODE_DPAD_UP -> move(0, -1)
            code == KeyEvent.KEYCODE_DPAD_DOWN -> move(0, 1)
            code == KeyEvent.KEYCODE_BUTTON_L2 -> size(-SIZE)
            code == KeyEvent.KEYCODE_BUTTON_R2 -> size(SIZE)
            code == KeyEvent.KEYCODE_BUTTON_X -> hide()
            code == KeyEvent.KEYCODE_BUTTON_Y -> undo()
        }
        return true
    }

    companion object {
        const val SIZE = 0.05f
        private const val NEAR = 10f
        /** One press of the D-pad, in dp. */
        const val STEP = 6f
    }
}
