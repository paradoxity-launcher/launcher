// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.saves.SaveVault
import com.paradox.launcher.update.ApkFile
import com.paradox.launcher.update.Catalog
import com.paradox.launcher.update.CatalogEntry
import com.paradox.launcher.update.DirTransport
import com.paradox.launcher.update.FeedClient
import com.paradox.launcher.update.FeedConfig
import com.paradox.launcher.update.FeedException
import com.paradox.launcher.update.FeedTransport
import com.paradox.launcher.update.FetchRange
import com.paradox.launcher.update.HttpTransport
import com.paradox.launcher.update.LauncherUpdate
import com.paradox.launcher.update.PackUpdater
import com.paradox.launcher.update.PieceIndex
import com.paradox.launcher.update.PieceKey
import com.paradox.launcher.update.Planner
import com.paradox.launcher.update.UpdateCancelled
import com.paradox.launcher.update.UpdatesState
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Base64
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong

/**
 * The launcher's updater against a feed made by the publisher tool (resources/feed-fixture):
 * - fixture_game 1.0 is installed, the feed has 1.1, a code-only change;
 * - the launcher's versionCode 1 APK is installed, the feed has versionCode 2 (a new classes.dex).
 */
class UpdateTest {
    @get:Rule val tmp = TemporaryFolder()

    private val fixture: File = File(javaClass.getResource("/feed-fixture/README.md")!!.toURI()).parentFile!!
    private val site = File(fixture, "site")
    private val pub = File(fixture, "fixture.pub").readText().trim()
    private val packRel = "games/fixture_game/eb15f118c28c563b.paradox"
    private val v1Build = "7d2eac9b9427c121"
    private val launcherId = "com.paradox.launcher"
    private val launcherV1 = File(fixture, "launcher-v1.apk")
    private val otherCertApk = File(fixture, "launcher-other-cert.apk")

    private fun game(cat: Catalog): CatalogEntry = cat.entries.single { it.kind == "game" }
    private fun launcher(cat: Catalog): CatalogEntry = cat.entries.single { it.isLauncher }
    private fun sha(f: File) = FeedClient.hex(LauncherUpdate.sha256(f))

    /** Serves the fixture folder and counts the bytes of range requests. */
    private open inner class CountingTransport : FeedTransport {
        private val dir = DirTransport(site)
        val rangeBytes = AtomicLong()
        /** Bytes actually read from range responses. */
        val readBytes = AtomicLong()
        override fun get(base: String, rel: String): ByteArray = dir.get(base, rel)
        override fun openRange(base: String, rel: String, offset: Long, len: Long): InputStream {
            rangeBytes.addAndGet(len)
            val counted = object : FilterInputStream(dir.openRange(base, rel, offset, len)) {
                override fun read(b: ByteArray, off: Int, l: Int): Int = super.read(b, off, l).also { if (it > 0) readBytes.addAndGet(it.toLong()) }
            }
            return wrap(counted)
        }
        open fun wrap(input: InputStream): InputStream = input
    }

    private fun client(transport: FeedTransport = CountingTransport(), key: String = pub) =
        FeedClient(FeedConfig("https://feed.invalid/", key), File(tmp.root, "state/feed.json"), transport)

    private fun installedCopy(): File = File(tmp.newFolder(), "fixture.paradox").also {
        File(fixture, "installed-v1.paradox").copyTo(it)
    }

    /** The files of a release on GitHub lie behind a second address, and that one works for a while only. */
    @Test
    fun whereAnAddressLedIsKeptUntilItGoesStale() {
        val file = ByteArray(5000) { (it * 7).toByte() }
        val asked = Collections.synchronizedList(mutableListOf<String>())
        val ticket = AtomicLong(1)
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { server ->
            val home = "http://127.0.0.1:${server.localPort}/"
            Thread {
                while (true) {
                    val s = runCatching { server.accept() }.getOrNull() ?: return@Thread
                    s.use {
                        val head = it.getInputStream().bufferedReader().let { r -> generateSequence { r.readLine() }.takeWhile { l -> l.isNotEmpty() }.toList() }
                        val path = head[0].split(' ')[1].also { p -> asked += p }
                        val (from, to) = head.first { l -> l.startsWith("Range: ") }.substringAfter("bytes=").split('-').map { n -> n.trim().toInt() }
                        val (status, body) = when (path) {
                            "/release/x" -> "302 Found\r\nLocation: ${home}file?ticket=${ticket.get()}" to ByteArray(0)
                            "/file?ticket=${ticket.get()}" -> "206 Partial Content\r\nContent-Range: bytes $from-$to/5000" to file.copyOfRange(from, to + 1)
                            else -> "403 Forbidden" to ByteArray(0)
                        }
                        it.getOutputStream().run { write("HTTP/1.1 $status\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(body); flush() }
                    }
                }
            }.apply { isDaemon = true }.start()
            val transport = HttpTransport(3000, 3000)
            fun piece(at: Int) = assertArrayEquals(file.copyOfRange(at, at + 100), transport.openRange("${home}release/", "x", at.toLong(), 100).use { it.readBytes() })
            piece(0); piece(100); piece(4900)
            assertEquals(listOf("/release/x", "/file?ticket=1", "/file?ticket=1", "/file?ticket=1"), asked.toList())
            asked.clear(); ticket.set(2)
            piece(200); piece(300)
            assertEquals(listOf("/file?ticket=1", "/release/x", "/file?ticket=2", "/file?ticket=2"), asked.toList())
        }
    }

    @Test
    fun localPiecesAreCutAndHashedLikeThePublisher() {
        val mine = PieceIndex.ofFile(File(fixture, "installed-v1.paradox"))
        val theirs = PieceIndex.decode(File(site, "games/fixture_game/$v1Build.pidx").readBytes())
        assertEquals(theirs.fileSize, mine.fileSize)
        assertArrayEquals(theirs.fileSha256, mine.fileSha256)
        assertArrayEquals(theirs.lens, mine.lens)
        for (i in 0 until theirs.count) assertEquals(theirs.hashOf(i), mine.hashOf(i))
        assertArrayEquals(theirs.encode().let { PieceIndex.decode(it).lens }, theirs.lens)
    }

    @Test
    fun signedCatalogIsReadAndForgeriesAreRefused() {
        val bytes = File(site, "feed.json").readBytes()
        val cat = client().verify(bytes)
        assertEquals(4L, cat.serial)
        val e = game(cat)
        assertEquals("fixture_game", e.id)
        assertEquals("1.1", e.version)
        assertEquals("New code", e.notes)
        assertEquals(packRel, e.pack)
        assertTrue(e.downloadFrom(v1Build + "ffff") in 1 until e.size)
        assertEquals(e.size, e.downloadFrom(null))

        // Another catalog under the same signature.
        val feed = JSONObject(String(bytes))
        val forged = JSONObject(String(Base64.getDecoder().decode(feed.getString("catalog")))).put("serial", 99)
        feed.put("catalog", Base64.getEncoder().encodeToString(forged.toString().toByteArray()))
        expectFeedError { client().verify(feed.toString().toByteArray()) }

        // A launcher built with another publisher's key.
        val otherKey = java.security.KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair().public
        expectFeedError { client(key = Base64.getEncoder().encodeToString(otherKey.encoded)).verify(bytes) }
    }

    @Test
    fun olderCatalogThanOneSeenIsRefused() {
        val c = client()
        assertEquals(4L, c.fetchCatalog().serial)
        File(tmp.root, "state/feed.json").writeText(JSONObject().put("https://feed.invalid/|" + pub.take(24), 5).toString())
        expectFeedError { c.fetchCatalog() }
    }

    /** Several places, each a folder of its own. One that isn't in [places] doesn't answer. */
    private inner class Places(private val places: Map<String, File>) : FeedTransport {
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        private fun at(base: String) = DirTransport(places[base] ?: throw IOException("nobody at $base"))
        override fun get(base: String, rel: String): ByteArray { asked += base; return at(base).get(base, rel) }
        override fun openRange(base: String, rel: String, offset: Long, len: Long): InputStream { asked += base; return at(base).openRange(base, rel, offset, len) }
    }

    @Test
    fun whenTheFirstAddressIsGoneTheNextOneIsAsked() {
        val config = FeedConfig("https://a.test/feed.json https://b.test", pub)
        assertEquals(listOf("https://a.test/", "https://b.test/"), config.bases)
        val state = File(tmp.root, "state.json")
        val both = Places(mapOf("https://a.test/" to site, "https://b.test/" to site))
        assertEquals("https://a.test/", FeedClient(config, state, both).fetchCatalog().from)
        assertEquals("the second one is left alone while the first works", listOf("https://a.test/"), both.asked)

        // The first is gone, or shows something nobody signed: the list, the pack and every piece come from the second.
        val broken = tmp.newFolder("broken").also { File(it, "feed.json").writeText("{}") }
        for (first in listOf(emptyMap(), mapOf("https://a.test/" to broken))) {
            val places = Places(first + ("https://b.test/" to site))
            val client = FeedClient(config, state, places)
            val cat = client.fetchCatalog()
            assertEquals("https://b.test/", cat.from)
            val out = File(tmp.newFolder(), "game.paradox")
            PackUpdater(client, tmp.newFolder(), connections = 3).run(cat, game(cat), null, null, out, {}, { false })
            assertEquals(game(cat).sha256, sha(out))
            assertTrue("a dead address may cost a few tries, not one for every part", places.asked.count { it == "https://a.test/" } <= 6)
        }
        // Nobody there at all: the reason is the first one's.
        val e = runCatching { FeedClient(config, state, Places(emptyMap())).fetchCatalog() }.exceptionOrNull()
        assertTrue("${e?.message}", e?.message.orEmpty().contains("a.test"))
    }

    @Test
    fun aGameCanLieSomewhereElse() {
        val cat = FeedClient(FeedConfig("https://a.test/", pub), File(tmp.root, "s.json"), DirTransport(site)).fetchCatalog()
        val moved = game(cat).copy(at = listOf("https://game.test/"))
        val places = Places(mapOf("https://game.test/" to site))
        val client = FeedClient(FeedConfig("https://a.test/", pub), File(tmp.root, "s.json"), places)
        val out = File(tmp.newFolder(), "game.paradox")
        PackUpdater(client, tmp.newFolder()).run(cat, moved, null, null, out, {}, { false })
        assertEquals(moved.sha256, sha(out))
        assertEquals(setOf("https://game.test/"), places.asked.toSet())
        // As the list writes it. What isn't an address is left out.
        val j = JSONObject("""{"serial": 1, "games": [{"id": "g", "kind": "game", "title": "G", "build": "b", "size": 1, "sha256": "x", "pack": "games/g/b.paradox",
            "index": "games/g/b.pidx", "index_size": 1, "index_sha256": "x", "at": ["https://game.test/", "nonsense"]}]}""")
        assertEquals(listOf("https://game.test/"), FeedClient.parseCatalog(j).entries.single().at)
    }

    @Test
    fun lastCatalogIsKeptForTheNextStartAndCheckedAgain() {
        assertNull(client().cachedCatalog())
        val fetched = client().fetchCatalog()
        // A new launcher process: same state folder, no network.
        val cached = client(object : FeedTransport {
            override fun get(base: String, rel: String): ByteArray = throw IOException("offline")
            override fun openRange(base: String, rel: String, offset: Long, len: Long): InputStream = throw IOException("offline")
        }).cachedCatalog()
        assertNotNull(cached)
        assertEquals(fetched.serial, cached!!.serial)
        assertEquals(fetched.entries.map { it.build }, cached.entries.map { it.build })
        // A launcher with another publisher key never trusts it.
        val otherKey = java.security.KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair().public
        assertNull(client(key = Base64.getEncoder().encodeToString(otherKey.encoded)).cachedCatalog())
        // Nor once a newer catalog has been seen.
        File(tmp.root, "state/feed.json").writeText(JSONObject().put("https://feed.invalid/|" + pub.take(24), 9).toString())
        assertNull(client().cachedCatalog())
    }

    @Test
    fun updateDownloadsOnlyTheChangedPiecesAndMatchesThePublishedPack() {
        val transport = CountingTransport()
        val c = client(transport)
        val cat = c.fetchCatalog()
        val entry = game(cat)
        val pack = installedCopy()
        val r = PackUpdater(c, tmp.newFolder("work")).run(cat, entry, pack, v1Build + "0".repeat(48), pack, {}, { false })
        assertArrayEquals(File(site, packRel).readBytes(), pack.readBytes())
        assertEquals(entry.updatesFrom[v1Build], transport.rangeBytes.get())
        assertEquals(transport.rangeBytes.get(), r.downloaded)
        assertTrue(r.downloaded < entry.size / 2)
        assertFalse(File(pack.path + ".partial").exists())
    }

    @Test
    fun sideloadedPackWithoutAKnownBuildIsReadLocally() {
        val transport = CountingTransport()
        val c = client(transport)
        val cat = c.fetchCatalog()
        val pack = installedCopy()
        PackUpdater(c, tmp.newFolder("work")).run(cat, game(cat), pack, null, pack, {}, { false })
        assertArrayEquals(File(site, packRel).readBytes(), pack.readBytes())
        assertEquals(game(cat).updatesFrom[v1Build], transport.rangeBytes.get())
    }

    @Test
    fun interruptedDownloadResumes() {
        val transport = CountingTransport()
        val c = client(transport)
        val cat = c.fetchCatalog()
        val entry = game(cat)
        val work = tmp.newFolder("work")
        val target = File(tmp.newFolder("games"), "fixture_game.paradox")
        try {
            // Paused by the player once some pieces are in.
            PackUpdater(c, work, connections = 1).run(cat, entry, null, null, target, {}, { transport.readBytes.get() > 150_000 })
            fail("expected a pause")
        } catch (_: UpdateCancelled) {
        }
        assertFalse(target.exists())
        val updater = PackUpdater(c, work, connections = 3)
        assertTrue(updater.hasResumable(entry, target))
        // After a restart the launcher finds where the download was going.
        assertEquals(target.absoluteFile, updater.resumeTarget(entry)?.absoluteFile)
        val before = transport.rangeBytes.get()
        updater.run(cat, entry, null, null, target, {}, { false })
        assertArrayEquals(File(site, packRel).readBytes(), target.readBytes())
        assertTrue("resumed download re-fetched everything", transport.rangeBytes.get() - before < entry.size)
        assertFalse(updater.hasResumable(entry, target))
        assertNull(updater.resumeTarget(entry))
    }

    @Test
    fun corruptBytesFromAMirrorNeverReachThePack() {
        val bad = object : CountingTransport() {
            override fun wrap(input: InputStream): InputStream = object : FilterInputStream(input) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val n = super.read(b, off, len)
                    if (n > 0) b[off] = (b[off].toInt() xor 0x5a).toByte()
                    return n
                }
            }
        }
        val c = client(bad)
        val cat = c.fetchCatalog()
        val pack = installedCopy()
        val original = pack.readBytes()
        try {
            PackUpdater(c, tmp.newFolder("work")).run(cat, game(cat), pack, v1Build, pack, {}, { false })
            fail("corrupt download accepted")
        } catch (_: IOException) {
        }
        assertArrayEquals(original, pack.readBytes())
    }

    @Test
    fun planCopiesHeldPiecesAndMergesRanges() {
        fun k(b: Int) = PieceKey(b.toLong(), b.toLong())
        val new = PieceIndex.of(intArrayOf(100, 200_000, 300, 400, 500_000, 600), (1..6).map(::k))
        val local = mapOf(k(1) to 0L, k(2) to 1000L, k(4) to 7L, k(6) to 9L)
        val lens = mapOf(k(1) to 100, k(2) to 200_000, k(4) to 400, k(6) to 999)
        val p = Planner.plan(new, local, lens)
        assertEquals(listOf(0 to 0L, 1 to 1000L), p.copies)
        assertEquals(listOf(FetchRange(200_100, 501_300, 2, 6)), p.fetches)
        assertEquals(new.fileSize, p.copyBytes + p.fetchBytes)
    }

    // ---- The launcher updating itself ----------------------------------------------------------

    /** The signer certificate as the JDK's own JAR verifier sees it (the APKs carry a v1 signature too). */
    private fun jarSigner(apk: File): String = java.util.jar.JarFile(apk, true).use { jar ->
        val e = jar.getJarEntry("classes.dex")
        jar.getInputStream(e).use { it.readBytes() }
        FeedClient.hex(FeedClient.sha256(e.certificates!!.first().encoded))
    }

    @Test
    fun launcherEntryCarriesItsVersionCodeAndSigner() {
        val cat = client().verify(File(site, "feed.json").readBytes())
        val e = launcher(cat)
        assertEquals(launcherId, e.id)
        assertEquals(2L, e.versionCode)
        assertEquals("1.1-fixture", e.version)
        assertEquals("Faster start", e.notes)
        assertTrue(e.pack.startsWith("launcher/$launcherId/") && e.pack.endsWith(".apk"))
        assertEquals(listOf(jarSigner(launcherV1)), e.signers)
        // Launcher builds are never offered as games.
        assertTrue(UpdatesState.offers(cat, emptyList()).none { it.entry.isLauncher })
    }

    @Test
    fun apkIsReadAndCutLikeThePublisherDoes() {
        // v2 signing block (like a Gradle build): package, versionCode and signer.
        val v1 = ApkFile.read(launcherV1)
        assertEquals(launcherId, v1.packageName)
        assertEquals(1L, v1.versionCode)
        assertEquals("1.0-fixture", v1.versionName)
        assertEquals(listOf(jarSigner(launcherV1)), v1.signers)
        // v3 signing block, same key.
        val cat = client().verify(File(site, "feed.json").readBytes())
        val v2 = ApkFile.read(File(site, launcher(cat).pack))
        assertEquals(2L, v2.versionCode)
        assertEquals(v1.signers, v2.signers)
        // Another key.
        val other = ApkFile.read(otherCertApk)
        assertEquals(listOf(jarSigner(otherCertApk)), other.signers)
        assertFalse(other.signers == v1.signers)
        // Not an APK.
        expectFeedError { ApkFile.read(File(fixture, "installed-v1.paradox")) }

        // The installed APK is cut at its zip entries exactly as the publisher cut it.
        val mine = PieceIndex.ofFile(launcherV1)
        val theirs = PieceIndex.decode(File(site, launcher(cat).indexPathFor(sha(launcherV1))).readBytes())
        assertArrayEquals(theirs.lens, mine.lens)
        assertArrayEquals(theirs.fileSha256, mine.fileSha256)
        for (i in 0 until theirs.count) assertEquals(theirs.hashOf(i), mine.hashOf(i))
        assertTrue("an APK is cut at its entries, not in 4 MiB steps", mine.count > 6)
    }

    @Test
    fun launcherUpdateIsOfferedOnlyForAHigherVersionCode() {
        val cat = client().verify(File(site, "feed.json").readBytes())
        val signers = ApkFile.read(launcherV1).signers
        val offer = LauncherUpdate.offer(cat, launcherId, 1L, sha(launcherV1), signers)
        assertNotNull(offer)
        assertFalse(offer!!.foreignSigner)
        assertEquals(launcher(cat).updatesFrom[sha(launcherV1).take(16)], offer.downloadBytes)
        assertTrue(offer.downloadBytes < launcher(cat).size / 2)
        // Unknown installed build: the full size.
        assertEquals(launcher(cat).size, LauncherUpdate.offer(cat, launcherId, 1L, null, signers)!!.downloadBytes)
        // Same or newer installed: nothing to offer. Another app id: not ours.
        assertNull(LauncherUpdate.offer(cat, launcherId, 2L, null, signers))
        assertNull(LauncherUpdate.offer(cat, launcherId, 7L, null, signers))
        assertNull(LauncherUpdate.offer(cat, "com.example.other", 1L, null, signers))
        // A launcher signed with another key sees it, flagged: Android would refuse the install.
        assertTrue(LauncherUpdate.offer(cat, launcherId, 1L, null, ApkFile.read(otherCertApk).signers)!!.foreignSigner)
    }

    @Test
    fun launcherUpdateDownloadsOnlyTheChangedEntriesAndPassesTheChecks() {
        val transport = CountingTransport()
        val c = client(transport)
        val cat = c.fetchCatalog()
        val entry = launcher(cat)
        val installed = File(tmp.newFolder("app"), "base.apk").also { launcherV1.copyTo(it) }
        val target = File(tmp.newFolder("updates"), "paradox-launcher-2.apk")
        val r = PackUpdater(c, tmp.newFolder("work")).run(cat, entry, installed, sha(installed), target, {}, { false })
        assertArrayEquals(File(site, entry.pack).readBytes(), target.readBytes())
        assertEquals(entry.updatesFrom[sha(launcherV1).take(16)], r.downloaded)
        assertEquals(r.downloaded, transport.rangeBytes.get())
        assertTrue("downloaded ${r.downloaded} of ${entry.size}", r.downloaded < entry.size / 2)
        assertArrayEquals("the installed APK is only read", launcherV1.readBytes(), installed.readBytes())

        val info = LauncherUpdate.verify(target, entry, launcherId, 1L, ApkFile.read(installed).signers)
        assertEquals(2L, info.versionCode)

        // A launcher installed by hand, with no build the feed knows: read locally, same download.
        val t2 = CountingTransport()
        val c2 = client(t2)
        val target2 = File(tmp.newFolder("updates2"), "paradox-launcher-2.apk")
        PackUpdater(c2, tmp.newFolder("work2")).run(c2.fetchCatalog(), entry, installed, null, target2, {}, { false })
        assertArrayEquals(target.readBytes(), target2.readBytes())
        assertEquals(r.downloaded, t2.rangeBytes.get())
    }

    @Test
    fun launcherApkThatIsNotThePublishedOneOrSignedByAnotherKeyIsRefused() {
        val cat = client().verify(File(site, "feed.json").readBytes())
        val entry = launcher(cat)
        val running = ApkFile.read(launcherV1).signers
        val apk = File(tmp.newFolder(), "paradox-launcher-2.apk").also { File(site, entry.pack).copyTo(it) }
        LauncherUpdate.verify(apk, entry, launcherId, 1L, running)

        // Not newer than the running launcher.
        expectFeedError { LauncherUpdate.verify(apk, entry, launcherId, 2L, running) }
        // Another app.
        expectFeedError { LauncherUpdate.verify(apk, entry, "com.example.other", 1L, running) }
        // One changed byte: not the file the catalog signed.
        val bytes = apk.readBytes().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        val corrupt = File(apk.parentFile, "corrupt.apk").also { it.writeBytes(bytes) }
        expectFeedError { LauncherUpdate.verify(corrupt, entry, launcherId, 1L, running) }
        // Signed with another key, even when the catalog names exactly that file.
        val foreign = entry.copy(size = otherCertApk.length(), sha256 = sha(otherCertApk), versionCode = 3L)
        try {
            LauncherUpdate.verify(otherCertApk, foreign, launcherId, 1L, running)
            fail("APK signed with another key accepted")
        } catch (e: FeedException) {
            assertTrue(e.message, e.message!!.contains("certificate"))
        }
    }

    @Test
    fun saveVaultBacksUpRestoresAndSurvivesAReinstall() {
        val files = tmp.newFolder("files")
        val vault = SaveVault(files, tmp.newFolder("ParadoxSaves"))
        val id = "fixture_game"
        assertNull(vault.backup(id))
        File(files, "saves/$id/save/slot1.sav").apply { parentFile!!.mkdirs(); writeText("level 3") }
        File(files, "saves/$id.whiteouts").writeText("data/intro.bik\n")
        val first = vault.backup(id)
        assertNotNull(first)
        assertNull("unchanged saves are not copied again", vault.backup(id))

        File(files, "saves/$id/save/slot1.sav").writeText("level 9, broken")
        vault.restore(id, first!!)
        assertEquals("level 3", File(files, "saves/$id/save/slot1.sav").readText())
        // The overwritten state was kept too.
        assertTrue(vault.snapshots(id).any { it.reason == SaveVault.REASON_BEFORE_RESTORE })

        // Reinstall: the app's data is gone, the vault is not.
        File(files, "saves").deleteRecursively()
        assertFalse(vault.hasLocalSaves(id))
        assertNotNull(vault.restoreIfMissing(id))
        assertEquals("level 3", File(files, "saves/$id/save/slot1.sav").readText())
        assertEquals("data/intro.bik\n", File(files, "saves/$id.whiteouts").readText())
        assertNull("saves present: nothing to restore", vault.restoreIfMissing(id))
    }

    private fun expectFeedError(block: () -> Unit) {
        try {
            block()
            fail("expected a FeedException")
        } catch (_: FeedException) {
        }
    }
}
