// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import android.app.ApplicationExitInfo
import com.paradox.launcher.model.GameEntry
import com.paradox.launcher.model.GpackProfileKind
import com.paradox.launcher.model.HardwareCapabilities
import com.paradox.launcher.play.GameEnd
import com.paradox.launcher.play.GameNumbers
import com.paradox.launcher.play.LauncherNumbers
import com.paradox.launcher.play.Pace
import com.paradox.launcher.play.Session
import com.paradox.launcher.social.NetAddress
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** What a player gives after a game, when they said yes. */
@RunWith(RobolectricTestRunner::class)
class NumbersTest {
    private val phone = HardwareCapabilities("Qualcomm", "Adreno (TM) 650", "Adreno", 11.4, "", 0, "", 60, 0, 0, null, null, null, false, 50, false, 33, socLabel = "Qualcomm Snapdragon\u2122 865 (SM8250)")
    private fun game(api: String = "") = GameEntry("ben", "Ben", "", "", "", "a", "b", "", "b.paradox", GpackProfileKind.LOSSLESS, 0, 1, 0, 0, 0, 0, "", "", 2026, 90, 9, false, false, 0, 0).copy(graphicsApi = api)
    private fun session(seconds: Int = 2000, driver: String = "stock_vulkan", pace: Pace? = Pace(56.0 * 100, 100.0, 48)) = Session(1, "hash", driver, seconds, pace, true)

    @Test fun nothingButThis() {
        val n = GameNumbers.of(game(), session(), GameEnd.LEFT, phone, 8)!!
        // The server's own test takes exactly these fields, and refuses any other.
        assertEquals(setOf("app", "game", "build", "chip", "driver", "android", "memory", "fps", "low", "time", "end"), n.toJson().keys().asSequence().toSet())
        assertEquals(JSONObject("""{"app":8,"game":"0123456789abcdef","build":"","chip":"SM8250","driver":"own","android":33,"memory":12,"fps":11,"low":9,"time":2,"end":0}""").toString(),
            n.copy(game = "0123456789abcdef", build = "", chip = "SM8250", memory = 12).toJson().toString())
        assertEquals("Qualcomm Snapdragon 865 (SM8250)", n.chip)
        assertTrue(n.chip.length <= 32 && Regex("[0-9a-f]{16}").matches(n.game) && Regex("[0-9a-f]{16}").matches(n.build))
        assertEquals(listOf("Ben", "The device's own", "55 to 59", "45 to 49", "20 minutes to an hour", "You closed it"), n.words("Ben").map { it.second }.filterIndexed { i, _ -> i in listOf(0, 2, 6, 7, 8, 9) })
    }

    @Test fun whatIsWorthTelling() {
        assertNull("only looked into", GameNumbers.of(game(), session(40), GameEnd.LEFT, phone, 8))
        val dead = GameNumbers.of(game(), session(3, pace = null), GameEnd.CRASH, phone, 8)!!
        assertFalse(dead.toJson().has("fps") || dead.toJson().has("low"))
        assertEquals("Too short to say", dead.words("Ben").first { it.first == "FPS" }.second)
        // Whatever a file is called stays on the device.
        assertEquals("file", GameNumbers.of(game(), session(driver = "own_my name"), GameEnd.LEFT, phone, 8)!!.driver)
        assertEquals("none", GameNumbers.of(game("opengl"), session(), GameEnd.LEFT, phone, 8)!!.driver)
        assertEquals("cat_turnip_r8", GameNumbers.of(game(), session(driver = "cat_turnip_r8"), GameEnd.LEFT, phone, 8)!!.driver)
        assertEquals("Unknown", GameNumbers.of(game(), session(), GameEnd.LEFT, phone.copy(socLabel = "\u82af\u7247", gpuRenderer = ""), 8)!!.chip)
        assertEquals(24, GameNumbers.of(game(), session(pace = Pace(24_000.0, 100.0, 200)), GameEnd.LEFT, phone, 8)!!.fps)
    }

    @Test fun howItEnded() {
        assertEquals("nothing is known", GameEnd.OTHER, GameEnd.of(RuntimeEnvironment.getApplication(), 1000))
        val all = ArrayList<GameEnd.Exit>()
        fun died(process: String, at: Long, why: Int) = all.add(0, GameEnd.Exit("com.paradox.launcher$process", at, why))
        died(":port_runner", 900, ApplicationExitInfo.REASON_ANR)
        died("", 1500, ApplicationExitInfo.REASON_LOW_MEMORY)
        assertEquals("neither an older game nor the launcher", GameEnd.OTHER, GameEnd.of(all, 1000))
        died(":port_runner", 2000, ApplicationExitInfo.REASON_CRASH_NATIVE)
        died(":port_runner", 3000, ApplicationExitInfo.REASON_USER_REQUESTED)
        assertEquals("the one of 1000 ended at 2000", GameEnd.CRASH, GameEnd.of(all, 1000))
        assertEquals(GameEnd.LEFT, GameEnd.of(all, 2500))
    }

    /** With a real server beside the test, its address in PARADOX_NET. */
    @Test fun theServerTakesIt() {
        val to = NetAddress.of(System.getenv("PARADOX_NET")); assumeTrue(to != null)
        assertTrue(LauncherNumbers.send(to!!, GameNumbers.of(game(), session(), GameEnd.LEFT, phone, 8)!!))
        assertFalse("nobody there", LauncherNumbers.send(NetAddress("127.0.0.1", 1, to.mark), GameNumbers.of(game(), session(), GameEnd.LEFT, phone, 8)!!))
    }
}
