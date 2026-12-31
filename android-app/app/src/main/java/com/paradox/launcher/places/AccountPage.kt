// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.places

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.paradox.launcher.account.AccountButton
import com.paradox.launcher.account.AccountFlow
import com.paradox.launcher.account.AccountStep
import com.paradox.launcher.account.NameAnswer
import com.paradox.launcher.account.ParadoxId
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.BigButton
import com.paradox.launcher.parts.Hint
import com.paradox.launcher.parts.Letter
import com.paradox.launcher.parts.Words
import com.paradox.launcher.parts.foldable
import com.paradox.launcher.skin.LocalSkin

/** A new account: a name, the file that is the only key to it, and that it worked. The rules are in [AccountFlow]. [why]: what is wrong with the name they have. [friend]: the player wants to add one now. */
class AccountPage(around: Around, private val flow: AccountFlow, private val why: String = "", private val friend: () -> Unit) : Page(around) {
    private val st get() = flow.state
    override val name get() = "account"
    override val title get() = when (st.step) {
        AccountStep.NAME -> if (st.renames) "Choose another name" else "Pick your @name"
        AccountStep.SAVE -> "Save your ID file"
        // On a narrow screen the longest names have no room up here.
        AccountStep.DONE -> if (units.narrow && st.name.length > 11) (if (st.renames) "Your new name" else "Welcome") else if (st.renames) "You are @${st.name} now" else "Welcome, @${st.name}"
    }
    override val count get() = st.buttons.size
    override fun keyOf(i: Int): Any? = st.buttons.getOrNull(i)
    override val explains get() = false
    override val hints get() = listOf(Hint(Act.YES, "Choose"), Hint(Act.BACK, if (st.step == AccountStep.DONE) "Done" else "Back"))

    init {
        flow.next = { b -> st.buttons.indexOf(b).takeIf { it >= 0 }?.let(::choose) }
    }

    override fun does(i: Int) {
        val b = st.buttons.getOrNull(i) ?: return
        when (b) {
            // The keyboard has a sound of its own.
            AccountButton.NAME -> {}
            AccountButton.CONTINUE -> if (st.step == AccountStep.SAVE) feel.start() else feel.ok()
            else -> feel.ok()
        }
        flow.press(b)
        if (b == AccountButton.DONE || b == AccountButton.FRIEND) { around.back(); if (b == AccountButton.FRIEND) friend() }
    }

    override fun back(): Boolean = flow.back().also { if (it) feel.back() }

    @Composable override fun RowScope.Sum() = Words("${st.step.ordinal + 1} of 3", ink = LocalSkin.current.skin.colours.dim, lines = 1)

    @Composable
    override fun BoxScope.Things() {
        // Low screens don't have the height for both: there the buttons stand beside the words.
        if (units.short) Row(Modifier.fillMaxWidth().padding(top = 16.dp), Arrangement.spacedBy(48.dp)) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(12.dp)) { Texts(TextAlign.Start) }
            Column(Modifier.weight(1f)) { Buttons() }
        } else Column(Modifier.align(Alignment.TopCenter).padding(top = if (units.narrow) 6.dp else 24.dp).widthIn(max = 760.dp), Arrangement.spacedBy(if (units.narrow) 12.dp else 16.dp), Alignment.CenterHorizontally) {
            Texts(TextAlign.Center)
            Column(Modifier.padding(top = 14.dp).width(minOf(560, units.wide - 128).dp)) { Buttons() }
        }
    }

    @Composable
    private fun Texts(align: TextAlign) {
        val dim = LocalSkin.current.skin.colours.dim
        when (st.step) {
            AccountStep.NAME -> {
                if (st.renames && why.isNotEmpty() && st.answer == null && !st.looks) Words(why, letter = Letter.STRONG, align = align)
                Words(if (st.renames) "This is no new account: your saves, friends and achievements stay. Nobody else gets your old name for a month." else "Friends find you with it. No email, no password.", align = align)
                if (st.problem.isEmpty()) Words(when {
                    st.looks -> "Looking whether @${st.name} is free."
                    st.answer == NameAnswer.FREE -> "@${st.name} is free."
                    st.answer == NameAnswer.WAITS -> "@${st.name} is kept back. Give it to this device in your server's window afterwards."
                    st.answer == NameAnswer.UNKNOWN || st.answer == NameAnswer.LATER -> "It can't be looked up right now." + if (st.renames) "" else " If someone else has it, you can take another one later."
                    else -> "Every name is there only once. You see at once whether yours is free."
                }, ink = dim, align = align)
            }
            AccountStep.SAVE -> {
                Words("This is the only key to your account.", letter = Letter.STRONG, align = align)
                Words(foldable("${st.name}${ParadoxId.EXTENSION} is your account: your name, friends and achievements. Whoever has the file is you."), align = align)
                Words("Lose this file and everything is gone. Nobody can bring it back, not even us. Never send it to anyone.", align = align)
            }
            AccountStep.DONE -> Words(if (st.renames) "Friends find you under this name from now on." else "You are done. Friends can find you now.", align = align)
        }
        if (st.problem.isNotEmpty()) Words(st.problem, letter = Letter.STRONG, align = align)
    }

    @Composable
    private fun Buttons() = st.buttons.forEachIndexed { i, b ->
        val (words, note) = when (b) {
            AccountButton.NAME -> (if (st.name.isEmpty()) "Type a name" else "@${st.name}") to ""
            AccountButton.CONTINUE -> "Continue" to ""
            AccountButton.HAVE_FILE -> "I already have an ID file" to ""
            AccountButton.SAVE_FILE -> if (st.saved) "Save another copy" to "Saved" else "Save the file" to ""
            AccountButton.TICK -> "I have a backup" to if (st.ticked) "Yes" else ""
            AccountButton.DONE -> "Done" to ""
            AccountButton.FRIEND -> "Add a friend" to ""
        }
        key(b) { BigButton(words, chosen(i), { tap(i) }, note = note, down = down && chosen(i)) }
    }
}
