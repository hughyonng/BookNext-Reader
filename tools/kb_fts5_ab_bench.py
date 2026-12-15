"""Local A/B benchmark of BookNext passage FTS5 detail/columnsize settings.

Uses the saved five-book passage index and the internal L2 questions. This is a
local approximation of the base FTS query; it does not replace the Android
instrumentation run that exercises the full query planner and merge pipeline.
"""

from __future__ import annotations

import argparse
import json
import math
import re
import sqlite3
import tempfile
import time
from collections import Counter, defaultdict
from pathlib import Path


ENGLISH_STOP = {
    "the", "and", "for", "with", "that", "this", "from", "have", "has", "was",
    "were", "are", "you", "your", "his", "her", "she", "him", "they", "them",
    "what", "who", "how", "why", "when", "which", "not", "but", "its", "into",
    "about",
}
CHINESE_STOP = {
    "什么", "为什", "怎么", "哪里", "哪些", "是不", "不是", "一个", "这个", "那个",
    "我们", "他们", "你们", "以及", "这本", "本书", "书里", "里面",
}
QUERY_NOISE = re.compile(
    "为什么|为何|怎样|怎么|如何|哪里|何处|哪些|哪个|哪一|什么时候|何时|多少|"
    "是谁|什么|谁|是否|能否|有没有|分别|各自|后来|之后|然后|以及|之间|"
    "书中|原文|这段|这段内容|关于|提到|内容|的内容|自己|对方|彼此|互相|"
    "时候|情况|问题|事情|里面|外面|上面|下面|这边|那边|这里|那里|当时|"
    "里的|上的|中的|下的|内的|外的|哪"
)


def is_cjk(char: str) -> bool:
    code = ord(char)
    return (
        0x4E00 <= code <= 0x9FFF
        or 0x3400 <= code <= 0x4DBF
        or 0xF900 <= code <= 0xFAFF
    )


def tokenize(text: str) -> list[str]:
    source = text.lower()
    output: list[str] = []
    index = 0
    while index < len(source):
        char = source[index]
        if is_cjk(char):
            end = index
            while end < len(source) and is_cjk(source[end]):
                end += 1
            run = source[index:end]
            if len(run) == 1:
                output.append(run)
            else:
                output.extend(
                    gram
                    for start in range(len(run) - 1)
                    if (gram := run[start:start + 2]) not in CHINESE_STOP
                )
            index = end
        elif char.isalnum():
            end = index
            while end < len(source) and (
                (source[end].isalnum() and not is_cjk(source[end]))
                or source[end] == "'"
            ):
                end += 1
            word = source[index:end].strip("'")
            if (len(word) >= 2 or word.isdigit()) and word not in ENGLISH_STOP:
                output.append(word)
            index = end
        else:
            index += 1
    return output


def query_terms(query: str, limit: int = 64) -> list[str]:
    cleaned = QUERY_NOISE.sub(" ", query)
    result = []
    for term in tokenize(cleaned):
        if term not in result:
            result.append(term)
        if len(result) >= limit:
            break
    return result


def match_query(query: str) -> str | None:
    terms = query_terms(query)
    if not terms:
        return None
    return " OR ".join('"' + term.replace('"', '""') + '"' for term in terms)


def percentile(values: list[float], fraction: float) -> float:
    if not values:
        return 0.0
    ordered = sorted(values)
    index = min(len(ordered) - 1, math.ceil(len(ordered) * fraction) - 1)
    return ordered[index]


def ranking_metrics(ranks: list[int], chapter_rank: int) -> dict:
    def hit(k: int) -> int:
        return 1 if 0 < chapter_rank <= k else 0

    def any_hit(k: int) -> int:
        return 1 if any(0 < rank <= k for rank in ranks) else 0

    return {
        "chapterHit5": hit(5),
        "chapterHit8": hit(8),
        "anyEvidenceHit5": any_hit(5),
        "anyEvidenceHit8": any_hit(8),
        "complete8": 1 if ranks and all(0 < rank <= 8 for rank in ranks) else 0,
        "conditionHit5": sum(1 for rank in ranks if 0 < rank <= 5),
        "conditionTotal": len(ranks),
        "mrr8": max((1.0 / rank for rank in ranks if 0 < rank <= 8), default=0.0),
        "ndcg8": max(
            (1.0 / math.log2(1 + rank) for rank in ranks if 0 < rank <= 8),
            default=0.0,
        ),
    }


def aggregate_metrics(items: list[dict], suffix: str) -> dict:
    if not items:
        return {"count": 0}
    count = len(items)
    condition_total = sum(item[f"conditionTotal{suffix}"] for item in items)
    condition_hit5 = sum(item[f"conditionHit5{suffix}"] for item in items)
    return {
        "count": count,
        "chapterHit5": sum(item[f"chapterHit5{suffix}"] for item in items) / count,
        "chapterHit8": sum(item[f"chapterHit8{suffix}"] for item in items) / count,
        "anyEvidenceHit5": sum(item[f"anyEvidenceHit5{suffix}"] for item in items) / count,
        "anyEvidenceHit8": sum(item[f"anyEvidenceHit8{suffix}"] for item in items) / count,
        "complete8": sum(item[f"complete8{suffix}"] for item in items) / count,
        "conditionHit5": condition_hit5 / condition_total if condition_total else 0.0,
        "mrr8": sum(item[f"mrr8{suffix}"] for item in items) / count,
        "ndcg8": sum(item[f"ndcg8{suffix}"] for item in items) / count,
    }


CREATE_SQL = (
    "CREATE VIRTUAL TABLE knowledge_passages USING fts5("
    "passageId UNINDEXED, bookId UNINDEXED, stableChapterId UNINDEXED, "
    "chapterIndex UNINDEXED, chapterTitle UNINDEXED, sourceKind UNINDEXED, "
    "sourceHref UNINDEXED, passageIndex UNINDEXED, charStart UNINDEXED, "
    "charEnd UNINDEXED, contentHash UNINDEXED, body, "
    "tokenize='unicode61'{options})"
)
SEARCH_SQL = (
    "SELECT passageId, -bm25(knowledge_passages) AS score "
    "FROM knowledge_passages "
    "WHERE knowledge_passages MATCH ? AND bookId=? "
    "AND CAST(chapterIndex AS INTEGER)<=? "
    "AND sourceKind IN (?,?) "
    "ORDER BY bm25(knowledge_passages), passageId LIMIT 32"
)


def load_questions(paths: list[Path]) -> list[dict]:
    rows = []
    for path in paths:
        rows.extend(json.loads(path.read_text(encoding="utf-8-sig")))
    return rows


def build_database(
    target: Path,
    rows: list[tuple],
    options: str,
) -> tuple[float, int]:
    started = time.perf_counter()
    connection = sqlite3.connect(target)
    connection.execute(CREATE_SQL.format(options=options))
    placeholders = ",".join("?" for _ in range(12))
    connection.executemany(
        f"INSERT INTO knowledge_passages VALUES ({placeholders})",
        rows,
    )
    connection.commit()
    connection.execute("VACUUM")
    elapsed_ms = (time.perf_counter() - started) * 1000
    size = target.stat().st_size
    connection.close()
    return elapsed_ms, size


def run_one(connection: sqlite3.Connection, sql: str, params: tuple) -> tuple[list[str], list[float], float]:
    started = time.perf_counter()
    result = connection.execute(sql, params).fetchall()
    elapsed_ms = (time.perf_counter() - started) * 1000
    return [row[0] for row in result], [float(row[1]) for row in result], elapsed_ms


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--search-db", type=Path, required=True)
    parser.add_argument("--questions", type=Path, nargs="+", required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()

    source = sqlite3.connect(args.search_db.resolve(strict=True).as_uri() + "?immutable=1", uri=True)
    rows = source.execute(
        "SELECT passageId, bookId, stableChapterId, chapterIndex, chapterTitle, "
        "sourceKind, sourceHref, passageIndex, charStart, charEnd, contentHash, body "
        "FROM knowledge_passages ORDER BY passageId"
    ).fetchall()
    source.close()
    questions = load_questions(args.questions)
    passage_meta = {
        row[0]: {
            "chapterIndex": int(row[3]),
            "charStart": int(row[8]),
            "charEnd": int(row[9]),
        }
        for row in rows
    }

    with tempfile.TemporaryDirectory(prefix="booknext-fts5-ab-") as directory:
        temp = Path(directory)
        db_a = temp / "detail-none.db"
        db_b = temp / "default.db"
        build_a_ms, size_a = build_database(
            db_a, rows, ", detail=none, columnsize=0"
        )
        build_b_ms, size_b = build_database(db_b, rows, "")

        conn_a = sqlite3.connect(db_a)
        conn_b = sqlite3.connect(db_b)
        results = []
        for index, row in enumerate(questions):
            match = match_query(row["question"])
            if not match:
                continue
            params = (
                match,
                row["bookId"],
                int(row["visibleThrough"]),
                "BODY",
                "UNKNOWN",
            )
            # One warm call per database, then one measured call.
            run_one(conn_a, SEARCH_SQL, params)
            run_one(conn_b, SEARCH_SQL, params)
            if index % 2:
                ids_a, scores_a, ms_a = run_one(conn_a, SEARCH_SQL, params)
                ids_b, scores_b, ms_b = run_one(conn_b, SEARCH_SQL, params)
            else:
                ids_b, scores_b, ms_b = run_one(conn_b, SEARCH_SQL, params)
                ids_a, scores_a, ms_a = run_one(conn_a, SEARCH_SQL, params)
            results.append(
                {
                    "id": row["id"],
                    "category": row["category"],
                    "bookTitle": row.get("bookTitle", ""),
                    "msA": ms_a,
                    "msB": ms_b,
                    "sameIds": ids_a == ids_b,
                    "sameTop8": ids_a[:8] == ids_b[:8],
                    "sameScores": scores_a == scores_b,
                    "candidateCountA": len(ids_a),
                    "candidateCountB": len(ids_b),
                    "idsA": ids_a,
                    "idsB": ids_b,
                    "scoresA": scores_a,
                    "scoresB": scores_b,
                }
            )
        conn_a.close()
        conn_b.close()

    def summary(items: list[dict]) -> dict:
        a = [item["msA"] for item in items]
        b = [item["msB"] for item in items]
        return {
            "count": len(items),
            "p50A": percentile(a, 0.50),
            "p95A": percentile(a, 0.95),
            "p99A": percentile(a, 0.99),
            "p50B": percentile(b, 0.50),
            "p95B": percentile(b, 0.95),
            "p99B": percentile(b, 0.99),
        }

    ranked_items = []
    spoiler_leak_a = 0
    spoiler_leak_b = 0
    question_by_id = {row["id"]: row for row in questions}
    for result in results:
        row = question_by_id[result["id"]]
        if row["category"] == "SPOILER":
            max_chapter = int(row["visibleThrough"])
            spoiler_leak_a += sum(
                1 for pid in result["idsA"] if passage_meta[pid]["chapterIndex"] > max_chapter
            )
            spoiler_leak_b += sum(
                1 for pid in result["idsB"] if passage_meta[pid]["chapterIndex"] > max_chapter
            )
            continue

        def ranks_for(ids: list[str]) -> tuple[list[int], int]:
            ranks = []
            for evidence in row["requiredEvidence"]:
                start, end = evidence["span"]
                chapter = int(evidence["chapterIndex"])
                rank = 0
                for index, passage_id in enumerate(ids, 1):
                    meta = passage_meta[passage_id]
                    if (
                        meta["chapterIndex"] == chapter
                        and meta["charStart"] <= start
                        and meta["charEnd"] >= end
                    ):
                        rank = index
                        break
                ranks.append(rank)
            chapter_rank = 0
            for index, passage_id in enumerate(ids, 1):
                if passage_meta[passage_id]["chapterIndex"] in row["goldChapters"]:
                    chapter_rank = index
                    break
            return ranks, chapter_rank

        ranks_a, chapter_rank_a = ranks_for(result["idsA"])
        ranks_b, chapter_rank_b = ranks_for(result["idsB"])
        metrics_a = ranking_metrics(ranks_a, chapter_rank_a)
        metrics_b = ranking_metrics(ranks_b, chapter_rank_b)
        ranked_items.append(
            {
                "id": result["id"],
                "category": result["category"],
                "bookTitle": result["bookTitle"],
                **{key + "A": value for key, value in metrics_a.items()},
                **{key + "B": value for key, value in metrics_b.items()},
            }
        )

    by_category = defaultdict(list)
    by_book = defaultdict(list)
    for item in results:
        by_category[item["category"]].append(item)
        by_book[item["bookTitle"]].append(item)
    report = {
        "scope": "local five-book base FTS query approximation; not Android full planner",
        "questions": len(results),
        "database": {
            "rows": len(rows),
            "buildAms": build_a_ms,
            "buildBms": build_b_ms,
            "sizeABytes": size_a,
            "sizeBBytes": size_b,
            "sizeRatioBToA": size_b / size_a,
        },
        "sameCandidateIds": sum(item["sameIds"] for item in results),
        "sameTop8CandidateIds": sum(item["sameTop8"] for item in results),
        "sameScores": sum(item["sameScores"] for item in results),
        "rankingMetricsApprox": {
            "warning": "base-query approximation; full Android planner and compound merge are not exercised",
            "groupA": aggregate_metrics(ranked_items, "A"),
            "groupB": aggregate_metrics(ranked_items, "B"),
        },
        "spoilerLeakHits": {"A": spoiler_leak_a, "B": spoiler_leak_b},
        "summary": summary(results),
        "byCategory": {key: summary(value) for key, value in sorted(by_category.items())},
        "byBook": {key: summary(value) for key, value in sorted(by_book.items())},
        "metricsByCategoryA": {
            key: aggregate_metrics([x for x in ranked_items if x["category"] == key], "A")
            for key in sorted({x["category"] for x in ranked_items})
        },
        "metricsByCategoryB": {
            key: aggregate_metrics([x for x in ranked_items if x["category"] == key], "B")
            for key in sorted({x["category"] for x in ranked_items})
        },
        "rows": results,
    }
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({key: value for key, value in report.items() if key != "rows"}, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
