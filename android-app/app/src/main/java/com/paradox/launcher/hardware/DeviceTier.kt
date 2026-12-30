// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.hardware

/** How much the device can afford. Drives launcher visuals, recommendations and impact meters. */
enum class DeviceTier(val label: String) { LOW("Low"), MID("Mid"), HIGH("High") }

/** GPU vendor family, from the GL renderer string. Matches families, never device names. */
enum class GpuKind(val label: String) {
    ADRENO("Adreno"), MALI("Mali"), IMMORTALIS("Immortalis"), XCLIPSE("Xclipse"),
    POWERVR("PowerVR"), MALEOON("Maleoon"), SOFTWARE("Software"), OTHER("GPU")
}

/** Rough GPU class inside its family. */
enum class GpuClass { LOW_END, MAINSTREAM, FLAGSHIP }

data class GpuInfo(val kind: GpuKind, val gpuClass: GpuClass, val label: String)

/**
 * Pure classification rules (unit-tested in DeviceTierTest). Inputs come from
 * [HardwareCapabilityEngine]; anything unknown is passed as null and never lowers the tier alone.
 */
object DeviceTiers {

    private val threeDigits = Regex("(\\d{3})")
    private val maliModel = Regex("(?i)mali-?\\s*([tg])\\s*(\\d+)")
    private val immortalisModel = Regex("(?i)immortalis-?\\s*g?\\s*(\\d+)")
    private val xclipseModel = Regex("(?i)xclipse\\s*(\\d+)")

    fun classifyGpu(renderer: String, vendor: String = ""): GpuInfo {
        val r = renderer.lowercase()
        val v = vendor.lowercase()
        return when {
            r.contains("adreno") -> {
                val n = threeDigits.find(renderer)?.value?.toIntOrNull()
                val cls = when {
                    n == null -> GpuClass.MAINSTREAM
                    n in 500..512 || n in 600..613 || n == 702 -> GpuClass.LOW_END
                    // 640/650/660 (Snapdragon 855/865/888), 73x-7xx (8 Gen 1-3) and 8xx; 642-644 are 7-series.
                    n == 640 || n == 650 || n == 660 || n == 690 || n >= 730 -> GpuClass.FLAGSHIP
                    else -> GpuClass.MAINSTREAM
                }
                GpuInfo(GpuKind.ADRENO, cls, if (n != null) "Adreno $n" else "Adreno")
            }
            r.contains("immortalis") -> {
                val n = immortalisModel.find(renderer)?.groupValues?.get(1)
                GpuInfo(GpuKind.IMMORTALIS, GpuClass.FLAGSHIP, if (n != null) "Immortalis-G$n" else "Immortalis")
            }
            r.contains("mali") -> {
                val m = maliModel.find(renderer)
                val series = m?.groupValues?.get(1)?.lowercase()
                val n = m?.groupValues?.get(2)?.toIntOrNull()
                val cls = when {
                    series == "t" -> GpuClass.LOW_END // Midgard (2014-2017)
                    n == null -> GpuClass.MAINSTREAM
                    n in setOf(31, 51, 52, 57, 310) -> GpuClass.LOW_END
                    n >= 900 -> GpuClass.FLAGSHIP
                    n in 700..799 -> GpuClass.FLAGSHIP // G710 / G715 / G720 / G725
                    n == 77 || n == 78 -> GpuClass.FLAGSHIP
                    else -> GpuClass.MAINSTREAM // G68, G76, G510, G610, G615, G620...
                }
                GpuInfo(GpuKind.MALI, cls, if (n != null) "Mali-${series!!.uppercase()}$n" else "Mali")
            }
            r.contains("xclipse") -> {
                val n = xclipseModel.find(renderer)?.groupValues?.get(1)?.toIntOrNull()
                GpuInfo(GpuKind.XCLIPSE, if (n != null && n < 900) GpuClass.MAINSTREAM else GpuClass.FLAGSHIP,
                    if (n != null) "Xclipse $n" else "Xclipse")
            }
            r.contains("powervr") || v.contains("imagination") || r.contains("img ") -> {
                val cls = when {
                    r.contains("dxt") -> GpuClass.FLAGSHIP
                    Regex("ge\\d{4}").containsMatchIn(r) -> GpuClass.LOW_END
                    else -> GpuClass.MAINSTREAM
                }
                GpuInfo(GpuKind.POWERVR, cls, renderer.trim().removePrefix("PowerVR ").take(24).ifBlank { "PowerVR" })
            }
            r.contains("maleoon") -> GpuInfo(GpuKind.MALEOON, GpuClass.MAINSTREAM, renderer.trim().take(24))
            r.contains("swiftshader") || r.contains("llvmpipe") || r.contains("softpipe") ->
                GpuInfo(GpuKind.SOFTWARE, GpuClass.LOW_END, "Software renderer")
            else -> GpuInfo(GpuKind.OTHER, GpuClass.MAINSTREAM, renderer.trim().take(28).ifBlank { "GPU" })
        }
    }

    /**
     * Low: anything that makes the whole device struggle (little RAM, no Vulkan 1.1, an entry GPU,
     * slow CPU cores). High: 8 GB-class RAM *and* a flagship GPU. Everything else is Mid.
     */
    fun tier(
        gpu: GpuInfo,
        ramGb: Double,
        maxCpuGhz: Double? = null,
        vulkan11: Boolean? = null,
        lowRamDevice: Boolean = false
    ): DeviceTier = when {
        lowRamDevice || ramGb < 4.5 -> DeviceTier.LOW
        vulkan11 == false -> DeviceTier.LOW
        gpu.gpuClass == GpuClass.LOW_END -> DeviceTier.LOW
        maxCpuGhz != null && maxCpuGhz < 2.0 -> DeviceTier.LOW
        ramGb >= 6.5 && gpu.gpuClass == GpuClass.FLAGSHIP -> DeviceTier.HIGH
        else -> DeviceTier.MID
    }

    /** Vulkan version from PackageManager's FEATURE_VULKAN_HARDWARE_VERSION value (null = none). */
    fun vulkanLabel(version: Int?): String {
        if (version == null || version <= 0) return "None"
        val major = version ushr 22
        val minor = (version ushr 12) and 0x3FF
        return "$major.$minor"
    }

    /** Art bitmap cache budget, also capped at a quarter of the app's heap class. */
    fun artCacheBytes(tier: DeviceTier, memoryClassMb: Int): Int {
        val want = when (tier) {
            DeviceTier.LOW -> 16
            DeviceTier.MID -> 32
            DeviceTier.HIGH -> 48
        }
        return minOf(want, (memoryClassMb / 4).coerceAtLeast(8)) * 1024 * 1024
    }
}
