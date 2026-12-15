"""汇总 Android 分级验收 JSONL。检索分数与语义复核、实际回跳分开。"""
import argparse
import json
import math
from collections import Counter, defaultdict
from pathlib import Path
from statistics import mean


def report(group):
    ranking = [r for r in group if r['category'] != "SPOILER"]
    times = sorted(r['warmMs'] for r in group)
    def percentile(fraction):
        return times[min(len(times) - 1, math.ceil(fraction * len(times)) - 1)]
    plan_kinds = Counter(r.get("planKind", "LEGACY") for r in group)
    rejected = Counter()
    for row in group:
        reasons = row.get("rejectedAliasCounts") or {}
        if isinstance(reasons, dict):
            for reason, count in reasons.items():
                rejected[reason] += int(count)
    result = dict(size=len(group), stages=dict(Counter(r['stage'] for r in group)),
                  warmP50Ms=percentile(.50), warmP95Ms=percentile(.95),
                  warmP99Ms=percentile(.99), planKinds=dict(plan_kinds),
                  expanded=sum(bool(r.get("expanded")) for r in group),
                  rejectedAliasCounts=dict(rejected))
    branch_counts = [r["branchCount"] for r in group if isinstance(r.get("branchCount"), int)]
    raw_counts = [r["rawCandidateCount"] for r in group if isinstance(r.get("rawCandidateCount"), int)]
    unique_counts = [r["uniqueCandidateCount"] for r in group
                     if isinstance(r.get("uniqueCandidateCount"), int)]
    candidate_counts = [r["candidateCount"] for r in group if isinstance(r.get("candidateCount"), int)]
    if branch_counts:
        result["branchCountMean"] = mean(branch_counts)
    if raw_counts:
        result["rawCandidateCountMean"] = mean(raw_counts)
    if unique_counts:
        result["uniqueCandidateCountMean"] = mean(unique_counts)
    if candidate_counts:
        result["candidateCountMean"] = mean(candidate_counts)
    if not ranking:
        return result
    def score(ranks):
        def hit(k):
            count = sum(0 < r <= k for r in ranks)
            n = len(ranks)
            p = count / n
            z = 1.959964
            den = 1+z*z/n
            radius = z*math.sqrt(p*(1-p)/n+z*z/(4*n*n))
            center = p+z*z/(2*n)
            return dict(numerator=count, denominator=n, rate=p,
                        wilson95=[max(0,(center-radius)/den), min(1,(center+radius)/den)])
        return dict(hit5=hit(5), hit8=hit(8),
                    MRR8=mean(1/r if 0<r<=8 else 0 for r in ranks),
                    nDCG8=mean(1/math.log2(1+r) if 0<r<=8 else 0 for r in ranks))
    conditions=[r['conditionRanks'] for r in ranking]
    result.update(chapter=score([r['chapterRank'] for r in ranking]),
                  passage=score([min((x for x in row if x),default=0) for row in conditions]),
                  conditionHit5=mean(0<x<=5 for row in conditions for x in row),
                  conditionRecall32=mean(0<x<=32 for row in conditions for x in row),
                  complete8=mean(all(0<x<=8 for x in row) for row in conditions))
    return result


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log",type=Path)
    args=parser.parse_args()
    rows=[json.loads(x) for x in args.log.read_text(encoding="utf-8-sig").splitlines() if x.strip()]
    if len({(x["sha256"],x["dataset"],x["device"]) for x in rows})!=1:
        raise ValueError("题集、设备或指纹不一致")
    n=len({x["id"] for x in rows})
    groups=defaultdict(list)
    by_book=defaultdict(lambda: defaultdict(list))
    paired=defaultdict(dict)
    for row in rows:
        mode=row["mode"]
        if mode in paired[row["id"]] or (not row['conditionRanks'] and row['category']!='SPOILER'):
            raise ValueError("重复或缺少证据条件")
        paired[row["id"]][mode]=row
        groups[mode].append(row)
        groups[mode+'/'+row["category"]].append(row)
        by_book[mode][row.get("bookTitle") or row.get("book", "unknown")].append(row)
    if len(paired)!=n or any(set(x)!={"FTS","FTS_ALIAS"} for x in paired.values()):
        raise ValueError("报告不完整")
    differences={k:{mode:v['conditionRanks'] for mode,v in pair.items()} for k,pair in paired.items()
                 if pair['FTS']['conditionRanks']!=pair['FTS_ALIAS']['conditionRanks']}
    print(json.dumps(dict(dataset=rows[0]['dataset'],sha256=rows[0]['sha256'],device=rows[0]['device'],
                          groups={k:report(v) for k,v in groups.items()}, changes=differences,
                          byBook={mode:{book:report(items) for book,items in books.items()}
                                  for mode,books in by_book.items()},
                          scope="仅检索，防剧透仅检查章界。答案正确性、语义支持和回跳另验。"),
                     ensure_ascii=False,indent=2))


if __name__=='__main__':
    main()
