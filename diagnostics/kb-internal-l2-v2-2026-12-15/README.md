# 内部 L2 v2（2026-12-15）

本目录是修正章节编号后的第二版内部验收集，用于 P1 开发与回归；它不是独立人工审核集。

- `internal-release-dev.json`：160 题
  - SHA-256：`d6df69de55a0df1b6df7b5061670b5afbc546190dcc036c942074299f30dc081`
- `internal-release-locked.json`：160 题
  - SHA-256：`f7771405cec4a21ed9c45becdb775b86f0e88463dd1cb756b276d48c3ab2b868`
- 两组按“题型 × 书目”完全配平；
- 生成器：`tools/knowledge_internal_l2.py`。

## 相对 v1 的唯一目的性变化

v1 直接把 `chapterIndex` 写成题面“第 N 章”，但部分 EPUB 含封面、前言、目录或混合编号，题面章节与真实目录不一致。v2 从书籍目录中选择覆盖章节数最多的主导编号方案（章/回、节、纯中文序号），题面章节引用必须能反向解析到金标章节，否则生成失败。

## 验证

- 两组各 160 题，题面无重复，证据 span/章节哈希与冻结快照一致；
- 每题证据 span 全局不重复；
- 非 `SHORT_QUOTE` 题面不存在 8 字及以上非人名连续泄漏；
- `FACT` / `MULTI_EVIDENCE` / `CROSS_CHAPTER` / `SPOILER` 的章节引用全部能反向映射到金标范围；
- 配额与 v1 相同：FACT 44、CAUSAL 16、MULTI_EVIDENCE 20、RELATION 12、ALIAS 8、SHORT_QUOTE 20、CROSS_CHAPTER 20、SPOILER 20（每组）。

## 注意

当前快照没有足够的可回查显式别名句覆盖《活着》，因此 ALIAS 为 0；不要伪造该题型。
