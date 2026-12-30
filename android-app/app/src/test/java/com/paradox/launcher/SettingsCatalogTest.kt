// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.data.ProfileStore
import com.paradox.launcher.hardware.DeviceTier
import com.paradox.launcher.model.PowerProfile
import com.paradox.launcher.model.ProfileKeys
import com.paradox.launcher.settings.DeviceContext
import com.paradox.launcher.settings.Level
import com.paradox.launcher.settings.Scope
import com.paradox.launcher.settings.SectionId
import com.paradox.launcher.settings.SettingsCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsCatalogTest {
    private fun ctx(tier: DeviceTier, hz: Int = 60) = DeviceContext(tier, hz, 6.0, "Mali-G57")

    @Test fun fpsFollowsRefreshRate() {
        assertEquals(listOf(30, 60), SettingsCatalog.fpsOptions(60))
        assertEquals(listOf(30, 45, 60, 90), SettingsCatalog.fpsOptions(90))
        assertEquals(listOf(30, 40, 60, 90, 120), SettingsCatalog.fpsOptions(120))
    }

    @Test fun higherResolutionNeverCostsLess() {
        for (tier in DeviceTier.entries) {
            val levels = SettingsCatalog.SCALES.map { SettingsCatalog.scaleImpact(it, tier).gpu.ordinal }
            assertEquals("tier $tier: $levels", levels.sorted(), levels)
        }
        // Same setting is cheaper on a stronger device.
        assertTrue(SettingsCatalog.scaleImpact(1f, DeviceTier.LOW).gpu.ordinal >= SettingsCatalog.scaleImpact(1f, DeviceTier.HIGH).gpu.ordinal)
        assertEquals(Level.HIGH, SettingsCatalog.scaleImpact(1f, DeviceTier.LOW).gpu)
    }

    @Test fun bothScopesShareDefinitions() {
        val c = ctx(DeviceTier.MID, 120)
        for (d in SettingsCatalog.PROFILE_DEFS) {
            val g = d.options(c, emptyList(), Scope.GLOBAL).map { it.value }
            val p = d.options(c, emptyList(), Scope.GAME).map { it.value }
            if (d.key == ProfileKeys.DRIVER) assertEquals(listOf("global") + g, p)
            else assertEquals(d.key, g, p)
        }
        assertTrue(SettingsCatalog.keysFor(SectionId.PERFORMANCE).containsAll(listOf(ProfileKeys.FPS, ProfileKeys.SCALE, ProfileKeys.POWER)))
    }

    @Test fun recommendationsAreOffered() {
        for (tier in DeviceTier.entries) {
            val c = ctx(tier, 120)
            for (d in SettingsCatalog.PROFILE_DEFS) {
                val r = d.recommended(c) ?: continue
                assertTrue("${d.key} on $tier", d.options(c, emptyList(), Scope.GLOBAL).any { SettingsCatalog.same(it.value, r) })
            }
        }
    }

    @Test fun gpuTurboMigratesToPerformance() {
        val m = ProfileStore.migrateLegacy(mapOf(ProfileKeys.TURBO to true, ProfileKeys.ADPF to false))
        assertEquals("PERFORMANCE", m[ProfileKeys.POWER])
        assertFalse(m.containsKey(ProfileKeys.TURBO))
        assertFalse(m.containsKey(ProfileKeys.ADPF))
        val kept = ProfileStore.migrateLegacy(mapOf(ProfileKeys.TURBO to true, ProfileKeys.POWER to "BATTERY_SAVER"))
        assertEquals("BATTERY_SAVER", kept[ProfileKeys.POWER])
        assertEquals(PowerProfile.PERFORMANCE, ProfileStore.effective(com.paradox.launcher.model.GameProfile(),
            m).powerMode)
    }
}
