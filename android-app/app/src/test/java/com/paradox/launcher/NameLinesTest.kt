// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.home.LogoSize
import com.paradox.launcher.home.NameLines
import com.paradox.launcher.shell.Units
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A game without a logo writes its name. */
class NameLinesTest {
    /** Letters that are all half as wide as high. */
    private fun name(words: String) = NameLines.of(words) { it.length * 0.5f }

    @Test fun shortNamesStayInOneLine() {
        assertEquals(listOf("Lighthouse"), name("Lighthouse").lines)
        assertEquals(listOf("Only a Cover"), name("Only a Cover").lines)
    }

    @Test fun longerOnesAreBrokenWhereTheLinesGetEven() {
        assertEquals(listOf("The Keeper", "of the Lamp"), name("The Keeper of the Lamp").lines)
        assertEquals(3, name("The Extraordinarily Long Name of a Game Nobody Drew Anything for").lines.size)
        assertEquals("nothing gets lost", "The Extraordinarily Long Name of a Game Nobody Drew Anything for", name("The Extraordinarily Long Name of a Game Nobody Drew Anything for").lines.joinToString(" "))
    }

    @Test fun strangeNamesAreFine() {
        assertEquals(listOf("?"), name("   ").lines)
        assertEquals(listOf("A B"), name(" A   B ").lines)
        assertEquals(1, name("Pneumonoultramicroscopicsilicovolcanoconiosis").lines.size)
    }

    @Test fun inTheCornerTheyCanStillBeRead() {
        for (units in listOf(Units.fit(1280f, 720f, false), Units.fit(800f, 360f, true), Units.fit(480f, 360f, true)))
            for (words in listOf("Lighthouse", "Only a Cover", "The Keeper of the Lamp", "The Extraordinarily Long Name of a Game Nobody Drew Anything for", "I", "Pneumonoultramicroscopicsilicovolcanoconiosis")) {
                val n = name(words)
                val z = LogoSize.of(units, n.shape, 4, null, n.letter)
                val letter = z.high * z.small * n.letter
                assertTrue("$words: $letter", letter >= 21.9f || z.smallWide > 279)
                assertTrue("$words: ${z.smallWide}", z.smallWide < 281)
                assertTrue("$words open: ${z.wide} x ${z.high}", z.wide <= 490.1f && z.high <= 214.1f)
            }
    }
}
