// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
#pragma once
#include "adrenotools_loader.h"
#include <string>

namespace aurora {

/**
 * Draws a known picture with one graphics driver, looks whether it came out right, and measures how fast
 * the driver draws a small scene for [seconds]. Needs no window. Call it once per process, in a process of
 * its own (DriverTryService): a driver that crashes or hangs takes only that process with it.
 *
 * Returns JSON: {"ok":true, "right":bool, "wrong":squares, "fps":, "low":, "gpu":, "driver":, "info":, "api":,
 * "grid":"rrggbb..."}, or {"ok":false, "why":"load|instance|device|memory|pipeline|draw|stuck", "code":VkResult}.
 */
std::string try_driver(const DriverLaunchConfig& cfg, float seconds);

}  // namespace aurora
