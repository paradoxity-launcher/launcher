// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.keyboard

import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.paradox.launcher.audio.Sfx
import com.paradox.launcher.audio.UiSounds
import com.paradox.launcher.input.Keys
import com.paradox.launcher.input.Layer
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** What may be typed. */
enum class TextKind {
    ANY, NAME, NUMBER;

    fun allows(c: Char): Boolean = when (this) {
        ANY -> !c.isISOControl()
        NAME -> c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_'
        NUMBER -> c in '0'..'9'
    }
}

/** Somebody needs a text: a screen of the launcher, or a game. */
data class TextRequest(
    val title: String,
    val text: String = "",
    val max: Int = 32,
    val kind: TextKind = TextKind.ANY,
    /** Shown while nothing is typed. */
    val hint: String = "",
    /** The word on the Done key. */
    val done: String = "Done",
    /** What is wrong with a text, or null. It is asked when the player is done, not while they type. */
    val check: (String) -> String? = { null }
)

enum class KeyLayout(val label: String, private val top: String, private val middle: String, private val bottom: String) {
    QWERTY("QWERTY", "qwertyuiop", "asdfghjkl'", "zxcvbnm"),
    AZERTY("AZERTY", "azertyuiop", "qsdfghjklm", "wxcvbn'"),
    QWERTZ("QWERTZ", "qwertzuiop", "asdfghjkl'", "yxcvbnm"),
    ABC("ABC", "abcdefghij", "klmnopqrst", "uvwxyz-");

    fun rows(kind: TextKind): List<String> = listOf(top, middle, bottom).map { if (kind == TextKind.NAME) it.replace('\'', '_').replace('-', '_') else it }
}

/** One key: a letter ([char]) or something it does ([act]). [width] in tenths of a row. */
data class Key(val char: Char? = null, val act: Act? = null, val width: Float = 1f, val label: String = char.toString())

enum class Act { SHIFT, DELETE, SYMBOLS, LAYOUT, LEFT, SPACE, RIGHT, DONE, /** To the phone's own keyboard. */ PHONE }

data class KeyboardState(
    val request: TextRequest,
    val text: String,
    val cursor: Int,
    val row: Int = 1,
    val col: Int = 4,
    /** Next letter is a capital. */
    val shift: Boolean = false,
    val symbols: Boolean = false,
    val layout: KeyLayout = KeyLayout.QWERTY,
    /** A row of digits on top: with a controller, where keys may be smaller than a thumb. A finger finds them on a page of their own. */
    val digits: Boolean = true,
    /** Android's own keyboard types, ours only shows the text. */
    val phone: Boolean = false,
    /** A real keyboard is typing: arrows move in the text. */
    val typing: Boolean = false,
    /** Why it can't be used, said when the player was done. The next letter takes it away. */
    val problem: String? = null
) {
    /** The keys, row by row. The widths of a row add up to ten. */
    val keys: List<List<Key>> = buildList {
        fun row(s: String) = s.map { Key(it, label = (if (shift && !symbols) it.uppercaseChar() else it).toString()) }
        if (request.kind == TextKind.NUMBER) {
            add(row("12345") .map { it.copy(width = 2f) }); add(row("67890").map { it.copy(width = 2f) })
            add(listOf(Key(act = Act.LEFT, width = 1.5f, label = "\u2039"), Key(act = Act.RIGHT, width = 1.5f, label = "\u203A"),
                Key(act = Act.DELETE, width = 3.5f, label = "Delete"), Key(act = Act.DONE, width = 3.5f, label = request.done)))
            return@buildList
        }
        val name = request.kind == TextKind.NAME
        if (digits) add(row("1234567890"))
        if (symbols && name) {
            // A name takes no other signs.
            add(row("12345").map { it.copy(width = 2f) }); add(row("67890").map { it.copy(width = 2f) })
            add(listOf(Key('_', width = 8.5f), Key(act = Act.DELETE, width = 1.5f, label = "Delete")))
        } else {
            val three = when {
                !symbols -> layout.rows(request.kind)
                digits && !shift -> listOf("!@#$%^&*()", "-_=+[]{}\\|", ";:'\"?/.")
                digits -> listOf("!@#$%^&*()", "~`<>,.-_=+", ";:'\"?/!")
                !shift -> listOf("1234567890", "!@#$%^&*()", "-_.,?'/")
                else -> listOf("[]{}<>=+\\|", "~`:;\"^*+=_", "-_.,?'/")
            }
            add(row(three[0])); add(row(three[1]))
            add(listOf(Key(act = Act.SHIFT, width = 1.5f, label = if (symbols) "More" else "Shift")) + row(three[2]) + Key(act = Act.DELETE, width = 1.5f, label = "Delete"))
        }
        add(buildList {
            val more = !digits || !name
            if (more) add(Key(act = Act.SYMBOLS, width = 1.8f, label = if (symbols) "Letters" else if (name) "Numbers" else "Symbols"))
            add(Key(act = Act.LAYOUT, width = 1.8f, label = layout.label))
            if (digits) add(Key(act = Act.LEFT, label = "\u2039")) else add(Key(act = Act.PHONE, width = 2.8f, label = "Phone keyboard"))
            add(Key(act = Act.SPACE, width = if (!digits) 1.8f else if (more) 2.6f else 4.4f, label = "Space"))
            if (digits) add(Key(act = Act.RIGHT, label = "\u203A"))
            add(Key(act = Act.DONE, width = 1.8f, label = request.done))
        })
    }

    fun has(what: Act): Boolean = keys.any { row -> row.any { it.act == what } }
}

/** What outlives one use: the layout, and where the window was. */
interface KeyboardMemory {
    var layout: KeyLayout
    var place: Pair<Float, Float>
}

/**
 * The floating keyboard without its picture: the launcher and the menu over a game use the same.
 * Codes are what the launcher calls them (A is Confirm, whatever is printed on it).
 */
class KeyboardController(private val sounds: UiSounds, private val memory: KeyboardMemory) : Layer {
    private val _state = MutableStateFlow<KeyboardState?>(null)
    val state: StateFlow<KeyboardState?> = _state
    private var answer: ((String?) -> Unit)? = null
    var onClose: () -> Unit = {}

    /** A text is being typed right now. */
    var open by mutableStateOf(false); private set
    /** Where the window lies: 0 to 1 of the free room, so it can never leave the screen. */
    var place: Pair<Float, Float> by mutableStateOf(memory.place); private set
    /** The right stick, -1 to 1. The window follows it as long as it is [pushed]. */
    var stick: Pair<Float, Float> by mutableStateOf(0f to 0f)
    val pushed: Boolean get() = abs(stick.first) > 0.2f || abs(stick.second) > 0.2f

    /** [result] gets the text, or null when the player cancelled. */
    fun ask(request: TextRequest, touch: Boolean, result: (String?) -> Unit) {
        answer?.invoke(null)
        answer = result
        val text = request.text.take(request.max)
        place = memory.place
        stick = 0f to 0f
        _state.value = KeyboardState(request, text, text.length, row = if (touch) 1 else 2, digits = !touch, layout = memory.layout, shift = text.isEmpty() && request.kind == TextKind.ANY)
        open = true
        sounds.playConfirm()
    }

    fun finish(ok: Boolean) {
        val st = _state.value ?: return
        val wrong = if (ok) st.request.check(st.text) else null
        if (wrong != null) { _state.value = st.copy(problem = wrong); sounds.play(Sfx.NO); return }
        val a = answer
        answer = null
        _state.value = null
        open = false
        if (ok) sounds.playConfirm() else sounds.playBack()
        onClose()
        a?.invoke(if (ok) st.text else null)
    }

    private fun edit(sound: Boolean = true, f: (KeyboardState) -> KeyboardState) {
        _state.update { old ->
            old?.let(f)?.let { if (it.text != old.text) it.copy(problem = null) else it }
        }
        if (sound) sounds.play(Sfx.MOVE)
    }

    fun type(c: Char) {
        val st = _state.value ?: return
        if (!st.request.kind.allows(c) || st.text.length >= st.request.max) { sounds.play(Sfx.NO); return }
        val ch = if (st.shift && !st.symbols) c.uppercaseChar() else c
        edit { it.copy(text = it.text.substring(0, it.cursor) + ch + it.text.substring(it.cursor), cursor = it.cursor + 1, shift = it.symbols && it.shift) }
    }

    fun delete() {
        val st = _state.value ?: return
        if (st.cursor == 0) { sounds.play(Sfx.NO); return }
        edit { it.copy(text = it.text.removeRange(it.cursor - 1, it.cursor), cursor = it.cursor - 1) }
    }

    fun act(a: Act) {
        when (a) {
            Act.SHIFT -> edit { it.copy(shift = !it.shift) }
            Act.DELETE -> delete()
            Act.SYMBOLS -> edit { it.copy(symbols = !it.symbols, shift = false) }
            Act.LAYOUT -> {
                edit { it.copy(layout = KeyLayout.entries[(it.layout.ordinal + 1) % KeyLayout.entries.size], symbols = false) }
                _state.value?.let { memory.layout = it.layout }
            }
            Act.LEFT, Act.RIGHT -> {
                val st = _state.value ?: return
                val to = st.cursor + if (a == Act.LEFT) -1 else 1
                if (to in 0..st.text.length) edit { it.copy(cursor = to) } else sounds.playWall()
            }
            // A name has no spaces, and this is what people write instead.
            Act.SPACE -> type(if (_state.value?.request?.kind == TextKind.NAME) '_' else ' ')
            Act.DONE -> finish(true)
            Act.PHONE -> phone(true)
        }
    }

    /** A finger or Confirm on a key. */
    fun use(row: Int, col: Int) {
        val st = _state.value ?: return
        val k = st.keys.getOrNull(row)?.getOrNull(col) ?: return
        _state.update { it?.copy(row = row, col = col, typing = false) }
        if (k.char != null) type(k.char) else k.act?.let(::act)
    }

    /** The player went from buttons to a finger, or back: other key sizes, so other rows. The focused key stays the same one. */
    fun byTouch(touch: Boolean) = _state.update { st ->
        if (st == null || st.digits == !touch || st.request.kind == TextKind.NUMBER) return@update st
        val next = st.copy(digits = !touch, symbols = false, phone = st.phone && touch)
        next.copy(row = (st.row + if (touch) -1 else 1).coerceIn(0, next.keys.lastIndex))
    }

    /** The key under the finger's text field: tap in the text to put the cursor there. */
    fun cursorTo(i: Int) = edit(false) { it.copy(cursor = i.coerceIn(0, it.text.length)) }

    fun phone(on: Boolean) = edit { it.copy(phone = on) }

    /** From Android's keyboard: only what the field takes. */
    fun replace(text: String, cursor: Int) = edit(false) {
        val clean = text.filter(it.request.kind::allows).take(it.request.max)
        it.copy(text = clean, cursor = cursor.coerceIn(0, clean.length))
    }

    /** A real keyboard. Returns false for keys it doesn't use here. */
    fun hardware(code: Int, char: Int): Boolean {
        val st = _state.value ?: return false
        when {
            code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER -> finish(true)
            code == KeyEvent.KEYCODE_ESCAPE -> finish(false)
            code == KeyEvent.KEYCODE_DEL -> { edit(false) { it.copy(typing = true) }; delete() }
            code == KeyEvent.KEYCODE_FORWARD_DEL -> if (st.cursor < st.text.length) { act(Act.RIGHT); delete() }
            char != 0 && !Character.isISOControl(char) && char <= Char.MAX_VALUE.code -> {
                edit(false) { it.copy(typing = true, shift = false) }   // Shift is on that keyboard
                type(char.toChar())
            }
            else -> return false
        }
        return true
    }

    override fun press(code: Int): Boolean {
        val st = _state.value ?: return false
        when {
            st.typing && code == KeyEvent.KEYCODE_DPAD_LEFT -> act(Act.LEFT)
            st.typing && code == KeyEvent.KEYCODE_DPAD_RIGHT -> act(Act.RIGHT)
            code == KeyEvent.KEYCODE_DPAD_LEFT -> move(0, -1)
            code == KeyEvent.KEYCODE_DPAD_RIGHT -> move(0, 1)
            code == KeyEvent.KEYCODE_DPAD_UP -> move(-1, 0)
            code == KeyEvent.KEYCODE_DPAD_DOWN -> move(1, 0)
            code == KeyEvent.KEYCODE_BUTTON_X -> delete()
            code == KeyEvent.KEYCODE_BUTTON_Y -> act(Act.SPACE)
            code == KeyEvent.KEYCODE_BUTTON_L1 -> act(Act.LEFT)
            code == KeyEvent.KEYCODE_BUTTON_R1 -> act(Act.RIGHT)
            code == KeyEvent.KEYCODE_BUTTON_L2 -> if (st.has(Act.SYMBOLS)) act(Act.SYMBOLS)
            code == KeyEvent.KEYCODE_BUTTON_THUMBL -> if (st.has(Act.SHIFT)) act(Act.SHIFT)
            code == KeyEvent.KEYCODE_BUTTON_THUMBR -> putBack()
            code == KeyEvent.KEYCODE_BUTTON_R2 || Keys.isStart(code) -> finish(true)
            Keys.isBack(code) -> finish(false)
            Keys.isConfirm(code) -> use(st.row, st.col)
            else -> return false
        }
        return true
    }

    /** To the key whose middle is nearest. The ends of a row meet; top and bottom don't. */
    private fun move(dy: Int, dx: Int) {
        val before = _state.value
        edit(false) { st ->
            val rows = st.keys
            val row = st.row.coerceIn(0, rows.lastIndex)
            val col = st.col.coerceIn(0, rows[row].lastIndex)
            if (dy == 0) return@edit st.copy(row = row, col = (col + dx).mod(rows[row].size), typing = false)
            val to = (row + dy).coerceIn(0, rows.lastIndex)
            if (to == row) return@edit st.copy(typing = false)
            fun middle(r: List<Key>, i: Int) = (r.take(i).sumOf { it.width.toDouble() } + r[i].width / 2) / r.sumOf { it.width.toDouble() }
            val x = middle(rows[row], col)
            st.copy(row = to, col = rows[to].indices.minBy { abs(middle(rows[to], it) - x) }, typing = false)
        }
        if (_state.value == before) sounds.playWall() else sounds.play(Sfx.MOVE)
    }

    fun moveTo(x: Float, y: Float) { place = x.coerceIn(0f, 1f) to y.coerceIn(0f, 1f) }

    /** The window came to rest: remember where. */
    fun rest() { memory.place = place }

    /** To where it lies at first: at the bottom, in the middle. */
    fun putBack() { moveTo(0.5f, 1f); rest() }
}
