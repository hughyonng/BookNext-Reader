cmake_minimum_required(VERSION 3.22.1)
project(booknext_qwen_jni CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

if(NOT DEFINED QWEN_LIB)
    message(FATAL_ERROR "QWEN_LIB must point to the optimized libqwen.so")
endif()
if(NOT DEFINED QWEN_SOURCE_DIR)
    message(FATAL_ERROR "QWEN_SOURCE_DIR must point to qwentts.cpp")
endif()

add_library(qwen3_tts_jni SHARED QwenJniBridge.cpp)
target_include_directories(
    qwen3_tts_jni
    PRIVATE
    "${QWEN_SOURCE_DIR}/src")
target_link_libraries(
    qwen3_tts_jni
    PRIVATE
    "${QWEN_LIB}"
    log
    android)
target_compile_options(
    qwen3_tts_jni
    PRIVATE
    -O3
    -fvisibility=hidden)
target_link_options(
    qwen3_tts_jni
    PRIVATE
    -Wl,--gc-sections
    -Wl,-z,max-page-size=16384)
