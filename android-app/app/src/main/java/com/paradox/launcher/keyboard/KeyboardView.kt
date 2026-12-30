// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.keyboard

import android.graphics.Typeface
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.res.ResourcesCompat
import com.paradox.launcher.R
import com.paradox.launcher.parts.Act as Button
import com.paradox.launcher.parts.Hint
import com.paradox.launcher.parts.Key as Cap
import com.paradox.launcher.parts.Letter
import com.paradox.launcher.parts.LocalHands
import com.paradox.launcher.parts.Panel
import com.paradox.launcher.parts.PanelKind
import com.paradox.launcher.parts.SignOn
import com.paradox.launcher.parts.Words
import com.paradox.launcher.parts.letterStyle
import com.paradox.launcher.parts.signOf
import com.paradox.launcher.parts.wider
import com.paradox.launcher.shell.LocalUnits
import com.paradox.launcher.shell.WhatButtonsDo
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.SignNames
import com.paradox.launcher.skin.SignSet
import com.paradox.launcher.ui.buttons.PadButton
import com.paradox.launcher.ui.theme.ParadoxTokens.House
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.collectLatest

// How the keyboard looks and where it lies. What its keys do is in KeyboardController, the rules are in the kit's docs/INPUT.md.

/**
 * The keyboard, in the look of what lies below it, which stays visible. It can be moved by its title or with the right stick. A tap beside it
 * does nothing: nobody loses a text that way.
 */
@Composable
fun KeyboardWindow(keys: KeyboardController) {
    val st = keys.state.collectAsState().value ?: return
    val hands = LocalHands.current
    LaunchedEffect(hands.touch) { keys.byTouch(hands.touch) }
    Box(Modifier.fillMaxSize().drawBehind { drawRect(Dusk) }.pointerInput(Unit) { detectTapGestures { } }) {
        if (st.phone) PhoneWindow(keys, st)
        else {
            Board(keys, st)
            val stop = Hint(Button.BACK, "Cancel")
            val hints = when {
                st.typing -> listOf(Hint(Button.YES, st.request.done), stop)
                hands.touch -> listOf(stop)
                else -> listOf(Hint(Button.PLACE, "Move"), Hint(Button.OTHER, "Delete"), Hint(Button.FAR_DOWN, st.request.done), stop)
            }
            // Whoever types on a real keyboard sees the keys of that one.
            CompositionLocalProvider(LocalHands provides if (st.typing) hands.copy(set = SignSet.KEYS, touch = false) else hands) {
                WhatButtonsDo(hints, Modifier.align(Alignment.BottomEnd)) { act ->
                    when (act) { Button.BACK -> keys.finish(false); Button.OTHER -> keys.delete(); Button.PLACE -> keys.putBack(); else -> keys.finish(true) }
                }
            }
        }
    }
}

private val Dusk = Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.25f), 0.4f to Color.Black.copy(alpha = 0.6f), 1f to Color.Black.copy(alpha = 0.6f))

@Composable
private fun wide(): Int = LocalUnits.current.let { minOf(1080, it.wide - if (it.narrow) 48 else 128) }

/** How much room there is around the window, in dots. */
private class Free { var wide = 1f; var high = 1f }

@Composable
private fun Board(keys: KeyboardController, st: KeyboardState) {
    val units = LocalUnits.current
    val hands = LocalHands.current
    val free = remember { Free() }
    Pushed(keys, free)
    val high = if (hands.touch) minOf(72, (units.high - 294) / 5) else 52
    Panel(PanelKind.WINDOW, Modifier.lies(keys, free).width(wide().dp).pointerInput(Unit) { detectTapGestures { } }, 22, 20) {
        // The whole edge above the text can be taken hold of, not only the letters.
        Title(st.request, Modifier.wider(18.dp, 10.dp).drag(keys, free).padding(start = 18.dp, top = 18.dp, end = 18.dp, bottom = 10.dp))
        Field(st) { room -> Typed(keys, st, room) }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            st.keys.forEachIndexed { r, line ->
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
                    line.forEachIndexed { c, k ->
                        val on = !hands.touch && !st.typing && r == st.row && c == st.col.coerceAtMost(line.lastIndex)
                        One(k, on, k.act == Act.SHIFT && st.shift, high, Modifier.weight(k.width)) { keys.use(r, c) }
                    }
                }
            }
        }
    }
}

/** It never leaves the screen, and never covers the line at the bottom. While it moves, only its place changes: nothing is drawn again. */
private fun Modifier.lies(keys: KeyboardController, free: Free) = layout { child, limits ->
    val window = child.measure(limits.copy(minWidth = 0, minHeight = 0))
    val edge = 24.dp.roundToPx()
    free.wide = (limits.maxWidth - 2 * edge - window.width).coerceAtLeast(1).toFloat()
    free.high = (limits.maxHeight - edge - 96.dp.roundToPx() - window.height).coerceAtLeast(1).toFloat()
    layout(limits.maxWidth, limits.maxHeight) {
        val (x, y) = keys.place
        window.placeWithLayer(edge + (x * free.wide).roundToInt(), edge + (y * free.high).roundToInt())
    }
}

private fun Modifier.drag(keys: KeyboardController, free: Free) = pointerInput(keys) {
    // Where the finger wants it. That may be outside, and then the way back is as long.
    var at = Offset.Zero
    detectDragGestures(onDragStart = { at = keys.place.let { (x, y) -> Offset(x, y) } }, onDragEnd = keys::rest, onDragCancel = keys::rest) { change, by ->
        change.consume()
        at += Offset(by.x / free.wide, by.y / free.high)
        keys.moveTo(at.x, at.y)
    }
}

/** The right stick moves it for as long as it is pushed. Nothing runs while the stick rests. */
@Composable
private fun Pushed(keys: KeyboardController, free: Free) {
    val speed = LocalUnits.current.high * LocalDensity.current.density * 0.9f
    LaunchedEffect(keys, speed) {
        snapshotFlow { keys.pushed }.collectLatest { on ->
            if (!on) return@collectLatest
            try {
                var last = withFrameNanos { it }
                while (true) {
                    val now = withFrameNanos { it }
                    // A phone that stumbles doesn't throw it across the screen.
                    val way = speed * minOf(now - last, 50_000_000L) / 1e9f
                    val (x, y) = keys.place
                    keys.moveTo(x + keys.stick.first * way / free.wide, y + keys.stick.second * way / free.high)
                    last = now
                }
            } finally { keys.rest() }
        }
    }
}

/** What is asked for, and what it may be. The three lines say that it can be moved. */
@Composable
private fun Title(request: TextRequest, modifier: Modifier = Modifier, grip: Boolean = true) {
    val colours = LocalSkin.current.skin.colours
    Row(modifier.fillMaxWidth(), Arrangement.spacedBy(20.dp), Alignment.CenterVertically) {
        if (grip) Box(Modifier.size(26.dp, 17.dp).drawBehind { for (i in 0..2) drawRect(colours.ink, Offset(0f, i * 7 * density), Size(size.width, 3 * density), 0.6f) })
        Words(request.title, letter = Letter.HEAD, lines = 1)
        if (request.hint.isNotEmpty()) Words(request.hint, Modifier.weight(1f, false), ink = colours.dim, lines = 1)
    }
}

/** The dark line the text stands in, and beside it how long it may be, or what is wrong with it. */
@Composable
private fun Field(st: KeyboardState, modifier: Modifier = Modifier, text: @Composable BoxScope.(TextStyle) -> Unit) {
    val density = LocalDensity.current
    val look = LocalSkin.current
    // The letters don't change in the middle of a text: they are the game's own when it has all that can be typed here.
    val own = remember(look, st.request.kind) { look.text != null && look.canWrite(every(st.request.kind)) } && look.canWrite(st.text)
    val style = remember(look, density, own) {
        if (own && look.skin.pixel) density.letterStyle(look, Letter.BUTTON, true)
        else density.letterStyle(look, Letter.TEXT, own).let { it.copy(fontSize = it.fontSize * 1.2f, lineHeight = it.lineHeight * 1.2f) }
    }
    Row(modifier.padding(top = 10.dp, bottom = 14.dp).fillMaxWidth().height(60.dp).drawBehind {
        drawRect(Color.Black, alpha = 0.4f)
        drawRect(Color.White, Offset(density.density / 2, density.density / 2), Size(size.width - density.density, size.height - density.density), 0.22f, Stroke(density.density))
    }.padding(horizontal = 18.dp), Arrangement.spacedBy(20.dp), Alignment.CenterVertically) {
        Box(Modifier.weight(1f).fillMaxHeight(), Alignment.CenterStart) { text(style.copy(color = Color.White)) }
        Words(st.problem ?: "${st.text.length} of ${st.request.max}", ink = if (st.problem != null) House.bad else House.dim, lines = 1, even = true)
    }
}

private fun every(kind: TextKind): String = when (kind) {
    TextKind.NUMBER -> "0123456789"
    TextKind.NAME -> ('0'..'z').filter { kind.allows(it) }.joinToString("") + "@"
    TextKind.ANY -> ('!'..'~').joinToString("")
}

/** The text with its cursor. A tap puts the cursor there, also behind the last letter. */
@Composable
private fun Typed(keys: KeyboardController, st: KeyboardState, style: TextStyle) {
    val scroll = rememberScrollState()
    var laid by remember { mutableStateOf<TextLayoutResult?>(null) }
    var room by remember { mutableIntStateOf(0) }
    val before = if (st.request.kind == TextKind.NAME) "@" else ""
    val cursor by rememberUpdatedState(st.cursor + before.length)
    fun place() = laid?.takeIf { it.layoutInput.text.length >= cursor }?.getCursorRect(cursor)
    LaunchedEffect(cursor, laid, room) {
        val x = place()?.left ?: return@LaunchedEffect
        if (x < scroll.value + 20) scroll.scrollTo((x - 60).roundToInt().coerceAtLeast(0)) else if (x > scroll.value + room - 20) scroll.scrollTo((x - room + 60).roundToInt())
    }
    Box(Modifier.fillMaxSize().onSizeChanged { room = it.width }
        .pointerInput(keys, before) { detectTapGestures { p -> laid?.let { keys.cursorTo(it.getOffsetForPosition(Offset(p.x + scroll.value, p.y)) - before.length) } } }, Alignment.CenterStart) {
        BasicText(before + st.text, Modifier.horizontalScroll(scroll).padding(end = 8.dp).drawBehind {
            val r = place() ?: return@drawBehind
            drawRect(style.color, Offset(r.left, r.top), Size(3 * density, r.height))
        }, style, onTextLayout = { laid = it }, softWrap = false, maxLines = 1)
    }
}

/** One key, with the button that does the same. Delete goes on for as long as a finger holds it. */
@Composable
private fun One(k: Key, on: Boolean, held: Boolean, high: Int, modifier: Modifier, press: () -> Unit) {
    val hands = LocalHands.current
    fun of(b: PadButton) = SignNames.of(hands.set, b)
    val sign = if (hands.touch || hands.set == SignSet.KEYS) null else when (k.act) {
        Act.SHIFT -> of(PadButton.L3)
        Act.DELETE -> signOf(Button.OTHER, hands.set)
        Act.SYMBOLS -> of(PadButton.L2)
        Act.LEFT -> of(PadButton.L1)
        Act.SPACE -> signOf(Button.MORE, hands.set)
        Act.RIGHT -> of(PadButton.R1)
        Act.DONE -> of(PadButton.R2)
        else -> null
    }
    Cap(k.label, on, press, modifier, held, high, repeats = k.act == Act.DELETE, inside = sign?.let { name -> { ink -> Signed(k.label, name, on, ink) } })
}

/** The button's sign and the word beside it. Where a narrow key has no room for both, the word stands alone: the signs for Delete and Done are below the keyboard as well. */
@Composable
private fun Signed(words: String, name: String, on: Boolean, ink: Color) {
    Layout({ Box { SignOn(name, on, high = 30) }; Box { Words(words, ink = ink, lines = 1) } }) { (sign, text), limits ->
        val free = limits.copy(minWidth = 0, minHeight = 0)
        val s = sign.measure(free)
        val before = s.width + 8.dp.roundToPx()
        val both = before + text.maxIntrinsicWidth(limits.maxHeight) <= limits.maxWidth
        val t = text.measure(if (both) free.copy(maxWidth = limits.maxWidth - before) else free)
        val high = maxOf(s.height, t.height)
        layout(t.width + if (both) before else 0, high) {
            if (both) s.place(0, (high - s.height) / 2)
            t.place(if (both) before else 0, (high - t.height) / 2)
        }
    }
}

/** The phone's own keyboard types: other languages, whole words, a voice. It covers the lower half, so this stands at the top. */
@Composable
private fun BoxScope.PhoneWindow(keys: KeyboardController, st: KeyboardState) {
    val high = LocalUnits.current.tall(52)
    Panel(PanelKind.WINDOW, Modifier.align(Alignment.TopCenter).padding(top = 16.dp).width(wide().dp).pointerInput(Unit) { detectTapGestures { } }, 22, 18) {
        Title(st.request, grip = false)
        Field(st) { style -> PhoneField(keys, st, style) }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
            @Composable fun RowScope.Way(words: String, press: () -> Unit) = Cap(words, false, press, Modifier.weight(1f), high = high)
            Way("Paradox keyboard") { keys.phone(false) }
            Way("Cancel") { keys.finish(false) }
            Way(st.request.done) { keys.finish(true) }
        }
    }
}

@Composable
private fun PhoneField(keys: KeyboardController, st: KeyboardState, style: TextStyle) {
    val size = with(LocalDensity.current) { style.fontSize.toPx() }
    AndroidView({ context ->
        EditText(context).apply {
            background = null
            setPadding(0, 0, 0, 0)
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(android.graphics.Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            typeface = runCatching { ResourcesCompat.getFont(context, R.font.archivo_regular) }.getOrNull() ?: Typeface.DEFAULT
            isSingleLine = true
            inputType = if (st.request.kind == TextKind.NUMBER) InputType.TYPE_CLASS_NUMBER
                else InputType.TYPE_CLASS_TEXT or (if (st.request.kind == TextKind.NAME) InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS else 0)
            // Without these Android fills the whole screen with its own text field in landscape.
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            filters = arrayOf(InputFilter { s, a, b, _, _, _ -> s.subSequence(a, b).filter(st.request.kind::allows).let { if (it.length == b - a) null else it } },
                InputFilter.LengthFilter(st.request.max))
            setText(st.text)
            setSelection(st.cursor.coerceIn(0, text.length))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun afterTextChanged(s: Editable?) = keys.replace(s.toString(), selectionEnd)
            })
            setOnEditorActionListener { _, action, _ -> if (action == EditorInfo.IME_ACTION_DONE || action == EditorInfo.IME_NULL) { keys.finish(true); true } else false }
            requestFocus()
            postDelayed({ context.getSystemService(InputMethodManager::class.java)?.showSoftInput(this, 0) }, 100)
        }
    }, Modifier.fillMaxSize(), onRelease = { it.context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(it.windowToken, 0) })
}
