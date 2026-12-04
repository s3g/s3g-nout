cmake_minimum_required(VERSION 3.22.1)

project(nout_native LANGUAGES C CXX)

if(NOT ANDROID)
    message(FATAL_ERROR "NOUT native audio is currently built only with the Android NDK")
endif()

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# NOUT requests float stereo directly from AAudio on Thor, so Oboe's optional
# flowgraph converters are not part of the real-time binary.
set(OBOE_DISABLE_CONVERSION ON CACHE BOOL "" FORCE)
add_subdirectory(third_party/oboe EXCLUDE_FROM_ALL)

add_library(nout_native SHARED
    native/nout_dsp.cpp
    native/nout_engine.cpp
    native/nout_layers.cpp
    native/nout_native.cpp
    native/nout_oboe_output.cpp
    native/nout_output_bus.cpp
    native/nout_reference.cpp
    native/nout_sample_analysis.cpp
)

target_include_directories(nout_native PRIVATE native)
target_compile_options(nout_native PRIVATE
    -Wall
    -Wextra
    -Wpedantic
    -Werror
    -ffp-contract=off
)
target_link_libraries(nout_native PRIVATE oboe android log)
target_link_options(nout_native PRIVATE "-Wl,-z,max-page-size=16384")

