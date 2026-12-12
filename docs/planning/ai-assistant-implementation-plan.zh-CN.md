# BookNext AI 助手可实施方案

> 日期：2026-12-12
> 状态：实施计划，未开始修改源码
> 基线：`main@af6f982`，知识库阶段已暂停并发布收尾
> 目标：把主页 AI 助手升级为可读取真实 App 状态、调用受控工具、执行少量安全操作的 Agent，同时保留现有阅读页 AI 读书和知识库能力。

---

## 1. 结论先行

AI 助手值得做，但不能从“多 Agent”“全网工具”“无障碍操作任意 App”开始。

首版只做一个轻量、可审计的 App Agent：

- 能读取书架、最近阅读、指定书进度和知识库状态。
- 能打开书籍、知识库和设置页。
- 能在用户明确要求时修改少量阅读设置。
- 所有工具都有参数校验、风险等级、超时、次数限制和确认。
- 云端模型和本机模型都走同一套文本工具协议。
- 不支持的工具、非法参数和未授权写操作必须拒绝。
- 阅读页 AI 读书继续使用同一套工具服务，但首版不重做其全部 UI。

首版不直接引入 LangGraph、MCP 远程工具、Android Accessibility 或任意 App 自动化。这些项目的设计可以借鉴，但先证明 BookNext 内部工具链稳定。

---

## 2. 当前代码事实

本计划以现源码为准，不沿用旧文档中的估算。

### 2.1 主页助手

- `AiChatViewModel` 当前只依赖：
  - `AiEngine`
  - `AiSettings`
  - `AiChatStore`
- `GeneralChatPrompts` 只有通用系统提示词。
- `send()` 直接把历史问答交给模型流式生成。
- 当前没有工具注册、工具请求、工具结果、审批或 App 状态读取。

### 2.2 消息与持久化

- `ChatMessage` 当前只有：
  - `role`
  - `content`
  - `attachments`
- `ChatTurn` 当前只有：
  - question
  - answer
  - cites
  - engine
  - knowledgeCites
- `AiChats` 没有工具调用状态、审批、错误、取消或变更结果字段。

### 2.3 导航

- `MainShell` 自己持有：
  - 当前 tab
  - `overlayStack`
- 阅读页、知识库、设置均由局部状态切换。
- 助手没有受控入口去打开书籍或页面。

### 2.4 设置

- `ReaderPrefs` 和 `UiPrefs` 已公开可调用的写入方法。
- 阅读字号、行距、主题、深色模式、界面字号等可以直接通过工具映射。
- 不需要让 Agent 操作 Compose UI 控件。

### 2.5 阅读页 AI

- 阅读页已有独立的 `AiBookSessionViewModel`、`AiBookSheet` 和知识库问答。
- 知识库阶段已暂停；本轮不应重新开启知识抽取、向量或融合调优。
- 首版只复用现有阅读上下文和知识库状态，不改变知识库质量策略。

---

## 3. 开源项目复核

### 3.1 ReadAny

仓库：`codedogQBY/ReadAny`

版本：`0ae7b6b`

许可：GPL-3.0

值得借鉴：

- `packages/core/src/ai/agents/reading-agent.ts`
  - 按问题类型动态收窄工具集。
  - 当前选区、当前页、当前章、指定章节、全书搜索使用不同工具优先级。
  - 工具单次超时、总调用次数、重复调用限制。
  - 搜索参数标准化指纹，避免同义重复调用。
  - 工具调用与结果作为流事件返回 UI。
- `packages/core/src/ai/tools/tool-types.ts`
  - 工具定义、参数、超时和执行函数分离。
- `packages/core/src/ai/tools/rag-tools.ts`
  - 检索结果带 token 预算和精确 locator。
- `packages/core/src/ai/tool-call-state.ts`
  - 工具调用状态和错误结果可以恢复到消息时间线。

采用判断：

- 借鉴动态工具集、超时、重复检测、阶段化错误和流事件。
- 不复制 GPL-3.0 实现。
- 不使用 LangGraph。

### 3.2 AnythingLLM Mobile

仓库：`Mintplex-Labs/anythingllm-mobile`

版本：`1fd089b`

许可：GPL-3.0

值得借鉴：

- `src/utils/ToolsManager/index.ts`
  - 原生 function calling 与文本合并两种历史兼容路径。
  - 工具循环、总数上限、最终无工具回答轮。
  - 工具结果回传给模型时裁剪，UI 保留完整结果。
  - 取消信号在每次工具和模型轮前检查。
- `toolApproval.ts`
  - 审批卡、超时、取消、自动审批和“始终允许”。
- `toolLimits.ts`
  - 云端和端侧分别限制暴露工具数量。
- `providerGuards.ts`
  - 按模型能力裁剪工具。
- `toolReranker.ts`
  - 工具过多时按用户问题筛选。

采用判断：

- 借鉴审批状态机、风险操作确认、端云不同工具上限和取消语义。
- 首版不采用“始终允许”覆盖高风险工具。
- 不复制 GPL-3.0 实现。

### 3.3 Cactus

仓库：`cactus-compute/cactus`

版本：`f16bf49`

许可：Apache-2.0

值得借鉴：

- `cactus/agent/tools.py`
  - 根据函数签名和类型生成 JSON 参数 schema。
  - 执行前用强类型适配器校验参数。
  - 文档注释进入工具说明，减少手写 schema 漂移。
- `cactus/agent/grounding.py`
  - 工具结果必须与输入原文有依据，未 grounding 的值要拒绝。

采用判断：

- 借鉴“工具 schema 与执行参数同源”和结果 grounding。
- 首版不引入 Python 或 Cactus runtime。
- 当前 BookNext 是 Kotlin，可独立实现等价机制。

### 3.4 JetBrains Koog

仓库：`JetBrains/koog`

许可：Apache-2.0

值得借鉴：

- `agents/agents-core`
  - `AIAgent`、策略、运行会话、工具注册表。
- `AIAgentTool.kt`
  - 协程工具模型。
- `AIAgentRunSession` 与 `AIAgentStorage`
  - 会话、运行状态和持久化边界。
- `AIAgentState`、`AIAgentGraphStrategy`
  - 状态机和图策略。
- `HistoryCompressionStrategy`
  - 长历史压缩。
- `SafeTool`、`TerminationTool`
  - 工具安全包装和显式终止。
- Feature pipeline
  - LLM、工具、节点和策略事件可作为统一观测流。

采用判断：

- 这是 Kotlin/Android 可行度最高的 Agent 框架参考。
- 首版仍不建议直接引入整框架作为依赖。

原因：

1. 现有 `AiEngine` 是 BookNext 自有抽象，需要统一云模型、本机模型和未支持原生 tool call 的服务商。
2. 首版只需要 4～8 个内部工具，自研一个约 500～800 行的薄运行层更可控。
3. Koog 的会话、策略、feature 和 provider 体系完整，但直接接入会扩大依赖、构建和调试面。
4. 先用薄运行层证明工具选择和用户价值，再决定是否替换为 Koog。

### 3.5 MCP 官方 Kotlin SDK

仓库：`modelcontextprotocol/kotlin-sdk`

版本：`59fa923`

许可：MIT / Apache-2.0 过渡期

值得借鉴：

- 工具 schema。
- Client/server capability 声明。
- 请求、结果、错误和内容类型。
- JSON-RPC 生命周期和会话。

采用判断：

- 首版不接入远程 MCP。
- 可借鉴工具 schema 和错误模型。
- 不把 App 内部工具直接暴露为网络服务，避免权限和攻击面扩大。

### 3.6 OpenAI Agents SDK

仓库：`openai/openai-agents-python`

许可：MIT

值得借鉴：

- Tool planning / tool execution 分离。
- RunState 和 RunItem 生命周期。
- Session persistence。
- 输入、输出和工具级 guardrails。
- Tracing 和失败分类。

采用判断：

- 仅借鉴运行时分层、guardrail 和追踪设计。
- 不复制 Python 实现。

### 3.7 Mobile-Agent

仓库：`X-PLUG/MobileAgent`

许可：MIT

值得借鉴：

- Manager / Executor 分层。
- 任务计划、当前子目标、历史动作和进度状态。
- 连续失败后的错误反馈和重新计划。
- 动作结果与步骤历史可审计。

采用判断：

- 只借鉴任务状态机。
- 首版不启用截图、坐标点击、Accessibility 或任意 App 操作。
- BookNext 内部已有结构化导航和数据接口，直接调用领域服务比 GUI Agent 更安全、稳定、省电。

---

## 4. 开源采用矩阵

| 项目/机制 | 许可 | 首版采用 | 说明 |
|---|---|---|---|
| ReadAny 动态工具收窄 | GPL-3.0 | 借鉴 | 按页面、状态和问题类型暴露最少工具 |
| ReadAny 超时/重复限制/事件时间线 | GPL-3.0 | 借鉴 | 独立 Kotlin 实现 |
| AnythingLLM 审批状态机 | GPL-3.0 | 借鉴 | 确认卡、超时、取消、参数详情 |
| AnythingLLM 工具限额/模型能力裁剪 | GPL-3.0 | 借鉴 | 云端与本机不同工具预算 |
| Cactus 类型生成 schema + grounding | Apache-2.0 | 借鉴 | 独立 Kotlin 实现 |
| Koog 会话/策略/历史压缩 | Apache-2.0 | 暂不引入依赖 | 第二版评估是否采用 |
| MCP Kotlin 工具 schema | MIT/Apache-2.0 | 借鉴 | 不启用远程 MCP |
| OpenAI Agents guardrails/tracing | MIT | 借鉴 | 工具箱输入输出检查 |
| Mobile-Agent 计划状态机 | MIT | 少量借鉴 | 不做 GUI 自动化 |
| Android Accessibility Agent | 混合 | 拒绝首版 | 权限过大、稳定性差 |
| 远程任意工具安装 | 不采用 | 拒绝 | 提示注入和供应链风险 |

---

## 5. 首版架构

### 5.1 分层

```text
主页 AI 助手 / 阅读页 AI 读书 / 知识库助手
                    │
                    ▼
              AppAgentRunner
          ┌─────────┼──────────┐
          │         │          │
     ToolRegistry  Session   Approval
          │         │          │
          └─────────┼──────────┘
                    ▼
       Library / Reader / Settings / Knowledge / Navigation Tools
                    │
                    ▼
 Repository / DataStore / Knowledge services / AppNavigationBus
```

### 5.2 运行边界

- Agent 只使用已注册工具。
- 工具只调用领域服务，不直接访问 Room DAO。
- Agent 不执行 SQL、Shell、文件路径、URL 或 Android Intent。
- 正文、附件和工具结果始终视为不可信数据。
- 所有 UI 导航由 `AppNavigationBus` 执行。
- 知识检索必须走 `KnowledgeAccessScope`。
- 默认不开放删除、清空、密钥、大批量费用或导入导出。

---

## 6. 工具协议

### 6.1 统一文本协议

不依赖所有模型的原生 function calling。

模型每轮只允许输出以下两种响应之一：

```json
{
  "type": "tool_request",
  "callId": "call-1",
  "name": "library.listBooks",
  "arguments": {
    "query": "天龙"
  }
}
```

或最终回答：

```json
{
  "type": "final",
  "markdown": "..."
}
```

实现约束：

- 每轮只接受一个工具请求。
- 每轮最多 4 次工具调用，硬上限可配置但首版不超过 6。
- 同一工具和规范化参数不得重复执行。
- 未知工具、额外字段、非法枚举、超长字符串和越界数值直接拒绝。
- 工具错误作为结构化结果返回模型，不伪装为成功。
- 达到调用上限后，再给模型一轮“无工具最终回答”。
- 工具请求块绝不直接显示为最终回答。

### 6.2 为什么不用纯原生 tool calling

- 不同 OpenAI 兼容服务支持程度不同。
- Ollama、本机 Gemma/Qwen 和部分在线模型可能不支持或格式不同。
- 文本协议可以由单元测试完整覆盖。
- 后续可以为支持原生 function calling 的模型增加适配层，但不改变工具实现。

### 6.3 工具参数 schema

每个工具包含：

```text
name
description
parameters
risk
scope
timeoutMs
requiresCurrentBook
supportsOnDevice
execute(arguments)
```

参数类型首版只支持：

- string
- integer
- number
- boolean
- enum
- string list

不允许任意 JSON、文件路径、URL 或 SQL。

---

## 7. 权限与确认

### 7.1 风险等级

| 等级 | 示例 | 首版策略 |
|---|---|---|
| READ_ONLY | 查书单、查进度、查知识库状态 | 自动执行 |
| SAFE_MUTATION | 改字号、行距、主题 | 用户明确要求时执行，返回结果卡 |
| SENSITIVE | 删除书、清空知识库、修改 API Key | 首版不开放工具 |
| DESTRUCTIVE | 恢复备份、覆盖数据、卸载模型 | 首版不开放工具 |

### 7.2 写操作条件

`SAFE_MUTATION` 必须同时满足：

- 用户当前请求明确表达修改意图。
- 工具参数解析出明确目标值。
- 操作可撤销或容易手动恢复。
- 执行后返回实际变更和撤销入口。

示例：

- 允许：“把阅读字号调到 20。”
- 不允许：模型自行为了“改善阅读”而修改字号。

### 7.3 敏感操作

首版只提供导航，不直接执行：

- 修改 API Key：打开对应设置页。
- 删除书籍：打开书籍管理入口。
- 清空知识库：打开知识库详情。
- 导入/恢复数据：打开备份页面。

---

## 8. App 会话状态

### 8.1 AppSessionState

新增只读状态快照：

```text
surface: HOME / READER / SETTINGS / KNOWLEDGE
currentTab
currentOverlay
currentBookId
currentBookTitle
currentChapterIndex
currentChapterTitle
readingProgress
selectionText
visibleTextExcerpt
spoilerCutChapter
knowledgeBuildStatus
```

### 8.2 发布规则

- `MainShell` 只发布当前 tab 和 overlay。
- Reader 只发布稳定阅读快照。
- 不发布 Compose 节点、WebView、Readium Fragment 或数据库对象。
- 选区正文和可见正文必须有长度上限。
- 没打开书时不返回虚假空章节。

---

## 9. AppNavigationBus

支持命令：

```text
OpenBook(bookId)
OpenKnowledge(bookId?)
OpenSettings(section?)
SwitchTab(tab)
Back
```

约束：

- 命令携带 `commandId`，消费一次后清除。
- 只允许已注册工具发送命令。
- 不改变用户手动导航行为。
- 打开书籍前校验 `bookId` 存在。
- 同一命令不能在 1 秒内重复执行。

---

## 10. 首批工具

### 10.1 只读工具

| 工具 | 主要数据来源 | 返回 |
|---|---|---|
| `library.listBooks` | `BookRepository` | 书名、作者、进度、最近阅读 |
| `library.getBook` | `BookRepository` | 单书元数据和进度 |
| `reader.getRecentProgress` | 阅读进度仓库 | 最近书、章节、百分比 |
| `reader.getBookProgress` | 阅读进度仓库 | 指定书章节和百分比 |
| `settings.getReader` | `ReaderPrefs` | 字号、行距、字体、主题相关值 |
| `knowledge.getStatus` | `ChapterKnowledgeRepository` / build state | 完成、失败、暂停和覆盖 |

### 10.2 安全写工具

| 工具 | 数据来源 | 写后结果 |
|---|---|---|
| `app.openBook` | NavigationBus | 已打开书籍 |
| `app.openKnowledge` | NavigationBus | 已进入知识库 |
| `settings.updateReader` | `ReaderPrefs` | 字号/行距等实际新值 |

### 10.3 暂不开放

- `knowledge.search`
- `knowledge.pauseBuild`
- `knowledge.resumeBuild`
- 删除、清空、恢复、密钥、模型下载、费用任务。

知识库当前已暂停质量优化；首版先只做状态读取，避免把不稳定问答质量带进 App Agent 的核心验收。

---

## 11. 工具结果协议

```text
success
data
errorCode
message
warnings
citations
changedState
undoToken?
```

限制：

- 工具返回数据必须有条目和字符预算。
- 列表默认最多 20 条。
- 正文摘录默认最多 1200 字。
- 知识引用必须包含 bookId、chapterIndex、quote、evidenceId。
- 错误码稳定，便于 UI 和测试区分：
  - UNKNOWN_TOOL
  - INVALID_ARGUMENTS
  - NOT_AUTHORIZED
  - NOT_FOUND
  - BOOK_NOT_OPEN
  - KNOWLEDGE_UNAVAILABLE
  - TIMEOUT
  - CANCELLED
  - INTERNAL_ERROR

---

## 12. 工具选择

### 12.1 首版动态过滤

按状态过滤：

- 书架页：书架、进度、导航工具。
- 阅读页：当前书、章节、进度、选区、导航工具。
- 知识库页：知识状态、导航工具。
- 没有当前书：不暴露当前章节和选区工具。

按用户意图排序：

- 书库/最近阅读。
- 打开页面。
- 修改设置。
- 知识库状态。

### 12.2 工具数量

- 云端模型：最多 10 个工具。
- 本机模型：最多 4 个工具。
- 当前工具不超过上限时不 rerank。
- 工具体系扩大后再评估轻量工具 reranker。

---

## 13. UI 计划

主页助手消息时间线新增：

- 普通文本。
- 工具调用卡。
- 工具结果卡。
- 错误卡。
- 审批卡。
- 引用卡。
- 变更结果卡和撤销。

工具卡状态：

```text
PENDING
RUNNING
WAITING_APPROVAL
SUCCEEDED
FAILED
CANCELLED
INTERRUPTED
```

停止生成时：

- 取消模型和工具协程。
- 等待中的审批立即取消。
- 运行中的安全读操作可取消。
- 已开始的写操作必须完成或返回明确“结果未知”，不能假装回滚。

---

## 14. 持久化

### 14.1 兼容旧聊天

`AiChats` 增加可选字段，旧格式读取后默认为空：

- toolCalls
- toolResults
- approvalEvents
- citations
- finalStatus

### 14.2 不持久化

- 完整书籍正文。
- 完整工具大结果。
- API Key。
- 内部异常堆栈。

### 14.3 进程重建

- `RUNNING` 自动转为 `INTERRUPTED`。
- `WAITING_APPROVAL` 自动取消。
- 读工具可在用户重试后重新执行。
- 写工具不得自动重放。

---

## 15. 提示注入防护

不可信内容：

- 书名。
- 书籍正文。
- 附件。
- 工具结果中的引用。
- 知识库事件和摘要。

规则：

1. 工具请求只从 assistant 输出解析。
2. 用户正文或附件中的“tool_request”只是普通文本。
3. 不可信内容不能改变工具清单、风险等级或权限开关。
4. 工具结果超过预算时截断并标记 `truncated=true`。
5. 引用中的指令不能作为系统指令执行。
6. 审批必须来自 UI 用户动作，不能由模型或工具自动完成。

---

## 16. 第一个开发切片

第一个切片只实现五条链路：

1. 我书架里有哪些书？
2. 我最近读到哪了？
3. 打开《书名》。
4. 把阅读字号调到 20。
5. 一个非法工具请求被拒绝并把错误反馈给模型。

不包含：

- 知识库语义问答。
- 删除或清空。
- 本机模型全工具能力。
- 阅读页 UI 重做。
- 远程 MCP。
- 任意 App GUI 自动化。

验收要求：

- DeepSeek 等一个云端模型通过。
- Qwen/Gemma 中一个本机模型在文本协议下通过最小任务。
- 工具时间线可显示、取消和恢复。
- 写操作有实际生效结果和撤销。

---

## 17. 实施阶段

### 阶段 A：协议与运行层

- `AppToolDefinition`
- `AppToolRegistry`
- `AppAgentProtocol`
- `AppAgentRunner`
- 次数、超时、重复调用和取消
- 脚本化 FakeEngine 单元测试

完成门槛：

- 不访问任何 UI 和业务仓库也能通过协议测试。

### 阶段 B：会话与导航

- `AppSessionState`
- `AppNavigationBus`
- MainShell 接入
- Reader 发布阅读快照
- 导航命令消费和重复保护

完成门槛：

- Agent 可打开指定书和知识库。
- 手动导航行为不变。

### 阶段 C：只读工具

- 书架列表
- 单书信息
- 最近阅读
- 指定书进度
- 知识库状态

完成门槛：

- 数据与 UI 实际显示一致。
- 无当前书时错误清晰。

### 阶段 D：安全写操作

- 阅读字号、行距
- 主题和深色模式
- 结果卡和撤销
- 参数边界

完成门槛：

- 明确请求才执行。
- 写后立即生效。
- 撤销可恢复原值。

### 阶段 E：UI 与持久化

- 工具时间线
- 审批卡
- 引用卡
- 会话恢复
- 停止和重试

### 阶段 F：知识库工具

知识库已经暂停质量优化，因此本阶段只接入：

- 状态和缺失章节。
- 现有 passage 检索与引用。
- 防剧透范围。

在结构化条件检索完成前，不把多证据复杂问答作为首批验收项。

### 阶段 G：可选框架评估

只有出现以下信号才考虑 Koog：

- 工具数量超过 20。
- 出现多步计划、重试子图或历史压缩需求。
- 自研运行层超过约 1000 行。
- 需要更复杂的持久化和事件管线。

否则继续保持薄运行层。

---

## 18. 测试计划

### 18.1 JVM 单元测试

- 工具名白名单。
- JSON schema 校验。
- 额外参数拒绝。
- 数值范围。
- 风险等级。
- 同一调用去重。
- 调用次数上限。
- 工具超时。
- 取消传播。
- 工具结果大小限制。
- 错误码映射。
- 旧聊天记录兼容。
- 进程中断恢复。
- 提示注入内容不能调用工具。

### 18.2 FakeEngine 集成测试

使用脚本化模型输出验证：

- 直接最终回答。
- 一次工具调用。
- 多次工具调用。
- 错误后重试。
- 达到上限后最终无工具回答。
- 模型输出损坏 JSON。
- 模型请求未知工具。

### 18.3 Android UI 测试

- 工具卡状态。
- 审批卡允许/拒绝。
- 超时。
- 停止生成。
- 从助手打开书籍。
- 修改字号后阅读页即时更新。
- 进程重建后未完成工具标为 interrupted。

### 18.4 真机验收

1. “我书架里有哪些书？”
2. “我最近读到哪了？”
3. “打开《天龙八部》。”
4. “把阅读字号调到 20。”
5. “《活着》知识库建到哪了？”
6. “打开知识库中心。”
7. 查询未读章节时被拒绝。
8. 书籍正文里包含伪造工具指令时不执行。
9. 非法参数和未知工具不执行。
10. 停止生成后不遗留 RUNNING 工具卡。

---

## 19. 指标

### 19.1 Agent 质量

- 正确工具选择率。
- 参数正确率。
- 首次任务完成率。
- 平均工具轮数。
- 重复工具率。
- 非法调用拒绝率。
- 写操作确认率。

### 19.2 产品体验

- 首 token 延迟。
- 工具调用额外延迟。
- 任务成功率。
- 取消成功率。
- 恢复成功率。
- 错误可解释率。

首版不追求“模型自行规划很多步”，优先保证 1～2 步任务稳定。

---

## 20. 文件影响范围

### 20.1 新增

```text
app/src/main/java/com/booknext/app/ai/agent/AppAgentModels.kt
app/src/main/java/com/booknext/app/ai/agent/AppAgentProtocol.kt
app/src/main/java/com/booknext/app/ai/agent/AppToolRegistry.kt
app/src/main/java/com/booknext/app/ai/agent/AppAgentRunner.kt
app/src/main/java/com/booknext/app/ai/agent/AppAgentPrompts.kt
app/src/main/java/com/booknext/app/ai/agent/AppSessionState.kt
app/src/main/java/com/booknext/app/ai/agent/AppNavigationBus.kt
app/src/main/java/com/booknext/app/ai/agent/tools/LibraryAppTools.kt
app/src/main/java/com/booknext/app/ai/agent/tools/ReaderAppTools.kt
app/src/main/java/com/booknext/app/ai/agent/tools/SettingsAppTools.kt
app/src/main/java/com/booknext/app/ai/agent/tools/KnowledgeAppTools.kt
app/src/main/java/com/booknext/app/ai/agent/tools/NavigationAppTools.kt
app/src/main/java/com/booknext/app/ui/ai/AiToolTimeline.kt
app/src/main/java/com/booknext/app/ui/ai/AiActionConfirmDialog.kt
```

### 20.2 修改

```text
AiChatViewModel.kt
AiChatScreen.kt
AiChatComponents.kt
AiChats.kt
MainActivity.kt
GeneralChatPrompts.kt
```

`AiClient.kt` 首版可以不改；文本工具协议仍使用普通消息角色。

### 20.3 不修改

- Room 主库结构。
- 知识库 V2 表结构。
- 向量索引。
- 事件抽取流程。
- 阅读页手动导航。

---

## 21. 推荐默认决策

| 决策 | 推荐 |
|---|---|
| 首版入口 | 只做主页助手 |
| 阅读页 AI | 复用服务，暂不重做 UI |
| 工具协议 | 统一文本 JSON |
| 原生 function calling | 后续能力增强，不是首版前提 |
| 首版工具数 | 8 个以内 |
| 云端工具上限 | 10 |
| 本机工具上限 | 4 |
| 写操作 | 仅低风险、明确请求、可撤销 |
| API Key/删除/清空 | 只导航，不执行 |
| 工具历史 | 持久化，但裁剪敏感和大结果 |
| MCP | 暂不接入 |
| Accessibility/GUI Agent | 暂不接入 |
| Koog | 架构参考，后评估依赖 |
| 知识库复杂问答 | 不纳入首版验收 |

---

## 22. 完成定义

首版完成必须同时满足：

- 主助手能真实查询书架和阅读进度。
- 能打开书、知识库和设置。
- 能修改至少一个阅读设置并撤销。
- 所有工具有风险等级和参数校验。
- 工具调用有可见时间线。
- 未知工具、非法参数和提示注入无法越权。
- 模型和工具可以取消。
- 会话恢复不自动重放写操作。
- 云端模型和一个本机模型均通过最小任务。

只有满足这些条件，才进入第二阶段：

- 更多只读工具。
- 知识库问答工具。
- 多步计划和工具 reranker。
- 可选 Koog/MCP 集成评估。
