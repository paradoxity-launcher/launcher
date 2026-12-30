// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.ingame

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.paradox.launcher.audio.UiSounds
import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.sheet.Sheet
import com.paradox.launcher.sheet.SheetController
import com.paradox.launcher.sheet.SheetRow
import com.paradox.launcher.social.Person
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** Something to play with: a controller, or the buttons on the screen. */
data class Control(val id: Int, val label: String, /** Counted from 0. */ val player: Int, val style: ButtonGlyphStyle? = null, val shapes: Boolean = false) {
    val touch get() = id == TOUCH
    companion object { const val TOUCH = -1 }
}

/** Who sits where on this device. */
interface Table {
    /** How many can play this game. */
    val seats: Int
    /** The controller in player 1's hands, once one was used. */
    val last: Int? get() = null
    fun controls(): List<Control>
    fun taken(player: Int): Boolean
    fun give(control: Control, player: Int)
    fun leave(player: Int)
    /** The seat of whoever holds this device. Not the first one while they visit a friend's game. */
    val mine: Int get() = 0
    /** The name of the friend who plays there from another device. */
    fun away(player: Int): String? = null
    /** That friend can be sent home from here. */
    val sends: Boolean get() = false
    fun sendAway() = Unit
}

data class PlayersState(/** The names given to guests, by seat. */ val names: Map<Int, String> = emptyMap(), val tick: Int = 0)

/**
 * The seats, without their page: up to four players, what each plays with and who they are. The same
 * four places stand for players on this device and for friends elsewhere.
 */
class PlayersController(
    private val table: Table, private val friends: () -> List<Person>, private val sheets: SheetController, private val sounds: UiSounds, names: Map<Int, String> = emptyMap()
) {
    private val _state = MutableStateFlow(PlayersState(names = names))
    val state: StateFlow<PlayersState> = _state
    private val now get() = _state.value
    /** The same, for what is drawn: whoever reads it is drawn again when somebody comes or goes. */
    var shown: PlayersState by mutableStateOf(now); private set
    private fun change(f: (PlayersState) -> PlayersState) { _state.update(f); shown = now }
    /** Somebody sits down there. */
    var came: (Int) -> Unit = {}
    /** What an empty seat offers beside the controllers here. */
    var invite: () -> SheetRow? = { null }
    val seats: Int get() = table.seats.coerceIn(1, 4)

    fun taken(player: Int) = table.taken(player)

    /** The friend behind a guest's name, if they picked one. */
    fun friend(player: Int, st: PlayersState = now): Person? = (away(player) ?: st.names[player])?.let { n -> friends().firstOrNull { it.name.equals(n, ignoreCase = true) } }
    fun away(player: Int): String? = table.away(player)
    val mine: Int get() = table.mine

    /** What a seat plays with. Player 1's touch buttons aren't named next to a controller: they are just there. */
    fun plays(player: Int): Control? = if (away(player) != null) null else table.controls().filter { it.player == player - mine }.let { all -> all.firstOrNull { it.id == table.last } ?: all.firstOrNull { !it.touch } ?: all.firstOrNull() }

    /** Something changed outside: who plays with what, a controller came or went. */
    fun look() = change { st -> st.copy(tick = st.tick + 1, names = st.names.filterKeys(table::taken)) }

    fun tap(player: Int) {
        if (player !in 0 until seats && player != mine && away(player) == null) return
        sheets.open { sheet(player) }
    }

    private fun sheet(player: Int): Sheet {
        away(player)?.let { name ->
            return Sheet("@$name", "Plays on their own device.", listOfNotNull(
                SheetRow("ok", "Okay") {},
                SheetRow("send", "Send home", "@$name stops playing here. Your game goes on.", danger = true, sure = "Press again to send home") { table.sendAway() }.takeIf { table.sends }
            ))
        }
        val all = table.controls()
        val taken = table.taken(player)
        val own = plays(player)
        val seat = player - mine
        fun others(c: Control) = c.player != seat && (c.player > 0 || c == plays(mine))
        val rows = buildList {
            // What is free comes first: one tap too many takes nothing away from anybody.
            all.sortedBy(::others).forEach { c ->
                add(SheetRow("with:${c.id}", c.label, if (others(c)) "In use. Choosing it takes it away there." else "", value = if (others(c)) "Player ${c.player + mine + 1}" else "", inUse = c == own) {
                    if (c != own) { table.give(c, seat); look(); if (!taken) came(player) }
                })
            }
            if (!taken) invite()?.let(::add)
            // Nothing here to play with: the window says what to do, and can be closed.
            if (isEmpty()) add(SheetRow("ok", "Okay") {})
            if (seat > 0 && taken) {
                add(SheetRow("who", "Name", "Shown on this device.", value = friend(player)?.let { "@${it.name}" } ?: "Guest", stays = true) { sheets.open { names(player) } })
                add(SheetRow("leave", "Leave", "The controller goes back to player 1.", danger = true, sure = "Press again to leave") { table.leave(player); look() })
            }
        }
        return Sheet("Player ${player + 1}", if (all.size < 2) "Connect a controller, then it is in this list." else "Choose what this player plays with.", rows, start = rows.indexOfFirst { it.inUse }.coerceAtLeast(0))
    }

    private fun names(player: Int): Sheet {
        val at = now.names[player]
        val others = now.names.filterKeys { it != player }.values
        return Sheet("Who is player ${player + 1}?", "A friend's name is only shown here. Achievements and the saved game stay yours.", buildList {
            add(SheetRow("guest", "Guest", inUse = at == null) { name(player, null) })
            friends().filter { it.name !in others }.forEach { p -> add(SheetRow(p.name, "@${p.name}", inUse = at == p.name, face = p.mark) { name(player, p.name) }) }
        })
    }

    private fun name(player: Int, name: String?) = change { it.copy(names = if (name == null) it.names - player else it.names + (player to name)) }
}
