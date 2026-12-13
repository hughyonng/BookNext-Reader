# Qwen3-TTS 离线听书研究归档

最后更新：2026-12-13（Asia/Shanghai）

## 一、当前结论

Qwen3-TTS 的音质不是当前问题。研究目标一直是：

- 连续长篇听书的实时性
- 首音延迟
- 峰值内存
- 连续播放、暂停、取消和热降频稳定性

截至本归档，结论是：

1. 原生流式回调有效。0.6B Q8 的首块约在 **0.426 秒**到达，但整句仍要生成十几秒，聚合 RTF 约 **2.29**。
2. Repack 对速度帮助很小，也没有降低实测内存，已经判定没有继续价值。
3. 0.6B Q4 比 Q8 略快、略省内存，但仍远慢于实时：RTF 约 **2.24**，加载后匿名内存约 **2.16 GB**。
4. 真正的多路批量融合确实生效，但短句场景 4 路只把聚合 RTF 降到约 **2.05**，峰值匿名内存升到约 **3.12 GB**。瓶颈主要落在 DAC 声码器解码，而不是 Talker 矩阵乘。
5. LightRead 的离线体验不是单靠 Qwen Q4 模型，而是“专用 `libqtts.so` + 多流共享权重 + 手写声码器 + 语义切块 + 预取/重新缓冲”共同完成。其代码为 AGPL-3.0，不能复制进当前项目；这些架构可以独立重写。
6. 用户已决定暂不继续多流和真实长块测试，当前维持现状，不再把该方案接入长篇听书默认链路。

## 二、设备与构建环境

- 设备：OPPO CPH2415
- SoC：Qualcomm SM8475 / 骁龙 8+ Gen 1
- 系统：Android 15
- ABI：arm64-v8a
- CPU 拓扑：
  - CPU 0-3：Cortex-A510
  - CPU 4-6：Cortex-A710
  - CPU 7：Cortex-X2
- CPU 关键特性：`fphp asimdhp asimddp i8mm`
- 真机序列号：`bdc9f62`
- 当前安装测试包：`3.0.451`
- NDK：`27.2.12479018`
- CMake：`3.22.1`
- 编译目标：`armv8.6-a+fp16+dotprod+i8mm`
- ggml：OpenMP + KleidiAI + Repack 实验开关

## 三、模型与体积

| 模型 | 文件 | 大小 |
|---|---|---:|
| 0.6B Q8 | Talker Q8_0 | 968,588,544 B |
| 0.6B Q8 | Tokenizer Q8_0 | 291,150,624 B |
| 1.7B Q4 | Talker Q4_K_M | 1,182,631,296 B |
| 1.7B Q4 | Tokenizer Q8_0 | 291,150,624 B |
| 0.6B Q4 实验 | Talker Q4_K_M | 604,878,080 B |
| 0.6B Q4 实验 | Tokenizer Q4_K_M | 254,974,752 B |
| LightRead 0.6B | Base Q4_K_M + mmproj Q8_0 | 约 762,152,800 B |
| LightRead | `libqtts.so` | 6,288,576 B |

完整的 SHA-256 与来源见 [manifest/models.md](manifest/models.md)。

## 四、结果摘要

### 1. 早期线程扫描

固定文本：

`第1024章，他打开手机里的 BookNext，听见窗外的雨已经停了。`

| 线程数 | RTF | 峰值 RssAnon |
|---:|---:|---:|
| 1 | 4.98 | 2.57 GB |
| 2 | 3.55 | 2.91 GB |
| 3 | 2.85 | 2.94 GB |
| 4 | 2.53 | 2.94 GB |

结论：6 线程会跨到小核，4 个大核是当前设备的安全上限。

### 2. 优化后的单路结果

- 0.6B Q8：RTF 约 **2.38-2.49**
- 1.7B Q4：RTF 约 **2.61-2.64**
- 0.6B Q4 实验：RTF 约 **2.24**

Q4 只改善约 7%-8%，没有改变“合成速度不到播放速度一半”的性质。

### 3. 原生流式

0.6B Q8：

- 首块：**0.426 秒**
- 15 个音频块
- 音频：7.92 秒
- 总生成：18.17 秒
- RTF：**2.294**
- 加载后匿名内存：约 **2.24 GB**
- 峰值匿名内存：约 **2.32 GB**
- 取消在首块后立即生效，取消后可正常恢复下一句

0.6B Q4：

- 首块：**0.555 秒**
- 音频：9.36 秒
- 总生成：20.97 秒
- RTF：**2.240**
- 加载后匿名内存：约 **2.16 GB**
- 峰值匿名内存：约 **2.19 GB**

### 4. Repack A/B

同源、同编译布局对照：

| Repack | 流式 RTF | 缓冲式 RTF | 加载后 RssAnon | 峰值 RssAnon |
|---|---:|---:|---:|---:|
| OFF | 2.320 | 2.400 | 约 2.44 GB | 约 2.48 GB |
| ON | 2.424 | 2.412 | 约 2.45 GB | 约 2.47 GB |

结论：Repack 没有内存收益，速度差异也落在波动范围，不再继续。

### 5. 真正多路批量

短句，每句约 20-30 个汉字，`maxAudioTokens=256`：

| 配置 | 请求数 | 总音频 | 总耗时 | 聚合 RTF | 加载后 RssAnon | 峰值 RssAnon |
|---|---:|---:|---:|---:|---:|---:|
| 2 × 1024 | 2 | 12.64 s | 26.54 s | 2.099 | 约 2.00 GB | 约 2.53 GB |
| 4 × 1024 | 4 | 20.64 s | 42.21 s | **2.045** | 约 2.48 GB | 约 **3.12 GB** |
| 4 × 1536 | 4 | 21.76 s | 45.73 s | 2.101 | 约 2.95 GB | 约 **4.21 GB** |

关键日志显示：

- Talker 批量确实在同一 worker 内跨 slot 执行。
- Code Predictor 也进入了批量路径。
- DAC CodecDecode 仍然消耗最大的一块时间。
- 4 路并没有让聚合吞吐接近 4 倍，只从约 2.3 改善到约 2.05。

因此“只把 `max_batch` 开到 4”不足以解决长听书问题。

### 6. 尚未执行的测试

已新增但没有运行的测试：

`Qwen3Tts06bCompileBenchmarkTest.realisticChunkBatchThroughput`

它会测试：

- 1 × 4096
- 2 × 1024
- 4 × 1024
- 4 × 512

输入块为约 70-110 个汉字，更接近真实听书块。用户决定停止研究后没有继续执行。

## 五、根因判断

### 1. KV Cache

默认 Talker KV 为 4096 位置：

- 单路 4096：约 896 MB
- 4 路 1024：合计约 896 MB
- 4 路 1536：合计约 1.34 GB

缩短上下文可以控制批量内存，但不能单独解决速度。

### 2. 声码器

在 4 × 1024 的短句测试中，每个 slot 的 Talker Decode 约 4 秒、Code Predictor 约 5-6 秒，但 CodecDecode 约 31 秒。声码器已经成为主要瓶颈。

LightRead 的主要性能收益来自它为 Code Predictor 和 DAC 声码器写的专用 NEON/FP16 路径，以及对多条句子流的统一调度。仅使用上游 ggml 图路径无法达到同样效果。

### 3. 实时性边界

RTF 大于 1 时，合成慢于播放。当前 RTF 仍在 2 以上，因此：

- 不能靠 1-2 秒的小缓冲解决
- 只能提前生成较长音频并重新缓冲
- 长段连续播放会持续追平缓冲区
- 热降频后会进一步恶化

## 六、LightRead 参考结论

LightRead 手机端实际使用：

- Qwen3-TTS 0.6B Base Q4_K_M
- mmproj Q8_0
- 专用 `libqtts.so`
- 最多 4 或 8 条句子流
- 共享权重读取
- 手写 NEON/FP16 Code Predictor 和声码器
- 首块约 60 字，后续按 1.3 倍扩大，至少 4 句
- 播空后先缓冲 10 秒，再次播空提高到 30/90/120 秒
- 只向有点积/FP16、4 个大核和至少 6 GB 内存的手机开放

K30 Pro 实测约 1.5-1.7 倍实时速度，发热后约 1.3 倍，峰值约 2.26 GB。

LightRead 仓库为 AGPL-3.0。可以独立实现相同架构，不复制其源码、补丁或 `libqtts.so`。

更多引用位置见 [manifest/lightread-reference.md](manifest/lightread-reference.md)。

## 七、当前工作区状态

- 分支：`codex/qwen-streaming-memory`
- HEAD：`affbc2d2882cc8a6aa70912b85622c8a7f901712`
- 安装包：`BookNext 3.0.451 Debug`
- 尚未提交：
  - 原生流式 JNI
  - `TtsController` 的 Qwen 流式播放
  - `QwenEngine` 的 `maxBatch` / `maxSeqLen` 实验接口
  - 批量、Q4、流式和取消基准测试
  - 带 `max_seq_len` 支持的 ABI 7 `libqwen.so`

默认值仍然是 `maxBatch=1`、`maxSeqLen=4096`，批量参数尚未接入实际阅读链路。

完整源码差异见：

- `patches/booknext-qwen-working-tree.patch`
- `patches/qwentts-max-seq-len-files/`

## 八、以后如何继续

### 路线 A：继续批量研究

1. 先运行尚未执行的 `realisticChunkBatchThroughput`。
2. 如果 4 路真实块聚合 RTF 仍大于 1.2，停止批量路线。
3. 如果接近 1.0，再决定是否把 `maxBatch=2/4` 接入 `TtsController`。
4. 接入后必须补 10 分钟热压力测试和音频 underrun 统计。

### 路线 B：声码器专项

优先分析 CodecDecode 的时间和内存访问，而不是继续改 Talker 矩阵乘。

可选方向：

- DAC causal conv 的直接卷积/隐式 GEMM
- F16/NEON 向量化
- 多路声码器共享输入调度
- 避免 im2col 临时缓冲

这些应以 Apache/MIT 上游代码或独立实现为来源，不复制 LightRead 的 AGPL 补丁。

### 路线 C：LightRead 式完整流程

需要自己实现：

1. 语义切块：首块短，后续块逐步放大。
2. 2-4 路顺序队列和预取。
3. 10 秒起步的重新缓冲状态机。
4. 整场复用 AudioTrack，而不是逐句创建。
5. 前台服务、锁屏、热降频和设备门槛。
6. 可选磁盘缓存。

即使流程完全复刻，如果不优化声码器，当前引擎速度仍可能不够。

## 九、构建与测试命令

```powershell
. 'G:\code\android-build\env.ps1'

& 'G:\code\BookNext Reader\gradlew.bat' `
  :app:assembleDebug `
  :app:assembleDebugAndroidTest `
  -PversionCode=451 `
  --no-daemon
```

```powershell
& 'G:\code\android-build\android-sdk\platform-tools\adb.exe' `
  -s bdc9f62 shell am instrument -w -r `
  -e class 'com.booknext.app.voice.Qwen3Tts06bCompileBenchmarkTest#batchConfigurationsMeasureAggregateThroughput' `
  com.booknext.app.test/androidx.test.runner.AndroidJUnitRunner
```

## 十、归档内容

- `benchmarks/`：设备持久化基准和汇总 CSV
- `logs/`：流式、Q4、Repack、批量关键日志
- `tests/`：Qwen 相关 instrumentation/JVM 测试快照
- `media/`：试听 WAV、界面截图
- `patches/`：当前工作区和 qwentts 源码改动快照
- `manifest/`：设备、模型、二进制、构建配置和参考项目

说明：Android logcat 是环形缓冲区，部分早期完整原始日志已经被后续测试覆盖。能持久化的设备结果文件已原样收入；关键 logcat 行按当时工具输出重建归档。
