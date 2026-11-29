cmake_minimum_required(VERSION 3.18)
project(ai2whisper CXX)

# WHISPER_DIR задаётся из CI: путь к исходникам whisper.cpp (клонируется в workflow).
if(NOT DEFINED WHISPER_DIR)
    set(WHISPER_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../whisper.cpp")
endif()

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)

add_subdirectory(${WHISPER_DIR} ${CMAKE_BINARY_DIR}/whisper.cpp)

add_library(ai2whisper SHARED whisper_jni.cpp)
target_compile_features(ai2whisper PRIVATE cxx_std_17)
target_link_libraries(ai2whisper PRIVATE whisper)
