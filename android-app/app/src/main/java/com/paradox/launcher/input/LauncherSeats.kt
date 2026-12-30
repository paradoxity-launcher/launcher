// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.input

import android.content.Context
import android.content.pm.PackageManager
import android.view.InputDevice
import com.paradox.launcher.ingame.Control
import com.paradox.launcher.ingame.Table
import com.paradox.launcher.model.ButtonGlyphStyle
import com.paradox.launcher.runner.PadPlayers

/** What there is to play with, named for the player. */
object Controls {
    fun of(context: Context, d: InputDevice, player: Int): Control {
        val pad = ControllerDetector.detect(context, d)
        val label = when {
            ControllerDetector.isOwn(d) -> "This device's buttons"
            !pad.confirmed -> "Controller"
            else -> when (pad.style) { ButtonGlyphStyle.XBOX -> "Xbox controller"; ButtonGlyphStyle.PLAYSTATION -> "PlayStation controller"; else -> "Nintendo controller" }
        }
        return Control(d.id, label, player, pad.style, pad.shapes)
    }

    /** Everything connected, and the touch buttons unless [touchPlayer] is null. */
    fun all(context: Context, touchPlayer: Int?, playerOf: (Int) -> Int): List<Control> {
        val found = InputDevice.getDeviceIds().sorted().mapNotNull(InputDevice::getDevice).filter(ControllerDetector::isGamepad).map { of(context, it, playerOf(it.id)) }
        val touch = touchPlayer?.takeIf { context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN) }
        return numbered(found) + listOfNotNull(touch?.let { Control(Control.TOUCH, "Touch buttons", it) })
    }

    /** Two of the same kind get a number. */
    fun numbered(all: List<Control>): List<Control> = all.mapIndexed { i, c ->
        if (all.count { it.label == c.label } < 2) c else c.copy(label = "${c.label} ${all.take(i + 1).count { it.label == c.label }}")
    }
}

/** The seats before a game starts. Whoever sits here plays from the game's first picture on. */
class LauncherSeats(private val context: Context) : Table {
    private val who = PadPlayers { _, _, _ -> }.also { it.players = PadPlayers.MAX }
    override var last: Int? = null
        private set

    override val seats get() = PadPlayers.MAX
    override fun controls() = Controls.all(context, who.touchPlayer, who::playerOf)
    override fun taken(player: Int) = who.taken(player)
    override fun give(control: Control, player: Int) { if (control.touch) who.touch(player) else who.sit(control.id, player) }
    override fun leave(player: Int) = who.leave(player)

    private val ids = LinkedHashSet<Int>()
    fun connect(d: InputDevice) { ids += d.id; who.came(d.id, d.descriptor) }
    fun gone(id: Int) { ids -= id; who.went(id); if (last == id) last = null }

    /** A button of this controller did something here. True when it wasn't the one in player 1's hands before. */
    fun used(id: Int): Boolean = (id != last && id in ids && who.playerOf(id) == 0).also { if (it) last = id }

    /** So many can play the game whose seats are on the screen. */
    var most = PadPlayers.MAX

    enum class Start { /** It sits now. */ JOINED, /** It has a seat already. */ SITS, /** It is player 1's. */ FIRST, /** No place left. */ FULL }

    /** Start was pressed on the page with the seats. [shown]: the controller that stands at player 1. */
    fun start(id: Int, shown: Int?): Start = when {
        who.playerOf(id) > 0 -> Start.SITS
        id == last || last == null && id == shown -> Start.FIRST
        who.free().let { it == null || it >= most } -> Start.FULL
        !who.couldJoin(id) -> Start.FIRST
        else -> { who.sit(id, who.free()!!); Start.JOINED }
    }
    fun playerOf(id: Int) = who.playerOf(id)

    /** For the game: controllers by seat, who plays by touch, and where each seat moves to so that none is empty in between. */
    fun seating(): Map<String, Int> = who.seating()
    fun touchSeat(): Int = who.order()[who.touchPlayer] ?: 0
    fun order(): Map<Int, Int> = who.order()
}
