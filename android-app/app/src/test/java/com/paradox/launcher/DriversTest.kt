// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.driver.CatalogDriver
import com.paradox.launcher.driver.Chip
import com.paradox.launcher.driver.DriverCatalog
import com.paradox.launcher.driver.DriverFinder
import com.paradox.launcher.driver.DriverManager
import com.paradox.launcher.driver.DriverRefused
import com.paradox.launcher.driver.Tried
import com.paradox.launcher.hardware.GpuKind
import com.paradox.launcher.model.GpuDriverEntry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The open drivers of our list, files players add themselves, and finding the best one. */
class DriversTest {
    @get:Rule val tmp = TemporaryFolder()

    private val list = DriverCatalog.parse(JSONObject(File("src/main/assets/drivers.json").readText()))
    private val library = ByteArray(64).also { it[0] = 0x7f; it[1] = 'E'.code.toByte(); it[2] = 'L'.code.toByte(); it[3] = 'F'.code.toByte(); it[4] = 2; it[18] = 183.toByte() }
    private fun zip(vararg files: Pair<String, ByteArray>) = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> files.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } } }.toByteArray()
    private fun add(bytes: ByteArray, name: String = "Nice.zip", android: Int = 33) = DriverManager.addOwn(tmp.root, name, android, bytes.inputStream())
    private fun refused(bytes: ByteArray, android: Int = 33) = runCatching { add(bytes, android = android) }.exceptionOrNull().let { assertTrue("$it", it is DriverRefused); it!!.message!! }

    @Test fun everyDriverOnTheListIsOneExactFile() {
        val written = JSONObject(File("src/main/assets/drivers.json").readText()).getJSONArray("drivers").length()
        assertEquals("all of them can be read", written, list.size)
        assertTrue(list.size >= 14)
        for (d in list) assertTrue(d.id, d.page.startsWith("https://") && d.by.isNotBlank() && d.state in setOf("Stable", "Beta", "Experimental") && d.api in 26..37)
    }

    @Test fun aChipGetsOnlyWhatFits() {
        fun ids(kind: GpuKind, name: String, maker: String = "Nobody", android: Int = 34, mapper: Boolean = false) = list.filter { it.fits(Chip(kind, name, maker, android, mapper)) }.map { it.id }
        val handheld = ids(GpuKind.ADRENO, "Adreno (TM) 650", "Moorechip", 33)
        assertTrue(handheld.containsAll(listOf("cat_turnip_r8", "turnip-faux123-1.3.1")))
        assertFalse(handheld.any { it.contains("a8xx") || it.contains("gen8") || it.endsWith("-ui") || it.contains("panvk") || it.contains("radv") })
        assertTrue("One UI only", "turnip-weab-2510-ui" in ids(GpuKind.ADRENO, "Adreno (TM) 740", "samsung") && "turnip-weab-2510-ui" !in ids(GpuKind.ADRENO, "Adreno (TM) 740", "Xiaomi"))
        assertTrue(ids(GpuKind.ADRENO, "Adreno (TM) 830").let { "cat_turnip_a8xx" in it && "cat_turnip_r8" !in it })
        assertEquals("too old", emptyList<String>(), ids(GpuKind.ADRENO, "Adreno (TM) 540"))
        assertEquals("an old Mali handheld", listOf("panvk-faux123-2.0.0"), ids(GpuKind.MALI, "Mali-G77", android = 33))
        assertEquals("G715 is not G71", emptyList<String>(), ids(GpuKind.IMMORTALIS, "Immortalis-G715"))
        assertTrue(ids(GpuKind.IMMORTALIS, "Immortalis-G925", android = 35, mapper = true).all { it.contains("panvk") })
        assertEquals("its Android is too old", emptyList<String>(), ids(GpuKind.XCLIPSE, "Samsung Xclipse 920", "samsung", 33))
        assertEquals(2, ids(GpuKind.XCLIPSE, "Samsung Xclipse 940", "samsung", 34).size)
    }

    @Test fun aListFromOutsideIsReadCarefully() {
        fun one(change: JSONObject.() -> Unit) = DriverCatalog.parse(JSONObject().put("drivers", org.json.JSONArray().put(JSONObject(mapOf("id" to "nice-1", "name" to "Nice", "version" to "1", "by" to "Ada",
            "url" to "https://a.dev/x.zip", "size" to 3_000_000, "sha256" to "a".repeat(64), "state" to "Beta", "note" to "Good.")).put("gpu", org.json.JSONArray().put("adreno")).apply(change)))).size
        assertEquals(1, one { })
        for (bad in listOf<JSONObject.() -> Unit>({ put("url", "http://a.dev/x.zip") }, { put("id", "../up") }, { put("id", "own_1234") }, { put("sha256", "abc") }, { put("size", 5L shl 30) }, { remove("gpu") }))
            assertEquals(0, one(bad))
    }

    @Test fun aFileOfTheirOwnIsTaken() {
        val d = add(zip("meta.json" to """{"name":"Turnip mine","driverVersion":"9","author":"Ada","libraryName":"vulkan.mine.so","minApi":28}""".toByteArray(), "vulkan.mine.so" to library))
        assertEquals(listOf("Turnip mine", "9", "Ada", "vulkan.mine.so", true, false), listOf(d.name, d.version, d.vendor, d.libraryName, d.own, d.isStock))
        assertTrue(File(d.extractedDir, d.libraryName).isFile)
        add(zip("meta.json" to """{"name":"Turnip mine","driverVersion":"9","author":"Ada","libraryName":"vulkan.mine.so","minApi":28}""".toByteArray(), "vulkan.mine.so" to library))
        // Without a description, in a folder, or the library alone.
        assertEquals("Some_v2", add(zip("lib/vulkan.so" to library), "Some_v2.adpkg.zip").name)
        assertEquals("libvulkan.so", add(library, "libvulkan.so").name)
        assertEquals("the same file is one driver", 3, DriverManager.installedIn(tmp.root).size)
        DriverManager.tidy(tmp.root)
        assertEquals("they stay", 3, tmp.root.list()!!.size)
    }

    @Test fun whatIsNoDriverIsRefusedAndLeavesNothing() {
        assertTrue(refused("hello".toByteArray()).contains("not a graphics driver"))
        assertTrue(refused(ByteArray(0)).contains("empty"))
        assertTrue(refused(zip("readme.txt" to library)).contains("no graphics driver"))
        assertTrue(refused(zip("vulkan.so" to ByteArray(64))).contains("64-bit"))
        assertTrue(refused(zip("../../evil.so" to library)).contains("not safe"))
        assertTrue(refused(zip("meta.json" to """{"minApi":34}""".toByteArray(), "a.so" to library), android = 33).contains("Android 14"))
        assertTrue(refused(zip(*Array(80) { "$it.txt" to ByteArray(1) })).contains("much more"))
        assertEquals(emptyList<String>(), tmp.root.list()!!.toList())
    }

    @Test fun halfADriverAndOldLeftoversGo() {
        File(tmp.root, "drv_1766999999999").apply { mkdirs(); File(this, "vulkan.so").writeText("code"); File(this, "meta.json").writeText("""{"name":"old","libraryName":"vulkan.so"}""") }
        File(tmp.root, "cat_half").mkdirs(); File(tmp.root, "loose.so").writeText("code")
        File(tmp.root, "good").apply { mkdirs(); File(this, "vulkan.so").writeText("code"); File(this, "meta.json").writeText("""{"name":"Good","libraryName":"vulkan.so"}""") }
        DriverManager.tidy(tmp.root)
        assertEquals(listOf("good"), tmp.root.list()!!.toList())
    }

    // ---- Find the best one -------------------------------------------------------------------

    private fun entry(id: String) = GpuDriverEntry(id, id, "1", "Ada", "x.so", "/x", false, isStock = id == DriverManager.SYSTEM)
    private fun offer(id: String) = list.first().copy(id = id, name = id)
    private val dropped = ArrayList<String>()
    private fun find(answers: Map<String, List<Tried>>, here: List<String> = listOf(DriverManager.SYSTEM), more: List<String> = emptyList(), order: ArrayList<String> = ArrayList()): DriverFinder {
        val left = answers.mapValues { ArrayDeque(it.value) }
        return DriverFinder(CoroutineScope(Dispatchers.Unconfined), { here.map(::entry) }, { more.map(::offer) }, { d: CatalogDriver, _ -> if (d.id == "gone") null else entry(d.id) },
            { d, _ -> order += d.id; left.getValue(d.id).let { if (it.size > 1) it.removeFirst() else it.first() } }, { dropped += it }).also { it.start() }
    }
    private fun ok(fps: Double, grid: String = "102030") = Tried(true, fps, fps, grid = grid)

    @Test fun theFastestOneThatDrawsRightIsProposed() {
        val order = ArrayList<String>()
        val f = find(mapOf(DriverManager.SYSTEM to listOf(ok(100.0), ok(90.0)), "fast" to listOf(ok(110.0), ok(131.0)), "wrong" to listOf(Tried(false, 300.0)), "dead" to listOf(Tried(false, why = "crash")), "other" to listOf(ok(400.0, "ff3030"))),
            more = listOf("fast", "wrong", "dead", "other", "gone"), order = order)
        assertEquals("fast", f.best); assertEquals(31, f.gain); assertFalse(f.running)
        assertEquals("the second turn goes the other way, and only with those that work", listOf(DriverManager.SYSTEM, "fast", "wrong", "dead", "other", "fast", DriverManager.SYSTEM), order)
        assertEquals(mapOf(DriverManager.SYSTEM to DriverFinder.Now.RIGHT, "fast" to DriverFinder.Now.RIGHT, "wrong" to DriverFinder.Now.WRONG, "dead" to DriverFinder.Now.FAILS, "other" to DriverFinder.Now.WRONG, "gone" to DriverFinder.Now.MISSED), f.lines.associate { it.id to it.now })
        assertEquals("guests leave again", listOf("wrong", "dead", "other"), dropped)
    }

    @Test fun aLittleFasterIsNotWorthAChange() {
        val f = find(mapOf(DriverManager.SYSTEM to listOf(ok(100.0)), "same" to listOf(ok(103.0))), here = listOf(DriverManager.SYSTEM, "same"))
        assertEquals(DriverManager.SYSTEM, f.best); assertEquals(0, f.gain); assertEquals("what was there stays", emptyList<String>(), dropped)
    }

    @Test fun aBrokenDriverOfThePhoneIsNoReasonToGiveUp() {
        val f = find(mapOf(DriverManager.SYSTEM to listOf(Tried(false, 50.0)), "open" to listOf(ok(20.0))), more = listOf("open"))
        assertEquals("open", f.best); assertNull(f.gain)
        assertNull(find(mapOf(DriverManager.SYSTEM to listOf(Tried(false, why = "load")))).best)
    }

    @Test fun theAnswerOfTheTestIsRead() {
        val t = Tried.parse("""{"ok":true,"right":true,"wrong":0,"fps":132.40,"low":98.10,"api":"1.4.335","gpu":"Turnip Adreno (TM) 650","driver":"turnip","info":"Mesa 26","grid":"0a0b0c"}""")
        assertTrue(t.right); assertEquals(132.4, t.fps, 0.001); assertEquals(1.0, t.apart(t.copy(grid = "0b0a0d")), 0.001); assertEquals(255.0, t.apart(t.copy(grid = "")), 0.0)
        assertEquals(Tried(false, why = "stuck"), Tried.parse("""{"ok":false,"why":"stuck","code":2}"""))
        assertEquals(Tried(false, why = "load"), Tried.parse("rubbish"))
    }
}
