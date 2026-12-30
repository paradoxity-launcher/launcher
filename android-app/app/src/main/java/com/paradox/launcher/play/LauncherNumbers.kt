// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.play

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.paradox.launcher.BuildConfig
import com.paradox.launcher.ParadoxViewModel
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.sheet.Sheet
import com.paradox.launcher.sheet.SheetRow
import com.paradox.launcher.social.MultiplayerController
import com.paradox.launcher.social.NetAddress
import com.paradox.launcher.social.NetPipe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * How games ran, from players who want to give it ([GameNumbers]). Off until somebody says yes, asked once and never
 * again, and the settings show word for word what went out last. When it doesn't get through it is gone: these are
 * only numbers.
 */
class LauncherNumbers(private val vm: ParadoxViewModel, private val context: Context, private val prefs: SharedPreferences, private val scope: CoroutineScope) {
    var on by mutableStateOf(prefs.getBoolean(ON, false)); private set
    /** What went out last. */
    var last by mutableStateOf(prefs.getString(LAST, null)?.let { runCatching { words(JSONObject(it)) }.getOrNull() }); private set

    private val list get() = vm.uiState.value.updates.catalog
    /** There is somebody to give them to. */
    val possible: Boolean get() = list?.network != null

    fun turn(to: Boolean) {
        on = to
        val e = prefs.edit().putBoolean(ON, to).putBoolean(ASKED, true)
        if (!to) { e.remove(LAST); last = null }
        e.apply()
    }

    /** A game is over. */
    fun played(game: GameEntry, s: Session) {
        val to = list?.network ?: return
        // Only games everybody can get. What somebody made for themselves is their own business.
        if (list?.entries.orEmpty().none { it.id == game.id }) return
        val end = if (s.left) GameEnd.LEFT else GameEnd.of(context, s.at)
        if (!on) { if (end == GameEnd.LEFT && s.seconds >= LONG) ask(); return }
        val n = GameNumbers.of(game, s, end, vm.uiState.value.capabilities, BuildConfig.VERSION_CODE) ?: return
        // The player can read it before it is gone.
        val said = JSONObject().apply { n.words(game.title) { id -> vm.uiState.value.drivers.firstOrNull { it.id == id }?.name }.forEachIndexed { i, (what, value) -> put("$i $what", value) } }
        prefs.edit().putString(LAST, said.toString()).apply()
        last = words(said)
        scope.launch(Dispatchers.IO) { send(to, n) }
    }

    private fun words(o: JSONObject) = o.keys().asSequence().sortedBy { it.substringBefore(' ').toIntOrNull() ?: 0 }.map { it.substringAfter(' ') to o.optString(it) }.toList()

    fun sent(): Sheet? = last?.let { all -> Sheet("What was sent last", "This and nothing else.", all.map { (what, value) -> SheetRow(what, what, value = value, info = true) }, house = true) }

    /** Once, after a game that went well, and never over something else. */
    private fun ask() {
        if (prefs.getBoolean(ASKED, false)) return
        scope.launch(Dispatchers.Main) {
            if (vm.layers.any) return@launch
            prefs.edit().putBoolean(ASKED, true).apply()
            vm.sheets.open {
                Sheet("Share how games run?", "After a game, Paradox would send how fast it ran and how it ended, with your chip and graphics driver. That shows which games need work. Your name is never with it.",
                    listOf(SheetRow("no", "No, thanks") {}, SheetRow("yes", "Share it") { turn(true) }), guardMs = MultiplayerController.GUARD_MS, question = true, house = true)
            }
        }
    }

    companion object {
        private const val ON = "numbers_on"; private const val ASKED = "numbers_asked"; private const val LAST = "numbers_last"
        /** Somebody who played so long knows what they are asked about. In seconds. */
        private const val LONG = 20 * 60

        /** On a connection of its own that never says who it is. */
        fun send(to: NetAddress, n: GameNumbers): Boolean = runCatching { NetPipe(to).use { it.open(); it.count(n.toJson().toString()) } }.getOrDefault(false)
    }
}
