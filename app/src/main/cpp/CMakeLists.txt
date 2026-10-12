cmake_minimum_required(VERSION 3.22)
project(diapason_native CXX)

set(RUBBERBAND_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/rubberband)

add_library(diapason_native SHARED
    rubberband_jni.cpp
    ${RUBBERBAND_DIR}/single/RubberBandSingle.cpp
)

target_include_directories(diapason_native PRIVATE ${RUBBERBAND_DIR})

# Audio DSP code: always optimise, even in debug builds, so slow-down works in real time.
target_compile_options(diapason_native PRIVATE -O3 -ffast-math -Wno-unused-parameter -Wno-unused-variable)

find_library(log-lib log)
target_link_libraries(diapason_native ${log-lib})
