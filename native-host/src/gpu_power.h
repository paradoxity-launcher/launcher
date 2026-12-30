// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
#pragma once

namespace aurora {

/**
 * Adreno (KGSL) GPU clock control for the port process.
 *
 * KGSL_PROP_PWRCTRL is device-wide and sticky: `0` (adrenotools' "turbo") turns the
 * msm-adreno-tz governor (DCVS) off and jumps to the top power level; nothing turns it back on
 * until someone sets `1` or the device reboots. Worse, with DCVS off the kernel wakes the GPU
 * from slumber at default_pwrlevel (the lowest clock on most phones) and never raises it again.
 * Measured on an Adreno 650: one Performance launch left every later game,
 * on any driver, stuck at 305 MHz with gpubusy frozen.
 *
 * So the launcher owns the state explicitly:
 *  - turbo off (Balanced / Battery saver): DCVS on. Called at every launch, which also repairs a
 *    turbo left behind by a crashed run or another app.
 *  - turbo on (Performance): DCVS off at the top level, re-asserted every second by a small
 *    keeper thread so a slumber/wake cannot leave the GPU at its lowest clock.
 * Non-Adreno devices have no /dev/kgsl-3d0; every call is then a no-op.
 */
void gpu_power_set_turbo(bool turbo);

/** Leaves the GPU to the kernel governor (stops the keeper, DCVS on). Safe to call repeatedly. */
inline void gpu_power_release() { gpu_power_set_turbo(false); }

}  // namespace aurora
