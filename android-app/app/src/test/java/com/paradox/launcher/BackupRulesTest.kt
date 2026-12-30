// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** Android copies an app's files to the player's Google account by itself. What the launcher calls "stays on this device" must not be in there. */
class BackupRulesTest {
    private val main = File("src/main")
    private fun code(path: String) = File(main, "java/com/paradox/launcher/$path").readText()
    private fun xml(path: String): Element = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(main, path)).documentElement
    private fun Element.all(tag: String) = getElementsByTagName(tag).let { l -> (0 until l.length).map { l.item(it) as Element } }
    private fun Element.leavesOut() = all("exclude").filter { it.getAttribute("domain") == "file" }.map { it.getAttribute("path") }.toSet()

    /** The player's photo, the pictures they chose for games, and the looks of the games. */
    private val staysHere = setOf("me", "own_art", "skins")

    @Test fun theFoldersAreStillCalledThat() {
        assertTrue(code("account/Me.kt").contains("""File(context.filesDir, "me")"""))
        assertTrue(code("library/OwnArt.kt").contains("""File(filesDir, FOLDER)""") && code("library/OwnArt.kt").contains("""FOLDER = "own_art""""))
        assertTrue(code("shell/Shell.kt").contains("""File(app.filesDir, "skins")"""))
        // The account's file is in the folder Android never copies.
        assertTrue(code("account/Me.kt").contains("""File(context.noBackupFilesDir, "account")"""))
    }

    @Test fun picturesStayOnThisDevice() {
        val app = xml("AndroidManifest.xml").all("application").single()
        assertEquals("@xml/backup_rules", app.getAttribute("android:fullBackupContent"))
        assertEquals("@xml/data_extraction_rules", app.getAttribute("android:dataExtractionRules"))
        // Up to Android 11
        assertTrue(xml("res/xml/backup_rules.xml").leavesOut().containsAll(staysHere))
        // From Android 12: the copy in the account, and the move to a new phone
        val rules = xml("res/xml/data_extraction_rules.xml")
        for (way in listOf("cloud-backup", "device-transfer")) assertTrue(way, rules.all(way).single().leavesOut().containsAll(staysHere))
    }
}
