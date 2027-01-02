// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.home

import androidx.compose.runtime.Immutable
import com.paradox.launcher.DiscBuild
import com.paradox.launcher.ParadoxUiState
import com.paradox.launcher.library.OwnArt
import com.paradox.launcher.library.Shelf
import com.paradox.launcher.model.Broken
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.formatByteSize
import com.paradox.launcher.saves.CloudMark
import com.paradox.launcher.saves.CloudState
import com.paradox.launcher.saves.CloudWords
import com.paradox.launcher.skin.Word
import com.paradox.launcher.social.Being
import com.paradox.launcher.update.UpdatePhase
import com.paradox.launcher.update.UpdateProgress
import com.paradox.launcher.update.UpdatesState
import java.util.Locale

/** What a button of Home does. Home only names it, the launcher does it. */
enum class HomeDo { PLAY, DOWNLOAD, PAUSE, DISC, STOP_DISC, NOTHING, TOGETHER, GOALS, SETTINGS, OPTIONS, ALL_GAMES, FRIENDS, ADD, LAUNCHER, ACCESS, CLOUD }

/** A sentence in two pieces. When there is little room the second one goes first, and nothing is ever cut. [goal]: the number of an achievement, for its picture. */
@Immutable
data class HomeLine(val first: String, val then: String = "", val goal: Int? = null)

/**
 * One of the big buttons. [note]: quieter, beside its words. [part]: how far something is, 0 to 1. [cloud]: it is the small one under the menu, and shows
 * how it stands with the saves. [line]: what that picture means. It stands beside it while it matters. [brief]: the note where there is no room for it.
 */
@Immutable
data class HomeButton(val what: HomeDo, val words: String, val note: String = "", val part: Float? = null, val cloud: CloudMark? = null, val line: HomeLine? = null, val brief: String = "")

/** One page of the row: a game, or the launcher itself. */
@Immutable
data class HomePage(
    val id: String, val title: String, val buttons: List<HomeButton>,
    /** Over the buttons, as long as the game can't be played. */
    val why: HomeLine? = null,
    /** At the lower left: what comes next. */
    val next: HomeLine? = null,
    val logo: String? = null, val back: String? = null, val cover: String? = null,
    /** Which version of its look belongs to it. */
    val build: String = "",
    /** The same for all versions of one game. */
    val group: String = id,
    /** Its look is there, whether the game can be played or not. */
    val look: Boolean = false,
    /** False: the page only shows a game that is not on this device. */
    val here: Boolean = true,
    /** The game's own colour, 0 for none. Without a picture its page gets light in it. */
    val colour: Int = 0
) {
    val own: Boolean get() = id == OWN
    val ready: Boolean get() = why == null
    /** It wears its own look. A game that can't be played yet and has none wears the one of the launcher. */
    val dressed: Boolean get() = !own && (ready || look)
    /** The player chose this picture. It counts more than the one of the look. */
    val ownBack: Boolean get() = OwnArt.isOwn(back)
    val ownLogo: Boolean get() = OwnArt.isOwn(logo)
    /** What the logo has to leave room for. The cloud stands under the last one, in the line there. */
    val lines: Int get() = buttons.count { it.cloud == null } + if (why != null) 1 else 0

    companion object { const val OWN = "paradox" }
}

/** Works out Home's pages from what the launcher knows. No drawing and no Android, so every state can be tested. */
object HomePages {
    /** A space that never breaks: a number stays with its unit. */
    private const val STAY = '\u00a0'

    fun size(bytes: Long): String = formatByteSize(bytes).replace(' ', STAY)
    fun percent(part: Float): String = "${(part * 100).toInt().coerceIn(0, 100)}$STAY%"

    /** 2 h 05 m. */
    fun played(minutes: Int): String = when {
        minutes <= 0 -> ""
        minutes < 60 -> "$minutes${STAY}m"
        else -> String.format(Locale.ROOT, "%d${STAY}h${STAY}%02d${STAY}m", minutes / 60, minutes % 60)
    }

    /** How long something still takes, roughly. */
    private fun left(seconds: Long): String = when {
        seconds < 60 -> "$seconds${STAY}s"
        seconds < 3600 -> "${(seconds + 30) / 60}${STAY}min"
        else -> "${seconds / 3600}${STAY}h${STAY}${seconds % 3600 / 60}${STAY}min"
    }

    /** The row shows games that aren't here only while there are few. With more of them the rest waits in Add a game. */
    private const val OFFERED = 6

    /**
     * The player's games: everything on this device and what is on its way here. What was played last is in front. Of the others one with a look of its own
     * comes first: it is the first thing somebody sees. A file that was never played and can't be stands behind all others.
     */
    fun inRow(games: List<GameEntry>, u: UpdatesState): List<GameEntry> =
        games.filter { !it.remote || it.id == u.running || it.id in u.waiting || it.id in u.resumable || it.id in u.troubles }
            .sortedWith(compareByDescending<GameEntry> { it.lastPlayedEpochMs }.thenBy { !it.remote && (it.refusal.isNotBlank() || it.archiveOnly) }.thenBy { it.looks.isEmpty() }.thenBy { it.title.lowercase(Locale.ROOT) }.thenBy { it.id })

    /**
     * What stands behind them in the row: the other games of the list, and the announced ones last.
     */
    fun offered(games: List<GameEntry>, mine: List<GameEntry>): List<GameEntry> {
        val here = mine.mapTo(HashSet()) { it.groupKey }
        return games.filter { it.remote && it.groupKey !in here }.sortedWith(compareBy<GameEntry> { it.soon }.thenBy { it.title.lowercase(Locale.ROOT) }).take(OFFERED)
    }

    /**
     * [games]: one of each, the version the player picked. [word]: what a game calls its achievements.
     * The last page is the launcher's own. It is always there. Without any game the ones the launcher has a look for stand before it, so nobody starts in an empty room.
     */
    fun of(st: ParadoxUiState, games: List<GameEntry> = st.allGames, word: (GameEntry) -> Word = { Word.ACHIEVEMENTS }): List<HomePage> {
        val mine = inRow(games, st.updates)
        val row = mine + offered(games, mine)
        // Nobody can load anything before the launcher may use the folder of the games. So that comes first.
        val pages = row.map { if (st.storageMissing && it.remote && !it.soon) shown(it, st) else game(it, st, word(it)) }
        val more = if (mine.any { !it.remote }) emptyList() else st.showcase.filter { s -> row.none { it.id == s.id || it.title.equals(s.title, ignoreCase = true) } }.map { shown(it, st) }
        return pages + more + own(st, mine.size)
    }

    /** A page for a game that is not here and that the games list doesn't have. It says so, and has the way to a game. */
    private fun shown(g: GameEntry, st: ParadoxUiState): HomePage {
        val add = HomeButton(HomeDo.ADD, "Add a game"); val settings = HomeButton(HomeDo.LAUNCHER, "Settings")
        val page = HomePage(g.id, g.title, emptyList(), cover = g.coverImagePath, back = g.fanartImagePath, build = g.wears, group = g.groupKey, look = g.looks.isNotEmpty(), here = false, colour = g.colour)
        if (st.storageMissing) return page.copy(buttons = listOf(HomeButton(HomeDo.ACCESS, "Allow file access"), add, settings), why = HomeLine("Paradox can't see your games yet."))
        return page.copy(buttons = listOf(add, HomeButton(HomeDo.FRIENDS, "Friends"), settings), why = HomeLine("Not on this device yet."))
    }

    /** The first button of a game's page, the one that plays it or brings it here. */
    fun first(g: GameEntry, st: ParadoxUiState): HomeButton = game(g, st, Word.ACHIEVEMENTS).buttons.first()
    /** Why a game can't be played yet. Null: it can. */
    fun why(g: GameEntry, st: ParadoxUiState): HomeLine? = waiting(g, st)?.second

    private fun game(g: GameEntry, st: ParadoxUiState, word: Word): HomePage {
        val waits = waiting(g, st)
        val page = HomePage(g.id, g.title, emptyList(), logo = g.logoImagePath, back = g.fanartImagePath, cover = g.coverImagePath, build = g.wears, group = g.groupKey,
            look = g.looks.isNotEmpty() && g.refusal.isBlank(), colour = g.colour)
        // Only announced: there is nothing to choose for it yet.
        if (g.soon) return page.copy(buttons = listOf(waits!!.first), why = waits.second, here = false)
        if (waits != null) return page.copy(buttons = listOf(waits.first, HomeButton(HomeDo.OPTIONS, "Options")), why = waits.second)
        val goals = g.achievements
        val together = g.multiplayer?.takeIf { it.maxPlayers > 1 }
        val playing = if (together == null) 0 else st.social.friends.count { it.being == Being.PLAYING && it.game?.id == g.id }
        val next = goals.indexOfFirst { !it.unlocked && !it.hidden }
        return page.copy(
            buttons = listOfNotNull(
                HomeButton(HomeDo.PLAY, if (g.lastPlayedEpochMs > 0) "Continue" else "Play", played(g.playtimeMinutes)),
                together?.let { HomeButton(HomeDo.TOGETHER, "Play together", if (playing > 0) "$playing playing" else "", brief = if (playing > 0) "$playing" else "") },
                // A game without achievements has no such button. It never says 0 / 0.
                if (goals.isEmpty()) null else HomeButton(HomeDo.GOALS, word.many, "${goals.count { it.unlocked }}$STAY/$STAY${goals.size}"),
                HomeButton(HomeDo.SETTINGS, "Settings"),
                // As on Steam, a game whose saves never leave the device has no cloud.
                if (g.cloudOff) null else (st.cloud[g.id] ?: CloudState(CloudMark.NOTHING)).let { HomeButton(HomeDo.CLOUD, CloudWords.NAME, cloud = it.sign, line = CloudWords.line(it)) }
            ),
            next = goals.getOrNull(next)?.let { HomeLine("Next: ${it.title.trimEnd('.')}.", it.description, next) }
        )
    }

    /** The first button of a game that can't be played yet, and the sentence that says why. Null: it is ready. */
    private fun waiting(g: GameEntry, st: ParadoxUiState): Pair<HomeButton, HomeLine>? {
        val u = st.updates
        val trouble = u.troubles[g.id]
        val disc = st.discBuild?.takeIf { it.gameId == g.id }
        val again = u.forGame(g.id)
        return when {
            g.soon -> HomeButton(HomeDo.NOTHING, Shelf.SOON) to HomeLine(g.synopsis.ifBlank { Shelf.SOON_LONG })
            disc != null -> disc(disc)
            // A changed copy is never started. When the games list has it, the original is one press away.
            g.refusal.isNotBlank() && !g.remote -> {
                val why = HomeLine("It can't be started.", g.refusal.trimEnd('.').replaceFirstChar { it.uppercase() } + "." + if (again?.part == true) " The original uses the game in this file." else "")
                when {
                    u.running == g.id -> running(u.progress)
                    again != null -> HomeButton(HomeDo.DOWNLOAD, if (g.broken == Broken.GAME && again.part != true) "Get it again" else "Get the original", size(again.downloadBytes)) to (trouble?.let { HomeLine("Not finished.", it) } ?: why)
                    else -> HomeButton(HomeDo.NOTHING, "Can't be played") to why
                }
            }
            g.archiveOnly -> HomeButton(HomeDo.NOTHING, "Can't be played") to HomeLine("The game itself is missing.", "This file holds only its data.")
            g.remote && u.running == g.id -> running(u.progress)
            g.remote && g.id in u.waiting -> HomeButton(HomeDo.NOTHING, "Waiting") to HomeLine("Another download goes first.", "This one follows by itself.")
            g.remote -> {
                val kept = g.id in u.resumable
                HomeButton(HomeDo.DOWNLOAD, if (kept) "Resume download" else "Download", if (kept) "" else size(g.packedBytes)) to
                    if (trouble != null) HomeLine("Not finished.", trouble) else if (kept) HomeLine("Paused.", "It goes on where it stopped.") else HomeLine("Not installed.", g.alsoNeeds)
            }
            g.needsDisc -> HomeButton(HomeDo.DISC, "Add disc") to if (g.broken == Broken.DATA) HomeLine("Its data is damaged.", "It is made from your disc image once more.")
                else if (g.discUnsure) HomeLine("Its data isn't from this device.", "Add your disc image here, too.")
                else HomeLine("Almost ready.", "It needs your own disc image once: .iso, .rvz or .wbfs.")
            g.needsCopy && g.id in st.copyWaits -> HomeButton(HomeDo.DISC, "Try again") to HomeLine("New parts of it are still missing.", st.copyWaits[g.id].orEmpty())
            g.needsCopy -> HomeButton(HomeDo.DISC, "Add your copy") to (if (g.broken == Broken.DATA) HomeLine("Your copy is damaged.", "Copy it onto this device again.") else if (g.id in st.copyTroubles) HomeLine("Your copy doesn't fit.", "Press the button to see why.") else HomeLine("Almost ready.", "It is made of your own ${g.copyName}."))
            else -> null
        }
    }

    private fun disc(d: DiscBuild) =
        HomeButton(HomeDo.STOP_DISC, "Stop", percent(d.fraction), d.fraction) to HomeLine("${d.what}.", if (d.again) "Your saves stay." else if (d.copy) "This happens only once." else "It is read only once.")

    private fun running(p: UpdateProgress?): Pair<HomeButton, HomeLine> {
        val phase = p?.phase ?: UpdatePhase.PREPARING
        // Nothing can stop the last step any more, so nothing offers it.
        if (phase == UpdatePhase.FINISHING) return HomeButton(HomeDo.NOTHING, "Installing", part = p?.fraction) to HomeLine("${phase.label}.")
        val part = p?.fraction ?: 0f
        return HomeButton(HomeDo.PAUSE, "Pause", if (part > 0f) percent(part) else "", part) to HomeLine("${phase.label}.", if (phase == UpdatePhase.DOWNLOADING && p != null) loaded(p) else "")
    }

    /** 174 MB of 412 MB, 8 MB/s, 30 s. A speed is only shown when it is known, and U+2060 keeps its unit on one line. */
    fun loaded(p: UpdateProgress): String = listOfNotNull(
        "${size(p.done)} of ${size(p.total)}",
        if (p.bytesPerSecond > 0) "${size(p.bytesPerSecond)}/\u2060s" else null,
        if (p.bytesPerSecond > 0 && p.total > p.done) left((p.total - p.done) / p.bytesPerSecond + 1) else null
    ).joinToString(", ")

    private fun own(st: ParadoxUiState, games: Int): HomePage {
        val news = st.updates.totalUpdateCount
        val settings = HomeButton(HomeDo.LAUNCHER, "Settings", when (news) { 0 -> ""; 1 -> "1 update"; else -> "$news updates" })
        val friends = HomeButton(HomeDo.FRIENDS, "Friends", if (st.social.waiting > 0) "${st.social.waiting}" else "")
        val add = HomeButton(HomeDo.ADD, "Add a game")
        val page = HomePage(HomePage.OWN, "Paradox", emptyList())
        return when {
            // Without access to the files there is nothing to see, so that comes first.
            st.storageMissing -> page.copy(buttons = listOf(HomeButton(HomeDo.ACCESS, "Allow file access")) + (if (games > 0) listOf(HomeButton(HomeDo.ALL_GAMES, "All games", "$games")) else listOf(add)) + friends + settings,
                next = HomeLine("Paradox can't see your games yet.", "Android asks once."))
            games == 0 -> page.copy(buttons = listOf(add, friends, settings), next = HomeLine("No games yet.", "Add one from the games list, or from a file."))
            else -> page.copy(buttons = listOf(HomeButton(HomeDo.ALL_GAMES, "All games", "$games"), friends, add, settings))
        }
    }
}
