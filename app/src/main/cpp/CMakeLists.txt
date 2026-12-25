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
target_link_libraries(flacdirect log)
