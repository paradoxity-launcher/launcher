// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.settings

import android.view.KeyEvent

/** Chip / warning colour role. */
enum class Tone { ACCENT, FAINT, WARN, INFO, PURPLE }

/**
 * One row of the shared settings panel (global Settings, game page, mods, info). The ViewModel
 * owns focus; rows carry their own actions so input routing stays generic.
 */
sealed interface SettingRow {
    val id: String
    val label: String
    val desc: String
    /** Extra label/value lines for the side panel. */
    val details: List<Pair<String, String>>
    /** A small heading above the first row of each group (World, Light, Camera, Picture). */
    val group: String? get() = null
}

/** Where a ChoiceRow's inherited value comes from (so Game options don't pretend to be "Global"). */
enum class OverrideSource(
    val ownDesc: String,
    val resetLabel: String,
    /** Beside the choice it would go back to. */
    val tag: String
) {
    GLOBAL("Set for this game only.", "Same as other games", "Other games"),
    DEFAULT("Changed by you.", "Back to default", "Default"),
    PRESET("Changed by you.", "Back to preset", "Preset")
}

/**
 * A number the player can also type (Custom). Everything is in the unit the player reads. [lo] to
 * [hi] is what the slider covers, not a limit; [fix] gives the nearest number that can be used and
 * [note] is one sentence of warning. Nothing is refused except an empty field.
 */
class NumberSpec(
    val unit: String,
    val value: Int,
    val lo: Int,
    val hi: Int,
    val step: Int,
    val set: (Int) -> Unit,
    val fix: (Int) -> Int = { it },
    val note: (Int) -> String? = { null },
    val impact: (Int) -> Impact = { Impact.NONE }
) {
    fun text(n: Int): String = "$n$unit"

    /** What the window says under the number. */
    fun advice(n: Int): String? {
        val used = fix(n)
        val warn = note(used)
        if (used == n) return warn
        val why = if (step > 1 && n % step != 0) "This works in steps of ${text(step)}. It will use ${text(used)}."
            else if (used < n) "The most that works here is ${text(used)}." else "The least that works here is ${text(used)}."
        return if (warn == null) why else "$why $warn"
    }
}

/** In the menu over a running game: this setting is only read when the game starts. [WAITING]: it was changed since. */
enum class Restart { NEEDED, WAITING }

/** ←/→ (or A) cycles [options]. [overridden] is null in the global scope (no source chip). */
class ChoiceRow(
    override val id: String,
    override val label: String,
    override val desc: String,
    val options: List<Option>,
    val index: Int,
    val pick: (Int) -> Unit,
    val overridden: Boolean? = null,
    val recommendedIndex: Int? = null,
    val reset: (() -> Unit)? = null,
    override val details: List<Pair<String, String>> = emptyList(),
    val overrideSource: OverrideSource = OverrideSource.GLOBAL,
    /** Set when any number works. The list then ends with Custom. */
    val number: NumberSpec? = null,
    /** How many of [options] are named choices; a typed number is shown after them. */
    val levels: Int = options.size,
    /** More about it, shown only in the list that opens. */
    val note: String = "",
    override val group: String? = null,
    val restart: Restart? = null,
    /** The value it has without the player's change, in words. */
    val base: String? = null
) : SettingRow {
    val current: Option get() = options[index]

    val entries: Int get() = levels + (if (number != null) 1 else 0)

    private fun with(group: String?, restart: Restart?) = ChoiceRow(id, label, desc, options, index, pick, overridden, recommendedIndex, reset, details,
        overrideSource, number, levels, note, group, restart, base)
    fun inGroup(name: String?) = with(name, restart)
    fun ungrouped() = inGroup(null)
    fun after(restart: Restart?) = with(group, restart)

    /** Plain Off / On: shown as a switch, one tap flips it. */
    val isSwitch: Boolean get() = number == null && options.size == 2 && options[0].label == "Off" && options[1].label == "On"

    /** More than two choices, or any number: opens a list, and nothing changes until the player picks. */
    val opensList: Boolean get() = options.size > 2 || number != null
}

/** A runs [run]; Y runs [secondary]. */
class ActionRow(
    override val id: String,
    override val label: String,
    override val desc: String,
    val run: () -> Unit,
    val enabled: Boolean = true,
    val primary: Boolean = false,
    val value: String? = null,
    val chip: String? = null,
    val tone: Tone = Tone.ACCENT,
    val secondary: (() -> Unit)? = null,
    val secondaryLabel: String? = null,
    override val details: List<Pair<String, String>> = emptyList(),
    /** The row says this after the first press, and only a second press runs it. */
    val sure: String? = null,
    /** What a press does, for the line at the lower right. */
    val verb: String = "Choose",
    /** How far it is, 0 to 1. */
    val part: Float? = null,
    /** It opens a list, so a press changes nothing yet. */
    val opens: Boolean = false,
    override val group: String? = null
) : SettingRow

/** A / ←→ toggles a checkbox (mods). */
class ToggleRow(
    override val id: String,
    override val label: String,
    override val desc: String,
    val checked: Boolean,
    val toggle: () -> Unit,
    val chip: String? = null,
    val warn: String? = null,
    val secondary: (() -> Unit)? = null,
    val secondaryLabel: String? = null,
    override val details: List<Pair<String, String>> = emptyList(),
    val action: (() -> Unit)? = null,
) : SettingRow

/** Read-only label + value. */
class InfoRow(
    override val id: String,
    override val label: String,
    val value: String,
    override val desc: String = "",
    val chip: String? = null,
    val tone: Tone = Tone.ACCENT,
    override val details: List<Pair<String, String>> = emptyList(),
    override val group: String? = null
) : SettingRow

/** The Custom window's places: the number, Use this, and a pad of 4 rows by 3. */
object NumberPad {
    const val VALUE = 0
    const val USE = 1
    private const val PAD = 2
    const val CLEAR = 10
    const val DELETE = 11
    /** Keys left to right, top to bottom. */
    val KEYS = listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, CLEAR, 0, DELETE)

    fun placeOf(key: Int) = PAD + KEYS.indexOf(key)
    fun keyAt(place: Int): Int? = KEYS.getOrNull(place - PAD)

    /** Where a direction leads. From the number, left and right change it instead. */
    fun move(at: Int, code: Int): Int {
        val row = (at - PAD) / 3
        val col = (at - PAD) % 3
        return when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> if (at == USE) VALUE else if (at >= PAD && row > 0) at - 3 else at
            KeyEvent.KEYCODE_DPAD_DOWN -> if (at == VALUE) USE else if (at >= PAD && row < 3) at + 3 else at
            KeyEvent.KEYCODE_DPAD_LEFT -> if (at < PAD) at else if (col > 0) at - 1 else if (row < 2) VALUE else USE
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (at == USE) PAD + 6 else if (at >= PAD && col < 2) at + 1 else at
            else -> at
        }
    }
}

data class SettingsSection(
    val id: SectionId,
    val rows: List<SettingRow>,
    val label: String = id.label,
    val badge: String? = null
)
