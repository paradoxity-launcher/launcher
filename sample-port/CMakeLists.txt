# SPDX-License-Identifier: MIT
# Copyright 2026 Paradoxity and contributors
cmake_minimum_required(VERSION 3.22.1)
project(sample_port LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(sample_port SHARED main.cpp)
target_include_directories(sample_port PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/../native-host/include)

if(ANDROID)
    add_library(surface_test_port SHARED surface_test.cpp)
    target_include_directories(surface_test_port PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/../native-host/include)
    target_link_libraries(surface_test_port PRIVATE android)

    # Coin Run: uses everything the launcher offers a port.
    add_library(demo_game SHARED demo_game.cpp)
    target_include_directories(demo_game PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/../native-host/include)
    target_link_libraries(demo_game PRIVATE android log)

    # Uses no SDK at all. Packed relocations, as many release builds use, so the host has to
    # redirect file calls in that relocation format too.
    add_library(posix_io_test_port SHARED posix_io_test.cpp)
    target_link_libraries(posix_io_test_port PRIVATE log)
    target_link_options(posix_io_test_port PRIVATE "-Wl,--pack-dyn-relocs=android")

    add_library(read_bench_port SHARED read_bench.cpp)
    target_link_libraries(read_bench_port PRIVATE log)
endif()
