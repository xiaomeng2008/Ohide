cmake_minimum_required(VERSION 3.22.1)

project(zygisk_wxhide LANGUAGES CXX)

option(WXH_ENABLE_LOG "Enable diagnostic logcat" OFF)

add_library(
    zygisk_wxhide
    SHARED
    zygisk_hide.cpp
)

target_compile_features(zygisk_wxhide PRIVATE cxx_std_17)

target_compile_options(
    zygisk_wxhide
    PRIVATE
    -O2
    -fno-exceptions
    -fno-rtti
    -fvisibility=hidden
    -fvisibility-inlines-hidden
    -Wall
    -Wextra
)

set_target_properties(
    zygisk_wxhide
    PROPERTIES
    OUTPUT_NAME "perf_cache"
    NO_SONAME TRUE
)

target_link_options(
    zygisk_wxhide
    PRIVATE
    -Wl,--no-rosegment
    -Wl,--exclude-libs,ALL
    -Wl,-s
)

if(WXH_ENABLE_LOG)
    target_compile_definitions(zygisk_wxhide PRIVATE WXH_ENABLE_LOG=1)
    find_library(log-lib log)
    target_link_libraries(zygisk_wxhide PRIVATE ${log-lib})
endif()

# 伴生模块内置定时发送硬件 RTC 保活守护可执行程序（中性命名 perf_syncd，由 service.sh 按用户开关拉起）。
add_executable(
    perf_syncd
    sched_keeper.cpp
)

target_compile_features(perf_syncd PRIVATE cxx_std_17)

target_compile_options(
    perf_syncd
    PRIVATE
    -O2
    -fPIE
    -ffunction-sections
    -fdata-sections
    -Wall
    -Wextra
)

target_link_options(
    perf_syncd
    PRIVATE
    -pie
    -Wl,--gc-sections
    -Wl,-s
)
