# 源码补丁与快照

## BookNext

`booknext-qwen-working-tree.patch`

包含当前分支未提交的 Qwen 相关源码差异。

不包含二进制 patch；二进制哈希见 `../manifest/binaries.md`。

## qwentts.cpp

`.codex-temp/qwentts-src/qwentts.cpp-master` 不是独立 Git 仓库，因此无法从该目录直接导出干净补丁。

当前改动文件的完整快照保存在：

`qwentts-max-seq-len-files/`

主要改动：

- ABI 6 -> 7
- `qt_init_params.max_seq_len`
- 默认 4096
- `pipeline_tts_load()` 接收并应用 `max_seq_len`
- Talker KV Cache 不再固定写死 4096

恢复源码时，将快照中的四个文件覆盖回原 qwentts 源码：

- `src/qwen.h`
- `src/qwen.cpp`
- `src/pipeline-tts.h`
- `src/pipeline-tts.cpp`

然后重新构建 `libqwen.so` 和 JNI。
