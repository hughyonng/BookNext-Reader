# 基准确认

本目录保存两类内容：

1. `qwen3_tts_baseline_sweep.txt`、`qwen3_tts_benchmark.txt`：从真机应用私有目录原样取出。
2. `benchmark-results.csv`：把各阶段关键结果统一成一张表，便于以后比较。

结果阅读规则：

- 长篇听书看 **聚合 RTF**，不是“单请求 RTF”。
- 聚合 RTF = 所有并发请求的总墙钟时间 / 所有请求生成的音频总时长。
- `load_rss_anon_kb` 是模型加载后匿名内存。
- `peak_rss_anon_kb` 是生成过程中采样到的匿名内存峰值。
- `RssFile` 主要包含 mmap 模型文件和动态库，不等同于匿名堆。

尚未执行的测试：

- `Qwen3Tts06bCompileBenchmarkTest.realisticChunkBatchThroughput`
- 10 分钟连续合成热压力
- 整场 AudioTrack underrun 统计
- 批量参数接入实际阅读 UI 后的端到端测试
