// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.social

import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/** A way for a game's messages to the other device. One thread reads, one writes. */
interface PlayWay : Closeable {
    /** Waits for the next message. Its size. */
    fun readInto(b: ByteArray): Int
    fun write(b: ByteArray, n: Int)
}

/**
 * Straight to the other device, inside one home. Both got the same secret over their encrypted connection to the network, and every message is
 * encrypted with a key made from it and from what both throw in anew for each connection. Whoever doesn't have the secret gets no further than hello.
 */
class NearPipe private constructor(private val line: Socket, private val outKey: SecretKeySpec, private val inKey: SecretKeySpec, private val from: DataInputStream) : PlayWay {
    private val seal = Cipher.getInstance(CIPHER)
    private val unseal = Cipher.getInstance(CIPHER)
    private var sent = 0L
    private var got = 0L
    private val out = ByteArray(2 + NetPipe.MOST + TAG)
    private val coming = ByteArray(NetPipe.MOST + TAG)
    /** Some versions of Android want room for the seal here too. */
    private val plain = ByteArray(NetPipe.MOST + TAG)
    private val size = ByteArray(2)

    /** Never the same twice for one key: a message can't be repeated, left out or moved. */
    private fun turn(n: Long) = GCMParameterSpec(TAG * 8, ByteArray(12).also { b -> for (i in 0..7) b[11 - i] = (n shr (8 * i)).toByte() })

    override fun write(b: ByteArray, n: Int) {
        out[0] = (n shr 8).toByte(); out[1] = n.toByte()
        seal.init(Cipher.ENCRYPT_MODE, outKey, turn(sent++))
        seal.updateAAD(out, 0, 2)
        val all = 2 + seal.doFinal(b, 0, n, out, 2)
        line.getOutputStream().write(out, 0, all)
    }

    override fun readInto(b: ByteArray): Int {
        from.readFully(size)
        val n = (size[0].toInt() and 255 shl 8) or (size[1].toInt() and 255)
        if (n == 0) throw IOException("empty")
        from.readFully(coming, 0, n + TAG)
        unseal.init(Cipher.DECRYPT_MODE, inKey, turn(got++))
        unseal.updateAAD(size)
        try { unseal.doFinal(coming, 0, n + TAG, plain, 0) } catch (e: java.security.GeneralSecurityException) { throw IOException("not from them", e) }
        plain.copyInto(b, 0, 0, n)
        return n
    }

    /** A device has several addresses, and more than one may lead to the same door. The one who came picks one way and says so here. */
    fun pick() = try { write(byteArrayOf(PICKED), 1) } catch (e: IOException) { close(); throw e }

    /** The other side of [pick]: whether this is the way they picked. */
    fun picked(): Boolean {
        val b = ByteArray(NetPipe.MOST)
        val yes = runCatching { line.soTimeout = HELLO_MS; (readInto(b) == 1 && b[0] == PICKED).also { line.soTimeout = QUIET_MS } }.getOrDefault(false)
        if (!yes) close()
        return yes
    }

    override fun close() { runCatching { line.close() } }

    companion object {
        private const val PICKED = '+'.code.toByte()
        private const val CIPHER = "AES/GCM/NoPadding"
        private const val TAG = 16
        private const val SALT = 16
        private const val HELLO_MS = 1_500
        /** A game says something four times a second. */
        private const val QUIET_MS = 5_000

        /** Both prove that they have the secret. Throws when the other one hasn't. */
        fun greet(line: Socket, secret: String, host: Boolean): NearPipe {
            try {
                line.tcpNoDelay = true
                runCatching { line.trafficClass = NetPipe.AT_ONCE }
                line.soTimeout = HELLO_MS
                val mine = ByteArray(SALT).also(SecureRandom()::nextBytes)
                val from = DataInputStream(line.getInputStream().buffered(1 shl 16))
                line.getOutputStream().write(mine)
                val theirs = ByteArray(SALT).also(from::readFully)
                val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret.toByteArray(), "HmacSHA256")) }
                mac.update("paradox near, 1\n".toByteArray())
                val keys = mac.doFinal(if (host) mine + theirs else theirs + mine)
                val a = SecretKeySpec(keys, 0, 16, "AES"); val b = SecretKeySpec(keys, 16, 16, "AES")
                val p = NearPipe(line, if (host) a else b, if (host) b else a, from)
                p.write(byteArrayOf('!'.code.toByte()), 1)
                if (p.readInto(ByteArray(NetPipe.MOST)) != 1) throw IOException("not a hello")
                line.soTimeout = QUIET_MS
                return p
            } catch (e: Throwable) { runCatching { line.close() }; throw e }
        }
    }
}

/**
 * Finds the short way to the other device, as often as it is needed and for as long as both are in one home. The host opens a door and says where, the
 * visitor comes. Nothing waits for it: until it is there the game goes over the network, and where it never opens (some routers keep their devices apart) it stays there.
 */
class NearWay(
    private val room: NetRoom,
    /** Tells the other one where the door is, over the network. */ private val tell: (List<String>) -> Unit,
    /** Where theirs is, as far as it was told. */ private val told: () -> List<String>,
    private val ready: () -> Boolean,
    private val here: () -> List<InetAddress> = ::homes,
    private val bind: InetAddress? = null
) : Closeable {
    @Volatile private var on = true
    private val found = AtomicReference<NearPipe?>()
    @Volatile private var door: ServerSocket? = null
    @Volatile private var needed = true
    private var short = 0
    @Volatile private var since = 0L
    /** Called when the way is there, on a thread of its own. */
    @Volatile var opened: () -> Unit = {}

    init { thread(name = "PlayNear", isDaemon = true) { runCatching { if (room.host) open() else come() } } }

    /** It was opened and nobody took it yet. */
    val waits: Boolean get() = found.get() != null
    /** It may still open. */
    val hopes: Boolean get() = on && short < GIVE_UP

    /** The way, if it opens in time. */
    fun take(ms: Long): PlayWay? {
        val end = System.nanoTime() + ms * 1_000_000
        while (true) {
            found.getAndSet(null)?.let { since = System.nanoTime(); needed = false; return it }
            if (!hopes || System.nanoTime() >= end) return null
            Thread.sleep(5)
        }
    }

    /** The way that was taken is over. One that breaks again and again is given up: the other one is slower, but steady. */
    fun broke() {
        if (System.nanoTime() - since < STEADY_NS) short++ else short = 0
        needed = true
    }

    private fun got(p: NearPipe) {
        needed = false
        found.getAndSet(p)?.close()
        if (!on) p.close() else opened()
    }

    private fun open() {
        val d = ServerSocket().also { door = it }
        d.bind(InetSocketAddress(bind, 0), 4)
        d.soTimeout = 1_000
        var said = 0L
        while (hopes) {
            // Said again now and then: the first time the other one may not have been connected yet, and addresses change.
            if (needed && ready() && System.nanoTime() - said > SAY_NS || said == 0L) { said = System.nanoTime(); here().map { "${if (it is Inet4Address) it.hostAddress else "[${it.hostAddress?.substringBefore('%')}]"}:${d.localPort}" }.take(MOST).takeIf { it.isNotEmpty() }?.let(tell) }
            val line = try { d.accept() } catch (e: java.net.SocketTimeoutException) { continue }
            if (!ready()) line.close() else runCatching { NearPipe.greet(line, room.near, host = true).let { if (it.picked()) got(it) } }
        }
    }

    private fun come() {
        var wait = 0L
        while (hopes) {
            val at = told()
            if (!needed || at.isEmpty() || !ready()) { Thread.sleep(20); continue }
            val one = AtomicBoolean()
            // All at once, and the first that answers is it: the wrong ones don't answer, and that takes longest.
            at.take(MOST).mapNotNull(::where).map { a -> thread(name = "PlayNearTry", isDaemon = true) {
                runCatching {
                    val n = NearPipe.greet(Socket().also { s -> runCatching { s.connect(a, TRY_MS) }.onFailure { s.close(); throw it } }, room.near, host = false)
                    if (one.compareAndSet(false, true)) { n.pick(); got(n) } else n.close()
                }
            } }.forEach { it.join() }
            if (one.get()) wait = 0 else { wait = (wait * 2).coerceIn(500, 30_000); val end = System.nanoTime() + wait * 1_000_000; while (hopes && told() == at && System.nanoTime() < end) Thread.sleep(50) }
        }
    }

    override fun close() { on = false; runCatching { door?.close() }; found.getAndSet(null)?.close() }

    companion object {
        private const val MOST = 8
        private const val TRY_MS = 800
        private const val GIVE_UP = 3
        private const val SAY_NS = 10_000_000_000L
        private const val STEADY_NS = 20_000_000_000L

        /** Only addresses that mean something inside a home and nowhere else. The network passes on no others. */
        fun inside(a: InetAddress) = if (a is Inet4Address) a.isSiteLocalAddress else a.address[0].toInt() and 0xfe == 0xfc

        /** This device's addresses in its home. */
        fun homes(): List<InetAddress> = runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !it.isPointToPoint }.flatMap { it.inetAddresses.toList() }.filter(::inside).sortedBy { it !is Inet4Address }
        }.getOrDefault(emptyList())

        /** An address in numbers and its door, like "[fd00::5]:40000". Null when it is anything else. */
        private fun where(text: String): InetSocketAddress? {
            val host = text.substringBeforeLast(':').removeSurrounding("[", "]")
            val port = text.substringAfterLast(':').toIntOrNull()?.takeIf { it in 1..65_535 } ?: return null
            if (host.any { it !in "0123456789abcdefABCDEF.:" } || ':' !in host && host.count { it == '.' } != 3) return null
            return runCatching { InetSocketAddress(InetAddress.getByName(host), port) }.getOrNull()
        }
    }
}
