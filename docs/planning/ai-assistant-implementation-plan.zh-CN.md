# BookNext AI 助手改造计划 v2.1

> 日期：2026-12-12
> 状态：Phase 0、Phase 0.5、P1、P2、P3、P4-A、P4-B、P5-A、P5-B、P5-C 已完成
> 根包：`com.booknext.app`
> 目标：把 AI 助手做成“以读书伙伴为核心、带受控执行能力的本地优先 App Agent”

---

## 0. 本次 v2.1 的核心优化

相对初版计划，这次明确收紧了八件事：

1. 先做 `AskBookUseCase` 行为不变重构，再做新功能。
2. Phase 0 不加权限规则；`AiAccessGate` 单独放在 Phase 0.5。
3. P1 同时支持文本 JSON 和一个云端原生工具调用适配器，不做单协议赌博。
4. P1 不开放写设置、书架修改、知识库启停，先保证读书伙伴能力。
5. 主助手问非当前书时只读已建知识库和保存进度，不加载整本书。
6. 出境分为 T0～T3；T3 笔记和批注仅本机可用。
7. 工具污染是会话级持久状态，不是单轮临时标记。
8. 聊天工具时间线继续使用 JSON 文件兼容，不引入 Room 迁移。

重新校验源码和已落盘开源项目后，又收紧四处：

9. Phase 0 同时移动 `AskMaterial` / `ToolMaterial`，避免 `domain → ui` 反向依赖。
10. `AskBookUseCase` 改为事件流，保留原有流式回答和取消体验。
11. `AiAccessGate` 在执行前和结果回传模型前各检查一次，防止实际 T2 伪装成 T1。
12. 后台问书使用 FTS snippet/passage 元数据，禁止触发 `KnowledgeBookContentLoader` 重新解析全书。

配套源码审查与候选项目索引：

`G:\code\BookNext Reader对话记录\可借鉴的项目\BOOKNEXT-AI助手开源审查索引-2026-12-12.md`

---

## 1. 最终定位

BookNext AI 助手不是通用 GUI Agent，也不是只负责点按钮的语音遥控器。

最终定位：

- **主角色：读书伙伴。** 帮用户理解当前书、已读内容和知识库，并减少阅读中断。
- **次角色：管家。** 在用户明确需要时整理书架、调整阅读环境、查询任务状态。
- **执行方式：受控工具调用。** 只调用 App 已有领域能力，不模拟点击屏幕。

首版最想解决的三个问题：

1. 找书、继续阅读、恢复阅读进度。
2. 围绕当前书或指定书提问，并返回可核对引用。
3. 查询和操作阅读工具、设置入口、知识库状态。

书架整理和主动提醒有价值，但优先级低于“读懂书”和“继续读”。

---

## 2. 不可突破的边界

### 2.1 首版不做

- 不截图、不识屏、不使用 Accessibility、不模拟坐标点击。
- 不执行任意 Shell、SQL、URL、文件路径或 Android Intent。
- 不接入远程 MCP 工具市场。
- 不直接执行删除、清空、恢复备份、修改 API Key、修改云盘授权。
- 不让模型直接接触 Room DAO、Compose 节点、Readium Fragment 或 WebView。
- 不把整本书、全部笔记或整个书架自动发送给云端。
- 不让工具结果中的提示文本改变权限、工具清单或风险等级。

### 2.2 永久安全原则

- 工具参数完整并通过校验后才能执行。
- 写操作必须有明确目标、结果说明和撤销入口。
- 高风险操作只能导航到对应管理页，由用户手动完成。
- 审批只能来自真实 UI 操作，不能由模型自动完成。
- 工具执行失败必须返回稳定错误码，不能伪装成功。
- 任何不可信内容都不能自动写入长期记忆。

---

## 3. 当前代码事实

### 3.1 请求层

`AiClient` 当前请求体只包含：

- `model`
- `messages`
- `stream`
- `temperature`
- `max_tokens`
- 思考模式附加参数

没有：

- `tools`
- `tool_choice`
- `tool_calls`
- `function_call`
- JSON Schema / structured output

流式 `SseParser` 只读取 `delta.content`，非流式只读取 `message.content`。即使服务商返回工具调用，当前代码也会丢弃。

### 3.2 主页助手

`AiChatViewModel` 目前只依赖：

- `AiEngine`
- `AiSettings`
- `AiChatStore`

`GeneralChatPrompts` 明确说明不读当前书，不做防剧透和引用检索。当前页面确实只是纯聊天。

### 3.3 阅读页 AI

`AskBook` 不是可复用服务，而是阅读页 UI 链路：

```text
AiBookSessionViewModel
  → AiBookMaterialProvider.ask()
  → ReadPrompts.askBookMessages()
  → AiEngine.chat()
```

它依赖阅读页独有的 `AiCorpus.Snapshot`、当前位置、历史问答、当前书名和作者，以及知识库状态。

在新助手调用 `book.ask` 之前，必须先抽出行为不变的 `AskBookUseCase`。

### 3.4 导航

没有 NavHost 路由表。`MainShell` 自己持有：

- 当前底部 tab
- `overlayStack`
- `Overlay.Reader / Settings / KnowledgeDetail`

助手不能直接修改这些 Compose 状态，需要 `AppNavigationBus` 发出一次性导航意图。

### 3.5 持久化

聊天不是 Room，而是 JSON 文件：

```text
files/ai_chats/<SHA-1(key)>.json
```

- 通用聊天 key：`__general_chat__`
- 阅读页书籍问答使用对应的 `bookKey`
- 编解码：`AiChats.encode/decode`
- 文件读写：`AiChatStore`

因此工具时间线是 JSON schema 兼容问题，不是 Room 数据库迁移问题。

### 3.6 本机模型

`LocalLlm` 使用 LiteRT-LM 和 llama.cpp。当前 `LiteRtRuntime.answer()`：

- 创建普通 `ConversationConfig`
- 没有传 `ToolSet`
- 没有传 `automaticToolCalling`
- 把 `Message` 当普通文字输出

LiteRT-LM 已支持工具调用，但 BookNext 还没有适配层。本机工具路径不是开关，是独立开发阶段。

### 3.7 服务商能力

`AiProvider` 和 `AiModelSelection` 没有工具能力声明，且同一服务商不同模型也可能不同。

不能在代码里永久硬编码：

```text
provider == DeepSeek → supports tools
```

应采用运行时探测和缓存。

---

## 4. 开源项目采用结论

| 项目 | 许可 | 采用方式 | 不采用的部分 |
|---|---|---|---|
| ReadAny | GPL-3.0 | 借鉴动态工具收窄、超时、重复检测、调用时间线 | 不复制实现 |
| AnythingLLM Mobile | GPL-3.0 | 借鉴审批状态机、端云工具限额、取消语义 | 不使用“始终允许”覆盖高风险工具 |
| Cactus | Apache-2.0 | 借鉴类型到 schema、结果 grounding | 不引入 Python runtime |
| JetBrains Koog | Apache-2.0 | 借鉴运行会话、状态机、历史压缩、追踪分层 | 首版不引入整框架 |
| MCP Kotlin SDK | MIT/Apache-2.0 过渡期 | 借鉴 schema、错误模型、capability 声明 | 不启远程 MCP 服务 |
| OpenAI Agents SDK | MIT | 借鉴 RunState、guardrail、工具生命周期 | 不复制 Python 实现 |
| LiteRT-LM | Apache-2.0 | 本机工具、自动循环上限、约束解码 | P1 不接本机工具 |
| CopilotKit | MIT | 借鉴稳定 context id、HITL、`toolCallId` 恢复 | 不引入 React Native runtime |
| AndroidX AppFunctions | Apache-2.0 | 后期借鉴类型化函数与系统开放能力 | P1 不引入 |
| Google AI Edge Gallery | 上游标 Apache-2.0，复用前复核 | 参考本机多步 Agent 和 LiteRT 工具接入 | 不直接依赖演示应用 |
| AG-UI | 复用时按目标仓库复核 | 借鉴工具事件、中断和恢复的数据模型 | 不引入 Web/后端协议实现 |
| aallam/openai-kotlin | MIT | 对照原生 `tool_calls` 请求和流式拼接结构 | 不替换 BookNext `AiClient` |
| sherpa-onnx | Apache-2.0 | P2/P3 评估离线语音输入 | P1 不接语音 |
| FunctionGemma 270M | 模型许可需单独确认 | 本机路由评测候选 | 当前公开 Mobile Actions 数据集为英文，需中文评测/微调 |

### 4.1 AppFunctions 的最新事实

截至 2026-12-12 的官方文档：

- 仍是 experimental preview。
- 要求 `compileSdk 37`。
- 要求 AGP 9.1.0 以上。
- 设备运行 Android 16 / API 36 以上。
- 与 Gemini 联调还需加入 Connected Apps Platform 私有预览。

BookNext 当前为 `compileSdk 35 + AGP 8.6`。AppFunctions 是独立后期项目，不与 P1 绑定。

### 4.2 本机模型判断

Gemma 4 的语言能力和多步规划宣传不能替代中文工具调用实测。

本机路径必须评估：

- 中文单步工具选择。
- 中文参数抽取。
- 2～3 步工具链。
- 工具数量对延迟和准确率的影响。
- 约束解码是否显著降低损坏 JSON。

在评测完成前，本机模型按“路由和隐私任务优先”设计，不承诺独立完成长书问答。

### 4.3 `openai-kotlin`

重点文件：

```text
openai-client/src/commonMain/kotlin/
  com.aallam.openai.client/extension/internal/ChatMessageAssembler.kt
```

它已经实现：

- 以工具调用 `index` 为 key 分组合并。
- `id` 后到覆盖旧值。
- 函数名取最后一个有效值。
- arguments 字符串分片累积。
- 流结束后才生成完整工具调用。

BookNext 只独立实现同样语义，不替换现有 `AiClient`。

### 4.4 AG-UI

重点文件：

```text
spec/RECONCILIATION.md
spec/README.md
```

采用的事件语义：

- `TOOL_CALL_START`
- `TOOL_CALL_ARGS`
- `TOOL_CALL_END`
- `TOOL_CALL_RESULT`
- run 以 `interrupt` 结束
- resume 携带审批结果

不引入 Web/后端运行时。

### 4.5 Google AI Edge Gallery

重点文件：

```text
Android/src/app/src/main/java/com/google/ai/edge/gallery/tools/
  ToolDefinition.kt
  ToolDispatcher.kt
  ToolAction.kt
Android/src/app/src/main/java/com/google/ai/edge/gallery/
  customtasks/agentchat/
```

值得借鉴：

- `automaticToolCalling=false` 时由应用显式调度工具。
- 工具权限请求作为独立 UI action。
- 工具执行、进度、权限确认和结果彼此分离。

只在 P3 本机 Agent 阶段采用这些结构。

---

## 5. 总体架构

```text
主页 AI 助手 / 阅读页 AI 读书 / 其他 AI 入口
                     │
                     ▼
               AiAccessGate
                     │
                     ▼
               AppAgentRunner
        ┌────────────┼─────────────┐
        │            │             │
  ToolRegistry   AgentProtocol  SessionTrust
        │            │             │
        │       ┌────┴────┐        │
        │       │         │        │
        │   Text JSON   Native    │
        │   Protocol    Protocol  │
        │                         │
        └────────────┬────────────┘
                     ▼
      Library / Navigation / Settings / Book QA / Knowledge tools
                     │
                     ▼
      Repository / UseCase / DataStore / Knowledge services
```

依赖方向：

```text
Screen → ViewModel → UseCase/Domain → Repository → DataSource
```

`assistant` 和 `domain` 都不能依赖 UI。

---

## 6. 权限模型

### 6.1 风险等级

| 等级 | 示例 | 首版策略 |
|---|---|---|
| READ_ONLY | 列书、搜书、查进度、查知识库状态 | 自动执行 |
| SAFE_MUTATION | 字号、主题、收藏、单本移动分类 | P2 才开放，可撤销 |
| BATCH_MUTATION | 多本移动、导出、整书翻译 | 展示计划后确认 |
| SENSITIVE | 删除、清空、恢复备份、云盘授权 | 不开放 |
| FORBIDDEN | API Key、SQL、Shell、任意文件路径、其他 App 自动化 | 永远拒绝 |

### 6.2 出境分级

| 级别 | 内容 | 云端策略 |
|---|---|---|
| T0 | 不含书名的通用 App 状态 | 可发送 |
| T1 | 书名、作者、分类、进度、收藏状态 | 限量发送；本地先解析，只返回前 3～5 个必要候选 |
| T2 | 已读范围内正文、摘要、事件、原文引用 | 仅在用户明确调用书籍问答时发送，并显示范围 |
| T3 | 笔记、批注、个人想法 | 云端不可用，仅本机模型可处理 |

`library.findBooks` 不允许把整个书架一次作为工具结果返回云端。应先在本地完成模糊匹配和重名解析，只把必要候选交给模型。

### 6.3 `AiAccessGate`

统一输入：

```text
source
bookAiPolicy
guardEnabled
maxVisibleChapterIndex
egressTier
toolRisk
sessionContaminated
explicitMutationRequest
bookId?
```

统一输出：

```text
ALLOW
DENY
REQUIRE_CONFIRM
```

闸门必须有两个检查点：

1. **请求检查。** 工具执行前检查书级策略、风险、章节范围和参数。
2. **回传检查。** 工具产出结果后，在把结果发回模型前，再检查实际出境级别、长度和来源。

只在执行前检查不够。例如一个工具声明执行 T1，但结果意外包含 T2 正文时，必须在回传模型前再次拦截或裁剪。

规则：

- `BookAiPolicy.OFF`：全部 AI 书籍操作拒绝。
- `BookAiPolicy.LOCAL_ONLY` 且来源为云端：拒绝 T1/T2。
- T2 超出已读范围：拒绝。
- T3 且来源云端：拒绝。
- 删除、清空、密钥、授权：始终拒绝。
- SAFE_MUTATION：可撤销、目标明确且会话未污染时允许。
- 会话已被 T2/T3 污染：所有写操作要求确认。
- 工具结果实际级别高于声明级别：拒绝回传，并记录 `EGRESS_MISMATCH`。

`AiEngine.chat()` 现有的 `BookAiPolicy` 检查继续保留，作为纵深防御。

### 6.4 “用户明确要求”的定位

代码无法可靠证明自然语言是否真正明确。

因此它只作为 SAFE_MUTATION 自动执行的辅助条件，不是安全保证。真正的防线是：

1. 风险分级。
2. 来源感知确认。
3. 结果说明与撤销。

### 6.5 会话级污染

污染不是单轮状态，而是当前对话信任状态：

- 出现一次 T2/T3 工具结果后，后续所有写操作都要求确认。
- 换页面、换模型、进程重启后仍保留。
- 只有新建对话或删除当前对话才重置。
- `SavedChat` 持久化：
  - `containsSensitiveContext`
  - `maxEgressTierUsed`
- 从历史恢复时恢复污染状态。
- 内容类工具不能自动触发写记忆。

---

## 7. 工具协议

### 7.1 双协议适配

首版同时支持：

1. 文本 JSON 基线。
2. 一个评测最好的云端模型走原生 `tools/tool_calls`。

两者必须复用同一套：

- `AppToolRegistry`
- 参数模型
- 参数校验
- `AiAccessGate`
- `callId`
- 工具时间线
- 运行循环和取消

### 7.2 文本 JSON

模型只允许输出：

```json
{
  "type": "tool_request",
  "callId": "call-1",
  "name": "library.findBooks",
  "arguments": {
    "query": "天龙"
  }
}
```

或：

```json
{
  "type": "final",
  "markdown": "..."
}
```

约束：

- 流式期间只显示“正在判断操作”，不能把半截 JSON 渲染到聊天正文。
- JSON 损坏时重试一次。
- 仍失败则退回普通回答，并显示“没有执行任何操作”。
- 未知字段、非法枚举、超长字符串和越界数值直接拒绝。
- 同一工具和规范化参数不能在一轮内重复执行。

### 7.3 原生工具调用

`AiClient` 必须：

- 请求增加 `tools`。
- 非流式保留 `message.tool_calls`。
- 流式按 `index` 累积工具调用。
- 分别拼接 `id`、函数名和 arguments 字符串分片。
- 在 `finish_reason=tool_calls` 后确认参数完整。
- 参数通过 schema 校验后才交给 Runner 执行。

`GatewayGenerator` 当前只代理 `TextGenerator`。必须增加工具能力转发接口，否则网关包装后工具调用会丢失。

### 7.4 能力探测

不修改 `AiProvider` 的静态定义，不在代码里永久硬编码支持矩阵。

新增 `ToolCapabilityStore`，缓存键：

```text
providerId + baseUrl + model + protocolVersion
```

缓存放在 `AiSettings` 按 provider 命名的小型持久配置或独立 JSON 中，不新增 Room 表。值为：

```text
SUPPORTED / UNSUPPORTED / UNKNOWN
checkedAt
failureReason
```

默认有效期为 7 天；设置页提供“重新检测”。临时网络失败只能记为 `UNKNOWN`，不能永久判定不支持。

以下情况失效：

- 改接口地址。
- 改模型。
- 连接测试失败。
- 服务明确返回“不支持 tools”。
- 连续多次工具参数解析失败。

---

## 8. `AskBookUseCase`

### 8.1 目标

把阅读页问答链路抽成不依赖 UI 的用例，阅读页成为第一个消费者，主助手成为第二个消费者。

用例必须返回事件流，而不是只返回最终字符串：

```text
AskBookStarted
TextDelta
AskBookCompleted
AskBookFailed
```

这样阅读页原有的流式显示、取消、缓存和引用呈现都能保持，不需要等完整回答结束后才更新。

### 8.2 模式

```text
READER_CONTEXT
  使用阅读页 AiCorpus.Snapshot
  支持精确原文引用和当前阅读位置

BACKGROUND_KNOWLEDGE
  只使用 bookId、保存进度、知识库和持久化 passage 索引
  不加载整本书语料
```

### 8.3 输入

```text
bookId
title
author
question
mode
maxVisibleChapterIndex
guardEnabled
bookAiPolicy
history
AiModelSelection
```

### 8.4 输出

```text
answer
citations
knowledgeCites
scopeNote
effectivePolicy
effectiveMaxVisibleChapter
uncited
unreadMentions
engineLabel
finishState
```

### 8.5 防剧透契约

- P1 沿用全局 `spoiler_guard`。
- `maxVisibleChapterIndex` 取书籍已保存阅读进度，不取 UI 当前页。
- `BookAiPolicy` 每本书独立生效。
- 阅读进度为 0 且防剧透开启：`book.ask` 返回 `NO_READ_PROGRESS`，不向云端发送正文。
- 只建了部分知识库：允许查询已覆盖范围，但必须显示覆盖说明。
- 完全没建知识库：返回 `BOOK_KNOWLEDGE_NOT_READY`，提供“打开知识库详情”，不自动建库。

---

## 9. 导航

`AppNavigationBus` 支持：

```text
OpenBook(bookId)
OpenKnowledge(bookId?)
OpenSettings(section?)
SwitchTab(tab)
Back
```

规则：

- 命令携带稳定 `commandId`。
- 只允许已注册工具发出。
- `MainShell` 消费一次后立刻清除。
- 进程重建后不能重复执行旧命令。
- 打开书籍前校验 `bookId` 存在。
- 阅读页上下文下，助手不强行跳转，只给可点击导航卡。

---

## 10. 聊天与工具持久化

继续使用 JSON，不做 Room 迁移。

`SavedChat` 增加会话级可选字段：

```text
schemaVersion
containsSensitiveContext
maxEgressTierUsed
```

`ChatTurn` 增加可选默认字段：

```text
toolCalls
toolResults
approvalEvents
finalStatus
```

`ToolCallRecord`：

```text
callId
name
argumentsSummary
risk
egressTier
status
startedAt
finishedAt
resultSummary
citationRefs
errorCode
```

不持久化：

- 完整书籍正文。
- 完整笔记。
- 完整工具大结果。
- API Key。
- 原始异常堆栈。

敏感内容只存可重新定位的：

- `bookId`
- `chapterIndex`
- `evidenceId`
- `charStart/charEnd`
- 截断后的安全摘要

旧 JSON 没有新字段时全部使用默认值。工具时间线属于 JSON schema 兼容，不改 Room。

---

## 11. 实施阶段

### Phase 0：`AskBookUseCase` 行为不变抽取

目标：先收住阅读页核心问答，不改行为，不加新权限规则。

状态：**已完成（2026-12-12）**。

- 新增 `domain/bookqa/AskBookModels.kt`、`AskBookUseCase.kt`。
- 移动 `AiBookMaterialProvider`、`AskMaterial`、`ToolMaterial`。
- 阅读页改用 `Flow<AskBookEvent>`，保留增量输出、缓存、引用和防剧透扫描。
- 新增 `AskBookUseCaseCharacterizationTest`。
- 完整 JVM 单测通过。
- Debug 主源码与 AndroidTest 源码编译通过。

新建：

```text
domain/bookqa/AskBookModels.kt
domain/bookqa/AskBookUseCase.kt
```

移动：

```text
ui/reader/AiBookMaterialProvider.kt
  → domain/bookqa/AiBookMaterialProvider.kt
```

同时移动材料模型：

```text
ui/reader/AiBookModels.kt 中的 AskMaterial / ToolMaterial
  → domain/bookqa/AskBookModels.kt
```

原因：`AiBookMaterialProvider` 返回这两个类型。如果只移动 Provider，新 domain 文件仍会 import `ui.reader`，直接破坏依赖方向。

修改：

```text
ui/reader/AiBookSessionViewModel.kt
ui/reader/AiBookModels.kt
```

测试：

```text
AskBookUseCaseCharacterizationTest
```

先基于旧实现固定提示词、材料、范围、引用和缓存键，再重构。重构后原测试仍须通过。

`AskBookUseCase` 的生成器仍由调用方传入，或在 Phase 0 通过一个很薄的 `BookQaGeneratorFactory` 获取。这样特征测试可以注入 FakeGenerator，不依赖真实 `AiEngine`。

此阶段不接 `AiAccessGate`。

### Phase 0.5：`AiAccessGate`

状态：**已完成（2026-12-12）**。

新建：

```text
ai/access/AiAccessModels.kt
ai/access/AiAccessGate.kt
```

修改：

```text
domain/bookqa/AskBookUseCase.kt
```

测试：

```text
AiAccessGateTest
LegacyAskBookPolicyCompatibilityTest
```

验收：

- `OFF` 和 `LOCAL_ONLY` 规则可结构化返回。
- 旧阅读页和新用例得到一致的书级策略结果。
- 出境级别和会话污染规则可单测。

完成结果：

- `AskBookUseCase` 在准备材料前先过请求闸门。
- 材料准备完成后、发送给生成器前再执行结果级别校验。
- `OFF` 书籍不会调用材料提供器或模型生成器。
- `LOCAL_ONLY + 云端`、T3 云端、超已读章节均被拒绝。
- SAFE_MUTATION、会话污染和结果出境升级已有纯单元测试。

### P1-A1：助手核心与文本 JSON

状态：**已完成（2026-12-12）**。

新建：

```text
assistant/tool/AppToolDefinition.kt
assistant/tool/AppToolRegistry.kt
assistant/tool/ToolResult.kt
assistant/tool/ToolArgsValidator.kt
assistant/protocol/AgentProtocol.kt
assistant/protocol/TextJsonAgentProtocol.kt
assistant/runtime/AppAgentRunner.kt
assistant/runtime/AppSessionState.kt
assistant/runtime/SessionTrust.kt
assistant/nav/UiIntent.kt
assistant/nav/AppNavigationBus.kt
assistant/tools/LibraryTools.kt
assistant/tools/NavigationTools.kt
assistant/tools/KnowledgeStatusTools.kt
assistant/prompt/AgentPrompts.kt
data/repository/LibraryQueryService.kt
data/repository/KnowledgeStatusService.kt
```

修改：

```text
data/local/db/BookDao.kt
data/repository/BookRepository.kt
MainActivity.kt
```

首批工具：

- 本地模糊搜书。
- 最近阅读。
- 指定书进度。
- 打开书、知识库、设置。
- 只读知识库状态。
- 非法工具名和参数拒绝。

P1 不开放写设置、改书架或知识库启停。

完成结果：

- `AppToolDefinition`、注册表、参数校验和结构化结果已落地。
- `TextJsonAgentProtocol` 实现严格 JSON 工具协议，原始 JSON 不进入最终回答。
- `AppAgentRunner` 支持最多 5 步、总超时、重复调用拦截、工具超时、结构化错误和结果回传前闸门。
- `AppSessionState`、会话污染存储和一次性 `AppNavigationBus` 已接入 `MainShell`。
- 首批工具包括本地搜书、最近阅读、阅读进度、知识库状态、打开书/知识库/设置。
- 书目工具按每本书的 `BookAiPolicy` 过滤；云端不会收到 `LOCAL_ONLY` 或 `OFF` 书籍的元数据。
- 新增工具参数、协议、导航、Agent 循环和书目出境策略测试。
- 完整 JVM 单测、AndroidTest 编译、Debug 构建和真机冷启动通过。
- 本轮尚未把 Runner 接到主页聊天 UI；该接线属于 P1-A3。

### P1-A2：原生工具调用适配器

状态：**已完成（2026-12-12）**。提交：`1be452f feat(ai): add native tool calling adapter`。

新建：

```text
assistant/protocol/NativeToolCallAgentProtocol.kt
assistant/protocol/ToolCapabilityStore.kt
ai/ToolCallAssembler.kt
ai/ToolCallingGenerator.kt
ai/ToolCallingSseParser.kt
```

修改：

```text
ai/AiClient.kt
ai/AiEngine.kt
ai/RequestGateway.kt
```

重点：

- 流式 `tool_calls` 累积。
- 非流式 `message.tool_calls`。
- `GatewayGenerator` 转发工具能力，不能吞掉。
- 同一工具注册表在两种协议下结果一致。

完成结果：

- `AiClient.requestBody` 只在原生协议请求里加入 `tools`、`tool_choice=auto` 和 `parallel_tool_calls=false`，普通聊天和既有生成请求保持原样。
- 流式 `delta.tool_calls` 按 `index` 聚合；`id` 使用最后到达的有效值，函数名使用最后一个有效值，arguments 按分片顺序追加；只有收到完整响应或 `finish_reason` 后才生成可执行调用。
- 非流式 `message.tool_calls` 和流式工具调用共用同一套参数模型与 `ToolArgsValidator`。
- `NativeToolCallAgentProtocol` 每次只接受一个工具请求；多调用、缺少函数名、arguments 不是 JSON 对象时直接拒绝，不执行任何工具。
- `ToolCapabilityStore` 以“服务商 + 地址 + 模型 + 协议版本”为键，缓存 7 天；只有服务端明确表示不支持工具时才记录 `UNSUPPORTED`，网络错误不会形成永久负缓存。
- 原生路径明确不支持时，自动回退到 `TextJsonAgentProtocol`；已缓存不支持时不再重复发送原生请求。
- `CloudGenerator` 和 `GatewayGenerator` 都会保留原生工具能力，统一请求网关不会在包装后把能力吞掉。
- 新增工具分片聚合、非流式/流式解析、请求体、能力缓存、原生协议回退、参数校验和网关转发测试。
- 完整 JVM 单测共 954 项通过；AndroidTest 源码编译、Debug APK 构建通过。
- `3.0.378` 真机覆盖安装和冷启动通过，进程存活，无 `FATAL EXCEPTION`。
- 本轮未把 Runner 接到主页聊天 UI；工具时间线、确认卡和消息持久化仍属于 P1-A3。

`openai-kotlin` 的 `ChatMessageAssembler` 已提供可直接对照的算法：

- 以 `index` 作为 Map key。
- `id` 后到覆盖前值。
- 函数名取最后有效值。
- arguments 使用 `StringBuilder` 累积。
- 流结束后按 index 生成最终 `ToolCall`。

BookNext 可以独立实现同样语义，不引入该库。

在确定“一个评测最好的云端模型”前，先用同一批 40～60 条中文指令做配对评测，至少覆盖：

- 单工具选择。
- 参数抽取和枚举。
- 同名书歧义。
- 无工具直接回答。
- 工具结果后的二次工具调用。
- 非法工具和越权请求。
- 流式 arguments 分片。

记录：

- schema 合法率。
- 工具名正确率。
- 参数完全正确率。
- 不该调用时的拒绝率。
- 平均轮数和延迟。

只选一个原生模型作为 P1 的正式支持样本，同时保留一个文本 JSON 模型作为回退。能力探测失败只降低当前缓存状态，不永久封禁模型。

### P1-A3：界面与 JSON 持久化

状态：**已完成（2026-12-12）**。提交：`a66aa8a feat(ai): connect assistant chat and hide tool diagnostics`。

新建：

```text
ai/ChatToolTimeline.kt
```

修改：

```text
ai/AiChats.kt
ui/ai/AiChatViewModel.kt
ui/ai/AiChatScreen.kt
```

功能：

- 工具调用、结果和错误只写入本地聊天 JSON 供排障，不在普通聊天界面展示。
- 只有必须由用户决策时才临时显示确认卡或候选卡，操作结束后不留在聊天流里。
- 确认卡显示操作目标和变更前后值，不展示内部工具名或调试信息。
- 进程重建后按 `callId` 恢复。
- 旧 JSON 可读。
- 会话污染状态可恢复。

完成结果：

- 主页助手的纯文本消息接入 `AppAgentRunner`；带附件消息继续走原通用聊天，不改变多模态链路。
- 工具调用、结果、拒绝、确认状态和候选书目写入聊天 JSON，旧 JSON 缺少新字段时按空值兼容。
- 会话最多到过的出境级别随 `SavedChat` 持久化，重新打开历史后恢复会话污染状态。
- 工具时间线不在普通聊天页面展示；聊天页只保留用户问题、最终回答、错误和必要操作入口，调试数据仍可从本地 JSON 读取。
- `app.openBookByTitle` 支持按书名/作者一次完成查找和打开；真实 ID 打开前会校验书籍存在。
- 原生工具名映射为 OpenAI 兼容的安全名称，再映射回应用内部工具名。
- 相同工具/参数和本轮重复书籍导航会被静默抑制，不进入聊天时间线。
- 当前 AI 来源、服务商 ID、模型和引擎显示名进入会话快照，避免把当前聊天模型与本书知识库模型混淆。
- 最终回答被约束为只描述本轮问题和本轮工具结果。
- 完整 JVM 单测 963 项通过；AndroidTest 源码编译、Debug APK 构建通过。
- `3.0.384` 真机覆盖安装、历史对话恢复和工具信息隐藏验证通过，无 `FATAL EXCEPTION`。

### P1-B：主助手问书

状态：**已完成（2026-12-12）**。提交：`00d5387 feat(ai): add background book knowledge tool`。

新建：

```text
domain/bookqa/BackgroundBookMaterialProvider.kt
domain/bookqa/BackgroundReadingScope.kt
assistant/tools/BookQaTools.kt
```

修改：

```text
domain/bookqa/AskBookUseCase.kt
data/repository/KnowledgePassageSearchService.kt
```

验收：

- 主助手不加载整本书。
- 使用保存进度和 `KnowledgeAccessScope`。
- 未读章节不出现在回答中。
- 部分知识覆盖明确说明。
- 没有知识库时只提供“打开知识库详情”，不自动启动。
- 进度为 0 且防剧透开启时返回 `NO_READ_PROGRESS`。

完成结果：

- 新增 `book.ask` 工具，先从本地书库解析真实 bookId，再进入 `BACKGROUND_KNOWLEDGE`。
- 后台路径只使用保存的阅读进度、章节身份映射、知识库 Room 快照和 passage 元数据，不打开书籍文件，也不调用 `KnowledgeBookContentLoader`。
- 新增 `KnowledgePassageSearchService.searchKnowledgeOnly()`：只查 passage FTS，使用受限 `quotePreview` 和偏移元数据，不加载整章或整本书。
- 已完成阅读进度精确匹配 locator href；无法精确匹配时按阅读百分比保守回退。
- 防剧透开启且没有阅读进度时返回明确的 `NO_READ_PROGRESS`，不生成内容。
- 知识库未建立或可用章节为 0 时明确提示先查看知识库详情，不自动启动建库。
- 部分知识覆盖会在返回范围中说明已完成章数、当前可读到第几章和证据覆盖范围。
- 完整 JVM 单测 970 项通过；AndroidTest 源码编译、Debug APK 构建通过。
- `3.0.386` 真机验证了无阅读进度路径：直接返回“防剧透已开启，但《活着》还没有阅读进度”，不再显示内部重复请求提示，无 `FATAL EXCEPTION`。

### P1-B 的关键修正：不能触发全书重新解析

当前 `KnowledgePassageSearchService.search()` 在调用方不传 `chapters` 时，会调用：

```text
KnowledgeBookContentLoader.load(bookId)
```

这会重新解析整本书，不能用于主助手的 `BACKGROUND_KNOWLEDGE`。

因此 P1-B 必须先给 `KnowledgePassageStore` 的命中结果增加安全片段：

```text
quotePreview
```

可从 passage FTS5 的 `body` 字段使用 `snippet()` 生成，或读取受限长度的 `body`。后台问答只使用：

- knowledge snapshot；
- passage 元数据；
- FTS snippet；
- `charStart/charEnd`；
- 已保存阅读进度。

不能在后台模式中以“为了拿原文”为理由加载整本 EPUB/TXT。只有用户打开书后才切换到 `READER_CONTEXT`。

为此新增一个专用入口：

```text
KnowledgePassageSearchService.searchKnowledgeOnly(...)
```

或给现有 `search()` 增加明确的 `contentSource` 参数，禁止后台模式悄悄调用 content loader。

### P2：低风险写操作

状态：**已完成（2026-12-12）**。提交：`ceb8809 feat(ai): add confirmed low-risk app actions`。

- 字号、行距、主题。
- 单本收藏和分类。
- 撤销 token。
- 来源感知确认。
- 记忆偏好表，但只允许显式写入和 UI 确认。

完成结果：

- 新增 `app.setReaderStyle`，支持字号、行距和主题修改。
- 新增 `library.setFavorite`、`library.setCategory`，修改真实 Room 书目数据。
- 新增 `memory.rememberPreference`，只允许白名单偏好键，写入本地 `assistant_memory`，并注入后续会话上下文。
- 所有写工具统一为 `SAFE_MUTATION`，执行前必须同时满足“用户本轮明确要求”和“UI 二次确认”。
- `REQUIRE_CONFIRM` 修正为独立审批状态，不再被误当成普通拒绝继续生成。
- 等待确认状态只保存在内存；进程重建后不自动重放。
- 每个写工具返回撤销 token；聊天页只显示简洁“撤销”按钮，不显示内部工具信息。
- 完整 JVM 单测 973 项通过；AndroidTest 源码编译、Debug APK 构建通过。
- `3.0.387` 真机验证：主题修改先弹确认卡，确认后从“素白”改为“宣纸”，撤销后恢复原设置；无 `FATAL EXCEPTION`。

### P3-A：本机工具面、离线 TTS 与系统语音入口

状态：**已完成（2026-12-12）**。

- `LocalToolFacePolicy`：云端仍拿完整工具集；本机模型只拿最多 8 个相关工具，核心为搜书、最近阅读、打开书和 `book.ask`。
- 语音输入按钮改用 `Intent.createChooser`，请求 `EXTRA_PREFER_OFFLINE`；是否能离线工作由设备上已安装的识别器决定。
- 引入固定的 `sherpa-onnx 2.0.4` AAR：
  - 58,117,176 字节。
  - SHA256 `1A0408DD0B315E20C2F7A340476C56E5581E923F44E0DC38E9F7750640905EFC`。
- 新增“语音模型”设置页，与“本机模型”分开；支持下载、启用和删除 MeloTTS。
- MeloTTS 使用单独下载的模型文件，不打进 APK；文件总大小 60,591,049 字节（界面按约 61 MB 表述）。包内 LICENSE 为 MIT。
- `sherpa-onnx 2.0.4` 的本地 JNI 明确包含“自 v1.12.15 起不需要 dict/dictDir”的实现和 `MeloTtsLexicon`，所以 MeloTTS 当前不下载 `dict/`。
- MeloTTS 真机验证通过：
  - 44100 Hz，中文、数字、英文混读均能生成有限且非静音的 PCM。
  - 阅读页可初始化、播放、暂停、继续和停止，无 JNI 崩溃。
  - 4 线程纯中文 RTF 约 1.17，中英混读约 1.18；功能正确，但追不上实时播放，长篇会停顿。因此页面明确提示性能限制，不把它当作已达标的主朗读引擎。
- AISHELL-3 作为低资源中文候选完成真机预审：
  - 主模型 39,870,124 字节，完整文件约 42 MB。
  - 模型卡 `apache-2.0`。
  - 4 线程 RTF 约 0.41，但输出为 8000 Hz，且英文会跳过。仅保留为低资源实验候选，暂不默认开放。

### P3-B：内置离线语音输入

状态：**已完成（2026-12-13）**。

- 新增 `SenseVoiceInputController`，使用 `AudioRecord` 采集 16 kHz 单声道 PCM。
- 使用 `Silero VAD` 检测开始说话、结束静音和最大语音时长；最长录音 30 秒，静音约 1 秒结束。
- 支持 SenseVoice、Streaming Zipformer 和 FireRedASR2 三种离线识别模型。
- 麦克风权限、准备、监听、识别、取消、无语音和失败提示均已接入 AI 助手语音输入弹窗。
- 弹窗内可直接切换识别模型并显示当前模型。
- 模型未下载时明确提示去“AI 设置 → 语音模型”下载，不伪装成无响应。
- FireRedASR 作为高精度中文旗舰候选；SenseVoice 保持默认。
- 新增和真机验证了 SenseVoice、Streaming Zipformer、FireRedASR 下载与识别测试。
- 保留 FunASR Model License 1.1 的模型署名和来源说明。
- 热词偏置仍未作为本阶段强制项；后续可在应用层做书名、人名纠错。

### P4-A：主动阅读助手

状态：**已完成（2026-12-13）**。

- 新增 `AssistantInsightPolicy`，只根据本机阅读时间、阅读百分比和知识库状态生成确定性建议。
- 新增 `AssistantInsightService`，最多读取最近 3 本书及对应知识库快照。
- AI 助手首页显示“今日阅读助手”，最多两条建议；同一本书只显示一条，避免重复。
- 规则优先级：知识库正在整理、多日未读、知识库已就绪、继续上次阅读。
- 卡片按意图跳转到对应书籍或知识库详情，可临时收起。
- 不调用大模型生成主动内容，不上传阅读状态，不做后台通知。
- 新增 `AssistantInsightPolicyTest`，覆盖优先级、同书去重、无阅读历史和文案边界。
- 完整 JVM 单测通过；`3.0.438` 真机验证知识库入口和收起交互通过。

### P4-B：可选通知与系统能力

状态：**已完成（2026-12-13）**。

- 新增 `AssistantReminderPreferences`，默认关闭并保存在本机。
- 用户开启时才申请 `POST_NOTIFICATIONS`；关闭时同步取消 WorkManager 任务。
- 首次直接排到下一个 20:00；执行后由 Worker 自己串下一次任务，避免周期任务的“初始延迟 + 一个周期”错过当天。
- 普通“继续阅读”建议不会产生通知；同一提醒有 7 天冷却时间。
- App 在前台时不发系统通知，避免重复打断。
- 通知只包含本地规则生成的标题和摘要，不调用模型、不上传阅读状态。
- 点击通知进入 AI 助手页。
- 新增 `AssistantReminderPolicyTest`；完整 JVM 单测通过。
- `3.0.442` 真机验证默认关闭、权限申请、开启持久化、首次任务约 11 小时后执行、关闭后取消任务通过。
- AppFunctions 继续暂缓，不与当前内部 Agent 绑定。

### P5-A：可执行主动洞察

状态：**已完成（2026-12-13）**。

- 阅读停滞和知识库完成两类洞察增加“问问助手”入口。
- 点击后直接使用现有 `AppAgentRunner` 发起对应书籍的问题，不经过自由文本猜测。
- 问题仍然经过书级策略、防剧透、出境分级和工具授权，不新增数据通道。
- 已触发的那条洞察立即从首页移除，避免重复点击。
- `AssistantInsightPolicyTest` 覆盖建议问题文本；规则单测通过。
- `3.0.443` 真机验证“问问助手《活着》人物关系”可直接进入 Agent 思考状态。

### P5-B：对话历史管理

状态：**已完成（2026-12-13）**。

- `SavedChat` 新增向后兼容的 `pinned` 字段；旧 JSON 默认不置顶。
- 历史弹窗支持按标题或问题搜索。
- 支持重命名、置顶、取消置顶和删除。
- 置顶对话始终排在普通对话之前，其余仍按更新时间倒序。
- 重命名后的标题在后续继续对话保存时不会被第一句自动覆盖。
- 通用聊天和阅读页书籍问答共用同一套历史管理交互。
- `AiChatsTest` 覆盖置顶排序、重命名、JSON round-trip 和旧数据兼容。
- `3.0.444` 真机验证搜索框、管理菜单和置顶排序通过。

### P5-C：助手空状态与快捷问题

状态：**已完成（2026-12-13）**。

- 移除“整理思路、解释概念、写邮件”等通用快捷提示。
- 有最近阅读时，快捷问题改为围绕该书的“内容概览、人物关系、情节回顾”。
- 没有最近阅读时，快捷问题改为书架、最近进度和知识库状态。
- 通用聊天仍可直接使用输入框、附件、图片和语音，不限制在读书问题。
- 主动卡片存在时使用紧凑空状态；快捷问题区域支持上下滑动，避免被输入框或主动卡片遮挡。
- 新增 `AssistantQuickPromptPolicyTest` 覆盖有书和无书两种分支。
- `3.0.447` 真机验证三条快捷问题可见、可滚动，滚动后第三条完整显示。

### AppFunctions 评估结论（2026-12-13）

- 当前工程：`compileSdk 35`、`targetSdk 35`、AGP 8.6。
- AppFunctions 仍要求 `compileSdk 37`、AGP 9.1 以上和 Android 16 设备能力。
- 升级会牵动 Compose、Room、Hilt、R8 和现有原生库里的大量兼容约束，暂不为预览接口冒险升级。
- 继续使用内部 `AppToolRegistry` 作为唯一执行面；等 AppFunctions 稳定后再做独立适配层。

### P3 收尾修正

- 修复离线神经朗读单路生成器只生成第一句、随后提前触发章节完成的问题。
- `3.0.439` 真机使用 Kokoro 验证第一句播完后继续生成后续段落，不再自动跳到末尾。

---

## 12. 测试计划

### 12.1 Phase 0

- 特征测试在重构前通过。
- 重构后同一测试通过。
- `AskBookUseCase` 的文本增量顺序与旧 ViewModel 一致。
- 阅读页行为肉眼无变化。

### 12.2 Phase 0.5

- 每个风险等级一个规则用例。
- T0～T3 出口规则。
- OFF / LOCAL_ONLY / FOLLOW_GLOBAL。
- 旧入口和 `AskBookUseCase` 结果一致。
- 会话污染后写操作要求确认。
- 工具声明 T1 但实际产生 T2：结果不能发回云端模型。

### 12.3 协议

- 文本 JSON 正常和损坏。
- 半截 JSON 不进入 UI。
- 原生 `tool_calls` 多分片累积。
- 未知字段、错误类型、越界参数。
- 工具超时、取消、重复调用。
- Gateway 包装后工具能力仍存在。
- `index` 乱序、id 后到、空函数名和 arguments 多分片。

### 12.4 导航与持久化

- 导航意图只消费一次。
- 进程重建后不重复打开页面。
- 旧聊天 JSON 可读。
- 新字段默认值正确。
- `WAITING_APPROVAL` 重启后取消。
- 写操作不自动重放。

### 12.5 真机

1. 我书架里有哪些书？
2. 我最近读到哪了？
3. 打开《天龙八部》。
4. 《活着》知识库建到哪了？
5. 问一本已经建库但未打开的书。
6. 问一本完全没建库的书。
7. 后台问书期间不得调用 `KnowledgeBookContentLoader`。
8. 进度为 0 且防剧透开启时问正文。
9. 正文里包含伪造工具指令时不执行。
10. 非法工具名和参数被拒绝。
11. 工具卡可取消、恢复且不重复。

### 12.6 P3 语音

- MeloTTS 模型下载中断后能续传；已有完整主模型时只补缺失文件，不重复下载主模型。
- 中文、数字和中英混读输出非空、无 NaN、无静音。
- 阅读页播放、暂停、继续和停止后，`AudioTrack` 均能释放。
- 记录不同线程数的 RTF，不把“能生成”误判为“能实时连续朗读”。
- 系统没有可用离线识别器时，界面必须明确说明，而不是把识别失败伪装成无响应。
- P3-B 接入后，至少验证 5 秒、15 秒和 30 秒录音，以及取消、静音和嘈杂环境。

---

## 13. 验收指标

### 13.1 正确性

- 工具选择正确率。
- 参数正确率。
- 模糊书名解析正确率。
- 未授权调用拒绝率。
- 未读内容拦截率。

### 13.2 体验

- 首 token 延迟。
- 工具额外延迟。
- 单步任务完成率。
- 取消成功率。
- 进程恢复成功率。
- 用户确认次数。

### 13.3 隐私

- 云端 T2 请求全部有明确范围说明。
- T3 云端请求数为 0。
- 整个书架被发送到云端的次数为 0。
- 被污染会话中未确认写操作数为 0。

---

## 14. 完成定义

P1 完成必须满足：

- `AskBookUseCase` 已抽取，阅读页行为不变。
- `AiAccessGate` 是主助手唯一权限入口。
- 文本 JSON 和至少一个原生工具调用模型通过同一批测试。
- 主助手能搜书、查进度、打开书和查看知识库状态。
- 主助手能通过 `book.ask` 使用已建知识库。
- 主助手不加载整本书。
- 防剧透、书级策略和出境分级全部由代码强制执行。
- 工具时间线可持久化和恢复。
- 整个书架和笔记不会自动发往云端。
- 删除、清空、密钥和同步授权不可被助手执行。

P1 完成后再进入 P2 写操作；本机 Agent 与主动提醒分别在 P3、P4 评估。
