// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.account.ParadoxId
import com.paradox.launcher.bring.Bringer
import com.paradox.launcher.bring.Brought
import com.paradox.launcher.bring.Source
import com.paradox.launcher.saves.SaveFile
import com.paradox.launcher.saves.SaveVault
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.random.Random

/** Saves in a file of the player's own, there and back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SaveFileTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun vault(name: String) = tmp.newFolder(name).let { SaveVault(it, File(it, "ParadoxSaves")) }
    private val old by lazy {
        vault("old").also { v ->
            File(v.saveDir("tower"), "slot/one.sav").run { parentFile!!.mkdirs(); writeText("level 7"); setLastModified(1_700_000_000_000) }
            File(v.saveDir("tower"), "empty").mkdirs()
            File(v.saveDir("world"), "region.bin").run { parentFile!!.mkdirs(); writeBytes(Random(3).nextBytes(300_000)) }
        }
    }
    private val games = listOf(SaveFile.One("tower", "Tower 9", 1_700_000_000_000, 90, 7, JSONObject().put("first", JSONObject().put("title", "First").put("at", 5))), SaveFile.One("world", "A World", 0, 0, 300_000, JSONObject()))
    private fun file(id: ParadoxId?) = tmp.newFile().also { f -> f.outputStream().use { SaveFile.write(it, games, id) { g, to -> old.write(g.game, to) } } }
    private fun source(f: File, seen: Boolean = true) = Source(f.name, f.length(), if (seen) f else null) { f.inputStream() }
    private val bringer = Bringer({ emptyList() }, { null }, { "" })

    @Test fun thereAndBack() {
        val f = file(null)
        val inside = SaveFile.look(f)!!
        assertNull(inside.id); assertEquals(listOf("Tower 9", "A World"), inside.games.map { it.title })
        assertEquals(90, inside.games[0].minutes); assertTrue(inside.games[0].goals.has("first"))
        val new = vault("new"); val temp = File(tmp.root, "one.zip")
        inside.games.forEachIndexed { i, g -> SaveFile.take(f, i, temp); new.restore(g.game, SaveVault.Snapshot(temp, g.at, "file", temp.length())) }
        assertEquals("level 7", File(new.saveDir("tower"), "slot/one.sav").readText())
        assertEquals("the day it was played stays", 1_700_000_000_000, File(new.saveDir("tower"), "slot/one.sav").lastModified())
        assertTrue(File(new.saveDir("tower"), "empty").isDirectory)
        assertTrue(File(old.saveDir("world"), "region.bin").readBytes().contentEquals(File(new.saveDir("world"), "region.bin").readBytes()))
        // What packs badly doesn't grow either.
        assertTrue("${f.length()}", f.length() < 303_000)
    }

    @Test fun aMoveTakesTheAccountAlong() {
        val me = ParadoxId.create("mira")
        val inside = SaveFile.look(file(me))!!
        assertEquals(me.publicKey, inside.id!!.publicKey); assertEquals("mira", inside.id!!.name)
        assertTrue("the same key opens the same cloud", me.keyFor("saves").contentEquals(inside.id!!.keyFor("saves")))
    }

    @Test fun theLauncherKnowsThem() {
        val f = file(null)
        assertEquals(2, (bringer.look(source(f)) as Brought.Saves).inside.games.size)
        assertTrue("also where only its beginning can be seen", f.inputStream().use(SaveFile::begins))
        val id = ParadoxId.create("mira"); val key = tmp.newFile("mira.paradox-id").apply { writeText(id.toFile()) }
        for (seen in listOf(true, false)) assertEquals(id.publicKey, (bringer.look(source(key, seen)) as Brought.Account).id.publicKey)
        // Anything else is none.
        assertFalse(SaveFile.begins(ByteArrayInputStream("PK nothing".toByteArray())))
        assertNull(SaveFile.look(tmp.newFile().apply { writeText("PK nothing") }))
        assertNull("half of one", SaveFile.look(tmp.newFile().apply { writeBytes(f.readBytes().copyOf(200_000)) }))
        assertNull("made by a newer launcher", SaveFile.look(tmp.newFile().also { n -> java.util.zip.ZipOutputStream(n.outputStream()).use { z -> z.putNextEntry(java.util.zip.ZipEntry("paradox-saves.json")); z.write("{\"format\":9}".toByteArray()); z.closeEntry() } }))
    }
}
