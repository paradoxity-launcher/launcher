// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.gpack.GpackReader
import com.paradox.launcher.model.AchievementItem
import com.paradox.launcher.model.GameProfile
import com.paradox.launcher.model.ProfileKeys
import com.paradox.launcher.play.Pace
import com.paradox.launcher.play.PaceMeter
import com.paradox.launcher.play.PlayEvent
import com.paradox.launcher.play.PlayLog
import com.paradox.launcher.play.PlayStore
import com.paradox.launcher.play.with
import com.paradox.launcher.settings.Tune
import com.paradox.launcher.settings.Tuned
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlayTest {
    @get:Rule val tmp = TemporaryFolder()
    private val store by lazy { PlayStore(tmp.root) }
    private fun log(at: Long, id: String = "g") = PlayLog(store.files.log(id, at))
    private fun begin(at: Long, key: String = "k", build: String = "b1", tuned: Tuned = Tuned(GameProfile()), id: String = "g") =
        store.begin(id, at, build, key, tuned)

    @Test fun aStartThatFailedIsNoPlaying() {
        begin(100); log(100).add(PlayEvent.Time(20))
        assertEquals(0L, store.collect("g", alive = false).playedAt)
        begin(200); log(200).add(PlayEvent.Picture)
        assertEquals(200L, store.collect("g", alive = false).playedAt)
    }

    @Test fun aSessionIsReadOnceWhileItRunsAndAfter() {
        begin(100)
        val log = log(100)
        log.add(PlayEvent.Picture)
        log.add(PlayEvent.Time(50))
        log.add(PlayEvent.Unlock("first", "First", 10, 5))
        val a = store.collect("g", alive = true)
        assertEquals(0, a.minutes)
        assertEquals(listOf("first"), a.unlocked.map { it.id })
        assertTrue(a.reachedPicture)
        assertTrue(store.collect("g", alive = true).isEmpty)

        log.add(PlayEvent.Time(80))
        log.add(PlayEvent.Unlock("first", "First", 10, 9))
        val b = store.collect("g", alive = false)
        assertEquals(2, b.minutes)                       // 50 + 80 seconds
        assertTrue(b.unlocked.isEmpty())
        assertEquals(10, store.record("g").spareSeconds)
        assertEquals(5L, store.record("g").unlocked.getValue("first").at)
        assertTrue(store.files.logs("g").isEmpty())
        assertTrue(store.collect("g", alive = false).isEmpty)
    }

    @Test fun aWholeSessionIsAddedUpWhenItIsOver() {
        store.begin("g", 100, "b1", "k", Tuned(GameProfile()), JSONObject().put("driver", "cat_turnip_r8"))
        val log = log(100)
        log.add(PlayEvent.Picture); log.add(PlayEvent.Time(400)); log.add(PlayEvent.Measured(Pace(24_000.0, 400.0, 50)))
        assertNull("it still runs", store.collect("g", alive = true).over)
        log.add(PlayEvent.Time(200)); log.add(PlayEvent.Measured(Pace(6_000.0, 200.0, 20))); log.add(PlayEvent.Left)
        val s = store.collect("g", alive = false).over!!
        assertEquals(listOf(100L, "b1", "cat_turnip_r8", 600, true), listOf(s.at, s.build, s.driver, s.seconds, s.left))
        assertEquals(50 to 40, s.pace!!.fps to s.pace!!.low)
        assertNull("once", store.collect("g", alive = false).over)
        // One that crashed says nothing at the end.
        begin(200); log(200).add(PlayEvent.Time(30))
        assertFalse(store.collect("g", alive = false).over!!.left)
    }

    @Test fun aLineCutOffByACrashCostsOnlyItself() {
        begin(1)
        log(1).add(PlayEvent.Time(120))
        val f = store.files.log("g", 1)
        f.appendText("not json\n{\"e\":\"from the future\"}\n{\"e\":\"time\",\"s\":6")
        assertEquals(2, store.collect("g", alive = true).minutes)
        f.appendText("0}\n")                             // the rest of the line arrives later
        assertEquals(1, store.collect("g", alive = false).minutes)
    }

    @Test fun workingSettingsAreKeptOnlyWhenAPictureCame() {
        val good = Tuned(profileOf(ProfileKeys.FPS to 30), preset = "low")
        begin(1, tuned = good)
        log(1).add(PlayEvent.Picture)
        store.collect("g", alive = false)
        begin(2, tuned = Tuned(profileOf(ProfileKeys.FPS to 120)))
        log(2).add(PlayEvent.Time(3))
        store.collect("g", alive = false)
        val kept = store.record("g").good!!.over(GameProfile())
        assertEquals("low", kept.preset)
        assertEquals(30, kept.profile.fpsCap)
        assertEquals(setOf(ProfileKeys.FPS), kept.profile.overrides)
    }

    private fun profileOf(vararg p: Pair<String, Any?>) =
        com.paradox.launcher.data.ProfileStore.effective(GameProfile(), p.toMap())

    @Test fun measurementsBelongToTheirSettingsAndVersion() {
        fun session(at: Long, key: String, build: String, seconds: Double, fps: Int) {
            begin(at, key, build)
            log(at).add(PlayEvent.Measured(Pace(seconds * fps, seconds, fps - 2)))
            store.collect("g", alive = false)
        }
        session(1, "a", "b1", 40.0, 30)
        assertNull(store.record("g").paceFor("a"))       // too short to say anything
        session(2, "a", "b1", 40.0, 40)
        assertEquals(35, store.record("g").paceFor("a")!!.fps)
        session(3, "b", "b1", 90.0, 60)
        assertEquals(35, store.record("g").paceFor("a")!!.fps)
        session(4, "b", "b2", 90.0, 50)                  // an update: older measurements no longer count
        assertNull(store.record("g").paceFor("a"))
        assertEquals(50, store.record("g").paceFor("b")!!.fps)
    }

    @Test fun changesInTheMenuOverAGameArrive() {
        begin(1)
        log(1).add(PlayEvent.Changed(Tune.Set(ProfileKeys.FPS, 40)))
        log(1).add(PlayEvent.Changed(Tune.SetOwn("shadows", "off")))
        assertEquals(listOf(Tune.Set(ProfileKeys.FPS, 40), Tune.SetOwn("shadows", "off")), store.collect("g", alive = false).changes)
    }

    @Test fun gamesNeverMixUpTheirFiles() {
        for (id in listOf("a.b", "a_b", "a", "a.1")) { begin(1, id = id); PlayLog(store.files.log(id, 1)).add(PlayEvent.Time(60)) }
        for (id in listOf("a.b", "a_b", "a", "a.1")) {
            assertEquals(id, 1, store.files.logs(id).size)
            assertEquals(id, 1, store.collect(id, alive = false).minutes)
        }
    }

    private fun PaceMeter.run(rate: Int, times: Int, ms: Long = 500): Int { var last = 0; repeat(times) { last = add(rate * ms / 1000, ms) }; return last }

    @Test fun theSamePictureShownSeveralTimesCountsOnce() {
        val m = PaceMeter(30)
        assertEquals(30, m.run(120, 10))                 // a 30 FPS game that fills a 120 Hz screen
        assertEquals(20, m.run(80, 4))
        m.run(120, 60)
        assertEquals(30.0, m.take()!!.fps.toDouble(), 1.0)
        val plain = PaceMeter(60)
        assertEquals(60, plain.run(60, 50))
        assertEquals(44, plain.run(44, 4))
        val free = PaceMeter(60)
        assertEquals(90, free.run(90, 50))               // no steady multiple: shown as it is
    }

    @Test fun shortMeasurementsSayNothing() {
        val m = PaceMeter(60)
        m.run(60, 10)
        assertNull(m.take())
        m.run(60, 40); m.run(30, 10)
        val p = m.take()!!
        assertEquals(55, p.fps)
        assertEquals(30, p.low)
        assertNull(m.take())
        repeat(100) { m.add(30, 500, counts = false) }   // a menu lies over the game
        assertNull(m.take())
    }

    @Test fun achievementsFromThePack() {
        val list = GpackReader.readAchievements(JSONObject("""{"achievements":[
            {"id":"a","title":"First","text":"Start","points":5},
            {"id":"b","title":"Secret","text":"?","points":-4,"hidden":true,"icon":"STAR"},
            {"id":"a","title":"Twice"},{"title":"No id"},{"id":"c"},"junk"]}"""))
        assertEquals(listOf("a", "b"), list.map { it.id })
        assertEquals(0, list[1].gamerscore)
        assertEquals("star", list[1].icon)
        assertTrue(list[1].secret)
        assertTrue(GpackReader.readAchievements(JSONObject("{}")).isEmpty())

        begin(1)
        log(1).add(PlayEvent.Unlock("b", "Secret", 0, 77))
        log(1).add(PlayEvent.Unlock("x", "", 3, 88))
        store.collect("g", alive = false)
        val merged: List<AchievementItem> = list.with(store.record("g"))
        assertEquals(listOf("a", "b", "x"), merged.map { it.id })
        assertEquals(listOf(false, true, true), merged.map { it.unlocked })
        assertTrue(!merged[1].secret)
        assertEquals("x", merged[2].title)
    }
}
