// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.places

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.Costs
import com.paradox.launcher.parts.Hint
import com.paradox.launcher.parts.Letter
import com.paradox.launcher.parts.Rolling
import com.paradox.launcher.parts.RowLine
import com.paradox.launcher.parts.Rows
import com.paradox.launcher.parts.RowsHead
import com.paradox.launcher.parts.TabName
import com.paradox.launcher.parts.Words
import com.paradox.launcher.parts.inSight
import com.paradox.launcher.settings.ActionRow
import com.paradox.launcher.settings.CUSTOM
import com.paradox.launcher.settings.ChoiceRow
import com.paradox.launcher.settings.Impact
import com.paradox.launcher.settings.InfoRow
import com.paradox.launcher.settings.OverrideSource
import com.paradox.launcher.settings.Restart
import com.paradox.launcher.settings.SectionId
import com.paradox.launcher.settings.SettingRow
import com.paradox.launcher.settings.SettingsSection
import com.paradox.launcher.settings.ToggleRow
import com.paradox.launcher.sheet.Sheet
import com.paradox.launcher.sheet.SheetRow
import com.paradox.launcher.skin.LocalSkin

/**
 * A page of lines: settings, and whatever else is a name with a value. The chosen line is explained on the right, with what it costs and what
 * it was before the player changed it.
 *
 * On and Off change with one press. Everything else opens its list, and nothing changes before something is picked there. What can't be taken
 * back asks once more, in the same line.
 */
open class LinesPage(around: Around, override val name: String, start: SectionId? = null, private val pages: () -> List<SettingsSection>) : Page(around) {
    private val all by derivedStateOf { pages() }
    private val rows: List<SettingRow> get() = all.getOrNull(tab)?.rows.orEmpty()
    private val row: SettingRow? get() = rows.getOrNull(at)
    /** The line that said "Press again". */
    private var armed by mutableStateOf<String?>(null)

    init { start?.let(::show) }

    /** Goes to one of its tabs. */
    fun show(section: SectionId) { all.indexOfFirst { it.id == section }.takeIf { it >= 0 }?.let(::begin) }
    val section: SectionId? get() = all.getOrNull(tab)?.id

    override val tabs get() = all.map { TabName(it.label, it.badge.orEmpty()) }
    override val count get() = rows.size
    override fun keyOf(i: Int): Any? = rows.getOrNull(i)?.id
    override val first get() = rows.indexOfFirst { it !is InfoRow }.coerceAtLeast(0)
    override fun moved() { armed = null }
    override fun leave() { super.leave(); armed = null }

    /** A press on the chosen line opens a list. */
    val opensList: Boolean get() = row.let { it is ChoiceRow && !it.isSwitch || it is ActionRow && it.opens }

    // ---- What a press does

    override fun tap(i: Int) { if (rows.getOrNull(i) is InfoRow) { if (i != at) feel.move(); choose(i) } else super.tap(i) }

    override fun does(i: Int) {
        when (val r = rows.getOrNull(i)) {
            is ChoiceRow -> if (r.isSwitch) { r.pick(1 - r.index); feel.ok() } else around.lists.open { choices(r.id) }
            is ActionRow -> when {
                !r.enabled -> feel.no()
                r.sure != null && armed != r.id -> { armed = r.id; feel.tab() }
                else -> { armed = null; feel.ok(); r.run() }
            }
            else -> feel.no()
        }
    }

    /** Left is off and right is on. */
    override fun sideways(i: Int, right: Boolean, again: Boolean): Boolean {
        val r = rows.getOrNull(i) as? ChoiceRow ?: return false
        if (!r.isSwitch) return false
        if ((r.index == 1) != right) { r.pick(1 - r.index); feel.move() } else if (!again) feel.wall()
        return true
    }

    /** Takes the player's change back. */
    override fun other(i: Int): Boolean {
        val r = rows.getOrNull(i) as? ChoiceRow
        if (r?.reset == null || r.overridden != true) return false
        feel.back(); r.reset.invoke()
        return true
    }

    override val hints: List<Hint> get() {
        val r = row
        val verb = when (r) { is ChoiceRow -> "Change"; is ActionRow -> r.verb.takeIf { r.enabled }; else -> null }
        return listOfNotNull(
            if (all.size > 1) Hint(Act.TAB_RIGHT, "Next page") else null,
            if (r is ChoiceRow && r.overridden == true && r.reset != null) Hint(Act.OTHER, r.overrideSource.resetLabel) else null,
            verb?.let { Hint(Act.YES, it) }, Hint(Act.BACK, "Back"))
    }

    // ---- The list of one line's choices

    private fun choices(id: String): Sheet? {
        val r = rows.firstOrNull { it.id == id } as? ChoiceRow ?: return null
        val known = r.index < r.levels
        val best = r.recommendedIndex.takeIf { r.overrideSource == OverrideSource.GLOBAL }
        return Sheet(r.label, r.note, r.options.take(r.levels).mapIndexed { i, o ->
            SheetRow("$i", o.label, listOf(sentence(o.text), if (i == best) "Recommended for this device." else "").filter { it.isNotEmpty() }.joinToString(" "),
                value = if (i == r.index) "Now" else if (i == best) "Recommended" else if (o.label == r.base && !o.label.startsWith("Default")) r.overrideSource.tag else "",
                inUse = i == r.index, impact = o.impact, reached = o.reached, pad = o.pad) { if (i != r.index) r.pick(i) }
        } + listOfNotNull(r.number?.let { n -> SheetRow("custom", CUSTOM, "Any number you like.", if (known) "" else r.current.label, inUse = !known, impact = if (known) Impact.NONE else r.current.impact, number = n) }),
            start = if (known) r.index else r.levels)
    }

    private fun sentence(text: String) = if (text.isEmpty() || text.last() in ".!?") text else "$text."

    // ---- How it is drawn

    /** What stands above the lines and stays there. */
    @Composable protected open fun Head() {}

    @Composable override fun BoxScope.Things() = Lined()

    @Composable
    protected fun Lined() = Column(Modifier.fillMaxSize()) {
        Head()
        Box(Modifier.fillMaxWidth().weight(1f)) { Lines() }
    }

    @Composable
    private fun Lines() = Rolling(Modifier.fillMaxSize(), roll()) {
        Rows {
            var head: String? = null
            rows.forEachIndexed { i, r ->
                if (r.group != null && r.group != head) RowsHead(r.group.orEmpty(), first = i == 0)
                head = r.group
                key(r.id) { Line(r, i) }
            }
        }
    }

    @Composable
    private fun Line(r: SettingRow, i: Int) {
        val on = chosen(i)
        val sure = (r as? ActionRow)?.sure?.takeIf { armed == r.id }
        RowLine(sure ?: r.label, on, { tap(i) }, Modifier.inSight(on), value = valueOf(r), off = r is ActionRow && !r.enabled, mine = r is ChoiceRow && r.overridden == true,
            sure = sure != null, down = on && down, part = (r as? ActionRow)?.part)
    }

    private fun valueOf(r: SettingRow): String = when (r) { is ChoiceRow -> r.current.label; is ActionRow -> r.value.orEmpty(); is InfoRow -> r.value; is ToggleRow -> if (r.checked) "On" else "Off" }

    @Composable override fun ColumnScope.Side() = Meaning()

    /** What the chosen line means. */
    @Composable
    protected fun Meaning() {
        val r = row ?: return
        val dim = LocalSkin.current.skin.colours.dim
        Words(r.label, letter = Letter.HEAD)
        if (r.desc.isNotEmpty()) Words(r.desc)
        if (r is ChoiceRow) {
            before(r).takeIf { it.isNotEmpty() }?.let { Words(it, ink = dim) }
            when (r.restart) { Restart.NEEDED -> Words("Needs a game restart.", ink = dim); Restart.WAITING -> Words("Changed. It counts after a game restart."); null -> {} }
            Costs(r.current.impact, short = units.short)
        }
        for ((name, value) in r.details) Words("$name: $value", ink = dim)
    }

    /** What the player's own value replaces. */
    private fun before(r: ChoiceRow): String = when {
        r.current.label == CUSTOM -> sentence(r.current.text)
        r.overridden != true -> if (r.overridden == false && r.overrideSource == OverrideSource.PRESET) "Set by the preset." else ""
        r.base == null -> r.overrideSource.ownDesc
        else -> sentence(when (r.overrideSource) {
            OverrideSource.PRESET -> "Changed by you. The preset says ${r.base}"
            OverrideSource.GLOBAL -> "Only for this game. Your other games: ${r.base}"
            OverrideSource.DEFAULT -> "Changed by you. Default: ${r.base}"
        })
    }
}
