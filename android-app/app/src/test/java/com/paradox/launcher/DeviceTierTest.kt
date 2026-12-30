// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.hardware.DeviceTier
import com.paradox.launcher.hardware.DeviceTiers
import com.paradox.launcher.hardware.GpuClass
import com.paradox.launcher.hardware.GpuKind
import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceTierTest {
    private fun gpu(r: String) = DeviceTiers.classifyGpu(r)

    @Test fun gpuFamilies() {
        assertEquals(GpuKind.ADRENO, gpu("Adreno (TM) 650").kind)
        assertEquals(GpuClass.FLAGSHIP, gpu("Adreno (TM) 650").gpuClass)
        assertEquals(GpuClass.FLAGSHIP, gpu("Adreno (TM) 740").gpuClass)
        assertEquals(GpuClass.LOW_END, gpu("Adreno (TM) 610").gpuClass)
        assertEquals(GpuClass.MAINSTREAM, gpu("Adreno (TM) 642L").gpuClass)
        assertEquals(GpuClass.LOW_END, gpu("Mali-G52 MC2").gpuClass)
        assertEquals(GpuClass.LOW_END, gpu("Mali-G57 MC2").gpuClass)
        assertEquals(GpuClass.MAINSTREAM, gpu("Mali-G68 MC4").gpuClass)
        assertEquals(GpuClass.FLAGSHIP, gpu("Mali-G710 MC10").gpuClass)
        assertEquals(GpuKind.IMMORTALIS, gpu("Immortalis-G720 MC12").kind)
        assertEquals(GpuClass.FLAGSHIP, gpu("Immortalis-G720 MC12").gpuClass)
        assertEquals(GpuKind.XCLIPSE, gpu("Samsung Xclipse 920").kind)
        assertEquals(GpuClass.FLAGSHIP, gpu("Samsung Xclipse 920").gpuClass)
        assertEquals(GpuKind.POWERVR, gpu("PowerVR Rogue GE8320").kind)
        assertEquals(GpuClass.LOW_END, gpu("PowerVR Rogue GE8320").gpuClass)
        assertEquals(GpuKind.MALEOON, gpu("Maleoon 910").kind)
        assertEquals(GpuClass.LOW_END, gpu("SwiftShader Device (Subzero)").gpuClass)
    }

    @Test fun tiers() {
        assertEquals(DeviceTier.HIGH, DeviceTiers.tier(gpu("Adreno (TM) 740"), 8.0, 3.2, true))
        assertEquals(DeviceTier.MID, DeviceTiers.tier(gpu("Adreno (TM) 650"), 6.0, 2.84, true))
        assertEquals(DeviceTier.LOW, DeviceTiers.tier(gpu("Mali-G52 MC2"), 4.0, 2.0, true))
        assertEquals(DeviceTier.LOW, DeviceTiers.tier(gpu("Mali-G57 MC2"), 6.0, 2.2, true))
        assertEquals(DeviceTier.HIGH, DeviceTiers.tier(gpu("Mali-G710 MC10"), 8.0, 2.85, true))
        assertEquals(DeviceTier.LOW, DeviceTiers.tier(gpu("PowerVR Rogue GE8320"), 3.0, 2.3, true))
        assertEquals(DeviceTier.MID, DeviceTiers.tier(gpu("Maleoon 910"), 12.0, 2.6, true))
        // Any hard limit forces Low.
        assertEquals(DeviceTier.LOW, DeviceTiers.tier(gpu("Adreno (TM) 740"), 8.0, 3.2, true, lowRamDevice = true))
        assertEquals(DeviceTier.LOW, DeviceTiers.tier(gpu("Adreno (TM) 740"), 8.0, 3.2, vulkan11 = false))
        assertEquals(DeviceTier.LOW, DeviceTiers.tier(gpu("Adreno (TM) 740"), 8.0, 1.8, true))
    }

    @Test fun budgets() {
        // Capped by a quarter of the app's memory class.
        assertEquals(32 * 1024 * 1024, DeviceTiers.artCacheBytes(DeviceTier.HIGH, 128))
    }
}
