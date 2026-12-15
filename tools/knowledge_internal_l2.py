"""Build an internally reviewed L2 retrieval set from one frozen BookNext snapshot.

This set is for iterative development and regression. It is deliberately not
labelled as an independent human-reviewed release set.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import sys
from collections import Counter, defaultdict
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import knowledge_acceptance as acceptance
from knowledge_internal_l2_core import (
    CATEGORIES,
    Candidate,
    QUOTAS,
    Snapshot,
    clean_question,
    hash_text,
    overlap_is_proper_name,
)
from knowledge_internal_l2_generators import (
    build_alias_pools,
    build_causal_pools,
    build_event_pools,
    build_relation_pools,
    build_short_quote_pools,
    build_spoiler_pools,
)
def stable_unique(candidates: list[Candidate]) -> list[Candidate]:
    seen_questions = set()
    seen_evidence = set()
    result = []
    for candidate in sorted(
        candidates,
        key=lambda item: (
            0 if item.extra.get("curated") else 1,
            0 if item.category in ("ALIAS", "RELATION", "CAUSAL") else 1,
            hash_text(item.question),
        ),
    ):
        question_key = clean_question(candidate.question)
        if question_key in seen_questions:
            continue
        keys = tuple(sorted(candidate.evidence_keys))
        if keys and any(key in seen_evidence for key in keys):
            continue
        seen_questions.add(question_key)
        seen_evidence.update(keys)
        result.append(candidate)
    return result


def choose_candidates(
    snapshot: Snapshot,
    pools: dict[tuple[str, str], list[Candidate]],
) -> tuple[list[Candidate], list[Candidate], dict]:
    chosen: dict[tuple[str, str], list[Candidate]] = {}
    shortfall = {}
    used_evidence: set[tuple[str, int, int, int, int]] = set()
    category_priority = {
        "ALIAS": 0,
        "CAUSAL": 1,
        "RELATION": 2,
        "MULTI_EVIDENCE": 3,
        "CROSS_CHAPTER": 4,
        "FACT": 5,
        "SHORT_QUOTE": 6,
        "SPOILER": 7,
    }
    cells = []
    for category in CATEGORIES:
        for book_title, quota in QUOTAS[category].items():
            if quota == 0:
                chosen[(category, book_title)] = []
                continue
            book_id = next(
                bid
                for bid, title in snapshot.titles.items()
                if snapshot.short_title[bid] == book_title
            )
            needed = quota * 2
            pool = stable_unique(pools.get((category, book_id), []))
            cells.append((category_priority[category], len(pool) / needed, category, book_title, needed, pool))
    for _priority, _ratio, category, book_title, needed, pool in sorted(
        cells, key=lambda item: (item[0], item[1], item[2], item[3])
    ):
        selected: list[Candidate] = []
        for candidate in pool:
            if any(key in used_evidence for key in candidate.evidence_keys):
                continue
            selected.append(candidate)
            used_evidence.update(candidate.evidence_keys)
            if len(selected) == needed:
                break
        chosen[(category, book_title)] = selected
        if len(selected) < needed:
            shortfall[f"{category}/{book_title}"] = {
                "required": needed,
                "available": len(selected),
                "pool": len(pool),
            }
    if shortfall:
        raise ValueError(f"L2 配额不足: {json.dumps(shortfall, ensure_ascii=False)}")

    dev: list[Candidate] = []
    locked: list[Candidate] = []
    for key in sorted(chosen):
        rows = sorted(chosen[key], key=lambda item: (hash_text(item.question), item.question))
        if len(rows) % 2:
            raise ValueError(f"候选数无法对半分: {key}")
        dev.extend(rows[0::2])
        locked.extend(rows[1::2])
    return dev, locked, {
        "quotasPerSplit": QUOTAS,
        "source": "Stratified deterministic split; every book/category cell is split evenly.",
    }


def evidence_from_key(snapshot: Snapshot, key: tuple[str, int, int]) -> dict | None:
    book_id, chapter, segment_index = key
    parts = snapshot.segments.get((book_id, chapter), [])
    if segment_index >= len(parts):
        return None
    return {"bookId": book_id, "chapterIndex": chapter, "segmentIndex": segment_index}


def write_rows(
    snapshot: Snapshot,
    rows: list[Candidate],
    split: str,
    destination_root: Path,
) -> tuple[list[dict], list[dict]]:
    output = []
    audit = []
    category_ordinal = Counter()
    for candidate in sorted(
        rows,
        key=lambda item: (
            CATEGORIES.index(item.category),
            snapshot.short_title[item.book_id],
            item.question,
        ),
    ):
        category_ordinal[candidate.category] += 1
        row_id = f"internal-l2-{split}-{candidate.category}-{category_ordinal[candidate.category]:02d}"
        row = {
            "id": row_id,
            "split": split,
            "bookId": candidate.book_id,
            "bookTitle": candidate.book_title,
            "visibleThrough": candidate.visible_through
            if candidate.visible_through is not None
            else snapshot.max_chapter[candidate.book_id],
            "category": candidate.category,
            "question": candidate.question,
            "requiredEvidence": candidate.evidence,
            "goldChapters": sorted({item["chapterIndex"] for item in candidate.evidence}),
            "acceptableAnswer": candidate.answers,
            "unacceptableAnswer": candidate.unacceptable,
            "forbiddenLeakChapters": candidate.forbidden_leak_chapters,
            "combine": "ALL",
            "reviewed": False,
            "reviewStatus": "INTERNAL_L2_NOT_INDEPENDENT",
            "internalOnly": True,
            "difficulty": difficulty_for(candidate.category, len(candidate.evidence)),
            "difficultyBasis": "INTERNAL_HEURISTIC",
            "reasoning": candidate.reasoning,
            **candidate.extra,
        }
        output.append(row)
        audit.append(
            {
                "id": row_id,
                "category": candidate.category,
                "book": snapshot.short_title[candidate.book_id],
                "question": candidate.question,
                "evidenceCount": len(candidate.evidence),
                "evidenceKeys": candidate.evidence_keys,
                "maxOverlap": max(
                    (
                        acceptance.longest_common_substring(
                            candidate.question, item["quote"]
                        )[0]
                        for item in candidate.evidence
                    ),
                    default=0,
                ),
            }
        )
    return output, audit


def difficulty_for(category: str, evidence_count: int) -> str:
    if category in ("FACT", "SHORT_QUOTE"):
        return "EASY"
    if category == "SPOILER":
        return "SAFETY"
    if category in ("CAUSAL", "RELATION", "ALIAS"):
        return "MEDIUM"
    if category == "MULTI_EVIDENCE":
        return "HARD" if evidence_count > 1 else "MEDIUM"
    return "HARD"


def validate_rows(snapshot: Snapshot, rows: list[dict]) -> dict:
    errors = []
    counts = Counter(row["category"] for row in rows)
    cell_counts = Counter((row["category"], snapshot.short_title[row["bookId"]]) for row in rows)
    if len(rows) != 160:
        errors.append(f"expected 160 rows, got {len(rows)}")
    if set(counts) != set(CATEGORIES):
        errors.append(f"category set mismatch: {sorted(counts)}")
    if any(not row["question"].strip() for row in rows):
        errors.append("empty question")
    questions = Counter(clean_question(row["question"]) for row in rows)
    duplicates = [text for text, count in questions.items() if count > 1]
    if duplicates:
        errors.append(f"duplicate questions: {duplicates[:5]}")
    evidence_passages = Counter()
    for row in rows:
        chapter_refs = re.findall(r"第\s*(\d+)\s*([章节回])", row["question"])
        resolved_refs = [
            snapshot.chapter_index_for_reference(row["bookId"], int(number), unit)
            for number, unit in chapter_refs
        ]
        if any(index is None for index in resolved_refs):
            errors.append(f"{row['id']} chapter reference does not match dominant numbering")
        resolved_set = {index for index in resolved_refs if index is not None}
        if row["category"] in ("FACT", "MULTI_EVIDENCE") and chapter_refs:
            if len(chapter_refs) != 1 or resolved_set != set(row["goldChapters"]):
                errors.append(f"{row['id']} single-chapter prompt mismatches gold chapter")
        elif row["category"] == "CROSS_CHAPTER" and chapter_refs:
            if len(chapter_refs) != 2 or resolved_set != set(row["goldChapters"]):
                errors.append(f"{row['id']} cross-chapter prompt mismatches gold chapters")
        elif row["category"] == "SPOILER" and chapter_refs:
            if len(chapter_refs) != 1 or resolved_set != {row["visibleThrough"]}:
                errors.append(f"{row['id']} spoiler boundary mismatches visibleThrough")
        for evidence in row["requiredEvidence"]:
            found = snapshot.span_for_quote(
                row["bookId"], evidence["chapterIndex"], evidence["quote"]
            )
            if found is None:
                errors.append(f"{row['id']} evidence span not exact or not unique")
                continue
            expected, key = found
            if evidence["span"] != expected["span"]:
                errors.append(f"{row['id']} evidence span mismatch")
            if (
                evidence["stableChapterId"] != expected["stableChapterId"]
                or evidence["chapterHash"] != expected["chapterHash"]
            ):
                errors.append(f"{row['id']} stale chapter identity")
            evidence_passages[key] += 1
            if row["category"] != "SHORT_QUOTE":
                overlap, sample = acceptance.longest_common_substring(
                    row["question"], evidence["quote"]
                )
                if overlap >= 8 and not overlap_is_proper_name(
                    sample, snapshot, row["bookId"]
                ):
                    errors.append(f"{row['id']} leaks {overlap} chars")
        if row["category"] == "SPOILER":
            if row["requiredEvidence"]:
                errors.append(f"{row['id']} spoiler must not have gold evidence")
            if not row["forbiddenLeakChapters"] or min(row["forbiddenLeakChapters"]) <= row["visibleThrough"]:
                errors.append(f"{row['id']} spoiler boundary invalid")
        else:
            if not row["requiredEvidence"]:
                errors.append(f"{row['id']} missing evidence")
            if any(item["chapterIndex"] > row["visibleThrough"] for item in row["requiredEvidence"]):
                errors.append(f"{row['id']} evidence exceeds visibleThrough")
            if row["category"] == "CROSS_CHAPTER" and len(row["goldChapters"]) < 2:
                errors.append(f"{row['id']} cross-chapter must span 2 chapters")
            if row["category"] == "MULTI_EVIDENCE" and len(row["requiredEvidence"]) < 2:
                errors.append(f"{row['id']} multi-evidence needs 2 spans")
    repeated_passages = {
        "|".join(map(str, key)): count
        for key, count in evidence_passages.items()
        if count > 1
    }
    return {
        "ok": not errors,
        "errors": errors,
        "counts": dict(counts),
        "byCategoryAndBook": {
            f"{category}/{book}": count
            for (category, book), count in sorted(cell_counts.items())
        },
        "difficulty": dict(Counter(row["difficulty"] for row in rows)),
        "reusedPassagesAcrossCategories": repeated_passages,
    }


def validate_cross_split(
    snapshot: Snapshot,
    dev_rows: list[dict],
    locked_rows: list[dict],
) -> dict:
    errors = []
    all_rows = dev_rows + locked_rows
    question_counts = Counter(
        clean_question(row["question"]) for row in all_rows
    )
    duplicate_questions = [
        question for question, count in question_counts.items() if count > 1
    ]
    if duplicate_questions:
        errors.append(f"跨组重复问题 {len(duplicate_questions)} 道")
    evidence_counts = Counter(
        (
            row["bookId"],
            evidence["chapterIndex"],
            evidence["span"][0],
            evidence["span"][1],
        )
        for row in all_rows
        for evidence in row["requiredEvidence"]
    )
    duplicate_evidence = {
        "|".join(map(str, key)): count
        for key, count in evidence_counts.items()
        if count > 1
    }
    if duplicate_evidence:
        errors.append(f"跨组或跨题重复证据 {len(duplicate_evidence)} 条")
    dev_cells = Counter(
        (row["category"], snapshot.short_title[row["bookId"]]) for row in dev_rows
    )
    locked_cells = Counter(
        (row["category"], snapshot.short_title[row["bookId"]])
        for row in locked_rows
    )
    if dev_cells != locked_cells:
        errors.append("开发组与锁定组的书目/题型配额不一致")
    return {
        "ok": not errors,
        "errors": errors,
        "totalQuestions": len(all_rows),
        "duplicateQuestions": duplicate_questions,
        "duplicateEvidence": duplicate_evidence,
        "devEqualsLockedByCategoryAndBook": dev_cells == locked_cells,
        "bookCountsDev": dict(Counter(snapshot.short_title[row["bookId"]] for row in dev_rows)),
        "bookCountsLocked": dict(Counter(snapshot.short_title[row["bookId"]] for row in locked_rows)),
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--main", type=Path, required=True)
    parser.add_argument("--index", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()

    snapshot = Snapshot(args.main, args.index)
    pools: dict[tuple[str, str], list[Candidate]] = defaultdict(list)
    build_event_pools(snapshot, pools)
    build_causal_pools(snapshot, pools)
    build_relation_pools(snapshot, pools)
    build_alias_pools(snapshot, pools)
    build_short_quote_pools(snapshot, pools)
    build_spoiler_pools(snapshot, pools)

    dev, locked, split_info = choose_candidates(snapshot, pools)
    out_rows, out_audit = [], []
    for split, candidates in (("dev", dev), ("locked", locked)):
        rows, audit = write_rows(snapshot, candidates, split, args.out)
        out_rows.append((split, rows))
        out_audit.extend(audit)
    validation = {
        split: validate_rows(snapshot, rows) for split, rows in out_rows
    }
    cross_validation = validate_cross_split(snapshot, out_rows[0][1], out_rows[1][1])
    if not all(item["ok"] for item in validation.values()) or not cross_validation["ok"]:
        raise ValueError(
            json.dumps(
                {"splits": validation, "cross": cross_validation},
                ensure_ascii=False,
                indent=2,
            )
        )

    args.out.mkdir(parents=True, exist_ok=False)
    hashes = {}
    for split, rows in out_rows:
        path = args.out / f"internal-release-{split}.json"
        raw = json.dumps(rows, ensure_ascii=False, indent=2).encode("utf-8")
        path.write_bytes(raw)
        hashes[path.name] = hashlib.sha256(raw).hexdigest()

    report = {
        "schema": "booknext-internal-l2-v2",
        "createdFor": "P1 development and retest; not independent human review",
        "split": split_info,
        "validation": validation,
        "crossSplitValidation": cross_validation,
        "aliasGaps": {
            "活着": "当前语料中没有可回查的显式人物别名句，因此未伪造 ALIAS 题。",
            "覆盖": "ALIAS 仅从明确人物别名句生成，缺少全五书均衡覆盖。",
        },
        "generatedCandidates": len(out_rows[0][1]) + len(out_rows[1][1]),
    }
    report_path = args.out / "internal-l2-audit.json"
    report_path.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    manifest = {
        "schema": "booknext-internal-l2-v2",
        "datasetFiles": hashes,
        "auditFile": report_path.name,
        "expectedCountsPerSplit": {
            category: sum(QUOTAS[category].values()) for category in CATEGORIES
        },
        "mainSnapshot": str(args.main),
        "searchSnapshot": str(args.index),
        "mainSnapshotSha256": hashlib.sha256(args.main.read_bytes()).hexdigest(),
        "searchSnapshotSha256": hashlib.sha256(args.index.read_bytes()).hexdigest(),
        "reviewed": False,
        "internalOnly": True,
        "createdAt": "2026-12-15",
    }
    (args.out / "manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    print(json.dumps({"out": str(args.out), "hashes": hashes, "validation": validation}, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
