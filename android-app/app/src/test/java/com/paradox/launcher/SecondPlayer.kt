// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.account.ParadoxId
import com.paradox.launcher.social.GameRef
import com.paradox.launcher.social.NearWay
import com.paradox.launcher.social.NetAddress
import com.paradox.launcher.social.NetNames
import com.paradox.launcher.social.NetPlayer
import com.paradox.launcher.social.ParadoxNetwork
import com.paradox.launcher.social.PlayLink
import com.paradox.launcher.social.PlayPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * A second player on this PC, by hand: the launcher's own code for invites, rooms and the straight way at home, and the PC build of a game behind it.
 * It is for trying two devices with only one at hand (docs/PRIVACY.md, "Trying it with two"). In a normal run it does nothing.
 *
 *     PARADOX_NET="127.0.0.1:port mark"      a test server, never the real one
 *     PARADOX_SECOND="NAME GAME FOLDER"      orders are lines added to FOLDER/say.txt, what happens goes to FOLDER/heard.txt
 *
 * Orders: add WHO, accept WHO, invite WHO, come WHO, not_now WHO, game PORT, play PLACES VERSION, visit WHO, leave, forget, end.
 * `game PORT`: the PC build listens at 127.0.0.1:PORT and puts four bytes of length before each message.
 */
class SecondPlayer {
    private class PcGame(private val at: Int, private val say: (String) -> Unit) : PlayPort {
        private class Line(val socket: Socket, val coming: LinkedBlockingQueue<ByteArray> = LinkedBlockingQueue())
        @Volatile private var line: Line? = null
        @Volatile private var now = 0
        override fun listens() = true
        override fun link(number: Int) {
            unlink(now)
            val s = Socket()
            runCatching { s.connect(InetSocketAddress("127.0.0.1", at), 3_000); s.tcpNoDelay = true }.onFailure { say("no game at $at"); return }
            val l = Line(s); line = l; now = number; say("the game has connection $number")
            thread(isDaemon = true) {
                runCatching { val d = DataInputStream(s.getInputStream().buffered(1 shl 16)); while (true) l.coming.put(ByteArray(Integer.reverseBytes(d.readInt())).also(d::readFully)) }
                if (now == number) { now = 0; say("the game closed connection $number") }
            }
        }
        override fun unlink(number: Int) { if (number != 0 && now == number) { now = 0; line?.socket?.close(); line = null } }
        override fun take(link: Int, into: ByteArray): Int {
            if (link != now) return -1
            val m = line?.coming?.poll(200, TimeUnit.MILLISECONDS) ?: return 0
            m.copyInto(into); return m.size
        }
        override fun heard(link: Int, from: ByteArray, size: Int): Boolean {
            val l = line?.takeIf { link == now } ?: return false
            val all = ByteArray(4 + size); for (i in 0..3) all[i] = (size shr (8 * i)).toByte(); from.copyInto(all, 4, 0, size)
            return runCatching { l.socket.getOutputStream().write(all) }.isSuccess
        }
    }

    @Test fun byHand() {
        val who = System.getenv("PARADOX_SECOND")?.split(" ", limit = 3)
        val to = NetAddress.of(System.getenv("PARADOX_NET"))
        assumeTrue(who?.size == 3 && to != null)
        val (name, id, folder) = who!!
        val orders = File(folder, "say.txt"); val out = File(folder, "heard.txt").printWriter(); val began = System.nanoTime()
        fun say(s: String) = synchronized(out) { out.println("%8.2f %s".format((System.nanoTime() - began) / 1e9, s)); out.flush() }
        val game = GameRef(id, id)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val net = ParadoxNetwork(scope, { null }, {}, { NetNames(listOf(game)) }, { from, text -> say("@$from: $text") })
        var port: PcGame? = null; var way: PlayLink? = null
        scope.launch { var last = ""; net.state.collect { s ->
            val line = "open ${s.open}, friends ${s.friends.map { it.name + if (it.free > 0) " (free ${it.free})" else "" }}, invites ${s.invites.map { it.from }}, coming ${s.coming.size}"
            if (line != last) { last = line; say(line) }
        } }
        scope.launch { net.refused.collect { if (it.isNotEmpty()) say("refused: $it") } }
        scope.launch { net.waits.collect { if (it) say("waits for their game") } }
        scope.launch { net.room.collect { r ->
            way?.close(); way = null
            say(if (r == null) "no room" else "room with ${r.with}, host ${r.host}, one home ${r.near.isNotEmpty()}")
            val p = port
            if (r != null && p != null) way = PlayLink(r, p, r.takeIf { it.near.isNotEmpty() }?.let { NearWay(it, net::near, net::theirs, p::listens) })
        } }
        scope.launch { var short: Boolean? = null; while (true) { val s = way?.short; if (s != short) { short = s; if (s != null) say(if (s) "STRAIGHT to the other device" else "over the server") }; delay(20) } }
        try {
            runBlocking {
                // The same player again next time, as long as the folder is there.
                val key = File(folder, "$name${ParadoxId.EXTENSION}"); val me = runCatching { ParadoxId.of(key.readText()) }.getOrNull() ?: ParadoxId.create(name).also { key.writeText(it.toFile()) }
                net.be(to, NetPlayer(me, "FOX", false))
                var done = 0
                while (true) {
                    val lines = if (orders.exists()) orders.readText().split('\n').dropLast(1) else emptyList()
                    for (l in lines.drop(done)) {
                        done++; val w = l.trim().split(" "); say("> $l")
                        when (w[0]) {
                            "add" -> say(net.add(w[1])); "accept" -> say(net.accept(w[1])); "not_now" -> say("not now ${net.notNow(w[1])}")
                            "invite" -> say(net.invite(w[1], game)); "come" -> say(net.come(w[1]) ?: "said yes")
                            "game" -> port = PcGame(w[1].toInt(), ::say)
                            "play" -> net.play(id, w[1].toInt(), w[2]); "visit" -> net.visit(w[1]); "leave" -> { net.leaveRoom(); net.play(null) }
                            "forget" -> say("forgotten ${net.forget()}"); "end" -> return@runBlocking
                        }
                    }
                    delay(50)
                }
            }
        } finally { way?.close(); scope.cancel(); say("end"); out.close() }
    }
}
