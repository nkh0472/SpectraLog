cmake_minimum_required(VERSION 3.22.1)
project(spectralog_fft C)

set(PFFFT_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../vendor/pffft")

add_library(spectralog_fft SHARED
    pffft_jni.c
    "${PFFFT_ROOT}/src/pffft.c"
    "${PFFFT_ROOT}/src/pffft_common.c"
)

target_include_directories(spectralog_fft PRIVATE
    "${PFFFT_ROOT}/include/pffft"
    "${PFFFT_ROOT}/src"
)

target_compile_options(spectralog_fft PRIVATE -O3)

target_link_libraries(spectralog_fft log m)

set_target_properties(spectralog_fft PROPERTIES
    C_STANDARD 11
    C_STANDARD_REQUIRED ON
)
