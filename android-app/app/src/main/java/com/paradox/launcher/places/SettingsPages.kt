// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.places

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import com.paradox.launcher.credits.CreditList
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.Hint
import com.paradox.launcher.parts.TabName
import com.paradox.launcher.settings.SectionId
import com.paradox.launcher.settings.SettingRow
import com.paradox.launcher.settings.SettingsSection
import com.paradox.launcher.skin.PageArt

/** A game's settings, in its look. Over the running game a held button shows the game, so that a change can be seen at once. */
class GameSettings(around: Around, start: SectionId? = null, credits: () -> CreditList? = { null }, visit: (String) -> Unit = {}, pages: () -> List<SettingsSection>) :
    LinesPage(around, "settings", start, pages) {
    private val makers = CreditWall(credits, around.feel, visit)
    /** The tab that says who made it. */
    private val naming get() = section == SectionId.CREDITS
    override val count get() = if (naming) makers.count else super.count
    override val columns get() = if (naming) makers.columns(units) else super.columns
    override val first get() = if (naming) 0 else super.first
    override fun keyOf(i: Int) = if (naming) makers.keyOf(i) else super.keyOf(i)
    override fun tap(i: Int) { if (naming) { if (i != at) { feel.move(); choose(i) } else does(i) } else super.tap(i) }
    override fun does(i: Int) = if (naming) makers.does(i) else super.does(i)
    override fun leap(i: Int, on: Boolean) = if (naming) makers.leap(i, on) else super.leap(i, on)
    @Composable override fun RowScope.Sum() { if (naming) makers.Sum() }
    @Composable override fun BoxScope.Things() { if (naming) makers.Cards(at, grid(), columns, { chosen(it) }, ::tap) else Lined() }
    @Composable override fun ColumnScope.Side() { if (naming) with(makers) { Side(at) } else Meaning() }

    override val wall get() = PageArt::settings
    override val bright get() = peek
    override val hints get() = when {
        naming -> listOfNotNull(Hint(Act.TAB_RIGHT, "Next page"), if (makers.long) Hint(Act.FAR_DOWN, "Next letter") else null, makers.verb(at)?.let { Hint(Act.YES, it) }, Hint(Act.BACK, "Back"))
        around.over -> listOf(Hint(Act.MORE, "Hold to see the game", held = true)) + super.hints
        else -> super.hints
    }
    override fun more(i: Int): Boolean { if (around.over) peek = true; return around.over }
    override fun released(act: Act) { if (act == Act.MORE) peek = false; super.released(act) }
}

/** The launcher's own settings. */
class LauncherSettings(around: Around, start: SectionId? = null, pages: () -> List<SettingsSection>) : LinesPage(around, "launcher", start, pages) {
    // Eight tabs, and on most screens they fit beside each other.
    override val tabSide get() = 19
}

/** The ways to bring a game to this device. */
class AddPage(around: Around, rows: () -> List<SettingRow>) : LinesPage(around, "add", pages = { listOf(SettingsSection(SectionId.LIBRARY, rows())) }) {
    override val title get() = "Add a game"
    override val tabs get() = emptyList<TabName>()
}
