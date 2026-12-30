// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.ingame

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.paradox.launcher.hardware.HardwareCapabilityEngine
import com.paradox.launcher.home.Row as HomeRow
import com.paradox.launcher.home.clock
import com.paradox.launcher.media.rememberArtBitmap
import com.paradox.launcher.parts.Act
import com.paradox.launcher.parts.Arrive
import com.paradox.launcher.parts.BigButton
import com.paradox.launcher.parts.Hint
import com.paradox.launcher.parts.Letter
import com.paradox.launcher.parts.Words
import com.paradox.launcher.parts.fitted
import com.paradox.launcher.parts.whole
import com.paradox.launcher.places.Around
import com.paradox.launcher.shell.LocalCalm
import com.paradox.launcher.shell.LocalUnits
import com.paradox.launcher.shell.Place
import com.paradox.launcher.skin.LocalSkin

/** What a button of the menu over a game does. */
enum class QuickDo { RESUME, TOGETHER, GOALS, SETTINGS, LEAVE }

class QuickButton(val what: QuickDo, val words: String, val note: String = "")

/** Always the same few, in the same order. [asks]: so many people wait for an answer. [goals]: the game's word for its achievements, null when it has none. */
fun quickButtons(together: Boolean, asks: Int, goals: String?, waits: Boolean): List<QuickButton> = listOfNotNull(
    QuickButton(QuickDo.RESUME, "Resume"),
    QuickButton(QuickDo.TOGETHER, if (together) "Play together" else "Friends", if (asks > 0) "$asks" else ""),
    goals?.let { QuickButton(QuickDo.GOALS, it) },
    QuickButton(QuickDo.SETTINGS, "Settings"),
    QuickButton(QuickDo.LEAVE, if (waits) "Leave or restart" else "Leave game")
)

/** The menu over a running game: one column at the left, in the game's look. The game can be seen behind it. */
class QuickPlace(
    private val around: Around, private val title: String,
    /** The game's sign, as a file. Without one its name stands there. */
    private val sign: () -> String?,
    buttons: () -> List<QuickButton>,
    /** Something in Settings needs a restart. */
    private val waits: () -> Boolean,
    private val does: (QuickDo) -> Unit
) : Place {
    override val name get() = "quick"
    override val look get() = around.look()
    override val game get() = around.game
    override val bright get() = true
    override val hints = listOf(Hint(Act.YES, "Choose"), Hint(Act.BACK, "Resume"))

    val all: List<QuickButton> by derivedStateOf(buttons)
    private var on by mutableStateOf(QuickDo.RESUME)
    private var down by mutableStateOf(false)
    /** It has come in. Back from a page it is simply there. */
    private var came = false
    val at: Int get() = all.indexOfFirst { it.what == on }.coerceAtLeast(0)

    /** The menu opens, with the cursor on [first]. */
    fun begin(first: QuickDo) { on = first; down = false; came = false; around.feel.look = look }

    override fun press(act: Act, again: Boolean): Boolean {
        when (act) {
            Act.UP, Act.DOWN -> {
                val to = at + if (act == Act.DOWN) 1 else -1
                if (to in all.indices) { on = all[to].what; around.feel.move() } else if (!again) around.feel.wall()
            }
            Act.YES -> if (!again) { down = true; does(all[at].what) }
            else -> return false
        }
        return true
    }

    override fun released(act: Act) { if (act == Act.YES) down = false }
    override fun leave() { down = false }
    override fun enter(again: Boolean) { around.feel.look = look }

    @Composable
    override fun Draw() {
        val units = LocalUnits.current
        val calm = LocalCalm.current
        val seen = remember { Animatable(if (came || calm) 1f else 0f) }
        LaunchedEffect(Unit) { came = true; seen.animateTo(1f, tween(200, easing = Arrive)) }
        // The buttons stand as low as they must and as high as they can, so that the sign has room.
        val from = minOf(274, units.high - 30 - all.size * (units.tall(80) + 8))
        Box(Modifier.fillMaxSize().drawBehind { drawRect(Ground, alpha = seen.value) })
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = seen.value; translationX = (seen.value - 1) * 24 * density; compositingStrategy = CompositingStrategy.ModulateAlpha }.padding(start = units.left.dp)) {
            val picture = rememberArtBitmap(sign(), 512)
            if (picture != null) Box(Modifier.padding(top = 8.dp).size(HomeRow.MENU.dp, (from - 62).dp).semantics { contentDescription = title }.drawBehind { whole(picture, fitted(picture, size.toRect())) })
            else Box(Modifier.size(HomeRow.MENU.dp, (from - 54).dp), Alignment.BottomCenter) { Words(title, letter = Letter.GAME, lines = if (from < 160) 1 else 2, align = TextAlign.Center) }
            Box(Modifier.size(HomeRow.MENU.dp, (from - 14).dp), Alignment.BottomCenter) {
                Words(if (waits()) "Some changes need a restart" else moment(), ink = LocalSkin.current.skin.colours.dim, lines = 1, align = TextAlign.Center)
            }
            Column(Modifier.padding(top = from.dp).width(HomeRow.MENU.dp), Arrangement.spacedBy(8.dp)) {
                all.forEachIndexed { i, b -> key(b.what) { BigButton(b.words, i == at, { on = b.what; does(b.what) }, note = b.note, down = down && i == at) } }
            }
        }
    }

    /** "21:34, battery 82%", or "21:34, charging 82%": it has to fit over the buttons in wide letters too. The game fills the screen, so there is no other place to see it. */
    @Composable
    private fun moment(): String {
        val time = clock()
        val context = LocalContext.current
        val (left, charging) = remember(time) { HardwareCapabilityEngine.battery(context) }
        return "$time, ${if (charging) "charging" else "battery"} $left%"
    }

    private companion object {
        /** Dark where the words are, and the game to be seen on the other side. */
        val Ground = Brush.horizontalGradient(0f to Color.Black.copy(alpha = 0.88f), 0.45f to Color.Black.copy(alpha = 0.64f), 1f to Color.Black.copy(alpha = 0.28f))
    }
}
