cmake_minimum_required(VERSION 3.22.1)
project(spectralog_fft C)

set(PFFFT_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../vendor/pffft")

add_library(spectralog_fft SHARED
    pffft_jni.c
    spectrum_bands.c
    "${PFFFT_ROOT}/src/pffft.c"
    "${PFFFT_ROOT}/src/pffft_common.c"
)

target_include_directories(spectralog_fft PRIVATE
    "${PFFFT_ROOT}/include/pffft"
    "${PFFFT_ROOT}/src"
)

target_link_libraries(spectralog_fft log m)

# Keep the scalar band kernel's float recurrence unfused (multiply and add
# rounded separately) so it matches the Kotlin reference's IEEE float order.
set_source_files_properties(spectrum_bands.c PROPERTIES
    COMPILE_FLAGS "-ffp-contract=off"
)

set_target_properties(spectralog_fft PROPERTIES
    C_STANDARD 11
    C_STANDARD_REQUIRED ON
)
