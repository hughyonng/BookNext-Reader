# 日志目录

- `streaming-2026-12-13.log`
- `q4-streaming-2026-12-13.log`
- `repack-ab-2026-12-13.log`
- `batch-short-2026-12-13.log`
- `qwen.perf.data`：之前保留的 perf 采样文件

由于 Android logcat 是环形缓冲区，早期完整原始日志已被覆盖。上面的关键日志文件来自当时的工具输出，保留了用于决策的字段；设备自己持久化的原始测试文件在 `benchmarks/`。
