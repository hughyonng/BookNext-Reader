"""Compare two Android knowledge-passage acceptance runs on the same case set."""

import argparse
import json
from collections import Counter
from pathlib import Path

from knowledge_metrics import report


SETS = ("dev", "locked")
MODES = ("FTS", "FTS_ALIAS")


def load_rows(path):
    rows = [json.loads(line) for line in path.read_text(encoding="utf-8-sig").splitlines() if line.strip()]
    if not rows:
        raise ValueError(f"empty result file: {path}")
    if len({(row["dataset"], row["sha256"], row["device"]) for row in rows}) != 1:
        raise ValueError(f"mixed dataset, hash, or device in {path}")
    return rows


def metric_snapshot(rows):
    return {
        "overall": report(rows),
        "byCategory": {
            category: report([row for row in rows if row["category"] == category])
            for category in sorted({row["category"] for row in rows})
        },
        "byBook": {
            book: report([row for row in rows if (row.get("bookTitle") or row.get("book")) == book])
            for book in sorted({row.get("bookTitle") or row.get("book") for row in rows})
        },
    }


def core_metrics(summary):
    chapter = summary.get("chapter", {})
    passage = summary.get("passage", {})

    def rate(score):
        value = score.get("rate")
        return value

    return {
        "warmP50Ms": summary["warmP50Ms"],
        "warmP95Ms": summary["warmP95Ms"],
        "warmP99Ms": summary["warmP99Ms"],
        "chapterHit5": rate(chapter.get("hit5", {})),
        "chapterHit8": rate(chapter.get("hit8", {})),
        "chapterMRR8": chapter.get("MRR8"),
        "chapterNDCG8": chapter.get("nDCG8"),
        "passageHit5": rate(passage.get("hit5", {})),
        "passageHit8": rate(passage.get("hit8", {})),
        "passageMRR8": passage.get("MRR8"),
        "passageNDCG8": passage.get("nDCG8"),
        "conditionHit5": summary.get("conditionHit5"),
        "conditionRecall32": summary.get("conditionRecall32"),
        "complete8": summary.get("complete8"),
        "expanded": summary.get("expanded"),
        "stages": summary.get("stages"),
    }


def delta(before, after):
    if isinstance(before, (int, float)) and isinstance(after, (int, float)):
        return after - before
    return None


def compare_summaries(before, after):
    result = {}
    for mode in MODES:
        a = before[mode]
        b = after[mode]
        block = {
            "overall": {
                "before": core_metrics(a["overall"]),
                "after": core_metrics(b["overall"]),
            },
            "byCategory": {},
            "byBook": {},
        }
        block["overall"]["delta"] = {
            key: delta(block["overall"]["before"].get(key), block["overall"]["after"].get(key))
            for key in block["overall"]["before"]
        }
        for group_name in ("byCategory", "byBook"):
            names = sorted(set(a[group_name]) | set(b[group_name]))
            for name in names:
                left = core_metrics(a[group_name][name]) if name in a[group_name] else None
                right = core_metrics(b[group_name][name]) if name in b[group_name] else None
                changes = {}
                if left is not None and right is not None:
                    changes = {key: delta(left.get(key), right.get(key)) for key in left}
                block[group_name][name] = {"before": left, "after": right, "delta": changes}
        result[mode] = block
    return result


def compare_rows(before_rows, after_rows):
    result = {}
    for mode in MODES:
        left = {row["id"]: row for row in before_rows if row["mode"] == mode}
        right = {row["id"]: row for row in after_rows if row["mode"] == mode}
        if set(left) != set(right):
            raise ValueError(f"case ids differ for mode {mode}")
        ids = sorted(left)
        top8_diffs = []
        for case_id in ids:
            a = left[case_id]
            b = right[case_id]
            ac = a.get("candidateIds", [])
            bc = b.get("candidateIds", [])
            if ac[:8] != bc[:8]:
                top8_diffs.append(
                    {
                        "id": case_id,
                        "category": a["category"],
                        "before": ac[:8],
                        "after": bc[:8],
                    }
                )
        rank_changes = Counter()
        stage_transitions = Counter()
        condition_rank_changes = []
        for case_id in ids:
            a = left[case_id]
            b = right[case_id]
            ar = a.get("chapterRank") or 0
            br = b.get("chapterRank") or 0
            if ar == br:
                rank_changes["same"] += 1
            elif br and (not ar or br < ar):
                rank_changes["improved"] += 1
            elif ar and (not br or br > ar):
                rank_changes["regressed"] += 1
            stage_transitions[f'{a.get("stage")}->{b.get("stage")}'] += 1
            if a.get("conditionRanks") != b.get("conditionRanks"):
                condition_rank_changes.append(
                    {
                        "id": case_id,
                        "category": a["category"],
                        "before": a.get("conditionRanks"),
                        "after": b.get("conditionRanks"),
                    }
                )
        result[mode] = {
            "caseCount": len(ids),
            "top32ExactOrderEqual": sum(
                left[case_id].get("candidateIds", []) == right[case_id].get("candidateIds", [])
                for case_id in ids
            ),
            "top32SetEqual": sum(
                set(left[case_id].get("candidateIds", [])) == set(right[case_id].get("candidateIds", []))
                for case_id in ids
            ),
            "top8ExactOrderEqual": len(ids) - len(top8_diffs),
            "top8SetEqual": sum(
                set(left[case_id].get("candidateIds", [])[:8])
                == set(right[case_id].get("candidateIds", [])[:8])
                for case_id in ids
            ),
            "top8DifferenceCount": len(top8_diffs),
            "top8Differences": top8_diffs,
            "chapterRankChanges": dict(rank_changes),
            "conditionRankChanges": len(condition_rank_changes),
            "conditionRankChangeExamples": condition_rank_changes[:20],
            "stageTransitions": dict(stage_transitions),
            "expandedBefore": sum(bool(row.get("expanded")) for row in left.values()),
            "expandedAfter": sum(bool(row.get("expanded")) for row in right.values()),
        }
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before_dir", type=Path)
    parser.add_argument("after_dir", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()

    result = {"sets": {}}
    for set_name in SETS:
        filename = f"internal-release-{set_name}.jsonl"
        before_rows = load_rows(args.before_dir / filename)
        after_rows = load_rows(args.after_dir / filename)
        if (before_rows[0]["dataset"], before_rows[0]["sha256"]) != (
            after_rows[0]["dataset"],
            after_rows[0]["sha256"],
        ):
            raise ValueError(f"datasets do not match for {set_name}")
        before_summary = {
            mode: metric_snapshot([row for row in before_rows if row["mode"] == mode]) for mode in MODES
        }
        after_summary = {
            mode: metric_snapshot([row for row in after_rows if row["mode"] == mode]) for mode in MODES
        }
        result["sets"][set_name] = {
            "dataset": before_rows[0]["dataset"],
            "sha256": before_rows[0]["sha256"],
            "device": before_rows[0]["device"],
            "metrics": compare_summaries(before_summary, after_summary),
            "rows": compare_rows(before_rows, after_rows),
        }
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
