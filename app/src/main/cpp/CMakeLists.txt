if(ANDROID_ABI STREQUAL "arm64-v8a")
    # 打开点积（dotprod）、8 位整数矩阵乘（i8mm）和半精度（fp16）指令：Q4_K / Q8_0 的矩阵运算快很多，
    # 用户的骁龙 8 Gen 1 / 8 Gen 2 都有。没有这些指令的老手机，App 在加载本库前先查 /proc/cpuinfo
    # （见 LlamaNative.kt 的 REQUIRED_ARM），只提示不支持，不会闪退。
    # 没用 llama.cpp 的「运行时按 CPU 选内核」（GGML_CPU_ALL_VARIANTS）：它要配合 GGML_BACKEND_DL 动态加载多个 .so，
    # 在安卓上打包和加载更复杂，安装包也更大；这里一个固定的 .so 更稳。
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+i8mm+fp16" CACHE STRING "" FORCE)
endif()# 离线翻译的原生库 libbnmt.so：把 llama.cpp（主线正式版，版本见 .github/llama-cpp.ref）静态编进来，外面包一层很薄的 JNI。
# llama.cpp 源码不进仓库：GitHub Actions 按固定提交拉取，路径通过 -DLLAMA_DIR=... 传进来（见 app/build.gradle.kts）。
cmake_minimum_required(VERSION 3.22.1)
project(bnmt C CXX)

if(NOT DEFINED LLAMA_DIR OR NOT EXISTS "${LLAMA_DIR}/CMakeLists.txt")
    message(FATAL_ERROR "找不到 llama.cpp 源码：LLAMA_DIR=${LLAMA_DIR}")
endif()

# 测试版也按 Release 优化编：不优化的 llama.cpp 慢十几倍，虚拟手机和真机都没法用
set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# 只要库本身：关掉测试、示例、工具、服务端、网络和不需要的后端
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_UI OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_MTMD OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(LLAMA_CONNECT OFF CACHE BOOL "" FORCE)
set(LLAMA_LLGUIDANCE OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
set(GGML_OPENCL OFF CACHE BOOL "" FORCE)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    # 打开点积和半精度指令：Q4_K / Q8_0 的矩阵运算快很多（骁龙 8 Gen 2 等近几年的芯片都有）；
    # 没有这些指令的老手机，App 在加载本库前先查 /proc/cpuinfo（见 LlamaNative.kt），只提示不支持，不会闪退。
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
endif()

add_subdirectory("${LLAMA_DIR}" llama-build EXCLUDE_FROM_ALL)

add_library(bnmt SHARED bn_mt.cpp)
target_link_libraries(bnmt PRIVATE llama ggml android log)
target_compile_options(bnmt PRIVATE -O2 -fvisibility=hidden)
# 去掉没用到的符号，减小安装包
target_link_options(bnmt PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
