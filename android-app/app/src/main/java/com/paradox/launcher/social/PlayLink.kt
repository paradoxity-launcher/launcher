// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.social

import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** The game's end of the way to the other device: the running game, or a test. */
interface PlayPort {
    /** The game asks for messages. Before that nobody would answer the other side. */
    fun listens(): Boolean
    /** A new connection. It replaces the one before. */
    fun link(number: Int)
    /** That connection is over, and there is none now unless a newer one has begun. */
    fun unlink(number: Int)
    /** Waits a moment for the game's next message. Its size, 0: none, below 0: this connection is over. */
    fun take(link: Int, into: ByteArray): Int
    /** False: this connection is over. */
    fun heard(link: Int, from: ByteArray, size: Int): Boolean
}

/**
 * Carries a game's messages between two phones, through the network's room for two, or straight from one to the other when both are in one home ([near]).
 * It only moves bytes: what they mean is between the two games (paradox_together.h). When the connection breaks
 * it makes the next one, for as long as the room is there.
 */
class PlayLink(private val room: NetRoom, private val port: PlayPort, private val near: NearWay? = null, private val pipe: (NetAddress) -> NetPipe = ::NetPipe, private val hurry: () -> Unit = {}) : Closeable {
    @Volatile private var on = true
    @Volatile private var line: PlayWay? = null
    /** The messages take the short way now. */
    @Volatile var short = false; private set

    init {
        // It opened while the messages already go the long way, or wait there: both sides change over.
        near?.opened = { line?.close() }
        thread(name = "PlayLink", isDaemon = true, block = ::run)
    }

    private fun run() {
        hurry()
        var fails = 0
        while (on) {
            if (!port.listens()) { Thread.sleep(50); continue }
            var together = false
            // Usually it is there before the long way is even open. A game that has begun on one has to begin again on the other, so it gets a moment.
            val quick = near?.take(if (fails == 0) NEAR_MS else 0)
            if (quick != null) {
                line = quick
                short = true
                together = true
                if (on) runCatching { carry(quick) }
                short = false
                quick.close()
                near.broke()
            } else {
                val p = pipe(room.at)
                line = p
                if (on && near?.waits != true) runCatching {
                    p.open()
                    p.seat(room.key)
                    together = true
                    carry(p)
                }
                p.close()
                if (near?.waits == true) together = true
            }
            // At once after a break: every second counts then. Slower while nothing works.
            fails = if (together) 0 else (fails + 1).coerceAtMost(5)
            if (on && near?.waits != true) Thread.sleep(200L shl fails)
        }
    }

    private fun carry(p: PlayWay) {
        val link = numbers.incrementAndGet().also(port::link)
        val over = AtomicBoolean()
        val sender = thread(name = "PlaySend", isDaemon = true) {
            hurry()
            val b = ByteArray(NetPipe.MOST)
            runCatching { while (!over.get()) { val n = port.take(link, b); if (n < 0) break; if (n > 0) p.write(b, n) } }
            p.close()   // wakes the other direction too
        }
        try {
            val b = ByteArray(NetPipe.MOST)
            while (on) { val n = p.readInto(b); if (!port.heard(link, b, n)) break }
        } finally {
            over.set(true)
            port.unlink(link)
            p.close()
            sender.join(2_000)
        }
    }

    override fun close() { on = false; near?.close(); line?.close() }

    private companion object {
        val numbers = AtomicInteger()
        const val NEAR_MS = 900L
    }
}
