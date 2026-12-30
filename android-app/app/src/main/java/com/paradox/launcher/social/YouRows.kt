// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.social

import com.paradox.launcher.ParadoxUiState
import com.paradox.launcher.home.HomePages
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.play.AchievementList
import com.paradox.launcher.settings.ActionRow
import com.paradox.launcher.settings.ChoiceRow
import com.paradox.launcher.settings.Option
import com.paradox.launcher.settings.SettingRow

/** Where the lines about the player lead. */
interface YouWork {
    fun make()
    /** Somebody comes back with their file. */
    fun come()
    fun picture()
    fun file()
    fun hide(on: Boolean)
    fun blocked()
    fun goals(id: String)
}

/** Under the player's name: how many friends, and what they achieved in all their games together. */
fun youNumbers(st: ParadoxUiState, games: List<GameEntry>): String {
    if (!st.profile.account) return "No account yet"
    val all = games.map { AchievementList(it.achievements) }
    fun count(n: Int, one: String, many: String) = "$n\u00a0${if (n == 1) one else many}"
    return listOf(count(st.social.friends.size, "friend", "friends"), count(all.sumOf { it.done }, "achievement", "achievements"), count(all.sumOf { it.points }, "point", "points")).joinToString(", ")
}

/** The player: their account, how others see them, and how far they are in their games. [word]: what a game calls its achievements. [hides]: friends can't see that they are here. */
fun youRows(st: ParadoxUiState, games: List<GameEntry>, hides: Boolean, word: (GameEntry) -> String, work: YouWork): List<SettingRow> = buildList {
    val me = st.profile
    if (!me.account) {
        add(ActionRow("make", "Make an account", "All it needs is a name. No mail address, no phone number.", work::make))
        add(ActionRow("come", "I already have an ID file", "The file you saved when you made your account.", work::come))
    }
    add(ActionRow("picture", "Your picture", "A photo stays on this device. Friends see your colour and your first letter.", work::picture, value = if (me.photo != null) "Photo" else me.mark.color.label, verb = "Change", opens = true))
    if (me.account) {
        add(ActionRow("file", "My ID file", "The only key to your account. Whoever has it is you.", work::file, opens = true))
        if (st.updates.catalog?.network != null) add(ChoiceRow("hide", "Look offline", "Off: friends see when you are here and what you play.", listOf(Option("Off", false), Option("On", true)), if (hides) 1 else 0, { work.hide(it == 1) }))
        val n = st.social.blocked.size
        add(ActionRow("blocked", "Blocked players", if (n == 0) "Nobody is blocked." else "They can't see you, invite you or write to you.", work::blocked, enabled = n > 0, value = if (n == 0) "None" else "$n", opens = true))
    }
    for (g in games.filter { !it.remote && it.achievements.isNotEmpty() }.sortedByDescending { it.lastPlayedEpochMs }) {
        val list = AchievementList(g.achievements)
        val time = HomePages.played(g.playtimeMinutes)
        add(ActionRow("of:${g.id}", g.title, listOfNotNull(if (time.isEmpty()) null else "$time played.", if (list.allPoints > 0) "${list.points} of ${list.allPoints} points." else null).joinToString(" "),
            { work.goals(g.id) }, value = "${list.done} of ${list.total}", part = list.part, verb = word(g), group = "Your games"))
    }
}
