// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.settings

import com.paradox.launcher.data.ProfileStore
import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GpuDriverEntry
import com.paradox.launcher.model.PortSetting
import com.paradox.launcher.model.PortSettingOption
import com.paradox.launcher.model.ProfileKeys
import com.paradox.launcher.model.TuningPreset

/** What the settings lists show besides the settings: the phone, the drivers and the buttons in use. */
class TuneContext(
    val device: DeviceContext,
    val drivers: List<GpuDriverEntry>,
    val glyphStyle: ButtonGlyphStyle
)

private fun fallbackLabel(key: String, v: Any?, c: TuneContext): String = when (key) {
    ProfileKeys.DRIVER -> c.drivers.firstOrNull { it.id == v }?.name ?: v?.toString() ?: "-"
    else -> v?.toString() ?: "-"
}

/** [n] as the row's number: it opens the Custom window at [value] and hands back what the player set. */
fun spec(n: NumberDef, value: Any?, set: (Any) -> Unit) =
    NumberSpec(n.unit, n.read(value), n.lo, n.hi, n.step, { set(n.write(it)) }, n.fix, n.note, n.impact)

/** One of the launcher's settings as a row. The current value always appears, even if it's no longer offered. */
fun profileChoice(
    key: String,
    c: TuneContext,
    scope: Scope,
    current: Any?,
    overridden: Boolean?,
    pick: (Any?) -> Unit,
    reset: (() -> Unit)? = null,
    label: String? = null,
    desc: String? = null,
    globalDriverName: String? = null,
    /** What it is without the player's change, and who says so. */
    base: Any? = NOTHING,
    source: OverrideSource = OverrideSource.GLOBAL
): ChoiceRow {
    val def = SettingsCatalog.def(key)
    var opts = def.options(c.device, c.drivers, scope).map { opt ->
        when {
            key == ProfileKeys.DRIVER && scope == Scope.GAME && opt.value == "global" && !globalDriverName.isNullOrBlank() ->
                opt.copy(label = "Default ($globalDriverName)")
            key == ProfileKeys.LAYOUT && opt.value == null -> opt.copy(label = "Auto (${c.glyphStyle.label})")
            else -> opt
        }
    }
    val number = def.number?.invoke(c.device)
    val levels = opts.size
    var idx = opts.indexOfFirst { SettingsCatalog.same(it.value, current) }
    if (idx < 0) {
        opts = opts + if (number != null) number.read(current).let { n -> Option("$n${number.unit}", current, number.impact(n)) }
            else Option(fallbackLabel(key, current, c), current)
        idx = opts.lastIndex
    }
    val rec = def.recommended(c.device)?.let { r -> opts.indexOfFirst { SettingsCatalog.same(it.value, r) } }?.takeIf { it >= 0 }
    return ChoiceRow(
        id = "set:$key", label = label ?: def.label,
        desc = desc ?: def.desc,
        options = opts, index = idx,
        pick = { i -> pick(opts[i].value) }, overridden = overridden, recommendedIndex = rec, reset = reset,
        number = number?.let { spec(it, current, pick) }, levels = if (number != null) levels else opts.size, overrideSource = source,
        base = if (base === NOTHING) null else opts.firstOrNull { SettingsCatalog.same(it.value, base) }?.label ?: number?.let { "${it.read(base)}${it.unit}" }
    )
}

private val NOTHING = Any()

/** One tap for resolution, frame rate and power. Turns to Custom when one of them is changed by hand. */
fun quickPresetRow(
    presets: List<QuickPreset>, pick: String?, value: (String) -> Any?, inherited: Boolean?, others: String? = null, started: String? = null, choose: (QuickPreset?) -> Unit
): ChoiceRow {
    val now = SettingsCatalog.matchPreset(presets, pick, value)
    // A game that changed nothing follows the player's own defaults, whatever those are.
    val first = if (inherited == null) emptyList() else listOf(Option("Default", null, text = "Same as your other games"))
    val named = first + presets.map { Option(it.label, it, text = it.text) }
    val opts = if (now == null && inherited != true) named + Option(CUSTOM, CUSTOM, text = started?.let { "Started from $it" } ?: "Set by you, below") else named
    return ChoiceRow("preset", "Preset", "Sets resolution, frame rate and power in one tap.", opts,
        index = when {
            inherited == true -> 0
            now == null -> opts.lastIndex
            else -> first.size + presets.indexOf(now)
        },
        pick = { i -> if (i < named.size) choose(opts[i].value as? QuickPreset) },
        recommendedIndex = if (inherited == null) 0 else null,
        overridden = inherited?.not(), reset = if (inherited == false) ({ choose(null) }) else null, base = others)
}

const val CUSTOM = "Custom"

/** One of the game's own settings with the shared names, and where it goes. */
private class GameRow(val shown: PlainWords.Shown, val row: ChoiceRow)

private fun gameRow(s: PortSetting, preset: TuningPreset?, own: Map<String, String>, ctx: DeviceContext, change: (Tune) -> Unit): GameRow {
    val shown = PlainWords.shown(s)
    val number = PlainWords.number(s)
    fun choice(o: PortSettingOption) = PlainWords.choice(s, o).let { Option(it.label, o.value, SettingsCatalog.portImpact(o), it.text) }
    var opts = s.options.map(::choice)
    // Yes or no is a switch, whichever way round the game lists it.
    val yesNo = opts.map { o -> o.label.takeIf { it == "On" || it == "Off" } }
    if (number == null && yesNo.toSet() == setOf("On", "Off") && opts.size == 2) {
        opts = opts.zip(yesNo).sortedBy { it.second == "On" }.map { it.first }
    }
    val levels = opts.size
    val base = preset?.settings?.get(s.key) ?: s.default
    val cur = own[s.key] ?: base
    var idx = opts.indexOfFirst { it.value == cur }
    /** The estimate of a typed number: that of the next choice up. */
    fun impactAt(n: Int): Impact = s.options.mapNotNull { o -> number?.shown(o.value)?.takeIf { it > 0 }?.let { it to o } }
        .sortedBy { it.first }.let { all -> (all.firstOrNull { it.first >= n } ?: all.lastOrNull())?.second }
        ?.let { SettingsCatalog.portImpact(it) } ?: Impact.NONE
    if (idx < 0) {
        val n = number?.shown(cur)
        opts = opts + if (n != null) Option("$n${number.unit}", cur, impactAt(n)) else Option(cur, cur)
        idx = opts.lastIndex
    }
    val changed = s.key in own
    val spec = number?.let { num ->
        val floor = if (num.lo == 0) 0 else num.step
        val now = num.shown(cur)?.takeIf { it > 0 } ?: (ctx.screenH / num.step * num.step).coerceIn(num.lo, num.hi)
        NumberSpec(num.unit, now, num.lo, num.hi, num.step,
            set = { n -> change(Tune.SetOwn(s.key, num.value(n))) },
            fix = { n -> (Math.round(n / num.step.toFloat()) * num.step).coerceAtLeast(floor) },
            note = { n -> when {
                shown.owns != ProfileKeys.SCALE -> null
                n >= ctx.screenH * 3 -> "Far more than your screen shows. The game may close. If it does, set a lower one here."
                n > ctx.screenH + num.step -> "Larger than your screen: costs a lot, and mainly smooths edges."
                else -> null
            } },
            impact = ::impactAt)
    }
    return GameRow(shown, ChoiceRow(
        id = "port:${s.key}", label = shown.label, desc = shown.desc, options = opts, index = idx,
        pick = { i -> change(Tune.SetOwn(s.key, opts[i].value as String)) },
        overridden = changed,
        recommendedIndex = s.options.firstOrNull { it.value == base }?.let { d -> opts.indexOfFirst { it.value == d.value } },
        reset = if (changed) ({ change(Tune.ResetOwn(s.key)) }) else null,
        overrideSource = if (preset != null && s.key in preset.settings) OverrideSource.PRESET else OverrideSource.DEFAULT,
        number = spec, levels = levels, note = shown.note, group = shown.group,
        base = opts.firstOrNull { it.value == base }?.label ?: number?.shown(base)?.let { "$it${number.unit}" } ?: base
    ))
}

/** The game's own presets: port.json `tuning`, or the one setting that sets the others. Null when it has none. */
private fun gamePresetRow(game: GameEntry, at: Tuned, tuner: GameTuner, change: (Tune) -> Unit): ChoiceRow? {
    val own = at.own
    val desc = "Sets the game's picture in one tap."
    val changed = tuner.presetParts(game).any { it in own }
    fun row(opts: List<Option>, now: Int, rec: Int?, pick: (Option) -> Unit): ChoiceRow {
        val all = if (changed) opts + Option(CUSTOM, CUSTOM, text = "Started from ${opts[now].label}") else opts
        val other = changed || now != (rec ?: 0)
        return ChoiceRow("preset", "Preset", desc, all, if (changed) all.lastIndex else now,
            pick = { i -> if (i < opts.size) pick(opts[i]) }, recommendedIndex = rec, overrideSource = OverrideSource.DEFAULT,
            overridden = other, reset = if (other) ({ pick(opts[rec ?: 0]) }) else null, base = opts[rec ?: 0].label)
    }
    if (game.tuningPresets.isNotEmpty()) {
        val auto = tuner.predictedPreset(game)
        val opts = listOf(Option("Auto", "", text = "${auto?.let { PlainWords.split(it.label).label } ?: "-"} suits your phone")) +
            game.tuningPresets.map { p -> PlainWords.split(p.label).let { Option(it.label, p.id, text = it.text) } }
        val now = at.preset?.let { id -> game.tuningPresets.indexOfFirst { it.id == id } + 1 } ?: 0
        return row(opts, now, null) { change(Tune.Preset((it.value as String).ifBlank { null })) }
    }
    val s = game.portSettings.firstOrNull(PlainWords::isPreset) ?: return null
    val opts = s.options.map { o -> PlainWords.choice(s, o).let { Option(it.label, o.value, SettingsCatalog.portImpact(o), it.text) } }
    val cur = own[s.key] ?: s.default
    return row(opts, opts.indexOfFirst { it.value == cur }.coerceAtLeast(0), opts.indexOfFirst { it.value == s.default }.takeIf { it >= 0 }) {
        change(Tune.Preset(it.value as String))
    }
}

/**
 * Everything about [game] a player can set: the one list the launcher's page for the game and the
 * menu over the running game both show. Each row makes a [Tune]; [change] applies it.
 */
fun tuningSections(
    game: GameEntry, at: Tuned, tuner: GameTuner, c: TuneContext, defaultDriverName: String,
    change: (Tune) -> Unit
): List<SettingsSection> {
    val p = at.profile
    fun setting(key: String, label: String? = null, desc: String? = null) = profileChoice(
        key, c, Scope.GAME, ProfileStore.value(p, key), key in p.overrides, label = label, desc = desc,
        pick = { v -> change(Tune.Set(key, v)) },
        reset = if (key in p.overrides) ({ change(Tune.Reset(key)) }) else null,
        globalDriverName = if (key == ProfileKeys.DRIVER) defaultDriverName else null,
        base = if (key == ProfileKeys.DRIVER) "global" else ProfileStore.value(tuner.defaults, key)
    )
    val preset = tuner.activePreset(game, at)
    // What the game sets itself has one home: the launcher's own version of it is not shown.
    val owned = PlainWords.ownedBy(game.portSettings)
    val gamePreset = gamePresetRow(game, at, tuner, change)
    val gameRows = game.portSettings.filterNot { PlainWords.isPreset(it) || it.key == GameTuner.TOUCH_LAYOUT }.map { gameRow(it, preset, at.own, c.device, change) }.sortedBy { it.shown.rank }
    fun rowsOf(id: SectionId) = gameRows.filter { it.shown.section == id }.map { it.row }
    val quick = SettingsCatalog.quickPresets(c.device)

    val performance = SettingsSection(SectionId.PERFORMANCE, buildList {
        if (gamePreset != null) add(gamePreset)
        else if (ProfileKeys.SCALE !in owned && ProfileKeys.FPS !in owned) add(quickPresetRow(quick, at.quick,
            { ProfileStore.value(p, it) }, quick.first().values.keys.none { it in p.overrides },
            SettingsCatalog.matchPreset(quick, null) { ProfileStore.value(tuner.defaults, it) }?.label ?: CUSTOM,
            quick.firstOrNull { it.id == at.quick }?.label) { change(Tune.Quick(it?.id)) })
        val mine = rowsOf(SectionId.PERFORMANCE)
        val firstOther = mine.indexOfFirst { it.label != "Resolution" && it.label != "Frame rate" }.let { if (it < 0) mine.size else it }
        addAll(mine.take(firstOther))
        for (key in listOf(ProfileKeys.SCALE, ProfileKeys.FPS)) if (key !in owned) add(setting(key))
        addAll(mine.drop(firstOther))
        add(setting(ProfileKeys.POWER))
    })

    val graphics = SettingsSection(SectionId.GRAPHICS, buildList {
        val mine = rowsOf(SectionId.GRAPHICS).sortedBy { PlainWords.GROUPS.indexOf(it.group) }
        // One group needs no heading.
        val grouped = mine.map { it.group }.distinct().size > 1
        addAll(if (grouped) mine else mine.map { it.ungrouped() })
        // The launcher can only reshape a picture whose own shape it knows.
        if (ProfileKeys.FIT !in owned && game.nativeWidth > 0 && game.nativeHeight > 0) add(setting(ProfileKeys.FIT).let { if (grouped) it.inGroup("Picture") else it })
    })

    val controls = SettingsSection(SectionId.CONTROLS,
        listOf(setting(ProfileKeys.LAYOUT)) + rowsOf(SectionId.CONTROLS) + setting(ProfileKeys.TOUCH) + setting(ProfileKeys.DEADZONE))

    val advanced = SettingsSection(SectionId.ADVANCED, buildList {
        // A value from before the game had its own setting still counts, so it stays in sight until it is reset.
        for (key in listOf(ProfileKeys.SCALE, ProfileKeys.FPS, ProfileKeys.FIT)) if (key in owned && key in p.overrides) add(setting(key,
            label = "Older " + SettingsCatalog.def(key).label.lowercase(), desc = "You set this before the game had its own. Reset it to use the game's."))
        addAll(rowsOf(SectionId.ADVANCED))
        // A game that draws in another way takes no notice of it.
        if (game.usesDriver) add(setting(ProfileKeys.DRIVER))
        add(setting(ProfileKeys.HUD))
    })

    return listOf(performance, graphics, controls, SettingsSection(SectionId.SOUND, rowsOf(SectionId.SOUND)),
        SettingsSection(SectionId.GAME, rowsOf(SectionId.GAME)), advanced)
}

fun resetGameRow(at: Tuned, change: (Tune) -> Unit) = ActionRow("reset", "Reset this game's settings",
    if (at.changes == 0) "Nothing is changed for this game." else "${at.changes} changed for this game. Mods and saves stay.",
    run = { change(Tune.ResetAll) }, enabled = at.changes > 0, sure = "Press again to reset")
