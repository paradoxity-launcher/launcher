// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.debug

import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import com.paradox.launcher.parts.SmallOnPurpose
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Asks a screen of the launcher what a person would see at a glance: is a text cut off, does something lie on it, can a finger
 * press everything, can everything be read. Works without a test library, so it also runs on a device. Only in developer builds.
 *
 * [unit]: dots of the screen in one unit. [tap]: the least size for a finger, in units. [least]: the smallest size these letters may have, in units.
 */
@OptIn(ExperimentalComposeUiApi::class)
class ScreenCheck(private val view: View, private val unit: Float, private val tap: Int, private val least: (FontFamily?) -> Float = { 23.4f }) {
    class Text(val words: String, val box: Rect, val whole: Rect, val layout: TextLayoutResult?, val scrolls: Boolean)
    class Button(val words: String, val box: Rect, val scrolls: Boolean, val small: Boolean)

    /** Without what is only kept ready and what is just leaving. */
    private val nodes: List<SemanticsNode> = roots(view).flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false) }
        .filter { n -> n.layoutInfo.isPlaced && generateSequence(n) { it.parent }.none { it.config.contains(SemanticsProperties.InvisibleToUser) } }

    /** So many things a screen reader can say. */
    val heard: Int = nodes.count { SemanticsProperties.Text in it.config || SemanticsProperties.ContentDescription in it.config }

    val texts: List<Text> = nodes.mapNotNull { n ->
        val words = n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val found = ArrayList<TextLayoutResult>()
        n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(found)
        val layout = found.firstOrNull()
        val at = n.positionInRoot
        // The answer is laid out in all the width there was. On the screen the text only has its own.
        val spare = layout?.let { it.multiParagraph.width - it.size.width } ?: 0f
        val aside = when (layout?.layoutInput?.style?.textAlign) { TextAlign.Center -> spare / 2; TextAlign.End, TextAlign.Right -> spare; else -> 0f }
        // The letters themselves, not the room they stand in.
        val lines = layout?.let { l -> (0 until l.lineCount).map { i -> Rect(l.getLineLeft(i) - aside, l.getLineTop(i), l.getLineRight(i) - aside, l.getLineBottom(i)) } }.orEmpty()
        val whole = (if (lines.isEmpty()) Rect(0f, 0f, n.size.width.toFloat(), n.size.height.toFloat()) else lines.reduce { a, b -> Rect(min(a.left, b.left), min(a.top, b.top), max(a.right, b.right), max(a.bottom, b.bottom)) })
            .let { Rect(it.left + at.x, it.top + at.y, it.right + at.x, it.bottom + at.y) }
        Text(words, n.boundsInRoot, whole, layout, scrolls(n))
    }

    val buttons: List<Button> = nodes.filter { it.config.getOrNull(SemanticsActions.OnClick) != null }.map { n ->
        Button(words(n), Rect(n.positionInRoot.x, n.positionInRoot.y, n.positionInRoot.x + n.size.width, n.positionInRoot.y + n.size.height), scrolls(n), n.config.getOrNull(SmallOnPurpose) == true)
    }

    /** Everything that is wrong, in words. Empty: nothing. [picture]: the same screen, to measure how well its texts can be read. */
    fun problems(picture: Bitmap? = null): List<String> = buildList {
        val screen = Rect(0f, 0f, view.width.toFloat(), view.height.toFloat())
        val seen = texts.filter { it.box.width > 1 && it.box.height > 1 }
        for (t in seen) {
            val l = t.layout
            if (l != null && cut(l)) add("cut off: \"${t.words}\"")
            if (l != null) broken(l)?.let { add("broken inside a word: \"$it\" in \"${t.words}\"") }
            if (t.scrolls) continue
            if (t.whole.left < screen.left - 1 || t.whole.right > screen.right + 1 || t.whole.top < screen.top - 1 || t.whole.bottom > screen.bottom + 1) add("not on the screen: \"${t.words}\" ${say(t.whole)}")
            else if (t.whole.left < t.box.left - 2 || t.whole.right > t.box.right + 2) add("hidden at the side: \"${t.words}\"")
            val size = l?.layoutInput?.style?.fontSize?.value
            if (size != null && size < least(l.layoutInput.style.fontFamily) && t.words.length > 1) add("small letters, $size units: \"${t.words}\"")
        }
        for (i in seen.indices) for (k in i + 1 until seen.size) {
            val (a, b) = seen[i] to seen[k]
            val both = shown(a).intersect(shown(b))
            // Lines of letters have air above and below, so a few units of overlap aren't seen.
            if (both.width > 3 * unit && both.height > 7 * unit) add("on each other: \"${a.words}\" and \"${b.words}\"")
        }
        if (tap > 0) for (b in buttons) if (!b.scrolls && min(b.box.width, b.box.height) < (tap * (if (b.small) 0.7f else 1f) - 1) * unit) add("too small for a finger: \"${b.words}\" ${say(b.box)}")
        // Half a line at the edge of a list can't be measured, and is read after scrolling.
        if (picture != null) for (t in seen) if (!t.scrolls || shown(t).height > 0.9f * t.whole.height) contrast(t, picture)?.let { if (it < 4.5) add("hard to read, %.1f to 1: \"%s\"".format(java.util.Locale.US, it, t.words)) }
    }

    /** Without what its list hides. */
    private fun shown(t: Text): Rect = if (t.scrolls) t.whole.intersect(t.box) else t.whole

    /** A word that goes on in the next line, although nobody said that it may. Null: there is none. */
    private fun broken(l: TextLayoutResult): String? {
        val text = l.layoutInput.text.text
        val at = (0 until l.lineCount - 1).map { l.getLineEnd(it) }.firstOrNull { it in 1 until text.length && text[it - 1].isLetterOrDigit() && text[it].isLetterOrDigit() } ?: return null
        val (one, two) = text.substring(0, at).takeLastWhile { !it.isWhitespace() } to text.substring(at).takeWhile { !it.isWhitespace() }
        // Very long words may, names of files, and the names of players, who can use 16 letters without a gap.
        return "$one|$two".takeIf { one.length + two.length < 15 && text[0] != '@' }
    }

    /** More lines or wider ones than there is room for. */
    private fun cut(l: TextLayoutResult): Boolean = l.multiParagraph.didExceedMaxLines ||
        (0 until l.lineCount).any { l.isLineEllipsized(it) || l.getLineRight(it) - l.getLineLeft(it) > l.size.width + 2 || l.getLineBottom(it) > l.size.height + 2 }

    /** The colour of the letters against the dots right around them. The worse tenth of them counts. */
    private fun contrast(t: Text, picture: Bitmap): Double? {
        val ink = t.layout?.layoutInput?.style?.color?.takeIf { it.alpha > 0.99f } ?: return null
        // Thin letters hardly leave any ground in their own box.
        val box = t.whole.let { Rect(it.left - 5 * unit, it.top, it.right + 5 * unit, it.bottom) }.intersect(Rect(0f, 0f, picture.width.toFloat(), picture.height.toFloat()))
        if (box.width < 4 || box.height < 4) return null
        val (r, g, b) = Triple(ink.red * 255, ink.green * 255, ink.blue * 255)
        val far = ArrayList<Double>()
        val step = max(1, (box.width * box.height / 6000).toInt().let { Math.sqrt(it.toDouble()).toInt() })
        var y = box.top.toInt()
        while (y < box.bottom.toInt()) {
            var x = box.left.toInt()
            while (x < box.right.toInt()) {
                val p = picture.getPixel(x, y)
                val d = abs(((p shr 16) and 255) - r) + abs(((p shr 8) and 255) - g) + abs((p and 255) - b)
                if (d > 90) far += bright(p)
                x += step
            }
            y += step
        }
        if (far.size < 8) return 1.0
        far.sort()
        val mine = bright(android.graphics.Color.rgb(r.toInt(), g.toInt(), b.toInt()))
        // Half blended dots at the edge of a letter lie between both colours: the median is the ground.
        val ground = far[far.size / 2].let { m -> if (mine > m) far[(far.size * 0.75).toInt()].coerceAtMost(max(m, (mine + m) / 3)) else far[(far.size * 0.25).toInt()].coerceAtLeast(m - (m - mine) / 3) }
        return (max(mine, ground) + 0.05) / (min(mine, ground) + 0.05)
    }

    private fun bright(p: Int): Double {
        fun lin(v: Int) = (v / 255.0).let { if (it <= 0.03928) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * lin((p shr 16) and 255) + 0.7152 * lin((p shr 8) and 255) + 0.0722 * lin(p and 255)
    }

    private fun say(b: Rect) = "(%.0f %.0f %.0f %.0f)".format(java.util.Locale.US, b.left / unit, b.top / unit, b.width / unit, b.height / unit)
    private fun words(n: SemanticsNode): String = n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") ?: n.children.joinToString(" ") { words(it) }.trim()
    private fun scrolls(n: SemanticsNode): Boolean = generateSequence(n.parent) { it.parent }.any { it.config.getOrNull(SemanticsActions.ScrollBy) != null }

    companion object {
        /** Every tree of Compose in this window. */
        fun roots(v: View): List<RootForTest> = when {
            v is RootForTest -> listOf(v)
            v is ViewGroup -> (0 until v.childCount).flatMap { roots(v.getChildAt(it)) }
            else -> emptyList()
        }
    }
}
