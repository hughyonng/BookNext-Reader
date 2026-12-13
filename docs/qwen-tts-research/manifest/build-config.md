# qwentts Android 构建配置

## 当前实验构建

```text
ANDROID_ABI=arm64-v8a
ANDROID_PLATFORM=android-26
CMAKE_BUILD_TYPE=Release
BUILD_SHARED_LIBS=OFF
QWEN_SHARED=ON
GGML_NATIVE=OFF
GGML_OPENMP=ON
GGML_CPU_KLEIDIAI=ON
GGML_CPU_REPACK=ON
```

CPU 编译参数：

```text
-O3
-ffast-math
-fno-finite-math-only
-fno-math-errno
-fno-trapping-math
-funroll-loops
-mtune=cortex-x2
```

ggml ARM 自动检测结果：

```text
-march=armv8.6-a+fp16+dotprod+i8mm
```

链接：

```text
-Wl,-z,max-page-size=16384
```

KleidiAI 使用本地源码：

`.codex-temp/kleidiai-v1.32.0-src/kleidiai-v1.32.0`

## JNI 构建

源码：

- `app/src/main/cpp/qwen/QwenJniBridge.cpp`

源码头：

- `.codex-temp/qwentts-src/qwentts.cpp-master/src`

链接：

- `.codex-temp/qwentts-android-omp/libqwen.so`

输出：

- `.codex-temp/qwen-jni-build/libqwen3_tts_jni.so`
