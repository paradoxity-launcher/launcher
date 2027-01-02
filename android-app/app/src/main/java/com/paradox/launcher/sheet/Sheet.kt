// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.sheet

import android.view.KeyEvent
import com.paradox.launcher.account.Mark
import com.paradox.launcher.audio.Sfx
import com.paradox.launcher.audio.UiSounds
import com.paradox.launcher.input.Keys
import com.paradox.launcher.input.Layer
import com.paradox.launcher.input.Layers
import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.settings.Impact
import com.paradox.launcher.settings.NumberPad
import com.paradox.launcher.settings.NumberSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** One line of a list. */
class SheetRow(
    val id: String,
    val label: String,
    val text: String = "",
    val value: String = "",
    /** A switch, on or off. Null for everything else. */
    val on: Boolean? = null,
    /** The one in use now, in a list to choose from. */
    val inUse: Boolean = false,
    val danger: Boolean = false,
    /** Somebody's square, in front of the text. */
    val face: Mark? = null,
    /** The row says this after the first press, and only a second press runs it. */
    val sure: String? = null,
    /** The list stays open: switches, and rows that open another list. */
    val stays: Boolean = on != null,
    val enabled: Boolean = true,
    /** It only says something. A press does nothing. */
    val info: Boolean = false,
    /** What this choice costs the phone. It stands at the foot of the list. */
    val impact: Impact = Impact.NONE,
    /** Any number the player likes. A press opens the window for it. */
    val number: NumberSpec? = null,
    /** The player goes over it: a choice between sounds lets each of them be heard. */
    val reached: (() -> Unit)? = null,
    /** The buttons of this controller stand beside it. */
    val pad: ButtonGlyphStyle? = null,
    val run: () -> Unit = {}
)

/** A small window with a title, one explanation and a list. */
class Sheet(
    val title: String,
    val text: String = "",
    val rows: List<SheetRow>,
    /** Which row is selected when it opens. */
    val start: Int = 0,
    /** Presses this soon after opening don't count, so nobody agrees to something by accident. */
    val guardMs: Long = 0,
    /** Who it is about, beside the title. */
    val face: Mark? = null,
    /** It stands in the middle, and its rows are buttons. The safe answer comes first. */
    val question: Boolean = false,
    /** What a question tells before it asks: how long, what was earned. */
    val lines: List<SheetLine> = emptyList(),
    /** What exactly went wrong, for whoever helps (README rule 27). It stands small beside the answers of a question. */
    val exact: List<String> = emptyList()
)

/** One line of a question. [dim]: less important than the others. */
data class SheetLine(val words: String, val dim: Boolean = false)

/** The window for any number, over the list it was opened from. */
data class Typing(
    /** The row it belongs to. */
    val row: String,
    val text: String,
    /** The next digit starts a new number instead of adding to the old one. */
    val fresh: Boolean = true,
    /** Where the cursor is, see [NumberPad]. */
    val focus: Int = NumberPad.VALUE
) {
    val number: Int? get() = text.toIntOrNull()
}

/** An open list. [make] is asked again each time, so it always shows how things are now. */
data class OpenSheet(val make: () -> Sheet?, val focus: Int, val sure: String? = null, val at: Long = 0, val typing: Typing? = null)

/**
 * Every small window with a list: the choices of a setting, a game's options, versions, links, pictures, a friend's options,
 * "Do you want to join?". One can open another; Back goes one step back and never changes anything.
 */
class SheetController(private val sounds: UiSounds, private val layers: Layers, private val now: () -> Long) : Layer {
    private val _state = MutableStateFlow<List<OpenSheet>>(emptyList())
    val state: StateFlow<List<OpenSheet>> = _state
    private var held = false

    val top: Sheet? get() = _state.value.lastOrNull()?.make?.invoke()
    /** The window for any number is open: a real keyboard types into it. */
    val counts: Boolean get() = _state.value.lastOrNull()?.typing != null

    fun open(make: () -> Sheet?) {
        val sheet = make() ?: return
        sounds.playConfirm()
        _state.value += OpenSheet(make, sheet.start.coerceIn(0, (sheet.rows.size - 1).coerceAtLeast(0)), at = now())
        layers.open(this)
    }

    /** One step back. */
    fun back() {
        sounds.playBack()
        if (_state.value.lastOrNull()?.typing != null) return change { it.copy(typing = null) }
        _state.value = _state.value.dropLast(1)
        if (_state.value.isEmpty()) layers.close(this)
    }

    fun closeAll() {
        if (_state.value.isEmpty()) return
        _state.value = emptyList()
        layers.close(this)
    }

    private fun change(f: (OpenSheet) -> OpenSheet) { _state.value = _state.value.dropLast(1) + f(_state.value.last()) }

    private fun go(sheet: Sheet, open: OpenSheet, to: Int) {
        val i = to.coerceIn(0, sheet.rows.size - 1)
        if (i == open.focus) { if (!held) sounds.playWall(); return }
        change { it.copy(focus = i, sure = null) }
        // A row that can be heard needs no other sound.
        sheet.rows[i].reached?.invoke() ?: sounds.playNavigate()
    }

    fun tap(index: Int) {
        val open = _state.value.lastOrNull() ?: return
        val sheet = open.make() ?: return closeAll()
        val row = sheet.rows.getOrNull(index) ?: return
        if (now() - open.at < sheet.guardMs) return
        change { it.copy(focus = index, sure = it.sure.takeIf { s -> s == row.id }) }
        when {
            !row.enabled || row.info -> sounds.play(Sfx.NO)
            row.number != null -> { sounds.playConfirm(); change { it.copy(typing = Typing(row.id, row.number.value.toString())) } }
            row.sure != null && open.sure != row.id -> { sounds.play(Sfx.NOTICE); change { it.copy(sure = row.id) } }
            else -> {
                if (!row.stays) { sounds.playConfirm(); closeAll() }
                else if (row.on != null) sounds.playToggle(!row.on)
                row.run()
            }
        }
    }

    override fun again(code: Int): Boolean { held = true; return try { press(code) } finally { held = false } }

    override fun press(code: Int): Boolean {
        val open = _state.value.lastOrNull() ?: return false
        val sheet = open.make()
        if (sheet == null) { closeAll(); return true }
        if (open.typing != null) return type(code, open.typing)
        val n = sheet.rows.size
        val at = open.focus.coerceIn(0, (n - 1).coerceAtLeast(0))
        when {
            Keys.isBack(code) -> if (!held) back()
            n == 0 -> return false
            code == KeyEvent.KEYCODE_DPAD_UP -> go(sheet, open, at - 1)
            code == KeyEvent.KEYCODE_DPAD_DOWN -> go(sheet, open, at + 1)
            code == KeyEvent.KEYCODE_BUTTON_L2 -> go(sheet, open, at - FAR)
            code == KeyEvent.KEYCODE_BUTTON_R2 -> go(sheet, open, at + FAR)
            code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                // Left is off and right is on.
                val on = sheet.rows[at].on ?: return false
                if (on != (code == KeyEvent.KEYCODE_DPAD_RIGHT)) tap(at) else if (!held) sounds.playWall()
            }
            Keys.isConfirm(code) -> if (!held) tap(at)
            else -> return false
        }
        return true
    }

    // ---- Any number -------------------------------------------------------------------------

    /** What the open window is about, read fresh. */
    private fun spec(): NumberSpec? = _state.value.lastOrNull()?.let { o -> o.typing?.let { t -> o.make()?.rows?.firstOrNull { it.id == t.row }?.number } }
    private val typed: Int? get() = _state.value.lastOrNull()?.typing?.number
    private fun typing(f: (Typing) -> Typing) = change { it.copy(typing = it.typing?.let(f)) }

    /** The slider, and what a step leads to. */
    fun setNumber(n: Int) {
        val v = n.coerceIn(0, MOST)
        if (v == typed) return
        sounds.playNavigate()
        typing { it.copy(text = v.toString(), fresh = true) }
    }

    /** One step of the setting; [big] is ten of them. Lands on whole steps. */
    fun stepNumber(up: Boolean, big: Boolean = false) {
        val n = spec() ?: return
        val by = if (big && n.step * 10 <= n.hi - n.lo) n.step * 10 else n.step
        val from = typed ?: n.value
        val to = if (up) (from / n.step) * n.step + by else maxOf(((from + n.step - 1) / n.step) * n.step - by, 0)
        if (to == typed || to > MOST) { if (!held) sounds.playWall() } else setNumber(to)
    }

    fun numberKey(key: Int) {
        val t = _state.value.lastOrNull()?.typing ?: return
        val next = when (key) {
            NumberPad.CLEAR -> ""
            NumberPad.DELETE -> t.text.dropLast(1)
            else -> ((if (t.fresh) "" else t.text) + key).trimStart('0').ifEmpty { "0" }
        }
        if (next.length > DIGITS) { sounds.play(Sfx.NO); return }
        sounds.playNavigate()
        typing { it.copy(text = next, fresh = false) }
    }

    /** Uses the number as the setting can take it. The window has already said what that is. */
    fun useNumber() {
        val spec = spec()
        val n = typed
        if (spec == null || n == null) { sounds.play(Sfx.NO); return }
        sounds.playConfirm()
        closeAll()
        spec.set(spec.fix(n))
    }

    private fun type(code: Int, t: Typing): Boolean {
        if (spec() == null) { change { it.copy(typing = null) }; return true }
        when {
            Keys.isBack(code) -> if (!held) back()
            code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> numberKey(code - KeyEvent.KEYCODE_0)
            code == KeyEvent.KEYCODE_DEL || code == KeyEvent.KEYCODE_BUTTON_X -> numberKey(NumberPad.DELETE)
            code == KeyEvent.KEYCODE_BUTTON_L1 || code == KeyEvent.KEYCODE_BUTTON_L2 -> stepNumber(false, big = true)
            code == KeyEvent.KEYCODE_BUTTON_R1 || code == KeyEvent.KEYCODE_BUTTON_R2 -> stepNumber(true, big = true)
            t.focus == NumberPad.VALUE && code == KeyEvent.KEYCODE_DPAD_LEFT -> stepNumber(false)
            t.focus == NumberPad.VALUE && code == KeyEvent.KEYCODE_DPAD_RIGHT -> stepNumber(true)
            Keys.isConfirm(code) -> if (!held) NumberPad.keyAt(t.focus)?.let(::numberKey) ?: useNumber()
            else -> NumberPad.move(t.focus, code).let { to -> if (to != t.focus) { sounds.playNavigate(); typing { it.copy(focus = to) } } else if (!held) sounds.playWall() }
        }
        return true
    }

    private companion object {
        const val FAR = 5
        const val DIGITS = 4
        const val MOST = 9999
    }
}
