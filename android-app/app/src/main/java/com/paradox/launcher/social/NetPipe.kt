// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.social

import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

internal fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }
internal fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

/**
 * Where the network is, and [mark], the fingerprint of the only key it may have. Both come from the
 * signed catalog, never from a setting or the network itself, so nobody can send players elsewhere.
 */
data class NetAddress(val host: String, val port: Int, val mark: String) {
    override fun toString() = "$host:$port $mark"

    companion object {
        /** "host:port mark", or null when it is anything else. */
        fun of(text: String?): NetAddress? {
            val m = Regex("([A-Za-z0-9.-]{1,200}):([0-9]{1,5}) ([0-9a-f]{64})").matchEntire(text ?: return null) ?: return null
            val port = m.groupValues[2].toInt()
            return if (port in 1..65535) NetAddress(m.groupValues[1], port, m.groupValues[3]) else null
        }
    }
}

/** An encrypted connection to exactly one server. Messages have two bytes of length in front. */
class NetPipe(private val to: NetAddress) : PlayWay {
    private val plain = Socket()
    @Volatile private var safe: SSLSocket? = null
    private lateinit var from: DataInputStream

    /** No certificate company and no name counts here, only the key itself. */
    private inner class OnlyThisKey : X509TrustManager {
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            val key = chain.firstOrNull()?.publicKey?.encoded ?: throw CertificateException("no key")
            if (!MessageDigest.isEqual(hex(sha256(key)).toByteArray(), to.mark.toByteArray())) throw CertificateException("another server")
        }
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException("not a server")
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    fun open() {
        plain.connect(InetSocketAddress(to.host, to.port), CONNECT_MS)
        plain.tcpNoDelay = true
        plain.soTimeout = CONNECT_MS
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(OnlyThisKey()), null) }
        val s = tls.socketFactory.createSocket(plain, to.host, to.port, true) as SSLSocket
        s.enabledProtocols = s.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
        safe = s
        s.startHandshake()
        s.soTimeout = QUIET_MS
        from = DataInputStream(s.inputStream)
    }

    fun read(): String {
        val n = from.readUnsignedShort()
        if (n == 0) throw IOException("empty")
        return String(ByteArray(n).also(from::readFully), Charsets.UTF_8)
    }

    @Synchronized fun write(text: String) {
        val b = text.toByteArray()
        require(b.size in 1..2048)
        safe!!.outputStream.run { write(byteArrayOf((b.size shr 8).toByte(), b.size.toByte()) + b); flush() }
    }

    // ---- A seat in a room for two: from here on the other side is the friend's phone, not the network ----

    /** Waits until the other one has their seat too. */
    fun seat(key: String) {
        read()   // the greeting, which is for others
        write("seat $key")
        safe!!.soTimeout = SEAT_MS
        if (from.readUnsignedByte() != '!'.code) throw IOException("not a room")
        runCatching { plain.trafficClass = AT_ONCE }
        safe!!.soTimeout = PLAY_QUIET_MS
        out = ByteArray(2 + MOST)
    }

    /** The player's own shelf, with a ticket the network just gave. */
    fun locker(ticket: String) {
        read()
        write("locker $ticket")
        safe!!.soTimeout = SHELF_MS
        out = ByteArray(2 + MOST)
    }

    /** Numbers after a game (`play/GameNumbers.kt`). A connection that does this never says who it is. */
    fun count(text: String): Boolean { read(); write("count $text"); return read() == "ok" }

    private lateinit var out: ByteArray

    override fun readInto(b: ByteArray): Int = from.readUnsignedShort().also { n -> if (n == 0) throw IOException("empty"); from.readFully(b, 0, n) }

    /** One thread only. */
    override fun write(b: ByteArray, n: Int) {
        out[0] = (n shr 8).toByte(); out[1] = n.toByte()
        b.copyInto(out, 2, 0, n)
        safe!!.outputStream.run { write(out, 0, n + 2); flush() }
    }

    /** Closing the plain socket never waits, also while another thread reads. */
    override fun close() { runCatching { plain.close() } }

    companion object {
        /** The longest message between two phones. */
        const val MOST = 65_535
        /** Asks the router and Wi-Fi to pass these on before everything else, as for a phone call. */
        const val AT_ONCE = 0xB8
        private const val CONNECT_MS = 10_000
        /** The network lets one wait for the other a little shorter than this. */
        private const val SEAT_MS = 60_000
        /** A game says something four times a second. */
        private const val PLAY_QUIET_MS = 15_000
        /** A shelf answers at once, or it is gone. */
        private const val SHELF_MS = 20_000
        /** We ask for a sign of life every 50 seconds. */
        private const val QUIET_MS = 80_000
    }
}
