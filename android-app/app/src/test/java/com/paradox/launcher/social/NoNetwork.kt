// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.social

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Used until the network is there: nobody is online, and nothing is sent anywhere. */
class NoNetwork : NetworkService {
    override val state: StateFlow<Social> = MutableStateFlow(Social())
    private val no = "Friends open when ParadoxNet does."
    override suspend fun add(name: String) = no
    override suspend fun accept(name: String) = no
    override suspend fun decline(name: String) = no
    override suspend fun invite(name: String, game: GameRef) = no
    override suspend fun notNow(name: String) = no
    override suspend fun message(name: String, what: ReadyMessage) = no
    override suspend fun report(name: String, why: ReportReason) = no
    override suspend fun block(name: String) = no
    override suspend fun unblock(name: String) = no
    override suspend fun unfriend(name: String) = no
    override suspend fun forget() = false
    override suspend fun join(name: String): String? = no
    override suspend fun come(name: String): String? = no
    override suspend fun takeBack(name: String) = no
}
