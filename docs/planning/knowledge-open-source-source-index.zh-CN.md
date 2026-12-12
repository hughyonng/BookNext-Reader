# BookNext 知识库：开源源码审查索引

日期：2026-12-12

用途：记录本次四个开源源码仓库的版本、许可、实际补齐模块，以及后续复核时应直接打开的文件。
项目结论和是否进入生产的决定仍以 `knowledge-p3-plan.zh-CN.md` 为准。

## 仓库位置

根目录：

`G:\code\BookNext Reader对话记录\可借鉴的项目`

| 仓库 | 本次提交 | 许可 | 本地目录 |
|---|---|---|---|
| Logseq | `da0ec28` | AGPL-3.0 | `logseq` |
| AppFlowy | `8fcee27` | AGPL-3.0 | `appflowy` |
| AFFiNE | `6de1c73` | MIT；部分目录另有许可 | `affine` |
| 思源笔记 | `b490d02` | AGPL-3.0 | `siyuan` |

Logseq、AppFlowy、思源笔记只作架构与算法参考，不把实现代码复制到 BookNext 主应用。
AFFiNE 仅可在确认属于 MIT 覆盖范围的目录内移植，并保留版权和许可声明。

## Logseq

重点文件：

- `deps/db/src/logseq/db/common/reference.cljs`
  - 直接引用、路径引用、别名合并、linked references 与 unlinked references。
- `src/main/frontend/worker/search.cljs`
  - `block/uuid` 稳定块身份、trigram FTS5、按受影响块增量更新、关键词与向量合并。
- `src/main/frontend/worker/handler/search.cljs`
  - 搜索索引版本、批处理、时间预算、向量索引重建和进度报告。
- `src/main/frontend/worker/search_benchmark.cljs`
  - 搜索性能基准。
- `deps/graph-parser/src/logseq/graph_parser/extract.cljc`
  - 从文档内容提取块和引用关系。

可借鉴：

- 引用变化时，不只重建当前块，还重建引用者、别名引用者和受影响路径。
- 索引更新以块 UUID 为单位，删除与新增成对生成。

不直接采用：

- ClojureScript/DataScript 架构。
- 全量 GraphRAG 式多跳。

## AppFlowy

重点文件：

- `frontend/rust-lib/flowy-search/src/services/manager.rs`
  - 多搜索处理器并行、搜索 ID 取消旧请求、结果流式返回。
- `frontend/rust-lib/flowy-search/src/document/local_search_handler.rs`
  - 本地文档搜索处理器。
- `frontend/rust-lib/flowy-sqlite-vec/src/db.rs`
  - 按 `(workspace_id, object_id)` 替换 fragment、删除陈旧 fragment、搜索和待索引队列。
- `frontend/rust-lib/flowy-sqlite-vec/migrations/001-init/up.sql`
  - `vec0` fragment 索引结构和待索引对象表。

可借鉴：

- 搜索请求可取消，旧请求不能覆盖新请求。
- 同一对象重新索引时，先算出陈旧项并删除，再插入新项。
- 待索引队列持久化，索引失败不丢任务。

不直接采用：

- Rust/Tantivy 索引层。
- Flutter/Rust FFI 架构。

## AFFiNE

重点文件：

- `packages/common/nbstore/src/storage/indexer/schema.ts`
  - `docId + blockId + content + parentBlockId + refDocId + ref` 的块级索引 schema。
- `packages/common/nbstore/src/sync/indexer/crawler.ts`
  - 每个索引文档使用 `${docId}:${blockId}` 稳定身份。
- `packages/common/nbstore/src/impls/idb/indexer/tokenizer.ts`
  - CJK bigram、emoji 和英文 token 化，保留 token 起止位置。
- `packages/common/nbstore/src/impls/idb/indexer/inverted-index.ts`
  - 词频、字段长度、位置范围、BM25 和前缀匹配。
- `packages/common/nbstore/src/impls/idb/indexer/bm25.ts`
  - BM25+ 参数和公式。
- `packages/common/nbstore/src/impls/idb/indexer/match.ts`
  - AND/OR/exclude/boost 与高亮范围合并。
- `packages/frontend/core/src/modules/doc-link/entities/doc-backlinks.ts`
  - 按 `refDocId` 聚合块级反向链接并返回 `docId/blockId`。

可借鉴：

- 块/证据应有自己的稳定检索身份，结果必须能回指到原始块和精确范围。
- 引用应保存为多值关系，而不是拼进摘要文本。
- 中文 bigram 需要保留 term frequency 和字符范围。

可直接复用的边界：

- 只有确认位于 MIT 覆盖范围的代码可以移植；不得复制 `packages/backend` 或
  `packages/common/native` 中另有许可的内容。

## 思源笔记

重点文件：

- `kernel/sql/database.go`
  - `blocks_fts` 多字段外部内容索引、含大小写与繁简折叠的自定义 tokenizer 配置、索引重建。
- `kernel/sql/block_ref.go`
  - `Ref` 的源块、定义块、父定义块、根块和路径字段；按文档整体替换引用。
- `kernel/sql/block_ref_query.go`
  - 按定义块和根块查询反向引用、引用数量和引用文本。
- `kernel/sql/index_queue.go`
  - 文件持久化索引队列、进度检查点、部分写入回滚、启动恢复。
- `kernel/sql/index_changes.go`
  - 文档树变更集合和索引重建提示。
- `kernel/model/search.go`
  - 多字段 `snippet/highlight`、查询类型、精确匹配和排序。
- `kernel/model/backlink.go`
  - 从 FTS 和引用表组合反向链接查询。
- `kernel/search/hanconv.go`
  - 繁简归一化和高亮等价类。

可借鉴：

- 正文、名称、别名、标签、备注分别建 FTS 字段。
- 引用边与全文索引分离，引用表可单独重建。
- 精确匹配先于截断排序。
- 索引操作持久化并可按检查点恢复。

不直接采用：

- 思源自定义 SQLite tokenizer 和内核架构。
- AGPL 实现代码。

## 与 BookNext 当前瓶颈的直接映射

| BookNext 问题 | 最相关源码 | 可操作结论 |
|---|---|---|
| 知识库路线只命中 3/18 | AFFiNE block schema、思源 `blocks_fts` | 先把 evidence quote 做成一级检索文档，再回指事实/事件 |
| 多证据完整覆盖 1/6 | AFFiNE 多值引用、Logseq path refs | 返回同一事件的全部 source；仅在第二条件缺失时做有界引用扩展 |
| evidence 只命中同章 7/18 | AFFiNE blockId + 范围、思源 refs | 检索结果必须携带 `evidenceId/chapter/charStart/charEnd` |
| 全局别名扩展退化 | Logseq linked references | 只在信息增益明确时扩展，不追加全部别名 |
| 大书增量索引 | AppFlowy fragment upsert、思源恢复队列 | BookNext 已有章节级增量，暂不重建任务框架 |
| 中文换说法检索 | AFFiNE CJK bigram、思源多字段 FTS | 先保留现有 bigram 与词频；exact-match/范围排序需独立 A/B |

## 下一步唯一候选

新增一条评测用 evidence-first 通道：

- evidence quote 作为 FTS 文档；
- 文档携带事件、章节、参与者和字符范围；
- 命中后回指事件并返回全部 `event_sources`；
- 不替换 passage 检索；
- 不启用向量；
- 在 baseline 和 pilot 上比较 evidence locator、条件覆盖和完整覆盖。

若该通道没有方向性收益，不进入生产。
