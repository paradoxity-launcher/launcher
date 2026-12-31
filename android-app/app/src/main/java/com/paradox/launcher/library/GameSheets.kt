// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.library

import com.paradox.launcher.home.HomeButton
import com.paradox.launcher.home.HomeDo
import com.paradox.launcher.home.HomePages
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.formatByteSize
import com.paradox.launcher.model.momentOf
import com.paradox.launcher.sheet.Sheet
import com.paradox.launcher.sheet.SheetRow
import com.paradox.launcher.update.FeedLink

/** What the lists below can do with a game. The launcher does it; the lists only name it. */
interface GameActions {
    fun game(id: String): GameEntry?
    fun versions(g: GameEntry): List<GameEntry>
    fun links(g: GameEntry): List<FeedLink>
    /** Bytes of a waiting update or download, or null. */
    fun waiting(g: GameEntry): Long?
    fun loading(g: GameEntry): Boolean
    fun savesText(g: GameEntry): String
    /** So many things of other people the game itself is made of. They are part of it and can't be turned off. 0: their list wasn't read yet. Null: it is made of none. */
    fun madeOf(g: GameEntry): Int?
    fun hasOwnArt(g: GameEntry): Boolean
    fun usesOwnArt(g: GameEntry, slot: ArtSlot): Boolean

    /** The first button of its page: it plays the game, or brings it here. */
    fun first(g: GameEntry): HomeButton
    fun does(g: GameEntry, what: HomeDo)
    /** The last step of an update. Nothing can stop it any more. */
    fun installing(g: GameEntry): Boolean
    /** What it takes on this device, with the data made from a disc. */
    fun size(g: GameEntry): Long
    /** What only people who make games want to know. Empty for everybody else. */
    fun inside(g: GameEntry): List<Pair<String, String>>
    fun openNews(g: GameEntry)
    fun favorite(g: GameEntry)
    fun update(g: GameEntry)
    fun pickVersion(g: GameEntry)
    fun openSettings(g: GameEntry)
    fun openMods(g: GameEntry)
    fun openSaves(g: GameEntry)
    fun openLink(l: FeedLink)
    fun pickArt(g: GameEntry, slot: ArtSlot)
    fun clearArt(g: GameEntry)
    fun remove(g: GameEntry)
    /** Stops a download for good. */
    fun drop(g: GameEntry)
    fun open(sheet: () -> Sheet?)
}

/**
 * A game's options: the same list from its own page and from its cover in All games. [cover]: there the first button of its page and its
 * settings are part of the list, because they can't be seen behind it.
 */
fun moreSheet(id: String, a: GameActions, cover: Boolean = false): Sheet? {
    val g = a.game(id)?.takeIf { !it.soon } ?: return null
    val first = a.first(g)
    val ready = first.what == HomeDo.PLAY
    val here = !g.remote
    val size = a.waiting(g)
    return Sheet(g.title, rows = buildList {
        if (cover && first.what != HomeDo.NOTHING) add(SheetRow("main", first.words, value = first.note) { a.does(g, first.what) })
        if (cover && ready) add(SheetRow("settings", "Settings", "Picture, controls, sound, saves and mods.") { a.openSettings(g) })
        if (here) add(SheetRow("favorite", "Favorite", "Found under Favorites.", on = g.isFavorite) { a.favorite(g) })
        if (here && a.installing(g)) add(SheetRow("update", "Installing the update", "Almost done.", info = true))
        else if (here && a.loading(g)) add(SheetRow("update", "Pause the update", "It goes on where it stopped.") { a.update(g) })
        else if (size != null) add(SheetRow("update", "Update", "Only what changed. Your saves stay.", formatByteSize(size)) { a.update(g) })
        if (size != null) add(SheetRow("news", "What is new", "Everything that changed since your version.") { a.openNews(g) })
        if (a.versions(g).size > 1) add(SheetRow("version", "Version", "All of them stay installed.", g.variant.ifBlank { g.version }, stays = true) { a.open { versionSheet(id, a) } })
        val made = a.madeOf(g)
        if (ready && made != null) add(SheetRow("mods", "Mods", "What this game is made of, and by whom.", if (made > 0) "$made inside" else "") { a.openMods(g) })
        else if (ready) add(SheetRow("mods", "Mods", "Turn them off to play the game as it came.", if (g.activeMods.isEmpty()) "None on" else "${g.activeMods.size} on") { a.openMods(g) })
        if (here) add(SheetRow("saves", "Saves", "Back up, go back to an earlier version, or save to a file.", a.savesText(g), stays = true) { a.openSaves(g) })
        if (a.links(g).isNotEmpty()) add(SheetRow("links", "Links", "Pages about this game.", stays = true) { a.open { linkSheet(id, a) } })
        if (here) add(SheetRow("art", "Change picture", "Background, cover and logo.", if (a.hasOwnArt(g)) "Yours" else "", stays = true) { a.open { artSheet(id, a) } })
        add(SheetRow("about", "About this game", "Version, size, time played.", stays = true) { a.open { aboutSheet(id, a) } })
        if (!here) add(SheetRow("drop", "Don't download", "It leaves the list of downloads. What has arrived so far is deleted.", danger = true, sure = "Press again to delete it") { a.drop(g) })
        if (here) add(SheetRow("remove", "Remove from this device", "Frees ${formatByteSize(a.size(g))}. Your saves stay.", danger = true, sure = "Press again to remove") { a.remove(g) })
    })
}

/** What there is to know about a game. */
fun aboutSheet(id: String, a: GameActions): Sheet? {
    val g = a.game(id) ?: return null
    val facts = listOf(
        "Made by" to g.developer,
        "Year" to if (g.releaseYear > 0) "${g.releaseYear}" else "",
        "Version" to listOf(g.variant, g.version).filter { it.isNotBlank() }.joinToString(", "),
        "Played" to HomePages.played(g.playtimeMinutes).ifEmpty { if (g.lastPlayedEpochMs > 0) "Less than a minute" else "Never" },
        "Last played" to if (g.lastPlayedEpochMs > 0) momentOf(g.lastPlayedEpochMs) else "",
        "Size" to formatByteSize(a.size(g)),
        "Players" to (g.multiplayer?.takeIf { it.maxPlayers > 1 }?.let { "Up to ${it.maxPlayers}" }.orEmpty())
    ) + a.inside(g)
    return Sheet("About this game", brief(g.synopsis), facts.filter { it.second.isNotBlank() }.map { (name, value) -> SheetRow(name, name, value = value, info = true) })
}

/** The first sentences of a longer text, as many as fit into [most] letters. A sentence is never cut, only a very long first one ends early. */
internal fun brief(text: String, most: Int = 170): String {
    val whole = text.trim()
    if (whole.length <= most) return whole
    val end = Regex("""[.!?](?=\s)""").findAll(whole).map { it.range.last + 1 }.lastOrNull { it <= most }
    return if (end != null) whole.take(end) else whole.take(most).substringBeforeLast(' ').trimEnd(',', ';', ':') + "\u2026"
}

fun versionSheet(id: String, a: GameActions): Sheet? {
    val g = a.game(id) ?: return null
    val all = a.versions(g)
    return Sheet("Version", "Each has its own settings.", all.map { v ->
        SheetRow(v.id, v.variant.ifBlank { v.version.ifBlank { v.id } }, listOf(if (v.remote) "Not installed" else "", if (v.version.isBlank()) "" else "Version ${v.version}").filter { it.isNotEmpty() }.joinToString(", "),
            inUse = v.id == g.id) { a.pickVersion(v) }
    }, start = all.indexOfFirst { it.id == g.id }.coerceAtLeast(0))
}

fun linkSheet(id: String, a: GameActions): Sheet? {
    val g = a.game(id) ?: return null
    return Sheet("Links", "They open in your browser.", a.links(g).map { l -> SheetRow(l.url, l.title, l.url.removePrefix("https://").substringBefore('/')) { a.openLink(l) } })
}

fun artSheet(id: String, a: GameActions): Sheet? {
    val g = a.game(id) ?: return null
    return Sheet("Change picture", "Your picture stays on this device. The game's file is not changed.", buildList {
        for (slot in ArtSlot.entries) add(SheetRow(slot.name, slot.label, slot.text, if (a.usesOwnArt(g, slot)) "Yours" else "Choose") { a.pickArt(g, slot) })
        if (a.hasOwnArt(g)) add(SheetRow("clear", "Back to the game's pictures", "Removes yours.", stays = true, sure = "Press again to remove yours") { a.clearArt(g) })
    })
}
