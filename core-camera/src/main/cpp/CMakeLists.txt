cmake_minimum_required(VERSION 3.22.1)
project(openfilm_hdrplus LANGUAGES CXX)

add_library(openfilm_hdrplus SHARED
    hdrplus_core.cpp
    jni_bridge.cpp
)

target_compile_features(openfilm_hdrplus PRIVATE cxx_std_20)
target_compile_options(openfilm_hdrplus PRIVATE
    -O3
    -ffast-math
    -fno-exceptions
    -fno-rtti
    -Wall
    -Wextra
)

# Enforce 16 KB ELF page alignment on 64-bit ABIs for Android 15-17 (SDK 35-37) compliance
if(ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "x86_64")
    target_link_options(openfilm_hdrplus PRIVATE
        "-Wl,-z,max-page-size=16384"
    )
endif()

find_library(log-lib log)
target_link_libraries(openfilm_hdrplus PRIVATE ${log-lib})
