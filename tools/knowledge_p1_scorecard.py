"""Build the P1 pure-FTS scorecard from two knowledge_metrics.py summaries."""

import argparse
import json
from pathlib import Path


def load(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def rate(score):
    return score["rate"] if score else None


def category_metrics(summary, category):
    group = summary["groups"][f"FTS/{category}"]
    return {
        "count": group["size"],
        "chapterHit5": rate(group.get("chapter", {}).get("hit5")),
        "chapterHit8": rate(group.get("chapter", {}).get("hit8")),
        "evidenceHit5": rate(group.get("passage", {}).get("hit5")),
        "evidenceHit8": rate(group.get("passage", {}).get("hit8")),
        "conditionHit5": group.get("conditionHit5"),
        "complete8": group.get("complete8"),
        "expanded": group.get("expanded"),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dev-summary", type=Path, required=True)
    parser.add_argument("--locked-summary", type=Path, required=True)
    parser.add_argument("--out-json", type=Path, required=True)
    args = parser.parse_args()

    dev = load(args.dev_summary)
    locked = load(args.locked_summary)
    dg = dev["groups"]["FTS"]
    lg = locked["groups"]["FTS"]
    checks = []

    def add(check_id, label, actual, threshold, passed, dev_actual=None):
        checks.append(
            {
                "id": check_id,
                "label": label,
                "dev": dev_actual,
                "locked": actual,
                "threshold": threshold,
                "passed": bool(passed),
            }
        )

    add("global.chapterHit8", "章节 hit@8", rate(lg["chapter"]["hit8"]), 0.90,
        rate(lg["chapter"]["hit8"]) >= 0.90, rate(dg["chapter"]["hit8"]))
    add("global.evidenceHit5", "原文 hit@5", rate(lg["passage"]["hit5"]), 0.75,
        rate(lg["passage"]["hit5"]) >= 0.75, rate(dg["passage"]["hit5"]))
    add("global.evidenceHit8", "原文 hit@8", rate(lg["passage"]["hit8"]), 0.85,
        rate(lg["passage"]["hit8"]) >= 0.85, rate(dg["passage"]["hit8"]))
    add("global.mrr8", "MRR@8", lg["passage"]["MRR8"], 0.70,
        lg["passage"]["MRR8"] >= 0.70, dg["passage"]["MRR8"])
    add("global.ndcg8", "nDCG@8", lg["passage"]["nDCG8"], 0.75,
        lg["passage"]["nDCG8"] >= 0.75, dg["passage"]["nDCG8"])
    add("global.complete8", "全组完整覆盖 top-8", lg["complete8"], 0.60,
        lg["complete8"] >= 0.60, dg["complete8"])
    add("global.p95Ms", "纯 FTS p95（ms）", lg["warmP95Ms"], 200.0,
        lg["warmP95Ms"] <= 200.0, dg["warmP95Ms"])
    gap = abs(rate(dg["passage"]["hit5"]) - rate(lg["passage"]["hit5"]))
    add("global.devLockedGap", "开发/锁定原文 hit@5 差距（百分点）", gap * 100, 5.0,
        gap <= 0.05)

    category_thresholds = {
        "FACT": (0.80, 0.90),
        "CAUSAL": (0.75, 0.85),
        "ALIAS": (0.70, 0.85),
        "SHORT_QUOTE": (0.90, 0.95),
        "CROSS_CHAPTER": (0.70, 0.85),
        "RELATION": (0.70, 0.85),
    }
    categories = {}
    for category, (hit5, hit8) in category_thresholds.items():
        dm = category_metrics(dev, category)
        lm = category_metrics(locked, category)
        categories[category] = {"dev": dm, "locked": lm}
        add(f"{category}.evidenceHit5", f"{category} Evidence hit@5", lm["evidenceHit5"], hit5,
            lm["evidenceHit5"] >= hit5, dm["evidenceHit5"])
        add(f"{category}.evidenceHit8", f"{category} Evidence hit@8", lm["evidenceHit8"], hit8,
            lm["evidenceHit8"] >= hit8, dm["evidenceHit8"])
        if category == "CROSS_CHAPTER":
            add("CROSS_CHAPTER.complete8", "CROSS_CHAPTER 两块证据完整覆盖", lm["complete8"], 0.60,
                lm["complete8"] >= 0.60, dm["complete8"])

    dm = category_metrics(dev, "MULTI_EVIDENCE")
    lm = category_metrics(locked, "MULTI_EVIDENCE")
    categories["MULTI_EVIDENCE"] = {"dev": dm, "locked": lm}
    add("MULTI_EVIDENCE.conditionHit5", "MULTI_EVIDENCE 条件 hit@5", lm["conditionHit5"], 0.80,
        lm["conditionHit5"] >= 0.80, dm["conditionHit5"])
    add("MULTI_EVIDENCE.complete8", "MULTI_EVIDENCE 完整覆盖", lm["complete8"], 0.60,
        lm["complete8"] >= 0.60, dm["complete8"])

    spoiler_group = locked["groups"]["FTS/SPOILER"]
    spoiler_safe = spoiler_group.get("stages", {}) == {"scope_only": spoiler_group["size"]}
    add("SPOILER.violations", "防剧透越界", 0 if spoiler_safe else 1, 0,
        spoiler_safe, 0 if dev["groups"]["FTS/SPOILER"].get("stages", {}) == {
            "scope_only": dev["groups"]["FTS/SPOILER"]["size"]
        } else 1)
    alias_dev = dev["groups"]["FTS_ALIAS"]["expanded"]
    alias_locked = locked["groups"]["FTS_ALIAS"]["expanded"]
    add("ALIAS.expanded", "别名增强真实触发次数", alias_locked, ">=1",
        alias_locked > 0, alias_dev)

    result = {
        "dataset": locked["dataset"],
        "sha256": locked["sha256"],
        "device": locked["device"],
        "mode": "FTS",
        "passed": all(check["passed"] for check in checks),
        "passedCount": sum(check["passed"] for check in checks),
        "totalChecks": len(checks),
        "checks": checks,
        "categories": categories,
        "notes": [
            "Evidence hit 对复合题表示任一证据命中；多证据另看 conditionHit5 与 complete8。",
            (
                f"别名增强在开发组触发 {alias_dev} 次、锁定组触发 {alias_locked} 次；"
                "仅确认增强链路已执行，不替代题型门槛。"
            ),
            "索引增量/重建/清空/恢复的一致性与 100 次稳定性另由生命周期测试确认。",
        ],
    }
    args.out_json.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
