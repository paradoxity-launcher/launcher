// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.debug.Exact
import com.paradox.launcher.play.EarlyEnd
import com.paradox.launcher.runner.StartProblem
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A photo of the screen has to be enough to know what went wrong. */
class ExactTest {
    @Test fun javasOwnRecord() {
        val crash = "#\n# A fatal error has been detected by the Java Runtime Environment:\n#\n#  SIGSEGV (0xb) at pc=0x0000007a1c2f3a4c, pid=123, tid=456\n#\n# JRE version: OpenJDK (21)\n# Problematic frame:\n# C  [libdriver.so+0x1f3a]  vkQueueSubmit+0x10\n#\n\nCurrent thread (0x1):  JavaThread \"Render thread\" [_thread_in_native, id=456]\n"
        assertEquals("Java: SIGSEGV (0xb) in C [libdriver.so+0x1f3a] vkQueueSubmit+0x10, thread \"Render thread\"", Exact.java(crash))
        assertEquals("Java: no memory left. Native memory allocation (mmap) failed to map 4096 bytes. Error detail: committing reserved memory.",
            Exact.java("#\n# There is insufficient memory for the Java Runtime Environment to continue.\n# Native memory allocation (mmap) failed to map 4096 bytes. Error detail: committing reserved memory.\n"))
        assertEquals("Java: Internal Error (os_linux.cpp:12) Error: no such page size", Exact.java("# A fatal error has been detected by the Java Runtime Environment:\n#\n#  Internal Error (os_linux.cpp:12), pid=1, tid=2\n#  Error: no such page size\n#\n# JRE version: x\n"))
        assertNull(Exact.java("nothing of that kind"))
    }

    @Test fun aGamesOwnReport() {
        val text = "---- Crash Report ----\n\nTime: 2027-01-01 10:00:00\nDescription: Rendering overlay\n\njava.lang.RuntimeException: it broke\n\tat LAYER/game@1/a.b.C.d(C.java:1)\nCaused by: java.lang.NullPointerException: no wheel\n\tat LAYER/wheels@6.0/x.y.Z.q(Z.java:5)\n\tat LAYER/game@1/a.b.C.d(C.java:1)\n\nA detailed walkthrough of the error:\n"
        assertEquals("Rendering overlay | java.lang.NullPointerException: no wheel | wheels, game", Exact.report(text))
        assertEquals("Mod loading failures | Wheels (wheels) needs version 7 or above", Exact.report("Description: Mod loading failures\n\n-- Issue --\nDetails:\n\tFailure message: Wheels (wheels) needs version 7 or above\n"))
        assertNull(Exact.report("no such line"))
        assertEquals("Last step: Loading wheels (a)", Exact.last("[01Jan2027 07:06:07.115] [main/INFO] [a/]: Loading wheels\n\tat x\n"))
        assertEquals("Log: java.lang.OutOfMemoryError: Java heap space (main)", Exact.loud("[10:00:00] [main/ERROR]: java.lang.OutOfMemoryError: Java heap space\n[10:00:01] [main/INFO]: bye\n"))
    }

    @Test fun androidsRecordOfANativeCrash() {
        fun field(n: Int, b: ByteArray) = byteArrayOf(*varint((n shl 3 or 2).toLong()), *varint(b.size.toLong()), *b)
        fun number(n: Int, v: Long) = byteArrayOf(*varint((n shl 3).toLong()), *varint(v))
        fun frame(file: String, name: String) = field(4, field(6, file.toByteArray()) + field(4, name.toByteArray()))
        val thread = number(1, 77) + field(2, "Render thread".toByteArray()) + frame("/apex/lib64/libc.so", "abort") + frame("/vendor/lib64/hw/vulkan.chip.so", "qsubmit")
        val t = number(5, 70) + number(6, 77) + field(10, number(1, 6) + field(2, "SIGABRT".toByteArray())) + field(14, "no such format".toByteArray()) +
            field(16, number(1, 70) + field(2, number(1, 70) + field(2, "main".toByteArray()))) + field(16, number(1, 77) + field(2, thread))
        assertEquals("Crash: SIGABRT, no such format, in vulkan.chip.so (qsubmit), thread \"Render thread\"", Exact.native(t))
        assertNull("cut in the middle", Exact.native(t.copyOf(9))?.takeIf { "SIGABRT" in it })
        assertNull(Exact.native(ByteArray(40) { -1 }))
    }

    @Test fun nothingPrivate() {
        // Built from numbers, so that no address stands in the source.
        val address = listOf(10, 1, 2, 3).joinToString(".")
        val s = Exact.clean("open /storage/emulated/0/My Games/a b.paradox failed, https://name.example/x?y=1 and $address:77 " + "x".repeat(300))
        for (w in listOf("storage", "My Games", "name.example", address)) assertFalse(w, w in s)
        assertTrue("a b.paradox" in s && s.length <= 170)
    }

    @Test fun whatTheGameSaysItself() {
        val p = StartProblem.of("ERROR: Not started: there is too little free memory\ncode -4, 3.1 of 11.3 GB free")
        assertEquals("There is too little free memory." to "code -4, 3.1 of 11.3 GB free", p.text to p.details)
        assertEquals("one line says both", "Not started: no room", StartProblem.of("Not started: no room").details)
        assertEquals("Your device ran out of memory while it was loading. It uses less from now on, so try again.", EarlyEnd(EarlyEnd.Kind.MEMORY).text(12, 15.0, less = true))
    }

    private fun varint(v: Long): ByteArray {
        val o = ByteArrayOutputStream(); var x = v
        while (x >= 128) { o.write((x and 127 or 128).toInt()); x = x ushr 7 }
        o.write(x.toInt()); return o.toByteArray()
    }
}
