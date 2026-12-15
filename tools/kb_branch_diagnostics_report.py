"""Attribute internal-L2 failures to branch stages and replay merge strategies."""

import argparse
import json
import math
import re
from collections import Counter, defaultdict
from pathlib import Path


RRF_K = 60.0
WEIGHTS = {
    "PRIMARY": 1.0,
    "CONDITION": 1.0,
    "ANCHOR": 1.35,
    "ACTION": 1.20,
    "PROXIMITY": 1.35,
    "EVENT": 1.40,
    "ALIAS": 0.75,
}
DISTINCT_CHAPTER_CUE = re.compile(r"分别|各自|两处|两章|跨章|前后|先后|后来|先.*后")
QUERY_NOISE = re.compile(
    "为什么|为何|怎样|怎么|如何|哪里|何处|哪些|哪个|哪一|什么时候|何时|多少|"
    "是谁|什么|谁|是否|能否|有没有|分别|各自|后来|之后|然后|以及|之间|"
    "书中|原文|这段|这段内容|关于|提到|内容|的内容|自己|对方|彼此|互相|"
    "时候|情况|问题|事情|里面|外面|上面|下面|这边|那边|这里|那里|当时|"
    "里的|上的|中的|下的|内的|外的|哪"
)
CORE_SPLIT = re.compile(
    r"(?:为什么|为何|怎么样|怎样|怎么|如何|何处|在哪里|哪里|哪些|哪个|哪一|哪位|"
    r"什么时候|什么|是否|能否|有没有|是谁的|是谁|谁|到底|有何|之间|有什么|"
    r"分别|各自|以及|后来|之后|然后|关于|提到|书中|原文|这段|哪|[的与和在把被给了，。？！；、\s])"
)
CHINESE_STOP = {
    "什么", "为什", "怎么", "哪里", "哪些", "是不", "不是", "一个", "这个", "那个",
    "我们", "他们", "你们", "以及", "这本", "本书", "书里", "里面",
}
ENGLISH_STOP = {
    "the", "and", "for", "with", "that", "this", "from", "have", "has", "was", "were",
    "are", "you", "your", "his", "her", "she", "him", "they", "them", "what", "who",
    "how", "why", "when", "which", "not", "but", "its", "into", "about",
}
ANCHOR_STOP = {"为什么", "为何", "怎样", "怎么", "如何", "什么", "哪些", "哪里"}


def is_cjk(char):
    code = ord(char)
    return (
        0x3400 <= code <= 0x4DBF
        or 0x4E00 <= code <= 0x9FFF
        or 0xF900 <= code <= 0xFAFF
    )


def tokenize(text):
    out = []
    source = text.lower()
    index = 0
    while index < len(source):
        char = source[index]
        if is_cjk(char):
            end = index
            while end < len(source) and is_cjk(source[end]):
                end += 1
            run = source[index:end]
            if len(run) == 1:
                out.append(run)
            else:
                for start in range(len(run) - 1):
                    gram = run[start:start + 2]
                    if gram not in CHINESE_STOP:
                        out.append(gram)
            index = end
        elif char.isalnum():
            end = index
            while (
                end < len(source)
                and (source[end].isalnum() or source[end] == "'")
                and not is_cjk(source[end])
            ):
                end += 1
            word = source[index:end].strip("'")
            if (len(word) >= 2 or word.isdigit()) and word not in ENGLISH_STOP:
                out.append(word)
            index = end
        else:
            index += 1
    return out


def query_terms(text):
    cleaned = QUERY_NOISE.sub(" ", text)
    return list(dict.fromkeys(tokenize(cleaned)))[:64]


def core_anchors(text):
    anchors = []
    seen = set()
    for segment in CORE_SPLIT.split(text):
        segment = segment.strip()
        if len(segment) < 2:
            continue
        candidates = []
        if len(segment) <= 4:
            candidates.append(segment)
        candidates.extend(query_terms(segment))
        for candidate in candidates:
            if candidate in ANCHOR_STOP or candidate in seen:
                continue
            seen.add(candidate)
            anchors.append(candidate)
            if len(anchors) >= 12:
                return anchors
    return anchors


def load_jsonl(path):
    return [json.loads(line) for line in path.read_text(encoding="utf-8-sig").splitlines() if line.strip()]


def covers(candidate, proof):
    start, end = proof["span"]
    return (
        candidate["chapterIndex"] == proof["chapterIndex"]
        and candidate["charStart"] <= start
        and candidate["charEnd"] >= end
    )


def overlaps(candidate, proof):
    start, end = proof["span"]
    return (
        candidate["chapterIndex"] == proof["chapterIndex"]
        and candidate["charStart"] < end
        and candidate["charEnd"] > start
    )


def percentile(values, fraction):
    if not values:
        return None
    ordered = sorted(values)
    return ordered[min(len(ordered) - 1, math.ceil(fraction * len(ordered)) - 1)]


def condition_attribution(row, case):
    proofs = case["requiredEvidence"]
    final_ranks = row.get("conditionRanks") or []
    if row.get("conditionCount", 0) == 1:
        branches = [branch for branch in row.get("branches", []) if branch.get("role") == "PRIMARY"]
        branch = branches[0] if branches else None
        proof = proofs[0] if proofs else None
        if branch is None:
            return "SPLIT_MISSING", [{"conditionIndex": 0, "cause": "SPLIT_MISSING"}]
        raw_rank = next(
            (index for index, candidate in enumerate(branch.get("candidates", []), 1) if covers(candidate, proof)),
            0,
        )
        accepted_candidates = [candidate for candidate in branch.get("candidates", []) if candidate.get("accepted")]
        accepted_rank = next(
            (index for index, candidate in enumerate(accepted_candidates, 1) if covers(candidate, proof)),
            0,
        )
        final_rank = final_ranks[0] if final_ranks else 0
        if not raw_rank:
            cause = "CHUNK_BOUNDARY" if any(
                overlaps(candidate, proof) for candidate in branch.get("candidates", [])
            ) else "CONDITION_RECALL_MISSING"
        elif not accepted_rank:
            cause = "CONDITION_ACCEPTANCE_DROP"
        elif final_rank == 0:
            cause = "QUOTA_OR_DEDUP_DROP"
        elif final_rank > 8:
            cause = "FINAL_RANK_BELOW_CUTOFF"
        else:
            cause = "RETURNED_TOP8"
        return cause, [
            {
                "conditionIndex": 0,
                "cause": cause,
                "rawGoldRank": raw_rank,
                "acceptedGoldRank": accepted_rank,
                "finalRank": final_rank,
                "queryText": branch.get("queryText"),
                "branchAccepted": branch.get("accepted"),
            }
        ]
    condition_branches = {
        branch["conditionIndex"]: branch
        for branch in row.get("branches", [])
        if branch.get("role") == "CONDITION" and branch.get("conditionIndex") is not None
    }
    conditions = []
    for index, proof in enumerate(proofs):
        branch = condition_branches.get(index)
        final_rank = final_ranks[index] if index < len(final_ranks) else 0
        raw_rank = branch.get("rawGoldRank") if branch else None
        accepted_rank = branch.get("acceptedGoldRank") if branch else None
        if branch is None:
            cause = "SPLIT_MISSING"
        elif not raw_rank:
            cause = "CHUNK_BOUNDARY" if any(
                overlaps(candidate, proof) for candidate in branch.get("candidates", [])
            ) else "CONDITION_RECALL_MISSING"
        elif not accepted_rank:
            cause = "CONDITION_ACCEPTANCE_DROP"
        elif accepted_rank > 8:
            cause = "CONDITION_RANK_BELOW8"
        elif final_rank == 0:
            cause = "QUOTA_OR_DEDUP_DROP"
        elif final_rank > 8:
            cause = "FINAL_RANK_BELOW_CUTOFF"
        else:
            cause = "RETURNED_TOP8"
        conditions.append(
            {
                "conditionIndex": index,
                "cause": cause,
                "rawGoldRank": raw_rank,
                "acceptedGoldRank": accepted_rank,
                "finalRank": final_rank,
                "queryText": branch.get("queryText") if branch else None,
                "branchAccepted": branch.get("accepted") if branch else None,
            }
        )
    priority = [
        "SPLIT_MISSING",
        "CHUNK_BOUNDARY",
        "CONDITION_RECALL_MISSING",
        "CONDITION_ACCEPTANCE_DROP",
        "CONDITION_RANK_BELOW8",
        "QUOTA_OR_DEDUP_DROP",
        "FINAL_RANK_BELOW_CUTOFF",
        "RETURNED_TOP8",
    ]
    main_cause = next(
        (cause for cause in priority if any(item["cause"] == cause for item in conditions)),
        "OTHER",
    )
    return main_cause, conditions


class Entry:
    def __init__(self, candidate):
        self.passage_id = candidate["passageId"]
        self.candidate = candidate
        self.occurrences = []

    @property
    def best_rank(self):
        return min(occurrence[1] for occurrence in self.occurrences)

    def score(self, mode):
        values = [WEIGHTS[role] / (RRF_K + rank) for role, rank, _, _ in self.occurrences]
        return max(values) if mode == "max" else sum(values)

    def condition_ranks(self):
        result = {}
        for role, rank, condition_index, _ in self.occurrences:
            if role == "CONDITION" and condition_index is not None:
                result[condition_index] = min(result.get(condition_index, rank), rank)
        return result

    def covers_condition(self, condition_index):
        return condition_index in self.condition_ranks()

    def anchor_match_count(self, condition_index):
        counts = []
        for role, _, occurrence_condition, anchors in self.occurrences:
            if role != "CONDITION" or occurrence_condition != condition_index:
                continue
            counts.append(sum(anchor in self.candidate.get("original", "") for anchor in set(anchors)))
        return max(counts, default=0)


def order_key(entry, score_mode):
    candidate = entry.candidate
    return (
        -entry.score(score_mode),
        entry.best_rank,
        candidate["chapterIndex"],
        candidate["charStart"],
        candidate["passageId"],
    )


def near_duplicate(left, right):
    a, b = left.candidate, right.candidate
    if left.passage_id == right.passage_id:
        return True
    if a["stableChapterId"] != b["stableChapterId"]:
        return False
    if a.get("original") and a.get("original") == b.get("original"):
        return True
    left_length = a["charEnd"] - a["charStart"]
    right_length = b["charEnd"] - b["charStart"]
    if left_length <= 0 or right_length <= 0:
        return False
    overlap = min(a["charEnd"], b["charEnd"]) - max(a["charStart"], b["charStart"])
    return overlap > min(left_length, right_length) * 0.8


def can_add(selected, entry):
    return entry not in selected and not any(near_duplicate(existing, entry) for existing in selected)


def build_entries(row):
    entries = {}
    for branch in row.get("branches", []):
        role = branch["role"]
        condition_index = branch.get("conditionIndex")
        anchors = core_anchors(branch.get("queryText", "")) if role == "CONDITION" else []
        details = {candidate["passageId"]: candidate for candidate in branch.get("candidates", [])}
        for accepted_rank, passage_id in enumerate(branch.get("acceptedCandidateIds", []), start=1):
            candidate = details.get(passage_id)
            if candidate is None:
                continue
            entry = entries.setdefault(passage_id, Entry(candidate))
            entry.occurrences.append((role, accepted_rank, condition_index, anchors))
    return entries


def choose_reserved(entries, base_ordered, conditions, require_distinct):
    reserved = []
    for condition_index in conditions:
        candidates = sorted(
            [entry for entry in entries.values() if entry.covers_condition(condition_index)],
            key=lambda entry: (
                -entry.anchor_match_count(condition_index),
                -entry.score("sum"),
                entry.best_rank,
                entry.candidate["chapterIndex"],
                entry.candidate["charStart"],
                entry.passage_id,
            ),
        )
        eligible = candidates
        if require_distinct and reserved:
            used_chapters = {entry.candidate["chapterIndex"] for entry in reserved}
            eligible = [entry for entry in candidates if entry.candidate["chapterIndex"] not in used_chapters]
            if not eligible:
                eligible = candidates
        chosen = next((entry for entry in eligible if can_add(reserved, entry)), None)
        if chosen is not None:
            reserved.append(chosen)
    return reserved


def merge_strategy(row, case, strategy, candidate_depth=32):
    entries = build_entries(row)
    conditions = list(range(row.get("conditionCount", 0))) if row.get("conditionCount", 0) > 1 else []
    require_distinct = len(conditions) > 1 and bool(DISTINCT_CHAPTER_CUE.search(case["question"]))
    score_mode = "max" if strategy in {"C", "C_NO_RESERVE"} else "sum"
    base_ordered = sorted(entries.values(), key=lambda entry: order_key(entry, score_mode))
    if strategy == "A" and conditions:
        queues = {}
        for condition_index in conditions:
            queues[condition_index] = sorted(
                [entry for entry in entries.values() if entry.covers_condition(condition_index)],
                key=lambda entry: (entry.condition_ranks()[condition_index], entry.best_rank, entry.passage_id),
            )
        selected = []
        cursor = {condition_index: 0 for condition_index in conditions}
        while len(selected) < min(8, candidate_depth):
            progress = False
            for condition_index in conditions:
                queue = queues[condition_index]
                while cursor[condition_index] < len(queue):
                    entry = queue[cursor[condition_index]]
                    cursor[condition_index] += 1
                    if require_distinct and any(
                        existing.candidate["chapterIndex"] == entry.candidate["chapterIndex"]
                        for existing in selected
                    ):
                        continue
                    if can_add(selected, entry):
                        selected.append(entry)
                        progress = True
                        break
                if len(selected) >= min(8, candidate_depth):
                    break
            if not progress:
                break
        for entry in base_ordered:
            if len(selected) >= candidate_depth:
                break
            if can_add(selected, entry):
                selected.append(entry)
        return selected[:candidate_depth]
    if strategy == "B" and conditions:
        selected = []
        for tier in (1, 2):
            for condition_index in conditions:
                queue = sorted(
                    [entry for entry in entries.values() if entry.covers_condition(condition_index)],
                    key=lambda entry: (entry.condition_ranks()[condition_index], entry.best_rank, entry.passage_id),
                )
                if tier <= len(queue):
                    entry = queue[tier - 1]
                    if can_add(selected, entry):
                        selected.append(entry)
        for entry in base_ordered:
            if len(selected) >= candidate_depth:
                break
            if can_add(selected, entry):
                selected.append(entry)
        return selected[:candidate_depth]
    reserved = [] if strategy == "C_NO_RESERVE" else choose_reserved(
        entries, base_ordered, conditions, require_distinct
    )
    selected = list(reserved)
    for entry in base_ordered:
        if len(selected) >= candidate_depth:
            break
        if can_add(selected, entry):
            selected.append(entry)
    return selected[:candidate_depth]


def rank_metrics(row, case, candidate_ids):
    proofs = case["requiredEvidence"]
    condition_ranks = []
    chapter_rank = 0
    for proof in proofs:
        rank = 0
        for index, passage_id in enumerate(candidate_ids, start=1):
            candidate = row["_candidate_details"].get(passage_id)
            if candidate and covers(candidate, proof):
                rank = index
                break
        condition_ranks.append(rank)
        if chapter_rank == 0:
            for index, passage_id in enumerate(candidate_ids, start=1):
                candidate = row["_candidate_details"].get(passage_id)
                if candidate and candidate["chapterIndex"] == proof["chapterIndex"]:
                    chapter_rank = index
                    break
    return chapter_rank, condition_ranks


def metrics_for_rows(items):
    non_spoiler = [item for item in items if item["category"] != "SPOILER"]
    condition_ranks = [rank for item in non_spoiler for rank in item["conditionRanks"]]
    min_ranks = [min(item["conditionRanks"], default=0) for item in non_spoiler]

    def hit_rate(values, limit):
        return sum(0 < value <= limit for value in values) / len(values) if values else None

    def ndcg(values):
        if not non_spoiler:
            return None
        return sum(1 / math.log2(1 + value) if 0 < value <= 8 else 0 for value in values) / len(values)

    return {
        "count": len(non_spoiler),
        "chapterHit5": hit_rate([item["chapterRank"] for item in non_spoiler], 5),
        "chapterHit8": hit_rate([item["chapterRank"] for item in non_spoiler], 8),
        "anyEvidenceHit5": hit_rate(min_ranks, 5),
        "anyEvidenceHit8": hit_rate(min_ranks, 8),
        "conditionHit5": hit_rate(condition_ranks, 5),
        "conditionRecall32": hit_rate(condition_ranks, 32),
        "complete8": sum(all(0 < rank <= 8 for rank in item["conditionRanks"]) for item in non_spoiler)
        / len(non_spoiler)
        if non_spoiler
        else None,
        "MRR8": sum(1 / rank if 0 < rank <= 8 else 0 for rank in min_ranks) / len(non_spoiler)
        if non_spoiler
        else None,
        "nDCG8": ndcg(min_ranks),
    }


def analyze_set(rows, cases):
    rows = [row for row in rows if row["mode"] == "FTS"]
    non_spoiler = [row for row in rows if row["category"] != "SPOILER"]
    attributions = []
    for row in non_spoiler:
        cause, conditions = condition_attribution(row, cases[row["id"]])
        attributions.append(
            {
                "id": row["id"],
                "bookTitle": row.get("bookTitle") or row.get("book"),
                "category": row["category"],
                "question": cases[row["id"]]["question"],
                "stage": row.get("stage"),
                "mainCause": cause,
                "conditions": conditions,
            }
        )
    branch_latencies = [
        branch["elapsedMs"]
        for row in rows
        for branch in row.get("branches", [])
        if branch.get("role") == "CONDITION"
    ]
    zero_accepted_branches = [
        {
            "id": row["id"],
            "category": row["category"],
            "queryText": branch["queryText"],
            "returned": branch["returned"],
            "accepted": branch["accepted"],
        }
        for row in rows
        for branch in row.get("branches", [])
        if branch.get("role") == "CONDITION" and branch.get("returned", 0) > 0 and branch.get("accepted", 0) == 0
    ]
    condition_causes = Counter(
        item["cause"] for attribution in attributions for item in attribution["conditions"]
    )
    question_causes = Counter(item["mainCause"] for item in attributions)

    strategy_results = {}
    strategies = ("BASELINE", "A", "B", "C", "C_NO_RESERVE")
    for strategy in strategies:
        replay_items = []
        top8_exact_matches = 0
        for row in non_spoiler:
            case = cases[row["id"]]
            details = {}
            for branch in row.get("branches", []):
                for candidate in branch.get("candidates", []):
                    details[candidate["passageId"]] = candidate
            row["_candidate_details"] = details
            selected = merge_strategy(row, case, strategy)
            candidate_ids = [entry.passage_id for entry in selected]
            chapter_rank, condition_ranks = rank_metrics(row, case, candidate_ids)
            if candidate_ids[:8] == row.get("candidateIds", [])[:8]:
                top8_exact_matches += 1
            replay_items.append(
                {
                    "id": row["id"],
                    "category": row["category"],
                    "chapterRank": chapter_rank,
                    "conditionRanks": condition_ranks,
                }
            )
        by_category = {
            category: metrics_for_rows([item for item in replay_items if item["category"] == category])
            for category in sorted({item["category"] for item in replay_items})
        }
        strategy_results[strategy] = {
            "overall": metrics_for_rows(replay_items),
            "byCategory": by_category,
            "top8ExactMatchAgainstDevice": top8_exact_matches,
        }

    return {
        "rows": len(rows),
        "nonSpoilerRows": len(non_spoiler),
        "questionCauses": dict(question_causes),
        "conditionCauses": dict(condition_causes),
        "conditionBranchLatencyMs": {
            "count": len(branch_latencies),
            "p50": percentile(branch_latencies, 0.50),
            "p95": percentile(branch_latencies, 0.95),
            "p99": percentile(branch_latencies, 0.99),
        },
        "zeroAcceptedConditionBranches": {
            "count": len(zero_accepted_branches),
            "examples": zero_accepted_branches[:30],
        },
        "strategies": strategy_results,
        "attributions": attributions,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--diagnostics-dir", type=Path, required=True)
    parser.add_argument("--dataset-dir", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    result = {}
    for set_name in ("dev", "locked"):
        diagnostics_path = args.diagnostics_dir / f"internal-release-{set_name}.jsonl"
        if not diagnostics_path.exists():
            continue
        rows = load_jsonl(diagnostics_path)
        cases = {
            case["id"]: case
            for case in json.loads((args.dataset_dir / f"internal-release-{set_name}.json").read_text("utf-8"))
        }
        result[set_name] = analyze_set(rows, cases)
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
