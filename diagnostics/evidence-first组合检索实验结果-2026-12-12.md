# BookNext evidence-first 组合检索实验结果

日期：2026-12-12

设备：OPPO `CPH2415`

应用版本：`3.0.373-diag`

数据：设备现有六本书，未重建、未清空知识库

题集：baseline 18 题 + pilot 18 题，共 36 题

## 结论

**evidence-first 不能单独作为知识库主检索。**

它可以明显提高“找到正确章节附近原文”的能力，但在当前 36 题上没有实质提高事实、关系和物品条件的支持覆盖。作为额外通道，36 题只增加 1 个条件命中、1 道完整覆盖题，而且 pilot 完全没有增益，因此不进入生产问答路径。

保留下来的部分是：

- evidence 作为可检索、可引用的原文单位。
- quote 和事件上下文分字段加权。
- evidence 结果按 `event_sources` 回指事件。
- 生产知识搜索显式排除 evidence 文档，避免污染现有路径。
- evidence-first 只保留为评测和后续引用能力候选。

## 最终对照

### 完整覆盖

| 路线 | baseline | pilot | 合计 |
|---|---:|---:|---:|
| 现有 passage + 知识路线 | 8/18（44.4%） | 10/18（55.6%） | 18/36（50.0%） |
| 追加 evidence-first | 9/18（50.0%） | 10/18（55.6%） | 19/36（52.8%） |

增量：

- baseline 多 1 题。
- pilot 无变化。
- 合计多 1 题。

### 条件覆盖

| 路线 | baseline | pilot | 合计 |
|---|---:|---:|---:|
| 现有路线 | 11/24 | 12/22 | 23/46 |
| 追加 evidence-first | 12/24 | 12/22 | 24/46 |

### evidence locator

最终 evidence-first 单路：

| 指标 | baseline | pilot | 合计 |
|---|---:|---:|---:|
| 同章 hit@8 | 72.2% | 55.6% | 63.9% |
| unique quote overlap hit@8 | 22.2% | 11.1% | 16.7% |
| 完整条件 hit@8 | 16.7% | 0% | 8.3% |

解释：

- 同章命中远高于 unique overlap，说明它常能找到正确章节，却不一定找到真正支撑答案的那一句。
- 同章提升不等于回答证据变好。
- 完整条件覆盖仍明显弱于现有 passage 路线，不能替换主检索。

## 已测试的配套工具

### 1. quote 字段加权 BM25

实现：

- evidence quote 写入 `title` 字段。
- 事件归纳、参与者和规范化文本写入 `body` 字段。
- evidence 查询使用字段权重 `title=5.0, body=1.0`。

结果：

- 同章 hit@8 从约 58.3% 提升到 63.9%。
- unique overlap 仍为 16.7%。
- 支持条件覆盖没有实质变化。

判断：

- 对定位有帮助，保留在评测通道。
- 不能解决“引文能找到但回答条件不支持”。

### 2. 实体和章节提及门控

实现：

- 从问题中匹配实体 ID。
- 优先排列包含该实体的 event participant 或同章 chapter mention 的 evidence。

结果：

- 没有改变整体支持条件覆盖。
- 同章定位有小幅稳定信号，但不能证明是单独有效组件。

判断：

- 保留为评测通道的轻量排序约束。
- 不作为独立能力宣称。

### 3. 带主语的上下文分句

实现：

- 使用现有 `KnowledgeContextualQueryPlanner`，为分句继承主语。
- evidence-first 对原问题与分句分别查询，再按最小排名合并。

结果：

- 支持条件覆盖没有提高。
- baseline unique locator 不变。
- pilot unique locator 从 11.1% 降到 5.6%。

判断：

- 已移除。
- 当前分句和主语继承仍不足以表达“第二条件需要的实体和关系”。

### 4. 跨事件引用扩展

实现：

- 从 direct evidence 关联事件和参与者扩展同实体、同章节 evidence。

结果：

- 支持条件覆盖没有提高。
- pilot unique locator 从 11.1% 降到 5.6%。

判断：

- 已移除。
- 当前参与者准确率不足，图扩展会把错误实体传播成更多候选。

## 为什么 evidence-first 单独不够

四个开源项目的搜索都不是只有一个全文索引：

- AFFiNE 是块级 schema、字段化索引、BM25、多值 `ref/refDocId` 和反向链接一起工作。
- Logseq 是稳定 block UUID、引用关系、精确标题、模糊回退和语义检索一起工作。
- 思源是 FTS、`refs` 表、章节路径、精确排序和可恢复索引队列一起工作。
- AppFlowy 是多搜索处理器、结果流式合并、对象级增量清理一起工作。

BookNext 目前验证出：

1. **字段化 FTS** 能改善章节定位。
2. **实体提及** 能提示应该在哪一章，但参与者准确率 49.8% 不足以支撑自动多跳。
3. **跨事件扩展** 会放大实体错误。
4. **分句拆分** 只能切语言，不能生成可验证的条件结构。

因此 evidence-first 的正确角色是：

> 作为“原文引用和 locator 副通道”，配合结构化的实体/关系/状态检索使用，而不是直接替代事实/事件检索。

## 下一步要求

要显著改善多证据支持覆盖，需要补的不是更大的全文索引，而是：

1. 问题到结构化条件的转换：
   - 实体；
   - 目标关系；
   - 状态变化；
   - 期望答案类型。
2. 条件到知识图的确定性查询：
   - 实体 participant；
   - fact subject/object；
   - event link；
   - item state；
   - chapter visibility。
3. evidence 只负责给已命中的结构化条件附加原文引用。

在完成结构化条件检索前：

- 不默认启用 evidence-first 问答。
- 不继续做无约束图扩展。
- 不把同章命中当作回答证据命中。
- 不根据这 36 题宣称 evidence-first 达到生产门槛。

## 代码与测试

评测专用实现：

- `KnowledgeSearchIndexer`：evidence FTS 文档、字段权重、生产路径隔离。
- `KnowledgeSearchService.searchEvidenceFirst()`：evidence 回指事件/事实。
- `KnowledgeQaEvidenceEvaluator`：单独 evidence-first 指标和追加通道并集指标。
- `KnowledgeWholeBookQaEvidenceInstrumentedTest`：六书 36 题真机实验。

测试结果：

- JVM 定向测试：2/2 通过。
- `KnowledgeSearchIndexerTest`：4/4 通过。
- 六书 QA instrumentation：1/1 通过，耗时约 59 秒（FTS 已建好）。
