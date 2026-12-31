cmake_minimum_required(VERSION 3.22.1)
project("oboeengine" C CXX)

# Oboe 1.11.2 prebuilt (extracted from com.google.oboe:oboe:1.11.2 AAR, Apache-2.0)
add_library(oboe SHARED IMPORTED)
set_target_properties(oboe PROPERTIES
    IMPORTED_LOCATION "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/liboboe.so")

add_library(oboeengine SHARED oboe_engine.cpp)
target_include_directories(oboeengine PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/oboe/include")

target_link_libraries(oboeengine
    oboe
    android
    log)

# dr_flac (public domain / MIT-0) direct FLAC decoder for bit-exact high-resolution USB output.
add_library(flacdirect SHARED flacdirect.c)
# Strip build-host paths from assertions and native source locations.
target_compile_options(flacdirect PRIVATE "-ffile-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}=chengyin/native")
target_link_libraries(flacdirect log)

# Per-ABI static archives produced from the pinned offline source with tools/prepare_lossless.sh.
set(LOSSLESS "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.lossless/${ANDROID_ABI}")
if(EXISTS "${LOSSLESS}/config_components.h")
    add_library(cylossless SHARED lossless.c)
    target_include_directories(cylossless PRIVATE "${LOSSLESS}/include")
    target_link_libraries(cylossless PRIVATE
        "${LOSSLESS}/lib/libavformat.a" "${LOSSLESS}/lib/libavcodec.a"
        "${LOSSLESS}/lib/libavutil.a" z m atomic)
    target_link_options(cylossless PRIVATE "-Wl,--exclude-libs,ALL")
elseif(CHENGYIN_REQUIRE_CODECS)
    message(FATAL_ERROR "Run tools/prepare_lossless.sh for ${ANDROID_ABI} before building the lossless QA variant")
else()
    message(STATUS "Building without the optional ALAC/APE/WavPack/DST decoder")
endif()

# Build the pinned upstream decoder only. No network, encoder tools or tests.
set(WV_PATH "usbdac-0.2.6/native/wavpack/vendor/wavpack-5.9.0.tar.xz")
set(WV_DIR "${CMAKE_CURRENT_BINARY_DIR}/wv")
set(WV_BUNDLE "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/usbdac-0.2.6-source.tar.gz")
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${WV_BUNDLE}")
file(ARCHIVE_EXTRACT INPUT "${WV_BUNDLE}" DESTINATION "${WV_DIR}" PATTERNS "${WV_PATH}")
file(SHA256 "${WV_DIR}/${WV_PATH}" WV_HASH)
if(NOT WV_HASH STREQUAL "b5291bc4e6d69ebbd3da3800c5bf4a70f19bb92679b23e09b3b612c1e648d1ff")
    message(FATAL_ERROR "Unexpected bundled WavPack archive")
endif()
file(ARCHIVE_EXTRACT INPUT "${WV_DIR}/${WV_PATH}" DESTINATION "${WV_DIR}")
set(WAVPACK_BUILD_PROGRAMS OFF CACHE BOOL "" FORCE)
set(WAVPACK_ENABLE_THREADS OFF CACHE BOOL "" FORCE)
set(WAVPACK_ENABLE_ASM OFF CACHE BOOL "" FORCE)
set(WAVPACK_ENABLE_LEGACY OFF CACHE BOOL "" FORCE)
set(WAVPACK_ENABLE_DSD OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(WV_SOURCE "${WV_DIR}/wavpack-5.9.0")
add_subdirectory("${WV_SOURCE}" "${WV_DIR}/obj" EXCLUDE_FROM_ALL)
add_library(cywv SHARED wavpack_direct.c)
target_include_directories(cywv PRIVATE "${WV_SOURCE}/include")
target_link_libraries(cywv PRIVATE wavpack m)
target_link_options(cywv PRIVATE "-Wl,--exclude-libs,ALL")

# UI only. No audio target or shared compiler option depends on this bridge.
add_library(cyreadings SHARED library_readings.c)
target_link_libraries(cyreadings PRIVATE icu)
