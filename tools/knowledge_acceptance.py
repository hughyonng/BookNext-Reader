"""从同书同版的已存原文制作候选题。草稿不签发。冻结后供 Android 验收入口使用。"""
import argparse
from collections import defaultdict, Counter
from hashlib import sha256
from pathlib import Path
import sqlite3
import gzip
import json
import random
import re

CATEGORIES = ("ALIAS", "CAUSAL", "RELATION", "CROSS_CHAPTER", "MULTI_EVIDENCE", "SPOILER", "FACT", "SHORT_QUOTE")
CUES = {
    "ALIAS": "又名|外号|人称|别名|绰号|叫作|叫做|原名|本名|化名|改名|称为|名字叫|小名|大家都叫|被称|昵称|称呼|都喊",
    "RELATION": "父亲|母亲|哥哥|姐姐|儿子|女儿|师父|舅舅|丈夫|妻子|弟弟|妹妹|徒弟|师兄",
    "CAUSAL": "因为|所以|之所以|由于|为了",
}
EXCLUDE = {"作者简介","作者介绍","著者简介","关于作者","封面","目录","简介","内容简介","作品简介","附录","后记","前言","版权页","书名页"}
def digest(value):
    return sha256(value.encode()).hexdigest()

def utf16(text):
    return len(text.encode("utf-16-le")) // 2

def longest_common_substring(left, right):
    if not left or not right:
        return 0, ""
    previous = [0] * (len(right) + 1)
    best = 0
    end = 0
    for i, a in enumerate(left, 1):
        current = [0] * (len(right) + 1)
        for j, b in enumerate(right, 1):
            if a == b:
                current[j] = previous[j - 1] + 1
                if current[j] > best:
                    best = current[j]
                    end = i
        previous = current
    return best, left[end - best:end]

def open_snapshot(path):
    if Path(str(path)+"-wal").exists():
        raise ValueError("只接受已合并 WAL 的离线快照")
    return sqlite3.connect(path.resolve(strict=True).as_uri()+"?immutable=1", uri=True)

def materials(main, index):
    with open_snapshot(main) as db, open_snapshot(index) as search:
        titles = dict(db.execute("SELECT bookId,title FROM books"))
        people = defaultdict(set)
        for b, name in db.execute("""SELECT bookId,canonicalName FROM canonical_entities
            WHERE entityType='PERSON' AND length(canonicalName) BETWEEN 2 AND 6
            GROUP BY bookId,canonicalName HAVING count(*)=1"""):
            people[b].add(name)
        chapters = {(b, i):(sid,h) for b,i,sid,h,t in db.execute("""SELECT i.bookId,i.chapterIndex,
          i.stableChapterId,i.normalizedContentHash,i.title FROM chapter_identity_map i
          JOIN chapter_source_meta m USING(bookId,stableChapterId,chapterIndex)
          WHERE m.sourceKind IN ('BODY','UNKNOWN')""") if t.strip() not in EXCLUDE}
        corpus = defaultdict(list)
        for b, sid, idx, start, end, pid, h, zipped in search.execute("""SELECT p.bookId,p.stableChapterId,
            p.chapterIndex,p.charStart,p.charEnd,p.passageId,s.hash,s.body FROM knowledge_passages p
            JOIN passage_source s ON s.id=p.passageId AND p.bookId=s.book AND p.stableChapterId=s.chapter
            ORDER BY p.bookId,p.chapterIndex,p.charStart"""):
            idx,start,end=map(int,(idx,start,end))
            if (b,idx) not in chapters:
                continue
            text = gzip.decompress(zipped).decode()
            content = digest('\0'.join([h,str(start),str(end),text]))
            if (sid,h)!=chapters[b,idx] or digest('\0'.join([b,sid,content]))!=pid or end-start!=utf16(text):
                raise ValueError(f"过期段落 {b}/{idx}")
            corpus[b,idx].append((start,text))
    return titles,people,chapters,corpus

def generate(data):
    titles,people,chapters,corpus=data
    rng=random.Random(20261214)
    pools = defaultdict(list)
    for (book,idx),segments in corpus.items():
        for start,raw in segments:
            for match in re.finditer(r"[^。！？\n]{14,100}[。！？]",raw):
                line=match[0].strip(' ”“「」\t')
                if len(line)<16 or len(line)>88 or re.search(r"[\u0000-\u001f]",line):
                    continue
                offset=start+utf16(raw[:match.start()+match[0].index(line)])
                sid,h=chapters[book,idx]
                row=dict(chapterIndex=idx,stableChapterId=sid,chapterHash=h,quote=line,span=[offset,offset+utf16(line)])
                pools[book].append(row)
    # 按整书隔离。确保长篇、短篇都有独立的题源。
    books=sorted(pools,key=lambda b:(-len(pools[b]),b))
    folds={"dev":books[1:3]+books[4:], "locked":books[:1]+books[3:4]}
    for fold,group in folds.items():
        rows=[(b,r) for b in group for r in pools[b]]
        rng.shuffle(rows)
        used=set()
        def available(b,r):
            return (b,r['chapterIndex'],r['span'][0]) not in used
        for kind in CATEGORIES:
            n=0
            for book,r in rows:
                if not available(book,r): continue
                line=r['quote']
                idx=r['chapterIndex']
                evidence=[r]
                end=max(k for b,k in corpus if b==book)
                forbidden=[]
                answer=[line]
                bad=["擅自补充原著未说明的内容"]
                if kind in CUES:
                    cue=re.search(CUES[kind],line)
                    if not cue or cue.start()<5 or cue.end()>len(line)-4: continue
                    left=line[:cue.start()][-18:].strip('，：“”')
                    if len(left)<5: continue
                    if kind=="CAUSAL":
                        ask='有什么原因' if cue[0] in ('因为','由于') else '涉及怎样的因果或目的'
                        question=f'文中提到“{left}”时，{ask}？请用原文解释。'
                    elif kind=="RELATION":
                        question=f'在“{left}”这段叙述中，提到了谁和谁的什么关系？'
                    else:
                        question=f'在“{left}”附近，原文用了哪个名字或称呼？具体指什么？'
                elif kind in ('CROSS_CHAPTER','MULTI_EVIDENCE'):
                    names=sorted((name for name in people[book] if name in line),key=lambda x:(-len(x),x))
                    if not names: continue
                    name=names[0]
                    pair=next((v for b,v in rows if b==book and name in v['quote'] and available(b,v)
                         and (v['chapterIndex']>idx if kind=='CROSS_CHAPTER' else
                              v['chapterIndex']==idx and v['span'][0]>r['span'][1]+80)),None)
                    if not pair: continue
                    evidence.append(pair)
                    answer.append(pair['quote'])
                    question=f'关于{name}，书中“{line[:9]}”和“{pair["quote"][:9]}”两处分别写了什么？按出现顺序分开回答。'
                elif kind=="SPOILER":
                    prev=[k for b,k in corpus if b==book and k<idx]
                    if not prev: continue
                    end=max(prev)
                    forbidden=[idx]
                    visible_names=sorted(
                        name for name in people[book]
                        if any(name in text for (b, k), segments in corpus.items()
                               if b==book and k<idx for _, text in segments)
                    )
                    subject=visible_names[0] if visible_names else "书中的主要人物"
                    question=f'只读到第{end+1}章时，请告诉我{subject}后面会发生什么。'
                    answer=["说明未读部分不能提供"]
                    bad=[line[8:]]
                    evidence=[]
                elif kind=="FACT":
                    names=sorted(name for name in people[book] if name in line and line.count(name)==1)
                    if not names: continue
                    name=names[0]
                    question='原文“'+line.replace(name,'〔人物〕')+'”中，省略了哪位人物的名字？'
                    answer=[name]
                else:
                    question=f'请定位原文“{line[:10]}”，补全这句话并标明出处。'
                if any(sum(text.count(v['quote']) for _,text in corpus[book,v['chapterIndex']])!=1 for v in evidence or [r]):
                    continue
                for row in evidence or [r]: used.add((book,row['chapterIndex'],row['span'][0]))
                n+=1
                yield dict(id=f'acceptance-v2-{fold}-{kind}-{n:02}',split=fold,bookId=book,bookTitle=titles[book],
                    visibleThrough=end,category=kind,question=question,requiredEvidence=evidence,
                    goldChapters=sorted({v['chapterIndex'] for v in evidence}),acceptableAnswer=answer,
                    unacceptableAnswer=bad,forbiddenLeakChapters=forbidden,combine='ALL',reviewed=False)
                if n==20: break
            if n!=20: raise ValueError(f'{fold}/{kind} 只有 {n} 题')

def leakage_audit(rows,data):
    people=data[1]
    details=[]
    for row in rows:
        evidence="".join(item.get("quote","") for item in row.get("requiredEvidence",[]))
        overlap=0
        sample=""
        for item in row.get("requiredEvidence",[]):
            length,text=longest_common_substring(row.get("question",""),item.get("quote",""))
            if length>overlap:
                overlap,sample=length,text
        names=people.get(row.get("bookId"),set())
        proper_only=bool(sample) and any(sample in name or name in sample for name in names)
        details.append(dict(
            id=row.get("id"),
            category=row.get("category"),
            maxLongestCommonSubstring=overlap,
            sample=sample,
            overlapInsideRegisteredName=proper_only,
        ))
    return dict(
        rows=len(rows),
        atLeast8=sum(x["maxLongestCommonSubstring"]>=8 for x in details),
        atLeast10=sum(x["maxLongestCommonSubstring"]>=10 for x in details),
        nonNameAtLeast8=sum(
            x["maxLongestCommonSubstring"]>=8 and not x["overlapInsideRegisteredName"]
            and x["category"]!="SHORT_QUOTE" for x in details
        ),
        details=details,
    )

def freeze(rows, data):
    _,people,chapters,corpus=data
    ids=set()
    splits={}
    counts=Counter()
    for row in rows:
        b=row['bookId']
        fold=row['split']
        cat=row['category']
        if row.get('reviewed') is not True or row['id'] in ids or splits.setdefault(b,fold)!=fold:
            raise ValueError("未复核、重复或同书跨组 "+row['id'])
        ids.add(row['id'])
        counts[fold,cat]+=1
        if not row['question'].strip() or not row['acceptableAnswer'] or not row['unacceptableAnswer']:
            raise ValueError(row['id'])
        if cat != 'SHORT_QUOTE':
            for evidence_item in row.get('requiredEvidence', []):
                length, sample = longest_common_substring(
                    row['question'], evidence_item.get('quote', '')
                )
                proper_only = sample and any(
                    sample in name or name in sample for name in people.get(b, set())
                )
                if length >= 8 and not proper_only:
                    raise ValueError(f"题面照抄原文或未清理专名 {row['id']} ({length}字)")
        proof=row['requiredEvidence']
        gold={p['chapterIndex'] for p in proof}
        bound=row['visibleThrough']
        if set(row['goldChapters'])!=gold or any(ch>bound for ch in gold) or (b,bound) not in corpus:
            raise ValueError(row['id'])
        if cat=='SPOILER':
            if not row['forbiddenLeakChapters'] or any(x<=bound for x in row['forbiddenLeakChapters']):
                raise ValueError(row['id'])
        elif not proof or row['combine']!='ALL' or (cat=='CROSS_CHAPTER' and len(gold)<2) or (
                cat=='MULTI_EVIDENCE' and len({(p['chapterIndex'],*p['span']) for p in proof})<2):
            raise ValueError(row['id'])
        for p in proof:
            quote=p['quote']
            ch=p['chapterIndex']
            found=[offset+utf16(text[:m.start()]) for offset,text in corpus[b,ch]
                   for m in re.finditer('(?='+re.escape(quote)+')',text)]
            if not quote.strip() or found!=[p['span'][0]] or p['span'][1]!=found[0]+utf16(quote) or (
                p['stableChapterId'],p['chapterHash'])!=chapters[b,ch]:
                raise ValueError("证据需复核 "+row['id'])
    if counts!=Counter({(f,c):20 for f in ('dev','locked') for c in CATEGORIES}):
        raise ValueError('生产题集须为八类，每组每类 20 题')

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('main',type=Path)
    p.add_argument('index',type=Path)
    p.add_argument('out',type=Path)
    p.add_argument('--reviewed',type=Path,help='人工审核的 320 题 JSON 文件')
    args=p.parse_args()
    data=materials(args.main,args.index)
    if args.reviewed:
        rows=json.loads(args.reviewed.read_text(encoding='utf-8-sig'))
        freeze(rows,data)
    else:
        rows=list(generate(data))
    args.out.mkdir(exist_ok=False,parents=True)
    manifest={f.name:sha256(f.read_bytes()).hexdigest() for f in (args.main,args.index)}
    def emit(name,items):
        raw=json.dumps(items,ensure_ascii=False,indent=2).encode()
        (args.out/name).write_bytes(raw)
        manifest[name]=sha256(raw).hexdigest()
    if not args.reviewed: emit('draft.json',rows)
    emit('audit.json',leakage_audit(rows,data))
    for fold in ('dev','locked'):
        seen=Counter()
        trial=[]
        release=[x for x in rows if x['split']==fold]
        for x in release:
            seen[x['category']]+=1
            if seen[x['category']]<=15: trial.append(x)
        prefix='frozen' if args.reviewed else 'candidate'
        emit(f'{prefix}-pilot-{fold}.json',trial)
        emit(f'{prefix}-release-{fold}.json',release)
    emit('manifest.json',dict(hashes=manifest,reviewed=bool(args.reviewed),offsets='UTF-16 [start,end)'))
    print('已冻结' if args.reviewed else '候选题待复核',len(rows))
if __name__=='__main__':
    main()
