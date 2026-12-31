// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.library

import com.paradox.launcher.LauncherEvent
import com.paradox.launcher.ParadoxViewModel
import com.paradox.launcher.home.HomeDo
import com.paradox.launcher.home.HomePages
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.settings.SectionId
import com.paradox.launcher.sheet.Sheet
import com.paradox.launcher.update.FeedLink
import com.paradox.launcher.update.UpdatePhase
import java.io.File
import java.util.Locale

/** The launcher behind a game's lists. */
class LauncherGameActions(private val vm: ParadoxViewModel, private val art: OwnArt) : GameActions {
    private val st get() = vm.uiState.value
    override fun game(id: String) = st.allGames.firstOrNull { it.id == id }
    override fun versions(g: GameEntry) = st.versionsOf(g)
    override fun links(g: GameEntry) = vm.linksOf(st, g)
    override fun waiting(g: GameEntry): Long? = st.updates.forGame(g.id)?.takeIf { it.installed != null }?.downloadBytes
    override fun loading(g: GameEntry) = st.updates.running == g.id
    override fun savesText(g: GameEntry) = vm.savesText(st, g)
    override fun madeOf(g: GameEntry) = if (vm.credits.has(g)) vm.credits.of(g.id)?.all?.size ?: 0 else null
    override fun hasOwnArt(g: GameEntry) = art.any(g.id)
    override fun usesOwnArt(g: GameEntry, slot: ArtSlot) = art.of(g.id, slot) != null
    override fun first(g: GameEntry) = HomePages.first(g, st)
    override fun does(g: GameEntry, what: HomeDo) = vm.shell.does(what, g.id)
    override fun installing(g: GameEntry) = loading(g) && st.updates.progress?.phase == UpdatePhase.FINISHING
    override fun size(g: GameEntry) = g.packedBytes + (g.dataPackPath?.let { File(it).length() } ?: 0L)
    override fun inside(g: GameEntry) = if (!st.settings.developerOptions) emptyList() else listOf(
        "ID" to g.id, "Build" to g.build.take(16), "Engine" to listOf(g.engine, g.graphicsApi).filter { it.isNotBlank() }.joinToString(", "), "Entry" to g.entryLib.substringAfterLast('/'),
        "Files" to if (g.fileCount > 0) "${g.fileCount}" else "", "Decompiled" to (g.decompPercent?.let { "%.1f\u00a0%%".format(Locale.US, it) }.orEmpty()))
    override fun openNews(g: GameEntry) = vm.shell.news(g.id)
    override fun favorite(g: GameEntry) = vm.toggleFavorite(g.id)
    override fun update(g: GameEntry) { if (loading(g)) vm.pauseLoading() else vm.load(listOf(g.id)) }
    override fun pickVersion(g: GameEntry) = vm.pickVersion(g)
    override fun openSettings(g: GameEntry) = vm.shell.settings(g.id)
    override fun openMods(g: GameEntry) = vm.shell.settings(g.id, if (vm.credits.has(g)) SectionId.CREDITS else SectionId.MODS)
    override fun openSaves(g: GameEntry) = vm.saves.open(g.id)
    override fun openLink(l: FeedLink) = vm.openLink(l.url)
    override fun pickArt(g: GameEntry, slot: ArtSlot) = vm.emit(LauncherEvent.PickArt(g.id, slot))
    override fun clearArt(g: GameEntry) = vm.clearArt(g.id)
    override fun remove(g: GameEntry) = vm.removeNow(g.id)
    override fun drop(g: GameEntry) = vm.dropDownload(g.id)
    override fun open(sheet: () -> Sheet?) = vm.sheets.open(sheet)
}
