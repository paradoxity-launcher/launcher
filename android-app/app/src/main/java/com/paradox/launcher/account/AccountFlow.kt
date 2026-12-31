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

/** What the network says about a name before there is an account. [UNKNOWN]: it can't be asked right now. [WAITS]: the owner's own, still to be given. [LATER]: changed too often. */
enum class NameAnswer { FREE, TAKEN, KEPT, REFUSED, UNKNOWN, WAITS, LATER }

data class AccountState(
    val step: AccountStep = AccountStep.NAME, val name: String = "",
    /** The account stays the same one, only its name and file are new. */
    val renames: Boolean = false,
    val saved: Boolean = false, val ticked: Boolean = false, val problem: String = "",
    /** Whether somebody could take [name]. Null while nobody knows: before one is typed, and while the network is asked ([looks]). */
    val answer: NameAnswer? = null, val looks: Boolean = false
) {
    /** The name can be had, or nobody can say right now. Then the network says it later, and the account stays. */
    private val goes: Boolean get() = answer == NameAnswer.FREE || answer == NameAnswer.UNKNOWN || answer == NameAnswer.WAITS || answer == NameAnswer.LATER

    /** Continue is only there when there is a way on. */
    val buttons: List<AccountButton> = when (step) {
        AccountStep.NAME -> listOfNotNull(AccountButton.NAME, AccountButton.CONTINUE.takeIf { name.isNotEmpty() && goes }, AccountButton.HAVE_FILE.takeIf { !renames })
        AccountStep.SAVE -> listOfNotNull(AccountButton.SAVE_FILE, AccountButton.TICK.takeIf { saved }, AccountButton.CONTINUE.takeIf { saved && ticked })
        AccountStep.DONE -> listOfNotNull(AccountButton.DONE, AccountButton.FRIEND)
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
    /** Whether the name is still to be had. Nobody saves a file for a name that somebody else has. */
    fun free(name: String, done: (NameAnswer) -> Unit) = done(NameAnswer.UNKNOWN)
    /** The account is to be called this from now on, on the network too. Its friends and saves stay. */
    fun rename(to: ParadoxId, done: (NameAnswer) -> Unit) = done(NameAnswer.UNKNOWN)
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
            AccountButton.NAME -> host.type(TextRequest("Pick your @name", st.name, NameRules.MAX, TextKind.NAME, "3 to 16 letters, numbers or _", check = NameRules::taking)) { t ->
                if (t == null) return@type
                state = state.copy(name = t, problem = "", answer = null, looks = true)
                host.free(t) { a ->
                    // They may have typed another one meanwhile.
                    if (state.step == AccountStep.NAME && state.looks && state.name == t) {
                        val no = why(a)
                        to(if (no.isEmpty()) AccountButton.CONTINUE else AccountButton.NAME) { it.copy(answer = a, looks = false, problem = no) }
                    }
                }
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
                if (st.looks) return
                val before = id
                if (st.renames && before != null && before.name != st.name) return rename(before.renamed(st.name))
                id = if (before == null) ParadoxId.create(st.name) else if (before.name == st.name) before else before.renamed(st.name)
                // Another name is another file: what was saved before doesn't count.
                val same = before?.name == st.name
                to(AccountButton.SAVE_FILE) { it.copy(step = AccountStep.SAVE, saved = same && st.saved, ticked = same && st.ticked, problem = "") }
            } else id?.let { mine -> if (host.ready(mine)) to(AccountButton.DONE) { it.copy(step = AccountStep.DONE, problem = "") } else to(b) { it.copy(problem = FULL) } }
            AccountButton.DONE, AccountButton.FRIEND -> {}
        }
    }

    /** The network first: it takes the friends along, and holds the name. Only then there is a new file to save. */
    private fun rename(new: ParadoxId) {
        state = state.copy(looks = true, problem = "")
        host.rename(new) { a ->
            if (state.step != AccountStep.NAME || !state.looks || state.name != new.name) return@rename
            val no = when (a) { NameAnswer.UNKNOWN -> OFFLINE; NameAnswer.LATER -> OFTEN; else -> why(a) }
            if (no.isNotEmpty()) return@rename to(AccountButton.NAME) { it.copy(answer = a, looks = false, problem = no) }
            id = new
            to(AccountButton.SAVE_FILE) { it.copy(step = AccountStep.SAVE, saved = false, ticked = false, looks = false, problem = "") }
        }
    }

    private fun why(a: NameAnswer) = when (a) { NameAnswer.TAKEN -> TAKEN; NameAnswer.KEPT -> KEPT; NameAnswer.REFUSED -> REFUSED; else -> "" }

    /** From the file back to the name. False: there is nothing to go back to. */
    fun back(): Boolean {
        if (state.step != AccountStep.SAVE) return false
        to(AccountButton.CONTINUE) { it.copy(step = AccountStep.NAME, problem = "") }
        return true
    }

    companion object {
        const val TAKEN = "Someone else has that name, or one that looks almost the same. Take another one."
        const val KEPT = "That name is kept back. Take another one."
        const val REFUSED = "That name is not allowed. Take another one."
        const val OFFLINE = "Your name can only change while you are online. Try again when there is a connection."
        const val OFTEN = "You changed your name a few times today. Try again tomorrow."
        const val NO_FILE = "That is not an ID file, or it is damaged."
        const val NOT_SAVED = "The file was not saved. Try another place."
        const val FULL = "Your account could not be kept on this device. Is the storage full?"
    }
}
