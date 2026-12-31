// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Paradoxity. This file may go into any game for the launcher, whatever its licence is.

#pragma once

/**
 * paradox_port.h — the Paradoxity Launcher port SDK (v9).
 *
 * The same ABI as aurora_port.h, under Paradox names. Export `paradox_port_bind` (preferred)
 * or `aurora_port_bind`; the runner looks for `paradox_port_bind` first.
 *
 *   #include "paradox_port.h"
 *   static const ParadoxHostApi* host;
 *   extern "C" void paradox_port_bind(const ParadoxHostApi* api) { host = api; }
 *   ...
 *   if (host && host->sdk_version >= 3 && host->button_layout == PARADOX_LAYOUT_NINTENDO) { ... }
 */

#include "aurora_port.h"

#ifdef __cplusplus
extern "C" {
#endif

#define PARADOX_PORT_SDK_VERSION AURORA_PORT_SDK_VERSION

typedef AuroraHostApi ParadoxHostApi;
typedef AuroraGamepadState ParadoxGamepadState;
typedef AuroraAchievementCallback ParadoxAchievementCallback;
typedef AuroraPortBindFn ParadoxPortBindFn;
/* ParadoxTextRequest has only this name. */

#ifdef __cplusplus
}
#endif
