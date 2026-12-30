// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.hardware

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.view.Display
import com.paradox.launcher.model.HardwareCapabilities
import java.io.File
import kotlin.math.roundToInt

/**
 * Universal, device-agnostic hardware probe.
 * Automatically classifies GPU family, RAM cache tier, storage volumes (Internal + microSD),
 * display refresh capabilities, and ADPF availability without hardcoding any device model names.
 */
object HardwareCapabilityEngine {

    /** GL strings never change while the process lives: probe them (an EGL context) once. */
    @Volatile private var glInfo: Pair<String, String>? = null

    /** Everything static about the device. Call once; [refresh] updates battery and storage. */
    fun probe(context: Context): HardwareCapabilities {
        val (gpuVendor, gpuRenderer) = glInfo ?: probeGlInfo().also { glInfo = it }
        val gpu = DeviceTiers.classifyGpu(gpuRenderer, gpuVendor)

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val totalRamGb = memInfo.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
        val (ramTierLabel, autoCacheMb) = when {
            totalRamGb >= 11.0 -> "12 GB class" to 160
            totalRamGb >= 6.5 -> "8 GB class" to 80
            totalRamGb >= 4.5 -> "6 GB class" to 64
            else -> "4 GB class or less" to 32
        }

        val (resLabel, maxHz) = probeDisplay(context)
        val vulkanVersion = probeVulkanVersion(context)
        val maxGhz = probeMaxCpuGhz()
        val lowRam = am.isLowRamDevice
        val tier = DeviceTiers.tier(
            gpu = gpu,
            ramGb = totalRamGb,
            maxCpuGhz = maxGhz,
            vulkan11 = vulkanVersion?.let { it >= VULKAN_1_1 } ?: false,
            lowRamDevice = lowRam
        )

        val base = HardwareCapabilities(
            gpuVendor = gpuVendor,
            gpuRenderer = gpuRenderer,
            gpuFamily = gpu.label,
            totalRamGb = totalRamGb,
            ramTierLabel = ramTierLabel,
            autoVfsCacheMb = autoCacheMb,
            displayResolution = resLabel,
            maxRefreshHz = maxHz,
            internalFreeBytes = 0L,
            internalTotalBytes = 0L,
            externalSdFreeBytes = null,
            externalSdTotalBytes = null,
            externalSdPath = null,
            supportsAdpf = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
            batteryPercent = 100,
            isCharging = false,
            androidApiLevel = Build.VERSION.SDK_INT,
            gpuKind = gpu.kind,
            gpuClass = gpu.gpuClass,
            socLabel = socLabel(),
            cpuCores = Runtime.getRuntime().availableProcessors(),
            cpuMaxGhz = maxGhz,
            vulkanVersion = DeviceTiers.vulkanLabel(vulkanVersion),
            lowRamDevice = lowRam,
            detectedTier = tier
        )
        return refresh(context, base)
    }

    /** Cheap, changing facts (battery, free space, SD card) for onResume. The battery also comes by itself: [battery]. */
    fun refresh(context: Context, caps: HardwareCapabilities): HardwareCapabilities {
        val internalStat = StatFs(Environment.getDataDirectory().path)
        val sdRoot = findRemovableSdCard(context)
        val (sdFree, sdTotal) = if (sdRoot != null) {
            runCatching {
                val st = StatFs(sdRoot.path)
                st.availableBytes to st.totalBytes
            }.getOrElse { null to null }
        } else {
            null to null
        }
        val (batteryPct, charging) = battery(context)
        return caps.copy(
            internalFreeBytes = internalStat.availableBytes,
            internalTotalBytes = internalStat.totalBytes,
            externalSdFreeBytes = sdFree,
            externalSdTotalBytes = sdTotal,
            externalSdPath = sdRoot?.absolutePath,
            batteryPercent = batteryPct,
            isCharging = charging
        )
    }

    private const val VULKAN_1_1 = (1 shl 22) or (1 shl 12)

    /** Highest FEATURE_VULKAN_HARDWARE_VERSION the system declares, or null without Vulkan. */
    private fun probeVulkanVersion(context: Context): Int? = runCatching {
        context.packageManager.systemAvailableFeatures
            .filter { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }
            .maxOfOrNull { it.version }
    }.getOrNull()

    /** Fastest core's max clock (big.LITTLE aware); null when cpufreq isn't readable. */
    private fun probeMaxCpuGhz(): Double? = runCatching {
        File("/sys/devices/system/cpu").listFiles { f -> f.name.matches(Regex("cpu\\d+")) }
            ?.mapNotNull { File(it, "cpufreq/cpuinfo_max_freq").takeIf { f -> f.canRead() }?.readText()?.trim()?.toLongOrNull() }
            ?.maxOrNull()
            ?.let { it / 1_000_000.0 }
    }.getOrNull()

    private fun socLabel(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val model = Build.SOC_MODEL
            if (!model.isNullOrBlank() && model != Build.UNKNOWN) {
                val maker = Build.SOC_MANUFACTURER.takeIf { !it.isNullOrBlank() && it != Build.UNKNOWN }
                return listOfNotNull(maker, model).joinToString(" ")
            }
        }
        return Build.HARDWARE.orEmpty()
    }

    private fun probeGlInfo(): Pair<String, String> {
        return runCatching {
            val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val vers = IntArray(2)
            if (!EGL14.eglInitialize(dpy, vers, 0, vers, 1)) {
                return "Unknown" to "Unknown GPU"
            }
            val cfgAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numCfg = IntArray(1)
            EGL14.eglChooseConfig(dpy, cfgAttribs, 0, configs, 0, 1, numCfg, 0)
            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            val ctx = EGL14.eglCreateContext(dpy, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            val surfAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
            val surf = EGL14.eglCreatePbufferSurface(dpy, configs[0], surfAttribs, 0)
            EGL14.eglMakeCurrent(dpy, surf, surf, ctx)
            val vendor = GLES20.glGetString(GLES20.GL_VENDOR) ?: "Unknown"
            val renderer = GLES20.glGetString(GLES20.GL_RENDERER) ?: "Unknown GPU"
            EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(dpy, surf)
            EGL14.eglDestroyContext(dpy, ctx)
            EGL14.eglTerminate(dpy)
            vendor to renderer
        }.getOrElse { "Unknown" to "Unknown GPU" }
    }

    private fun probeDisplay(context: Context): Pair<String, Int> {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val display: Display? = dm.getDisplay(Display.DEFAULT_DISPLAY)
        val mode = display?.mode
        val maxHz = display?.supportedModes?.maxOfOrNull { it.refreshRate.roundToInt() }
            ?: mode?.refreshRate?.roundToInt()
            ?: 60
        val res = if (mode != null) {
            "${mode.physicalWidth}×${mode.physicalHeight}"
        } else {
            "1920×1080"
        }
        return res to maxHz
    }

    private fun findRemovableSdCard(context: Context): File? {
        val externalDirs = context.getExternalFilesDirs(null)
        for (dir in externalDirs) {
            if (dir == null) continue
            runCatching {
                if (Environment.isExternalStorageRemovable(dir)) {
                    // Strip /Android/data/<pkg>/files to point to the SD volume root
                    val path = dir.absolutePath
                    val marker = "/Android/"
                    val idx = path.indexOf(marker)
                    return if (idx > 0) File(path.substring(0, idx)) else dir
                }
            }
        }
        return null
    }

    /** How full it is, and whether it is being charged. */
    fun battery(context: Context): Pair<Int, Boolean> {
        return battery(context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return 100 to false)
    }

    /** Percent and charging, from Android's ACTION_BATTERY_CHANGED. */
    fun battery(intent: Intent): Pair<Int, Boolean> {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 100)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        return ((level * 100) / scale).coerceIn(0, 100) to charging
    }
}
