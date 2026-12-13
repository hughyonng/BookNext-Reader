# LightRead 参考记录

本地源码快照：

`.codex-temp/LightRead-src/LightRead-main`

许可证：AGPL-3.0

## 手机模型登记

- `src-tauri/src/local_llm/mod.rs:218`
- 模型：Qwen3-TTS 0.6B Base Q4_K_M + mmproj Q8_0
- 引擎：`libqtts.so`

## 引擎调用

- `src-tauri/src/local_llm/qtts.rs`
- `qtts_speak()` 阻塞返回一整段 PCM
- 最多 4/8 条句子流
- 共享一次权重读取

## 切块与缓冲

- `src/services/listenPlan.ts:90`
  - 首块约 60 字
  - 后续按 1.3 倍增长
  - 至少 4 句
- `src/services/listenPlayer.ts:58`
  - 播空后先缓冲 10 秒
  - 再次播空提高到 30/90/120 秒

## Android 引擎构建

- `scripts/build-qtts-android.mjs`
- 固定 llama.cpp 提交加项目补丁
- ARM NEON/FP16/dotprod
- 手写 Code Predictor 和声码器

## 合规边界

可以独立重写相同架构和流程。

不要复制：

- `libqtts.so`
- `qtts-llama-a691b23.patch`
- `listenPlan.ts`
- `listenPlayer.ts`
- `qtts.rs`

除非整个 BookNext 接受 AGPL-3.0 的源码开放义务。
