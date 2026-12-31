// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.parts

import android.graphics.Paint
import android.graphics.Typeface
import android.view.KeyEvent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.res.ResourcesCompat
import com.paradox.launcher.R
import com.paradox.launcher.input.Keys
import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.saves.CloudMark
import com.paradox.launcher.shell.LocalUnits
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.SignNames
import com.paradox.launcher.skin.SignSet
import com.paradox.launcher.ui.buttons.PadButton
import com.paradox.launcher.ui.buttons.menuShape
import com.paradox.launcher.ui.buttons.padLabel
import com.paradox.launcher.ui.theme.ParadoxTokens.House
import kotlin.math.roundToInt

/** What a player can do with the buttons of the launcher, whatever they hold in their hands. */
enum class Act(internal val button: PadButton?, internal val key: String?) {
    YES(PadButton.BOTTOM, "Enter"), BACK(PadButton.RIGHT, "Back"), OTHER(PadButton.LEFT, "X"), MORE(PadButton.TOP, "G"),
    TAB_LEFT(PadButton.L1, "E"), TAB_RIGHT(PadButton.R1, "E"), FAR_UP(PadButton.L2, null), FAR_DOWN(PadButton.R2, null),
    OPTIONS(PadButton.START, "Q"), SELECT(PadButton.SELECT, null), SIDE(null, SignNames.SIDE), UPDOWN(null, null),
    UP(null, null), DOWN(null, null), LEFT(null, null), RIGHT(null, null),
    /** The right stick: it moves the keyboard, and pressed it puts it back. */
    PLACE(PadButton.R3, null);

    companion object {
        /** What a button means here. [code]: after Confirm and Back changed places, as the player's layout wants it. Null: nothing. */
        fun of(code: Int): Act? = when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> UP
            KeyEvent.KEYCODE_DPAD_DOWN -> DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> RIGHT
            KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_X -> OTHER
            KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_G -> MORE
            KeyEvent.KEYCODE_BUTTON_L1 -> TAB_LEFT
            KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_E -> TAB_RIGHT
            KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_PAGE_UP -> FAR_UP
            KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_PAGE_DOWN -> FAR_DOWN
            KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_Q -> OPTIONS
            KeyEvent.KEYCODE_BUTTON_SELECT -> SELECT
            else -> if (Keys.isConfirm(code)) YES else if (Keys.isBack(code) || code == KeyEvent.KEYCODE_DEL) BACK else null
        }
    }
}

/**
 * What is in the player's hands: the signs on the screen follow it. [touch]: a finger, so there are words instead of signs.
 * [shapes]: a handheld that prints a triangle and a square where others have Start and Select.
 */
@Immutable
data class Hands(val set: SignSet, val touch: Boolean = false, val shapes: Boolean = false)

val LocalHands = staticCompositionLocalOf { Hands(SignSet.XBOX) }

/** The name of the sign for [act] in this set. Null: this set has none for it. Nintendo says yes on the right and back below. */
internal fun signOf(act: Act, set: SignSet): String? {
    if (set == SignSet.KEYS) return act.key?.let(SignNames::key) ?: if (act == Act.UPDOWN) SignNames.UPDOWN else null
    val button = when {
        act == Act.SIDE -> return SignNames.SIDE
        act == Act.UPDOWN -> return SignNames.UPDOWN
        set.style?.confirmOnRight == true && act == Act.YES -> PadButton.RIGHT
        set.style?.confirmOnRight == true && act == Act.BACK -> PadButton.BOTTOM
        // The two others change places too, as on every Nintendo console.
        set.style?.confirmOnRight == true && act == Act.OTHER -> PadButton.TOP
        set.style?.confirmOnRight == true && act == Act.MORE -> PadButton.LEFT
        else -> act.button ?: return null
    }
    return SignNames.of(set, button)
}

/** One sign in the art of the game, [high] units high. A game without signs has those of the house. */
@Composable
fun Sign(name: String, modifier: Modifier = Modifier, high: Int = House.signSize, ink: Color = LocalSkin.current.skin.colours.ink, paper: Color = House.room) {
    val look = LocalSkin.current
    val sheet = look.skin.signs
    val shapes = LocalHands.current.shapes && (name == "n_START" || name == "n_SELECT")
    val box = sheet?.at?.get(if (!shapes) name else if (name == "n_START") SignNames.START_SHAPE else SignNames.SELECT_SHAPE)
    val picture = look.picture(sheet?.file)
    if (sheet == null || box == null || picture == null) return PlainSign(name, modifier, high * 0.84f, ink, paper, shapes)
    val density = LocalDensity.current
    // Pixel art keeps whole dots: three units each, two where the sign is small.
    val k = if (sheet.dots) density.dot(if (high < 40) 2f else 3f) / density.density else high / sheet.high.toFloat()
    Box(modifier.size((box.wide * k).dp, (sheet.high * k).dp).drawBehind {
        drawImage(picture, IntOffset(box.x, box.y), IntSize(box.wide, sheet.high), dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
            filterQuality = if (sheet.dots) FilterQuality.None else FilterQuality.Medium)
    })
}

/** The same sign beside words that can be chosen. A chosen line or card is as bright as letters are elsewhere, so the sign turns dark there. */
@Composable
fun SignOn(name: String, on: Boolean, modifier: Modifier = Modifier, high: Int = House.signSize) {
    val look = LocalSkin.current
    val art = look.skin.row.on.takeIf { on && it.file == null && it.fill.isNotEmpty() }
    Sign(name, modifier, high, art?.ink ?: look.skin.colours.ink, art?.fill?.first()?.colour ?: House.room)
}

/** The house look: a thin line, and what says yes is filled. Everything on a grid of 48 dots. */
@Composable
private fun PlainSign(name: String, modifier: Modifier, high: Float, ink: Color, paper: Color, shapes: Boolean) {
    CloudMark.entries.firstOrNull { SignNames.cloud(it) == name }?.let { mark -> return Box(modifier.size((high * PLAIN_CLOUD / 48).dp, high.dp).drawBehind { plainCloud(mark, ink, paper) }) }
    val context = LocalContext.current
    val sign = remember(name, shapes) { PlainSigns.of(name) }
    val pen = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = runCatching { ResourcesCompat.getFont(context, R.font.archivo_semibold) }.getOrNull() ?: Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER } }
    Box(modifier.size((high * sign.wide / 48).dp, high.dp).drawBehind { plainSign(sign, ink, paper, pen, if (shapes) name == "n_START" else null) })
}

private class PlainLook(val word: String, val line: String?, val round: Boolean, val key: Boolean, val filled: Boolean) {
    val wide: Float = if (round) 48f else if (line != null) 62f else maxOf(48f, 22f + word.length * 13f)
    val path: Path? by lazy { line?.let { PathParser().parsePathString(it).toPath() } }
}

private object PlainSigns {
    /** Signs without letters, drawn as lines. */
    private val lines = mapOf(
        "cross" to "M17 17L31 31M31 17L17 31", "circle" to "M24 15A9 9 0 1 0 24.01 15Z", "square" to "M16 16H32V32H16Z", "triangle" to "M24 13.5L33.5 30.5H14.5Z",
        "Menu" to "M16 18H32M16 24H32M16 30H32", "Options" to "M16 18H32M16 24H32M16 30H32", "View" to "M20 27H15V15H28V20M20 20H33V33H20Z",
        "Create" to "M16 13L19.5 20M24 11V19.5M32 13L28.5 20M18.5 26H29.5A4 4 0 0 1 29.5 34H18.5A4 4 0 0 1 18.5 26Z",
        "+" to "M24 15V33M15 24H33", "-" to "M15 24H33", SignNames.SIDE to "M19 17L12 24L19 31M29 17L36 24L29 31", SignNames.UPDOWN to "M17 19L24 12L31 19M17 29L24 36L31 29"
    )

    fun of(name: String): PlainLook {
        val set = SignSet.entries.firstOrNull { name.startsWith(it.key + "_") }
        val place = if (set == null) name else name.substringAfter('_')
        val button = PadButton.entries.firstOrNull { it.name == place }
        val style = set?.style
        val word = if (style != null && button != null) padLabel(style, button) else place
        val yes = if (style?.confirmOnRight == true) PadButton.RIGHT else PadButton.BOTTOM
        val round = set != SignSet.KEYS && (button == null || button.isFace || button.ordinal >= PadButton.SELECT.ordinal)
        return PlainLook(word, lines[word], round, set == SignSet.KEYS, name == "k_Enter" || (style != null && button == yes))
    }
}

private fun DrawScope.plainSign(sign: PlainLook, ink: Color, paper: Color, pen: Paint, shape: Boolean?) {
    val u = size.height / 48
    val style = if (sign.filled) Fill else Stroke(2.6f * u)
    if (sign.round) {
        drawCircle(ink, 21 * u, Offset(24 * u, 24 * u), style = style)
        if (sign.filled) drawCircle(ink, 21 * u, Offset(24 * u, 24 * u), style = Stroke(2.6f * u))
    } else drawRoundRect(ink, Offset(2 * u, 5 * u), Size((sign.wide - 4) * u, 38 * u), CornerRadius((if (sign.key) 5 else 12) * u), style)
    val on = if (sign.filled) paper else ink
    if (shape != null) return menuShape(shape, Offset(24 * u, 24 * u), u, on)
    val path = sign.path
    if (path != null) {
        val move = (sign.wide - 48) / 2 * u
        drawContext.canvas.save(); drawContext.canvas.translate(move, 0f); drawContext.canvas.scale(u, u)
        drawPath(path, on, style = Stroke(3.2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawContext.canvas.restore()
        return
    }
    val long = sign.word.length > 1
    pen.color = on.toArgb(); pen.textSize = (if (!long) 25 else if (sign.round) 18 else 20) * u
    drawContext.canvas.nativeCanvas.drawText(sign.word, sign.wide / 2 * u, (if (long) 31f else 32.5f) * u, pen)
}

/** One thing the buttons do here. [held]: as long as it is held, not pressed once. */
@Immutable
data class Hint(val act: Act, val words: String, val held: Boolean = false)

/** A finger presses the thing itself, so there is no sign for these. */
private val NotForFingers = setOf(Act.YES, Act.SIDE, Act.UPDOWN, Act.TAB_LEFT, Act.TAB_RIGHT, Act.FAR_UP, Act.FAR_DOWN, Act.SELECT, Act.PLACE)

/**
 * What the buttons do, at the lower right. [over]: over a picture of the game nobody knows what is behind the words, so they bring
 * their own dark ground. [end] and [low]: between them and the edges of the screen. [release]: a held one was let go.
 */
@Composable
fun Hints(hints: List<Hint>, press: (Act) -> Unit, modifier: Modifier = Modifier, over: Boolean = false, end: Int = 0, low: Int = 0, release: (Act) -> Unit = {}) {
    val hands = LocalHands.current
    val look = LocalSkin.current
    val high = LocalUnits.current.tall(80)
    val shown = if (hands.touch) hints.filter { it.act !in NotForFingers } else hints.filter { signOf(it.act, hands.set) != null }
    if (shown.isEmpty()) return
    Row(
        // Always the same chain, so that a finger keeps what it holds when the ground comes.
        modifier.drawBehind {
            if (!over) return@drawBehind
            val soft = 120 * density
            drawRect(androidx.compose.ui.graphics.Brush.horizontalGradient(0f to Color.Transparent, soft / size.width.coerceAtLeast(soft) to Color.Black.copy(alpha = 0.72f), 1f to Color.Black.copy(alpha = 0.72f)))
        }.padding(start = if (over) 120.dp else 0.dp, end = end.dp, bottom = low.dp),
        Arrangement.spacedBy(if (hands.touch) 0.dp else 28.dp), Alignment.CenterVertically
    ) {
        for (h in shown) key(h.act) {
            val finger = rememberFinger()
            val down = finger.down
            if (h.held) DisposableEffect(down) { if (down) press(h.act); onDispose { if (down) release(h.act) } }
            Row(Modifier.height(high.dp).tap(finger, { if (!h.held) press(h.act) }).padding(horizontal = if (hands.touch) 30.dp else 0.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                if (hands.touch) { if (h.act == Act.BACK) BackArrow(look.skin.colours.ink) } else signOf(h.act, hands.set)?.let { Sign(it) }
                Words(h.words, ink = if (down) look.skin.colours.mark else look.skin.colours.ink, lines = 1)
            }
        }
    }
}

@Composable
private fun BackArrow(ink: Color) = Box(Modifier.size(14.dp, 26.dp).drawBehind {
    val w = 3 * density
    drawPath(Path().apply { moveTo(size.width - w, w); lineTo(w, size.height / 2); lineTo(size.width - w, size.height - w) }, ink, style = Stroke(w))
})

/** The set of a controller by its place on the pad, for lists that show it. */
fun signs(style: ButtonGlyphStyle): List<String> = PadButton.entries.map { SignNames.of(SignSet.of(style), it) }
