# 当前原生二进制

路径均相对于：

`app/src/main/jniLibs/arm64-v8a/`

| 文件 | 大小 | SHA-256 |
|---|---:|---|
| `libqwen.so` | 18,005,472 B | `59B2DAF65829BEBB4545AE299CA9831A64C7F56C75B36FB4A81417BC272755BD` |
| `libqwen3_tts_jni.so` | 477,760 B | `57B1E27C3F3C1DE0AFA89E743B4D66AD4EAD79F3E641B1BFB887BDB762925B48` |
| `libggml-cpu.so` | 717,320 B | `8126AA1359681162D9243BF99307DE410DEAF707494FCEF5DD4B9523EAFCD26F` |
| `libomp.so` | 1,229,304 B | `DA75DCBE6026A3E08D01BFE86860159432051B329A84DEB5EE042CE9B8E1A302` |

当前 `libqwen.so` 已包含本轮实验的：

- ABI 7
- `max_seq_len`
- `max_batch`

但 JNI 默认仍为：

- `maxBatch=1`
- `maxSeqLen=4096`

实验构建产物：

- `.codex-temp/qwentts-android-omp/libqwen.so`
- `.codex-temp/qwentts-android-omp-norepack-build/`（如仍存在）
- `.codex-temp/qwen-jni-build/libqwen3_tts_jni.so`
