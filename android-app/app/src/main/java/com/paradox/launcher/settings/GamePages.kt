// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.settings

import com.paradox.launcher.LauncherEvent
import com.paradox.launcher.ParadoxUiState
import com.paradox.launcher.ParadoxViewModel
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.ModEntry
import com.paradox.launcher.model.formatByteSize
import com.paradox.launcher.model.momentOf
import com.paradox.launcher.play.Expect
import com.paradox.launcher.saves.CloudWords
import com.paradox.launcher.saves.LauncherSaves
import com.paradox.launcher.sheet.Sheet
import com.paradox.launcher.sheet.SheetRow
import java.io.File

/**
 * The pages of a game's settings, the same in the launcher and over the running game: how fast it runs and how it looks first, then everything
 * else. A page with nothing on it is left out. [more]: what only the launcher can do with a game.
 */
fun pagesOf(tuned: List<SettingsSection>, speed: Expect?, more: Map<SectionId, List<SettingRow>> = emptyMap(), credits: Boolean = false): List<SettingsSection> {
    fun of(id: SectionId) = tuned.firstOrNull { it.id == id }?.rows.orEmpty()
    // The page itself is called Picture, so its last group has another name.
    val look = of(SectionId.GRAPHICS).map { if (it is ChoiceRow && it.group == "Picture") it.inGroup("Details") else it }
    return listOf(
        SettingsSection(SectionId.PICTURE, listOf(speedRow(speed)) + of(SectionId.PERFORMANCE) + look),
        *listOf(SectionId.CONTROLS, SectionId.SOUND, SectionId.GAME, SectionId.SAVES, SectionId.CREDITS, SectionId.MODS, SectionId.ADVANCED).map {
            // A game made of mods names them there. What the player added stands on a page of its own.
            SettingsSection(it, of(it) + more[it].orEmpty(), if (it == SectionId.MODS && credits) "Your mods" else it.label)
        }.toTypedArray()
    ).filter { it.rows.isNotEmpty() || it.id == SectionId.CREDITS && credits }
}

/** What all the lines below it are for. A speed is only said when somebody knows it. */
private fun speedRow(speed: Expect?) = InfoRow("speed", "Speed", speed?.text?.replace(" FPS", "\u00a0FPS") ?: "Play to measure", when {
    speed == null -> "After about a minute of play the launcher knows how fast it runs here."
    speed.measured -> "Measured on this device while you played, with these settings."
    else -> "An estimate for these settings. After about a minute of play it is measured."
})

/** The settings of [game] in the launcher. */
fun gamePages(game: GameEntry, st: ParadoxUiState, vm: ParadoxViewModel): List<SettingsSection> {
    val at = vm.tunedOf(game)
    val change: (Tune) -> Unit = { vm.tune(game.id, it) }
    val tuned = tuningSections(game, at, vm.tuner(st), vm.tuneContext(st), vm.resolvedGlobalDriver(st).name, change)
    val made = vm.credits.has(game)
    return pagesOf(tuned, vm.expect(game), credits = made, more = mapOf(
        SectionId.SAVES to savesRows(game, st, vm),
        SectionId.MODS to if (made && game.mods.all { it.isGlyphPack }) emptyList() else modRows(game, vm),
        SectionId.ADVANCED to buildList {
            if (game.usesDriver) add(ActionRow("driver:find", "Find the best driver", "Tries every one that fits your device. About a minute.", run = { vm.sheets.open { finderSheet(vm, game) } }, opens = true))
            add(ActionRow("shader", "Clear graphics cache", "Fixes a wrong picture after a driver change. The next start takes longer.", run = { vm.clearShaderCache(game.id) }))
            addAll(discRows(game, st, vm))
            add(resetGameRow(at, change))
            if (!game.remote && game.archivePath != null) add(ActionRow("game:remove", "Remove from this device", "Frees ${formatByteSize(game.packedBytes + (game.dataPackPath?.let { File(it).length() } ?: 0))}. Your save backups stay.",
                run = { vm.removeNow(game.id) }, sure = "Press again to remove"))
        }
    ))
}

private fun savesRows(game: GameEntry, st: ParadoxUiState, vm: ParadoxViewModel): List<SettingRow> {
    val s = st.saveInfo[game.id]
    val last = s?.lastBackup?.let(::momentOf)
    val cloud = st.cloud[game.id]
    val any = s?.hasLocal != false
    return listOfNotNull(
        InfoRow("saves:status", "Status", if (last != null) "Backed up $last" else if (s?.hasLocal == true) "Not backed up yet" else "None yet",
            "Updating or removing the game never touches them." + if ((s?.backups ?: 0) > 1) " The last ${s?.backups} copies are kept in ParadoxSaves." else ""),
        if (game.cloudOff) InfoRow("saves:cloud", "Cloud", "On this device", LauncherSaves.BIG_WORLDS)
        else cloud?.let { ActionRow("saves:cloud", "Cloud", CloudWords.whole(it), run = { vm.saves.open(game.id) }, value = CloudWords.short(it), opens = true) },
        ActionRow("saves:backup", "Back up now", vm.saves.backs(game, any), run = { vm.backupSaves(game.id) }, enabled = any),
        ActionRow("saves:older", "Earlier versions", "Go back to how it was before. What you have now is backed up first.", run = { vm.saves.older(game.id) }, opens = true),
        ActionRow("saves:file", "Save to a file", "To keep, or for another device.", run = { vm.saves.export(listOf(game.id)) }, enabled = any)
    )
}

private fun modRows(game: GameEntry, vm: ParadoxViewModel): List<SettingRow> = buildList {
    val on = game.mods.count { it.enabled && !it.isGlyphPack }
    if (on > 0) add(ActionRow("vanilla", "Play without mods", "Runs once with $on ${if (on == 1) "mod" else "mods"} turned off.", run = { vm.launch(game, true) }, verb = "Play"))
    if (game.mods.isEmpty()) add(InfoRow("mods:none", "No mods yet", "", "Import one, or put it in the mods folder of this game."))
    game.mods.forEachIndexed { i, m ->
        if (m.isGlyphPack) add(InfoRow("mod:${m.id}", m.name, "Auto", "Button art that follows the controller you use. It switches on by itself."))
        else add(ActionRow("mod:${m.id}", m.name, listOfNotNull("v${m.version} by ${m.author}.", conflictFor(game.mods, i)).joinToString(" "),
            run = { vm.sheets.open { modSheet(game.id, m.id, vm) } }, value = if (m.enabled) "On" else "Off", verb = "Options", opens = true))
    }
    add(ActionRow("mods:import", "Import mod", "Pick a mod file from your phone.", run = { vm.emit(LauncherEvent.ImportMod(game.id)) }))
    if (on > 0) add(ActionRow("mods:disable", "Disable all", "Turns every mod off for this game.", run = { vm.disableAllMods(game.id) }))
}

/** One mod: use it, put it in front of others, throw it away. */
fun modSheet(gameId: String, modId: String, vm: ParadoxViewModel): Sheet? {
    val mods = vm.uiState.value.allGames.firstOrNull { it.id == gameId }?.mods ?: return null
    val i = mods.indexOfFirst { it.id == modId }
    val m = mods.getOrNull(i) ?: return null
    val order = "The mod further up wins when two change the same thing."
    return Sheet(m.name, rows = listOf(
        SheetRow("use", "Use this mod", "v${m.version} by ${m.author}", on = m.enabled) { vm.toggleMod(gameId, modId) },
        SheetRow("up", "Move up", if (i > 0) order else "It is the first already.", "${i + 1} of ${mods.size}", stays = true, enabled = i > 0) { vm.moveModUp(gameId, modId) },
        SheetRow("down", "Move down", if (i < mods.lastIndex) order else "It is the last already.", "${i + 1} of ${mods.size}", stays = true, enabled = i < mods.lastIndex) { vm.moveModDown(gameId, modId) },
        SheetRow("size", "Size", conflictFor(mods, i) ?: "What it brings along.", "${formatByteSize(m.sizeBytes)}, ${m.fileCount}\u00a0${if (m.fileCount == 1) "file" else "files"}", stays = true),
        SheetRow("remove", "Remove", "Deletes the mod's files. The game stays.", danger = true, sure = "Press again to remove") { vm.removeModNow(gameId, modId) }
    ))
}

private fun discRows(game: GameEntry, st: ParadoxUiState, vm: ParadoxViewModel): List<SettingRow> = buildList {
    val path = game.dataPackPath?.takeIf { game.requiresDisc.isNotBlank() || game.requiresCopy.isNotBlank() } ?: return@buildList
    val copy = game.requiresCopy.isNotBlank()
    val job = st.discBuild?.takeIf { it.gameId == game.id }
    if (job != null) add(ActionRow("disc:shrink", "Stop making it smaller", "Stopping changes nothing.", run = { vm.cancelDiscBuild() }, value = "${(job.fraction * 100).toInt()}\u00a0%", part = job.fraction, verb = "Stop"))
    else if (game.dataPackOld && !copy && !game.needsDisc) add(ActionRow("disc:shrink", "Make the disc data smaller", "Packs it a newer way. Same quality, no disc needed. Takes about a minute.", run = { vm.shrinkDisc(game.id) }))
    add(ActionRow("disc:remove", if (copy) "Remove your copy" else "Remove disc data", "Frees ${formatByteSize(File(path).length())}. Saves stay. To play again you need ${if (copy) "the file from your PC" else "your disc file"}.",
        run = { vm.removeDiscNow(game.id) }, enabled = job == null, sure = "Press again to remove"))
}

/** Which files of [mods][index] are overridden by an enabled mod above it. */
fun conflictFor(mods: List<ModEntry>, index: Int): String? {
    val mod = mods[index]
    if (!mod.enabled || mod.files.isEmpty()) return null
    val above = mods.take(index).filter { it.enabled }
    for (a in above) {
        val n = a.files.count { it in mod.files }
        if (n > 0) return "$n of its files are overridden by ${a.name}, which sits above it."
    }
    return null
}
