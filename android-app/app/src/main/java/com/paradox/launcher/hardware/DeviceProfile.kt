// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.hardware

import android.os.Build
import java.io.File
import java.util.Locale

/**
 * What this phone can do, as two numbers ports pick settings from:
 *  - cpuScore: single-thread speed of the fastest core (Snapdragon 865's 2.84 GHz Cortex-A77 = 100).
 *    Computed for any ARM SoC from the core types in /proc/cpuinfo and their top clocks, so no
 *    chip list is needed (recompiled games run one hot thread: this decides their frame rate).
 *  - gpuScore: GPU throughput (Adreno 650 = 100, roughly 3DMark Wild Life). Android often names
 *    only the GPU family ("Mali-G68"), not its core count, so the SoC table below comes first;
 *    the GPU name is the fallback.
 * Ports receive both in their launch config (device.cpu_score, device.gpu_score) and the
 * launcher picks each game's graphics preset from them (port.json `tuning`), until the game's
 * own benchmark on this phone has measured the right one.
 */
data class DeviceProfile(
    val soc: String,
    val gpu: String,
    val gpuScore: Int,
    val cpuScore: Int,
    val fastCores: Int,
    val gpuSource: String,      // "chip table", "GPU name" or "estimate"
    val cores: String           // e.g. "4x Cortex-A78 2.4 GHz + 4x Cortex-A55 2.0 GHz"
) {
    val key: String get() = "${Build.MANUFACTURER}/${Build.MODEL}/${Build.VERSION.INCREMENTAL}"
}

object DeviceProfiles {

    private class Soc(val ids: List<String>, val name: String, val gpu: String, val score: Int)

    private fun s(ids: String, name: String, gpu: String, score: Int) =
        Soc(ids.split(',').map { it.trim().lowercase(Locale.US) }, name, gpu, score)

    // GPU scores: Adreno 650 = 100. Ids are Build.SOC_MODEL, ro.board.platform or ro.hardware
    // values. Calibrated points: Snapdragon 865 and Exynos 1380,
    // measured with the benchmark of a big game.
    private val SOCS = listOf(
        // Qualcomm Snapdragon
        s("sm8850,canoe", "Snapdragon 8 Elite Gen 5", "Adreno 840", 680),
        s("sm8750,sun", "Snapdragon 8 Elite", "Adreno 830", 560),
        s("sm8735", "Snapdragon 8s Gen 4", "Adreno 825", 350),
        s("sm8650,pineapple", "Snapdragon 8 Gen 3", "Adreno 750", 410),
        s("sm8635,cliffs", "Snapdragon 8s Gen 3", "Adreno 735", 260),
        s("sm8550-ac,sg8275", "Snapdragon G3x Gen 2", "Adreno A32", 300),
        s("sm8550,kalama", "Snapdragon 8 Gen 2", "Adreno 740", 310),
        s("sm8475,cape", "Snapdragon 8+ Gen 1", "Adreno 730", 250),
        s("sm8450,taro", "Snapdragon 8 Gen 1", "Adreno 730", 220),
        s("sm8350,lahaina", "Snapdragon 888", "Adreno 660", 135),
        s("sm8250,kona", "Snapdragon 865/870", "Adreno 650", 100),
        s("sm8150,msmnile", "Snapdragon 855", "Adreno 640", 80),
        s("sdm845", "Snapdragon 845", "Adreno 630", 60),
        s("msm8998", "Snapdragon 835", "Adreno 540", 40),
        s("sm7675", "Snapdragon 7+ Gen 3", "Adreno 732", 300),
        s("sm7550", "Snapdragon 7 Gen 3", "Adreno 720", 120),
        s("sm7475", "Snapdragon 7+ Gen 2", "Adreno 725", 230),
        s("sm7450", "Snapdragon 7 Gen 1", "Adreno 644", 85),
        s("sm7435", "Snapdragon 7s Gen 2", "Adreno 710", 65),
        s("sm7325,yupik", "Snapdragon 778G/780G", "Adreno 642L", 75),
        s("sm7350", "Snapdragon 780G", "Adreno 642", 85),
        s("sm7250,lito", "Snapdragon 765G", "Adreno 620", 40),
        s("sm7225", "Snapdragon 750G", "Adreno 619", 38),
        s("sm7150", "Snapdragon 730/732G", "Adreno 618", 34),
        s("sm7125,atoll", "Snapdragon 720G", "Adreno 618", 33),
        s("sm6450", "Snapdragon 6 Gen 1", "Adreno 710", 50),
        s("sm6375,blair", "Snapdragon 695", "Adreno 619", 28),
        s("sm6350", "Snapdragon 690", "Adreno 619L", 25),
        s("sm6225,khaje", "Snapdragon 680/685", "Adreno 610", 10),
        s("sm6125,trinket", "Snapdragon 665", "Adreno 610", 9),
        s("sm6115,bengal", "Snapdragon 662/460", "Adreno 610", 9),
        s("sm4450", "Snapdragon 4 Gen 2", "Adreno 613", 17),
        s("sm4375,holi", "Snapdragon 4 Gen 1/480", "Adreno 619", 24),
        s("sdm710,sdm712", "Snapdragon 710/712", "Adreno 616", 22),
        s("sdm660,sdm636", "Snapdragon 660/636", "Adreno 512", 14),
        s("msm8953,sdm450,sdm632", "Snapdragon 625/450/632", "Adreno 506", 6),
        s("g3xgen1", "Snapdragon G3x Gen 1", "Adreno 730", 220),
        // Samsung Exynos
        s("s5e9955", "Exynos 2500", "Xclipse 950", 450),
        s("s5e9945", "Exynos 2400", "Xclipse 940", 380),
        s("s5e9925", "Exynos 2200", "Xclipse 920", 200),
        s("s5e9840,exynos2100", "Exynos 2100", "Mali-G78 MP14", 140),
        s("exynos990", "Exynos 990", "Mali-G77 MP11", 110),
        s("exynos9825,exynos9820", "Exynos 9820/9825", "Mali-G76 MP12", 75),
        s("exynos9810", "Exynos 9810", "Mali-G72 MP18", 45),
        s("s5e8855", "Exynos 1580", "Xclipse 540", 130),
        s("s5e8845", "Exynos 1480", "Xclipse 530", 95),
        s("s5e8835", "Exynos 1380", "Mali-G68 MP5", 70),
        s("s5e8825", "Exynos 1280", "Mali-G68 MP4", 50),
        s("s5e8535", "Exynos 1330", "Mali-G68 MP2", 28),
        s("s5e8545", "Exynos 1430", "Mali-G68 MP2", 28),
        s("exynos9611,exynos9610", "Exynos 9611", "Mali-G72 MP3", 14),
        s("exynos850,s5e3830", "Exynos 850", "Mali-G52 MP1", 7),
        // MediaTek
        s("mt6991", "Dimensity 9400", "Immortalis-G925 MC12", 550),
        s("mt6989", "Dimensity 9300", "Immortalis-G720 MC12", 430),
        s("mt6985", "Dimensity 9200", "Immortalis-G715 MC11", 330),
        s("mt6983", "Dimensity 9000", "Mali-G710 MC10", 260),
        s("mt6897", "Dimensity 8300", "Mali-G615 MC6", 220),
        s("mt6896", "Dimensity 8200", "Mali-G610 MC6", 170),
        s("mt6895", "Dimensity 8100", "Mali-G610 MC6", 160),
        s("mt6886", "Dimensity 7200", "Mali-G610 MC4", 95),
        s("mt6878", "Dimensity 7300", "Mali-G615 MC2", 55),
        s("mt6893", "Dimensity 1200", "Mali-G77 MC9", 100),
        s("mt6891", "Dimensity 1100", "Mali-G77 MC9", 95),
        s("mt6889,mt6885", "Dimensity 1000", "Mali-G77 MC9", 85),
        s("mt6877", "Dimensity 900/1080/7050", "Mali-G68 MC4", 50),
        s("mt6875,mt6873", "Dimensity 800", "Mali-G57 MC4", 30),
        s("mt6855", "Dimensity 930/7025", "IMG BXM-8-256", 30),
        s("mt6853", "Dimensity 720", "Mali-G57 MC3", 25),
        s("mt6835", "Dimensity 6100+/6300", "Mali-G57 MC2", 20),
        s("mt6833", "Dimensity 700/6020/6080", "Mali-G57 MC2", 20),
        s("mt6789", "Helio G99", "Mali-G57 MC2", 22),
        s("mt6785", "Helio G90T/G95", "Mali-G76 MC4", 30),
        s("mt6781", "Helio G96", "Mali-G57 MC2", 18),
        s("mt6769,mt6768", "Helio G85/G88/G70", "Mali-G52 MC2", 11),
        s("mt6771", "Helio P60/P70", "Mali-G72 MP3", 12),
        s("mt6765,mt6762", "Helio G35/P35", "PowerVR GE8320", 5),
        // Google Tensor
        s("laguna,tensor g5", "Tensor G5", "PowerVR DXT-48", 210),
        s("zumapro,tensor g4", "Tensor G4", "Mali-G715 MP7", 200),
        s("zuma,gs301,tensor g3", "Tensor G3", "Mali-G715 MP7", 190),
        s("gs201,tensor g2", "Tensor G2", "Mali-G710 MP7", 165),
        s("gs101,tensor", "Tensor", "Mali-G78 MP20", 150),
        // Unisoc, HiSilicon, Rockchip (handhelds, budget phones)
        s("ums9620,t820", "Unisoc T820", "Mali-G57 MC4", 28),
        s("ums9230,t606,t616,t612", "Unisoc T606/T616", "Mali-G57 MP1", 8),
        s("ums512,t610,t618", "Unisoc T610/T618", "Mali-G52 MP2", 10),
        s("kirin9000", "Kirin 9000", "Mali-G78 MP24", 160),
        s("kirin990", "Kirin 990", "Mali-G76 MP16", 85),
        s("kirin980", "Kirin 980", "Mali-G76 MP10", 60),
        s("kirin710", "Kirin 710", "Mali-G51 MP4", 8),
        s("rk3588,rk3588s", "Rockchip RK3588", "Mali-G610 MP4", 70),
        s("rk3566,rk3568", "Rockchip RK3566", "Mali-G52 MP2", 8)
    )

    // Fallback by GPU family with its usual core count (Adreno 650 = 100).
    private fun gpuNameScore(renderer: String): Int? {
        val r = renderer.lowercase(Locale.US)
        Regex("adreno.*?(\\d{3})").find(r)?.groupValues?.get(1)?.toInt()?.let { n ->
            return when {
                n >= 840 -> 680; n >= 830 -> 560; n >= 825 -> 350; n >= 750 -> 410; n >= 740 -> 310
                n >= 735 -> 260; n >= 732 -> 300; n >= 730 -> 220; n >= 725 -> 230; n >= 720 -> 120
                n >= 710 -> 55; n >= 690 -> 75; n >= 660 -> 135; n >= 650 -> 100; n >= 644 -> 85
                n >= 640 -> 80; n >= 630 -> 60; n >= 620 -> 40; n >= 616 -> 30; n >= 613 -> 17
                n >= 610 -> 10; n >= 540 -> 40; n >= 530 -> 20; n >= 512 -> 14; else -> 6
            }
        }
        if ("immortalis" in r) return when { "925" in r -> 550; "720" in r -> 430; else -> 330 }
        Regex("xclipse\\s*(\\d{3})").find(r)?.groupValues?.get(1)?.toInt()?.let { n ->
            return when { n >= 950 -> 450; n >= 940 -> 380; n >= 920 -> 200; n >= 540 -> 130; else -> 95 }
        }
        Regex("mali-?g(\\d+)").find(r)?.groupValues?.get(1)?.toInt()?.let { n ->
            val cores = Regex("m[cp](\\d+)").find(r)?.groupValues?.get(1)?.toInt()
            // per-core throughput and the usual core count of each family
            val (perCore, usual) = when (n) {
                925 -> 46 to 12; 720 -> 36 to 7; 715 -> 28 to 7; 710 -> 24 to 7; 625, 620 -> 22 to 5
                615 -> 27 to 2; 610 -> 22 to 6; 78 -> 7 to 14; 77 -> 10 to 9; 76 -> 6 to 10; 72 -> 3 to 3
                68 -> 13 to 4; 57 -> 10 to 2; 52 -> 5 to 2; 51 -> 2 to 4; 31 -> 3 to 1; else -> 10 to 2
            }
            return perCore * (cores ?: usual)
        }
        if ("maleoon" in r) return 120
        if ("powervr" in r || "img" in r) return when {
            "dxt" in r -> 210; "bxm" in r -> 30; else -> 5
        }
        if ("llvmpipe" in r || "swiftshader" in r) return 1
        return null
    }

    // Single-thread IPC relative to Cortex-A55, by (implementer, part) from /proc/cpuinfo.
    private fun ipc(impl: Int, part: Int): Double? = when (impl) {
        0x41 -> when (part) {
            0xd03 -> 0.85; 0xd04 -> 0.9; 0xd05 -> 1.0; 0xd46 -> 1.15; 0xd80 -> 1.2; 0xd8a -> 1.25
            0xd07, 0xd08 -> 1.3; 0xd09 -> 1.6; 0xd0a -> 1.8; 0xd0b -> 2.3; 0xd0e -> 2.4; 0xd0d -> 2.6
            0xd41 -> 2.9; 0xd47 -> 3.0; 0xd4d -> 3.2; 0xd81 -> 3.4; 0xd87 -> 3.6; 0xd44 -> 3.4
            0xd48 -> 3.6; 0xd4e -> 4.0; 0xd82 -> 4.6; 0xd85 -> 5.3; 0xd8e -> 4.0; 0xd84 -> 5.0
            else -> null
        }
        0x51 -> when (part) {   // Qualcomm Kryo (ARM-derived) and Oryon
            0x800 -> 1.6; 0x801 -> 0.85; 0x802 -> 1.8; 0x803 -> 1.0; 0x804 -> 2.3; 0x805 -> 1.0
            0x001, 0x002 -> 5.5
            else -> null
        }
        0x53 -> when (part) { 0x001 -> 1.8; 0x002 -> 2.0; 0x003 -> 2.3; 0x004 -> 2.6; else -> null }  // Exynos Mongoose
        else -> null
    }

    private fun coreName(impl: Int, part: Int): String = when (impl to part) {
        0x41 to 0xd03 -> "Cortex-A53"; 0x41 to 0xd05 -> "Cortex-A55"; 0x41 to 0xd46 -> "Cortex-A510"
        0x41 to 0xd80 -> "Cortex-A520"; 0x41 to 0xd09 -> "Cortex-A73"; 0x41 to 0xd0a -> "Cortex-A75"
        0x41 to 0xd0b -> "Cortex-A76"; 0x41 to 0xd0d -> "Cortex-A77"; 0x41 to 0xd41 -> "Cortex-A78"
        0x41 to 0xd47 -> "Cortex-A710"; 0x41 to 0xd4d -> "Cortex-A715"; 0x41 to 0xd81 -> "Cortex-A720"
        0x41 to 0xd87 -> "Cortex-A725"; 0x41 to 0xd44 -> "Cortex-X1"; 0x41 to 0xd48 -> "Cortex-X2"
        0x41 to 0xd4e -> "Cortex-X3"; 0x41 to 0xd82 -> "Cortex-X4"; 0x41 to 0xd85 -> "Cortex-X925"
        0x51 to 0x001, 0x51 to 0x002 -> "Oryon"; 0x51 to 0x804 -> "Kryo Gold"; 0x51 to 0x805 -> "Kryo Silver"
        else -> "core %x:%03x".format(Locale.US, impl, part)
    }

    private const val REFERENCE = 2.6 * 2.84   // Cortex-A77 at 2.84 GHz (Snapdragon 865) = 100

    private class Core(val impl: Int, val part: Int, val khz: Long)

    private fun readCores(): List<Core> {
        val text = runCatching { File("/proc/cpuinfo").readText() }.getOrDefault("")
        val out = mutableListOf<Core>()
        var cpu = -1; var impl = -1; var part = -1
        fun flush() {
            if (cpu < 0) return
            val khz = runCatching {
                File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq").readText().trim().toLong()
            }.getOrDefault(0L)
            out += Core(impl, part, khz)
        }
        for (line in text.lineSequence()) {
            val k = line.substringBefore(':').trim(); val v = line.substringAfter(':', "").trim()
            when (k) {
                "processor" -> { flush(); cpu = v.toIntOrNull() ?: -1; impl = -1; part = -1 }
                "CPU implementer" -> impl = v.removePrefix("0x").toIntOrNull(16) ?: -1
                "CPU part" -> part = v.removePrefix("0x").toIntOrNull(16) ?: -1
            }
        }
        flush()
        // Kernels that list fewer processors than are present: add the rest from cpufreq alone.
        val n = Runtime.getRuntime().availableProcessors()
        for (i in out.size until n) {
            val khz = runCatching { File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong() }
                .getOrDefault(0L)
            out += Core(-1, -1, khz)
        }
        return out
    }

    private fun prop(name: String): String = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as? String
    }.getOrNull().orEmpty().trim()

    fun detect(gpuRenderer: String): DeviceProfile {
        // CPU: the fastest core's type x clock.
        val cores = readCores()
        val known = cores.filter { it.khz > 0 }
        val top = known.maxByOrNull { (ipc(it.impl, it.part) ?: 2.0) * it.khz }
        val cpuScore = top?.let { (((ipc(it.impl, it.part) ?: 2.0) * it.khz / 1e6) / REFERENCE * 100).toInt() } ?: 50
        val lowest = known.minOfOrNull { it.khz } ?: 0L
        val fastCores = known.count { it.khz > lowest }.let { if (it == 0) known.size else it }
        val coreText = known.groupBy { coreName(it.impl, it.part) to it.khz }.entries
            .sortedByDescending { it.key.second }
            .joinToString(" + ") { (k, v) -> "${v.size}x ${k.first} %.1f GHz".format(Locale.US, k.second / 1e6) }

        // GPU: the SoC table first, then the GPU's name.
        val ids = buildList {
            if (Build.VERSION.SDK_INT >= 31) add(Build.SOC_MODEL)
            add(prop("ro.soc.model")); add(prop("ro.board.platform")); add(prop("ro.hardware.chipname"))
            add(prop("ro.hardware")); add(Build.HARDWARE); add(Build.BOARD)
        }.map { it.lowercase(Locale.US).trim() }.filter { it.isNotBlank() && it != "unknown" }
        val soc = SOCS.firstOrNull { s -> ids.any { id -> s.ids.any { it == id || id.startsWith(it) } } }
        val nameScore = gpuNameScore(gpuRenderer)
        val (gpuScore, source) = when {
            soc != null -> soc.score to "chip table"
            nameScore != null -> nameScore to "GPU name"
            else -> 30 to "estimate"
        }
        val socName = soc?.name ?: if (Build.VERSION.SDK_INT >= 31 && Build.SOC_MODEL.isNotBlank() && Build.SOC_MODEL != "unknown")
            "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else ids.firstOrNull().orEmpty()
        return DeviceProfile(
            soc = socName, gpu = soc?.gpu ?: gpuRenderer.trim().ifBlank { "GPU" },
            gpuScore = gpuScore, cpuScore = cpuScore, fastCores = fastCores,
            gpuSource = source, cores = coreText
        )
    }
}
