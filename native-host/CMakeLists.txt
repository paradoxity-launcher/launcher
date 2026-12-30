# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
cmake_minimum_required(VERSION 3.22.1)
project(paradox_native_host LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Keep the build machine's folders (user name, home folder) out of the shipped libraries: __FILE__
# in asserts and logging, and debug info, name sources relative to these roots instead.
# Set before any target, so third_party/libadrenotools and its hooks get it too.
set(_aurora_prefix_maps
    "${CMAKE_BINARY_DIR}=native-host/build"
    "${CMAKE_SOURCE_DIR}=native-host")
if(ANDROID_NDK)
    file(TO_CMAKE_PATH "${ANDROID_NDK}" _aurora_ndk)
    list(APPEND _aurora_prefix_maps "${_aurora_ndk}=ndk")
endif()
foreach(_home IN ITEMS "$ENV{USERPROFILE}" "$ENV{HOME}")
    if(_home)
        file(TO_CMAKE_PATH "${_home}" _home)
        list(APPEND _aurora_prefix_maps "${_home}=~")
    endif()
endforeach()
foreach(_map IN LISTS _aurora_prefix_maps)
    add_compile_options("-ffile-prefix-map=${_map}")
endforeach()

# Custom GPU drivers (Turnip / patched Adreno) load through libadrenotools, vendored in
# third_party/libadrenotools (BSD-2-Clause, see third_party/README.md). It only supports arm64-v8a,
# so it is on by default there and off elsewhere.
# Redirecting the port's file calls into the archive is built in (src/vfs_hook_bridge.cpp).
if(ANDROID AND ANDROID_ABI STREQUAL "arm64-v8a")
    set(_aurora_adrenotools_default ON)
else()
    set(_aurora_adrenotools_default OFF)
endif()
option(AURORA_ENABLE_ADRENOTOOLS "Link libadrenotools for non-root Turnip/Adreno Vulkan injection" ${_aurora_adrenotools_default})

# The library keeps its name: the launcher loads "aurora_port_host".
add_library(aurora_port_host SHARED
    src/adrenotools_loader.cpp
    src/driver_try.cpp
    src/gpu_power.cpp
    src/vfs_hook_bridge.cpp
    src/port_host_jni.cpp
)

target_include_directories(aurora_port_host PUBLIC
    ${CMAKE_CURRENT_SOURCE_DIR}/include
)

# Link the Rust libparadox_core.a (cargo ndk -t arm64-v8a build -p paradox-core).
# GPACK_CORE_LIB is the pre-rename name of the same option.
if(NOT DEFINED PARADOX_CORE_LIB AND DEFINED GPACK_CORE_LIB)
    set(PARADOX_CORE_LIB "${GPACK_CORE_LIB}")
endif()
if(DEFINED PARADOX_CORE_LIB AND EXISTS "${PARADOX_CORE_LIB}")
    # z: nod (disc images in paradox-core) links the system zlib.
    target_link_libraries(aurora_port_host PRIVATE "${PARADOX_CORE_LIB}" z)
endif()

if(AURORA_ENABLE_ADRENOTOOLS)
    if(NOT EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/third_party/libadrenotools/CMakeLists.txt")
        # Fail loudly: without it every custom driver silently falls back to the system one.
        message(FATAL_ERROR "AURORA_ENABLE_ADRENOTOOLS is ON but third_party/libadrenotools is missing "
                            "(see third_party/README.md), or pass -DAURORA_ENABLE_ADRENOTOOLS=OFF.")
    endif()
    # Static libadrenotools inside the host; the four hook libraries stay shared because
    # adrenotools loads them by name from the app's nativeLibraryDir at run time.
    set(BUILD_SHARED_LIBS OFF)
    add_subdirectory(third_party/libadrenotools)
    target_compile_definitions(aurora_port_host PRIVATE AURORA_HAS_ADRENOTOOLS=1)
    target_link_libraries(aurora_port_host PRIVATE adrenotools)
    set(AURORA_ADRENOTOOLS_HOOKS hook_impl main_hook file_redirect_hook gsl_alloc_hook)
    add_dependencies(aurora_port_host ${AURORA_ADRENOTOOLS_HOOKS})
endif()

# Optional: copy the host (and the adrenotools hooks) into the APK's jniLibs after each build,
# e.g. -DAURORA_JNILIBS_DIR=<launcher>/android-app/app/src/main/jniLibs/arm64-v8a
# The copies lose their debug info (the APK build does not strip jniLibs, and debug info names build
# folders); the unstripped files stay in the build folder for simpleperf and llvm-symbolizer.
set(AURORA_JNILIBS_DIR "" CACHE PATH "Copy the built .so files here after each build (app jniLibs/<abi>)")
if(AURORA_JNILIBS_DIR)
    add_custom_command(TARGET aurora_port_host POST_BUILD
        COMMAND ${CMAKE_COMMAND} -E make_directory "${AURORA_JNILIBS_DIR}"
        VERBATIM)
    foreach(lib IN ITEMS aurora_port_host LISTS AURORA_ADRENOTOOLS_HOOKS)
        if(CMAKE_STRIP)
            add_custom_command(TARGET aurora_port_host POST_BUILD
                COMMAND "${CMAKE_STRIP}" --strip-debug -o "${AURORA_JNILIBS_DIR}/$<TARGET_FILE_NAME:${lib}>" "$<TARGET_FILE:${lib}>"
                VERBATIM)
        else()
            add_custom_command(TARGET aurora_port_host POST_BUILD
                COMMAND ${CMAKE_COMMAND} -E copy_if_different "$<TARGET_FILE:${lib}>" "${AURORA_JNILIBS_DIR}"
                VERBATIM)
        endif()
    endforeach()
endif()

if(ANDROID)
    find_library(log-lib log)
    find_library(android-lib android)
    target_link_libraries(aurora_port_host PRIVATE ${log-lib} ${android-lib} dl)
endif()
