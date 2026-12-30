// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.parts

import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.paradox.launcher.skin.HouseLetters
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.Look
import com.paradox.launcher.ui.theme.ParadoxTokens.House
import kotlin.math.roundToInt

/**
 * What a text is. How big it is and what its letters look like comes from the skin.
 * [house]: its size in the house look. [line]: how high a line is, as a part of the size. Null: what the skin says.
 */
enum class Letter(internal val house: Int, internal val line: Float? = null, internal val weight: FontWeight = FontWeight.Normal, internal val title: Boolean = false, internal val dots: Float = 2.4f) {
    TEXT(House.textSize),
    /** The first line of a message, the name of a person. */
    STRONG(House.textSize, weight = FontWeight.SemiBold),
    BUTTON(House.buttonSize, 1.15f, FontWeight.SemiBold, true, 3f),
    /** Beside the words of a button, quieter. */
    NOTE(House.textSize, 1.15f, FontWeight.Medium, true),
    TAB(House.buttonSize, 1.15f, title = true),
    TAB_ON(House.buttonSize, 1.15f, FontWeight.SemiBold, true),
    /** Over an explanation, a list, a window. */
    HEAD(House.headSize, 1.14f, FontWeight.SemiBold, true, 3f),
    /** The name of a page. */
    PAGE(House.pageSize, 1.1f, FontWeight.SemiBold, true, 4f),
    QUESTION(House.questionSize, 1.08f, FontWeight.SemiBold, true, 4f),
    /** A number that is being typed. */
    NUMBER(House.numberSize, 1.1f, title = true, dots = 4f),
    /** The name of the game over its menu. */
    GAME(House.gameSize, 1.1f, FontWeight.SemiBold, true, 3f),
    /** On a game that has no cover. */
    COVER(House.textSize, 1.15f, FontWeight.SemiBold),
    POPUP(House.popupSize, 1.12f, FontWeight.SemiBold, true)
}

/** How high these letters are, in units. Pixel letters are ten dots high, and a dot is a whole number of screen dots. */
internal fun Density.letterSize(look: Look, letter: Letter): Float {
    val l = look.skin.letters
    if (look.text == null) return letter.house.toFloat()
    if (look.skin.pixel) return dot(letter.dots) / density * 10
    val big = l.big ?: (l.size * 1.25f).roundToInt().toFloat()
    return when (letter) {
        Letter.TEXT, Letter.STRONG, Letter.COVER -> l.size
        Letter.BUTTON -> big
        Letter.NOTE -> big * 0.8f
        Letter.TAB, Letter.TAB_ON -> big * 0.95f
        Letter.POPUP -> big * 0.92f
        else -> letter.house.toFloat()
    }
}

/** [own]: in the letters of the game. Otherwise in those of the house, in the same size. */
internal fun Density.letterStyle(look: Look, letter: Letter, own: Boolean = look.text != null, even: Boolean = false): TextStyle {
    val l = look.skin.letters
    // House letters in a word the game can't write look as tall as the game's own.
    val size = letterSize(look, letter) * if (own || letter.house > House.buttonSize) 1f else if (letter.title) look.tallTitle else look.tall
    val lines = letter.line ?: l.line
    val shadow = when {
        !own -> null
        look.skin.pixel -> l.shadow?.let { Shadow(it, dot(letter.dots).let { d -> Offset(d, d) }, 0f) }
        letter == Letter.BUTTON && l.glow != null -> Shadow(l.glow, Offset(0f, density), 9 * density)
        letter == Letter.BUTTON && l.shadow != null -> Shadow(l.shadow, Offset(0f, 2 * density), 0f)
        else -> null
    }
    return TextStyle(
        fontFamily = if (!own) HouseLetters else if (letter.title) look.title else look.text,
        // A game's letters have one strength. Android would smear them to make another.
        fontWeight = if (own) FontWeight.Normal else letter.weight,
        fontSize = size.sp, lineHeight = (size * lines).sp,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
        platformStyle = PlatformTextStyle(includeFontPadding = false),
        fontFeatureSettings = if (even) "tnum" else null,
        shadow = shadow
    )
}

/** Every text of the new launcher. [even]: all digits equally wide, for numbers that change. [house]: in the letters of the house, whatever the look is. */
@Composable
fun Words(
    text: String, modifier: Modifier = Modifier, letter: Letter = Letter.TEXT, ink: Color = LocalSkin.current.skin.colours.ink,
    lines: Int = Int.MAX_VALUE, align: TextAlign = TextAlign.Unspecified, even: Boolean = false, house: Boolean = false
) {
    val look = LocalSkin.current
    val density = LocalDensity.current
    val own = !house && look.text != null && look.canWrite(text)
    val style = remember(look, letter, density, own, even) { density.letterStyle(look, letter, own, even) }
    val down = if (own) look.skin.letters.down * (if (look.skin.pixel) density.dot(2.4f) / density.density else 1f) else 0f
    BasicText(text, if (down != 0f) modifier.offset(y = down.dp) else modifier, style.copy(color = ink, textAlign = align), maxLines = lines, overflow = if (lines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis)
}

/** One text in two pieces: what it is, stronger, and quieter what there is to know about it. More than [lines] end with dots. */
@Composable
fun TwoWords(first: String, then: String, modifier: Modifier = Modifier, lines: Int = Int.MAX_VALUE) {
    val look = LocalSkin.current
    val density = LocalDensity.current
    val own = look.text != null && look.canWrite(first + then)
    val colours = look.skin.colours
    val style = remember(look, density, own) { density.letterStyle(look, Letter.TEXT, own) }
    val words = remember(first, then, own, colours) {
        buildAnnotatedString {
            withStyle(SpanStyle(colours.ink, fontWeight = if (own) null else FontWeight.SemiBold)) { append(first) }
            if (then.isNotEmpty()) withStyle(SpanStyle(colours.dim)) { append(" "); append(then) }
        }
    }
    BasicText(words, modifier, style, maxLines = lines, overflow = TextOverflow.Ellipsis)
}
