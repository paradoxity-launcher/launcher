// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.places

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.paradox.launcher.account.Mark
import com.paradox.launcher.account.PictureColor
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.BigButton
import com.paradox.launcher.parts.Cell
import com.paradox.launcher.parts.Costs
import com.paradox.launcher.parts.Cover
import com.paradox.launcher.parts.Dark
import com.paradox.launcher.parts.Face
import com.paradox.launcher.parts.FootNote
import com.paradox.launcher.parts.FreePlace
import com.paradox.launcher.parts.GoalPicture
import com.paradox.launcher.parts.GoalState
import com.paradox.launcher.parts.Hail
import com.paradox.launcher.parts.Hint
import com.paradox.launcher.parts.Hints
import com.paradox.launcher.parts.Key
import com.paradox.launcher.parts.Letter
import com.paradox.launcher.parts.ListWindow
import com.paradox.launcher.parts.Loading
import com.paradox.launcher.parts.Meter
import com.paradox.launcher.parts.Note
import com.paradox.launcher.parts.Panel
import com.paradox.launcher.parts.PanelKind
import com.paradox.launcher.parts.PlusCover
import com.paradox.launcher.parts.QuestionWindow
import com.paradox.launcher.parts.RowLine
import com.paradox.launcher.parts.Rows
import com.paradox.launcher.parts.RowsHead
import com.paradox.launcher.parts.Seat
import com.paradox.launcher.parts.SeatFace
import com.paradox.launcher.parts.Shot
import com.paradox.launcher.parts.Sign
import com.paradox.launcher.parts.SliderValue
import com.paradox.launcher.parts.Tab
import com.paradox.launcher.parts.TabName
import com.paradox.launcher.parts.Toast
import com.paradox.launcher.parts.Words
import com.paradox.launcher.parts.inSight
import com.paradox.launcher.settings.Impact
import com.paradox.launcher.settings.Level
import com.paradox.launcher.shell.LocalUnits
import com.paradox.launcher.shell.Units
import com.paradox.launcher.skin.LocalSkin
import com.paradox.launcher.skin.SignNames
import com.paradox.launcher.skin.SignSet
import com.paradox.launcher.ui.buttons.PadButton
import com.paradox.launcher.ui.theme.ParadoxTokens.House

/** The sheets of the page with one of every part. */
enum class PartsSheet(internal val words: String) { BUTTONS("Buttons"), LINES("Lines"), SIDE("Text"), PICTURES("Pictures"), PEOPLE("People"), MESSAGES("News"), SIGNS("Signs"), WINDOW(""), QUESTION(""), LOADING("") }

/**
 * One of every part in the look around it: plain, chosen and pressed. For people who make games: does this skin work?
 * It is also what is drawn once behind the start picture, so that nothing is made ready for the first time while the player
 * looks at it. A new part goes in here too.
 *
 * [long]: the widest words a player or a game may bring.
 */
@Composable
fun PartsPage(sheet: PartsSheet, long: Boolean = false, pick: (PartsSheet) -> Unit = {}) {
    val units = LocalUnits.current
    val name = if (long) "WWWWWWWWWWWWWWWW" else "ibra"
    val game = if (long) "The Legend of the Very Long Name: Another Edition" else "Lighthouse"
    if (sheet == PartsSheet.LOADING) return Loading(game, { 0.6f })
    Box(Modifier.fillMaxSize().background(House.room)) {
        if (sheet.words.isNotEmpty()) Row(Modifier.padding(start = 36.dp, top = 24.dp), Arrangement.spacedBy(if (units.narrow) 0.dp else 6.dp)) {
            for (s in PartsSheet.entries) if (s.words.isNotEmpty()) Tab(TabName(s.words, if (s == PartsSheet.PEOPLE) "2" else ""), s == sheet, { pick(s) }, tight = units.narrow)
        }
        when (sheet) {
            PartsSheet.BUTTONS -> Buttons(units, long)
            PartsSheet.LINES -> Lines(units, long)
            PartsSheet.SIDE -> Side(units)
            PartsSheet.PICTURES -> Pictures(units, game)
            PartsSheet.PEOPLE -> People(units, name, game)
            PartsSheet.MESSAGES -> Messages(units, name, game)
            PartsSheet.SIGNS -> Signs()
            PartsSheet.WINDOW -> Window(units, name, long)
            PartsSheet.QUESTION -> Question(name)
            PartsSheet.LOADING -> Unit
        }
        Hints(listOf(Hint(Act.TAB_RIGHT, "Next page"), Hint(Act.OPTIONS, "Options"), Hint(Act.YES, "Choose"), Hint(Act.BACK, "Back")), {},
            Modifier.align(Alignment.BottomEnd).padding(end = 64.dp, bottom = 12.dp))
    }
}

@Composable
private fun BoxScope.Buttons(units: Units, long: Boolean) {
    Column(Modifier.align(Alignment.BottomStart).padding(start = units.left.dp, bottom = 96.dp).width(408.dp)) {
        BigButton("Continue", true, {}, note = "2 h 05 m")
        BigButton(if (long) "Update the launcher first" else "Play together", false, {}, note = if (long) "" else "Up to 4")
        BigButton(LocalSkin.current.skin.word.many, false, {}, note = "12 / 40", down = true)
        BigButton("Downloading", false, {}, note = "42 %", part = 0.42f)
    }
    Column(Modifier.align(Alignment.TopEnd).padding(end = 64.dp, top = 124.dp).width(if (units.narrow) 360.dp else 408.dp), Arrangement.spacedBy(14.dp)) {
        BigButton("Chosen, pressed", true, {}, down = true)
        Words("Achievements", letter = Letter.PAGE)
        Meter(0.4f, Modifier.width(230.dp))
        Words("1080", letter = Letter.NUMBER)
    }
}

@Composable
private fun BoxScope.Lines(units: Units, long: Boolean) {
    val quiet = LocalSkin.current.skin.row.plain?.ink ?: LocalSkin.current.skin.colours.ink
    Row(Modifier.align(Alignment.TopStart).padding(horizontal = 64.dp).padding(top = 124.dp), Arrangement.spacedBy(24.dp)) {
        Rows(Modifier.weight(1f)) {
            RowsHead("Picture", first = true)
            RowLine("Resolution", true, {}, value = if (long) "Same as your screen, as sharp as it can be" else "Auto", mine = true)
            RowLine("Waves", false, {}, value = "High", down = true)
            RowLine("Music volume", false, {}, after = { SliderValue(0.6f, "60", quiet) })
        }
        Rows(Modifier.weight(1f)) {
            RowsHead("Mods", first = true)
            RowLine(if (long) "Every_night_has_a_new_fog.and.a.very.long.file" else "Red beam", false, {}, value = "On", second = "1.0 · 2 files", part = 0.42f)
            RowLine("Fog", false, {}, value = "Off", off = true)
            RowLine("Press again to delete it", false, {}, sure = true)
        }
    }
}

@Composable
private fun BoxScope.Side(units: Units) {
    val cost = Impact(cpu = Level.NONE, gpu = Level.HIGH, battery = Level.MED, ram = Level.LOW)
    Panel(PanelKind.SIDE, Modifier.align(Alignment.TopEnd).padding(end = 64.dp, top = 124.dp, bottom = 96.dp).width(units.side.dp), apart = 14.dp) {
        Words("Resolution", letter = Letter.HEAD)
        Words("Higher is sharper and costs the most.")
        Costs(cost)
        Words("Changed by you. The preset says On.", ink = LocalSkin.current.skin.colours.dim)
    }
    Column(Modifier.align(Alignment.TopStart).padding(start = 64.dp, top = 124.dp).width((units.wide - units.side - 168).dp), Arrangement.spacedBy(14.dp)) {
        Words("Fog", letter = Letter.HEAD)
        Words("Some nights the fog comes in, and the light has to find its way. 0123456789")
        Words("What belongs to it is a little quieter.", ink = LocalSkin.current.skin.colours.dim)
        Costs(cost, short = true)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BoxScope.Pictures(units: Units, game: String) {
    Column(Modifier.align(Alignment.TopStart).padding(start = 64.dp, top = 124.dp).width((units.wide - 128).dp), Arrangement.spacedBy(24.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Cell(0, GoalState.EARNED, true, {})
            Cell(1, GoalState.EARNED, false, {})
            Cell(2, GoalState.MISSING, false, {}, count = "12")
            Cell(3, GoalState.HIDDEN, false, {})
            Shot(null, "First night", true, {}, Modifier.width(166.dp).padding(start = 10.dp))
            Shot(null, "First night", false, {}, Modifier.width(166.dp).padding(start = 10.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(26.dp)) {
            Cover(null, game, "2 h 05 m", true, {})
            Cover(null, game, "42 %", false, {}, part = 0.42f, pale = true)
            PlusCover("Add a game", false, {})
        }
    }
}

@Composable
private fun BoxScope.People(units: Units, name: String, game: String) {
    val w = ((units.wide - 128 - 44) / 3).coerceAtMost(300)
    Row(Modifier.align(Alignment.TopStart).padding(start = 64.dp, top = 124.dp).height(IntrinsicSize.Max), Arrangement.spacedBy(22.dp)) {
        Seat("@$name", "Playing $game", true, {}, Modifier.width(w.dp).fillMaxHeight()) { Face(Mark(name, PictureColor.BLUE), 84) }
        Seat("Free", "Press a button on another controller", false, {}, Modifier.width(w.dp).fillMaxHeight()) { FreePlace(84, it) }
        Seat("Invite a friend", "", false, {}, Modifier.width(w.dp).fillMaxHeight()) { FreePlace(84, it, plus = true) }
    }
    Row(Modifier.align(Alignment.BottomStart).padding(start = 64.dp, bottom = 96.dp), Arrangement.spacedBy(16.dp)) {
        for (c in PictureColor.entries) Face(Mark(name, c), 72)
    }
}

/** The three kinds of messages. Here all at once, in the launcher never. */
@Composable
private fun BoxScope.Messages(units: Units, name: String, game: String) =
    Column(Modifier.align(Alignment.TopEnd).padding(end = 40.dp, top = 124.dp).widthIn(max = (units.wide - 104).dp), Arrangement.spacedBy(18.dp), Alignment.End) {
        Toast(LocalSkin.current.skin.word.earned, "Through the storm") { GoalPicture(1, GoalState.POPUP, it, roomy = false) }
        Note("$game is ready", "Its page has the look of the game now.", Modifier.widthIn(max = 720.dp))
        Hail("@$name invites you", game, { 1f }, sign = { Sign(SignNames.of(SignSet.XBOX, PadButton.LEFT), high = 40) }) { Face(Mark(name, PictureColor.GREEN), 84) }
        Hail("@$name", game, { 0f }) { SeatFace(1, 84) }
    }

@Composable
private fun BoxScope.Window(units: Units, name: String, long: Boolean) {
    Dark(0.6f, {}) {
        ListWindow("@$name", foot = listOf(FootNote("You go into their game. Yours is saved first."), FootNote("They see it at once.")), at = 0) {
            RowLine("Join", true, {}, Modifier.inSight(true), value = "Now")
            RowLine("Say hello", false, {})
            RowLine(if (long) "Remove this friend and everything about them" else "Remove", false, {})
            RowLine("Press again to block", false, {}, sure = true)
        }
    }
    Column(Modifier.align(Alignment.TopStart).padding(start = 64.dp, top = 24.dp).width((units.wide - 404 - 64 - 64 - 40).dp), Arrangement.spacedBy(6.dp)) {
        listOf("12345", "qwert", "asdfg").forEachIndexed { r, line ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { line.forEachIndexed { i, c -> Key("$c", r == 1 && i == 2, {}, Modifier.weight(1f), held = r == 2 && i == 0, high = 72) } }
        }
        RowsHead("Your games", first = true)
        Words("At least 3 letters", ink = House.bad)
    }
}

@Composable
private fun BoxScope.Question(name: String) = Dark(0.66f, {}) {
    QuestionWindow("Join @$name?", "Your game is saved, then you play in theirs. What you earn there counts for you too.", foot = "") {
        BigButton("Not now", true, {})
        BigButton("Join", false, {})
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BoxScope.Signs() = Column(Modifier.align(Alignment.TopStart).padding(start = 64.dp, top = 118.dp, end = 64.dp), Arrangement.spacedBy(14.dp)) {
    listOf("x_", "p_", "n_", "k_").forEach { set ->
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { SignNames.all.filter { it.startsWith(set) }.forEach { Sign(it) } }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Sign(SignNames.SIDE); Sign(SignNames.UPDOWN)
        listOf("x_BOTTOM", "p_LEFT", "n_RIGHT", "k_Enter").forEach { Sign(it, high = 36) }
        Words("How they look small, beside words.")
    }
}
