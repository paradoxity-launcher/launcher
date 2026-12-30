// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.saves

import com.paradox.launcher.account.ParadoxId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File

/**
 * The cloud while a game runs, out of the game's own process: that one has the connection then, and knows when the
 * game stands still. It only sends. What another device did comes down when the game is over.
 *
 * So a player can switch one device off in the middle of a game and go on with it on another one.
 */
class RunnerSaves(
    filesDir: File, private val game: String,
    /** This device, as the launcher calls it in the cloud ([CloudDoor.device]). */
    override val device: String,
    private val minutes: () -> Int, private val me: ParadoxId, private val goals: () -> JSONObject, scope: CoroutineScope, private val shelf: suspend () -> CloudShelf?, part: SaveScope? = null
) : CloudDoor {
    // Nothing is backed up or put in place from here, so there is no folder for it.
    private val vault = SaveVault(filesDir, File(filesDir, "cloud/none")) { part }
    private val cloud = CloudSaves(scope, { vault }, File(filesDir, "cloud"), this)
    private val one = Mutex()
    private var noted = false
    private var rested = false

    override val resting get() = true
    override fun games() = listOf(CloudGame(game, minutes()))
    override fun closed(): String? = null
    override fun key() = SaveKey(me.keyFor("saves"))
    override fun who() = me.publicKey
    override suspend fun open() = shelf()
    override fun playing() = false
    override fun goals(id: String) = goals()
    override fun learn(id: String, goals: JSONObject, minutes: Int) = Unit

    /** There is a connection. Tells the other devices that this game is open here. After a rest: what the player did elsewhere since, or null. */
    suspend fun online(): SaveLid? = one.withLock {
        if (noted) return@withLock null
        val o = cloud.opens(game, rested) ?: return@withLock null
        noted = true; rested = false
        o.newer
    }

    /** The screen is off, or something else is in front. Comes back when everything is in the cloud, or after [REST_MS]. */
    suspend fun rest() = one.withLock {
        rested = true; noted = false
        withTimeoutOrNull(REST_MS) { cloud.rests(game) }
    }

    /** The player wants the save from the other device. It is put in place when this game is over. */
    fun take() = cloud.want(game, true)

    companion object {
        /** Android leaves a game that is no longer in front about so much time. */
        const val REST_MS = 9_000L
    }
}
