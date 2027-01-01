#!/usr/bin/env python3
"""离线词典数据构建脚本（BookNext Reader）。

从公开数据源拉取、过滤、合并，生成一个 SQLite 文件，供 App 内按需下载
（见 app 侧 DictionaryAssets.kt）。只在 GitHub Actions 里跑（workflow_dispatch
手动触发），不是 App 本身的一部分，纯数据整理脚本。

数据来源（均为公开仓库自行下载，不含任何商业词典的受版权文本原样复制）：
- ECDICT（skywind3000/ECDICT，MIT 许可）：英汉词典主体，自带四级/六级/中高考/
  雅思/托福/GRE 标记（tag 字段）。
- mahavivo/english-wordlists 的《英语专业四八级词汇表》：补充专八（TEM8）标记，
  ECDICT 本身没有这个标记。
- pwxcoo/chinese-xinhua（中华新华字典数据库）：汉语单字 + 词语 + 成语。该仓库 README 注明
  数据系自行收集整理、非商业用途，如有侵权会删除——这里只做二次加工使用，
  不代表对原始版权状态做了法律判断，建议上线前再复核一次。

生成结果：booknext_dict_v2.db（SQLite），表：
  dict_en(word PK, phonetic, pos, translation, tag, frq, bnc)
  dict_cn_char(word PK, pinyin, radicals, strokes, explanation)
  dict_cn_ci(word PK, explanation)
  dict_cn_idiom(word PK, pinyin, explanation, derivation, example)
  meta(key PK, value)

v2 相比 v1 新增了 dict_cn_ci（词语表，ci.json）——v1 只有单字表+成语表，遇到
普通多字词语查不到整词，只能退化到按首字查字典。app 侧查词时按“先查词语表→
查不到再查成语表→查不到再退化到首字查单字表”的最长匹配顺序（见
DictionaryLookup.kt 的 lookupWord + DictionaryPopup.kt 的 lookupChineseLongestMatch）。
"""
import csv
import hashlib
import json
import os
import re
import sqlite3
import sys
import urllib.request

csv.field_size_limit(sys.maxsize)

ECDICT_URL = "https://raw.githubusercontent.com/skywind3000/ECDICT/master/ecdict.csv"
TEM48_URL = (
    "https://raw.githubusercontent.com/mahavivo/english-wordlists/master/"
    "%E8%8B%B1%E8%AF%AD%E4%B8%93%E4%B8%9A%E5%9B%9B%E5%85%AB%E7%BA%A7%E8%AF%8D%E6%B1%87%E8%A1%A8.txt"
)
XINHUA_WORD_URL = "https://raw.githubusercontent.com/pwxcoo/chinese-xinhua/master/data/word.json"
XINHUA_IDIOM_URL = "https://raw.githubusercontent.com/pwxcoo/chinese-xinhua/master/data/idiom.json"
XINHUA_CI_URL = "https://raw.githubusercontent.com/pwxcoo/chinese-xinhua/master/data/ci.json"

FREQ_THRESHOLD = 50000  # ECDICT 的 frq/bnc 排名超过这个值的词基本都没有排名数据了
OUT_PATH = os.environ.get("DICT_OUT_PATH", "booknext_dict_v2.db")


def fetch(url: str) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": "BookNext-Reader-dict-builder"})
    with urllib.request.urlopen(req, timeout=120) as resp:
        return resp.read()


def parse_tem48(raw_text: str):
    """解析《英语专业四八级词汇表》：行首 '*' 表示专八新增词，否则是专四词。"""
    tem8 = set()
    for line in raw_text.splitlines():
        line = line.strip()
        if not line:
            continue
        is_tem8 = line.startswith("*")
        body = line[1:] if is_tem8 else line
        m = re.match(r"^([A-Za-z][A-Za-z'\-]*(?:,\s*[A-Za-z][A-Za-z'\-]*)*)\s*\[", body)
        if not m:
            m2 = re.match(r"^([A-Za-z][A-Za-z'\-]*)\s", body)
            if not m2:
                continue
            word_part = m2.group(1)
        else:
            word_part = m.group(1)
        first_word = word_part.split(",")[0].strip().lower()
        if first_word and is_tem8:
            tem8.add(first_word)
    return tem8


def frqval(row: dict, key: str) -> int:
    try:
        return int(row.get(key) or "0")
    except ValueError:
        return 0


def build():
    print("下载 ECDICT 主词典…", flush=True)
    ecdict_csv = fetch(ECDICT_URL).decode("utf-8")
    print("下载专四专八词汇表…", flush=True)
    tem48_text = fetch(TEM48_URL).decode("utf-8", errors="replace")
    print("下载新华字典（汉字）…", flush=True)
    xinhua_word = json.loads(fetch(XINHUA_WORD_URL))
    print("下载新华字典（成语）…", flush=True)
    xinhua_idiom = json.loads(fetch(XINHUA_IDIOM_URL))
    print("下载新华字典（词语）…", flush=True)
    xinhua_ci = json.loads(fetch(XINHUA_CI_URL))

    tem8_words = parse_tem48(tem48_text)
    print(f"专八补充词数：{len(tem8_words)}", flush=True)

    if os.path.exists(OUT_PATH):
        os.remove(OUT_PATH)
    conn = sqlite3.connect(OUT_PATH)
    cur = conn.cursor()
    cur.execute(
        """CREATE TABLE dict_en (
            word TEXT PRIMARY KEY, phonetic TEXT, pos TEXT, translation TEXT,
            tag TEXT, frq INTEGER, bnc INTEGER
        )"""
    )
    cur.execute("CREATE INDEX idx_dict_en_word_lower ON dict_en(word COLLATE NOCASE)")

    rows = []
    reader = csv.DictReader(ecdict_csv.splitlines())
    for row in reader:
        word = (row.get("word") or "").strip()
        if not word:
            continue
        tag = (row.get("tag") or "").strip()
        frq = frqval(row, "frq")
        bnc = frqval(row, "bnc")
        is_tem8 = word.lower() in tem8_words
        if not (tag or (frq and frq < FREQ_THRESHOLD) or (bnc and bnc < FREQ_THRESHOLD) or is_tem8):
            continue
        tags = set(tag.split()) if tag else set()
        if is_tem8:
            tags.add("tem8")
        rows.append(
            (
                word,
                (row.get("phonetic") or "").strip(),
                (row.get("pos") or "").strip(),
                (row.get("translation") or "").strip(),
                " ".join(sorted(tags)),
                frq,
                bnc,
            )
        )
    print(f"英汉词典条目数：{len(rows)}", flush=True)
    cur.executemany("INSERT OR REPLACE INTO dict_en VALUES (?,?,?,?,?,?,?)", rows)

    cur.execute(
        """CREATE TABLE dict_cn_char (
            word TEXT PRIMARY KEY, pinyin TEXT, radicals TEXT, strokes INTEGER, explanation TEXT
        )"""
    )
    char_rows = []
    for w in xinhua_word:
        word = w.get("word", "")
        if not word:
            continue
        try:
            strokes = int(w.get("strokes") or 0)
        except ValueError:
            strokes = 0
        char_rows.append(
            (word, w.get("pinyin", ""), w.get("radicals", ""), strokes, (w.get("explanation") or "").strip())
        )
    print(f"汉语单字条目数：{len(char_rows)}", flush=True)
    cur.executemany("INSERT OR REPLACE INTO dict_cn_char VALUES (?,?,?,?,?)", char_rows)

    cur.execute(
        """CREATE TABLE dict_cn_idiom (
            word TEXT PRIMARY KEY, pinyin TEXT, explanation TEXT, derivation TEXT, example TEXT
        )"""
    )
    idiom_rows = []
    for it in xinhua_idiom:
        word = it.get("word", "")
        if not word:
            continue
        idiom_rows.append(
            (word, it.get("pinyin", ""), it.get("explanation", ""), it.get("derivation", ""), it.get("example", ""))
        )
    print(f"成语条目数：{len(idiom_rows)}", flush=True)
    cur.executemany("INSERT OR REPLACE INTO dict_cn_idiom VALUES (?,?,?,?,?)", idiom_rows)

    cur.execute("CREATE TABLE dict_cn_ci (word TEXT PRIMARY KEY, explanation TEXT)")
    ci_rows = []
    seen_ci = set()
    for it in xinhua_ci:
        word = (it.get("ci") or "").strip()
        if not word or word in seen_ci:
            continue
        seen_ci.add(word)
        ci_rows.append((word, (it.get("explanation") or "").strip()))
    print(f"词语条目数：{len(ci_rows)}", flush=True)
    cur.executemany("INSERT OR REPLACE INTO dict_cn_ci VALUES (?,?)", ci_rows)

    cur.execute("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT)")
    cur.executemany(
        "INSERT INTO meta VALUES (?,?)",
        [
            ("version", "2"),
            ("en_words", str(len(rows))),
            ("cn_chars", str(len(char_rows))),
            ("cn_idioms", str(len(idiom_rows))),
            ("cn_ci", str(len(ci_rows))),
            (
                "sources",
                "ECDICT(skywind3000,MIT) + mahavivo/english-wordlists TEM4/8 + pwxcoo/chinese-xinhua(word+idiom+ci)",
            ),
        ],
    )
    conn.commit()
    cur.execute("VACUUM")
    conn.commit()
    conn.close()

    size = os.path.getsize(OUT_PATH)
    sha = hashlib.sha256(open(OUT_PATH, "rb").read()).hexdigest()
    print(f"完成：{OUT_PATH}  大小={size} 字节  sha256={sha}", flush=True)
    # 供 workflow 的后续步骤读取（GITHUB_OUTPUT）
    gh_out = os.environ.get("GITHUB_OUTPUT")
    if gh_out:
        with open(gh_out, "a", encoding="utf-8") as f:
            f.write(f"size={size}\n")
            f.write(f"sha256={sha}\n")


if __name__ == "__main__":
    build()
