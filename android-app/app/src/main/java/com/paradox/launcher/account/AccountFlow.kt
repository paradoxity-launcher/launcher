// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.account

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.paradox.launcher.keyboard.TextKind
import com.paradox.launcher.keyboard.TextRequest

enum class AccountStep { NAME, SAVE, DONE }

enum class AccountButton { NAME, CONTINUE, HAVE_FILE, SAVE_FILE, TICK, DONE, FRIEND }

data class AccountState(
    val step: AccountStep = AccountStep.NAME, val name: String = "",
    /** The account stays the same one, only its name and file are new. */
    val renames: Boolean = false,
    val saved: Boolean = false, val ticked: Boolean = false, val problem: String = ""
) {
    /** Continue is only there when there is a way on. */
    val buttons: List<AccountButton> = when (step) {
        AccountStep.NAME -> listOfNotNull(AccountButton.NAME, AccountButton.CONTINUE.takeIf { name.isNotEmpty() }, AccountButton.HAVE_FILE.takeIf { !renames })
        AccountStep.SAVE -> listOfNotNull(AccountButton.SAVE_FILE, AccountButton.TICK.takeIf { saved }, AccountButton.CONTINUE.takeIf { saved && ticked })
        AccountStep.DONE -> listOfNotNull(AccountButton.DONE, AccountButton.FRIEND.takeIf { !renames })
    }
}

/** What a new account needs from outside. */
interface AccountHost {
    fun type(request: TextRequest, result: (String?) -> Unit)
    /** Lets the player choose where to save, and answers whether the file is really there. */
    fun saveFile(id: ParadoxId, done: (Boolean) -> Unit)
    /** Lets the player choose a file, and answers with its text, or null when nothing was chosen. */
    fun openFile(done: (String?) -> Unit)
    /** This is the account of this device now. False: it could not be kept. */
    fun ready(id: ParadoxId): Boolean
}

/**
 * A new account in three steps: the name, the ID file with its warning, and that it worked. The second step has no way around it: Continue
 * only comes when the file is saved and the player says so. Until then there is no account, so leaving loses nothing.
 */
class AccountFlow(private val host: AccountHost, rename: ParadoxId? = null) {
    var state by mutableStateOf(AccountState(name = rename?.name.orEmpty(), renames = rename != null)); private set
    /** The button that comes next. It is chosen by itself. */
    var next: (AccountButton) -> Unit = {}
    /** Somebody came back with their file. */
    var found: (ParadoxId) -> Unit = {}
    private var id: ParadoxId? = rename

    private fun to(then: AccountButton, f: (AccountState) -> AccountState) { state = f(state); next(then) }

    fun press(b: AccountButton) {
        val st = state
        if (b !in st.buttons) return
        when (b) {
            AccountButton.NAME -> host.type(TextRequest("Pick your @name", st.name, NameRules.MAX, TextKind.NAME, "3 to 16 letters, numbers or _", check = NameRules::problem)) { t ->
                if (t != null) to(AccountButton.CONTINUE) { it.copy(name = t, problem = "") }
            }
            AccountButton.HAVE_FILE -> host.openFile { text ->
                if (text == null) return@openFile
                val mine = ParadoxId.of(text)
                if (mine == null) to(b) { it.copy(problem = NO_FILE) } else if (host.ready(mine)) found(mine) else to(b) { it.copy(problem = FULL) }
            }
            AccountButton.SAVE_FILE -> id?.let { mine ->
                host.saveFile(mine) { ok -> if (ok) to(AccountButton.TICK) { it.copy(saved = true, problem = "") } else to(b) { it.copy(problem = NOT_SAVED) } }
            }
            AccountButton.TICK -> to(if (st.ticked) b else AccountButton.CONTINUE) { it.copy(ticked = !it.ticked) }
            AccountButton.CONTINUE -> if (st.step == AccountStep.NAME) {
                val before = id
                id = if (before == null) ParadoxId.create(st.name) else if (before.name == st.name) before else before.renamed(st.name)
                // Another name is another file: what was saved before doesn't count.
                val same = before?.name == st.name
                to(AccountButton.SAVE_FILE) { it.copy(step = AccountStep.SAVE, saved = same && st.saved, ticked = same && st.ticked, problem = "") }
            } else id?.let { mine -> if (host.ready(mine)) to(AccountButton.DONE) { it.copy(step = AccountStep.DONE, problem = "") } else to(b) { it.copy(problem = FULL) } }
            AccountButton.DONE, AccountButton.FRIEND -> {}
        }
    }

    /** From the file back to the name. False: there is nothing to go back to. */
    fun back(): Boolean {
        if (state.step != AccountStep.SAVE) return false
        to(AccountButton.CONTINUE) { it.copy(step = AccountStep.NAME, problem = "") }
        return true
    }

    companion object {
        const val NO_FILE = "That is not an ID file, or it is damaged."
        const val NOT_SAVED = "The file was not saved. Try another place."
        const val FULL = "Your account could not be kept on this device. Is the storage full?"
    }
}
