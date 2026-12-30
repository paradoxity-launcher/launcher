// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.home

/** How a game without a logo writes its name. [wide]: its widest line, when a letter is 1 high. */
class NameLines(val lines: List<String>, val wide: Float) {
    /** Wide divided by high, as for a logo. */
    val shape: Float get() = wide / (lines.size * LINE)
    /** How much of its height one letter has. */
    val letter: Float get() = 1 / (lines.size * LINE)

    companion object {
        /** From one line to the next. */
        const val LINE = 1.05f

        /** One line where that is big enough, else two or three. [measure]: how wide words are, when a letter is 1 high. */
        fun of(name: String, measure: (String) -> Float): NameLines {
            val words = name.split(' ').filter { it.isNotBlank() }.ifEmpty { listOf("?") }
            val best = (1..minOf(3, words.size)).map { n -> broken(words, n).map { l -> NameLines(l, l.maxOf(measure).coerceAtLeast(0.1f)) }.minBy { it.wide } }
            val size = best.map { LogoSize.letters(it) }
            return best[size.indexOfFirst { it >= size.max() * 0.85f }]
        }

        /** Every way to write [words] in [n] lines. */
        private fun broken(words: List<String>, n: Int): List<List<String>> =
            if (n == 1) listOf(listOf(words.joinToString(" ")))
            else (1..words.size - n + 1).flatMap { k -> broken(words.drop(k), n - 1).map { listOf(words.take(k).joinToString(" ")) + it } }
    }
}
