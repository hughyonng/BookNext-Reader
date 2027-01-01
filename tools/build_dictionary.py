#!/usr/bin/env python3
"""离线词典数据构建脚本（BookNext Reader）。

从公开数据源拉取、过滤、合并，生成一个 SQLite 文件，供 App 内按需下载
（见 app 侧 DictionaryAssets.kt）。只在 GitHub Actions 里跑（workflow_dispatch
手动触发），不是 App 本身的一部分，纯数据整理脚本。

数据来源（均为公开仓库自行下载，不含任何商业词典的受版权文本原样复制）：
- ECDICT（skywind3000/ECDICT，MIT 许可）：英汉词典主体。v3 起不再按"考试标记/频率排名"
  过滤，取全部有释义的词条，覆盖面不再局限于中高考/四级/六级/雅思/托福/GRE。
  exchange 字段记录了词形变换，用来建"变形→原形"反查表（dict_en_forms）。v4 新增导入
  collins（柯林斯星级 1~5，常见词才有）、oxford（是否牛津 3000 核心词）、definition
  （英文原版释义，部分词条有）——这三个字段 ECDICT 原始数据里一直都有，之前没接入。
  detail/audio 两个字段 ECDICT 官方 README 标注"待添加"，目前实际是空的，不接入。
- mahavivo/english-wordlists 的《英语专业四八级词汇表》：补充专八（TEM8）标记，
  ECDICT 本身没有这个标记。
- pwxcoo/chinese-xinhua（中华新华字典数据库）：汉语单字 + 词语 + 成语。该仓库 README 注明
  数据系自行收集整理、非商业用途，如有侵权会删除——这里只做二次加工使用，
  不代表对原始版权状态做了法律判断，建议上线前再复核一次。

生成结果：booknext_dict_v4.db（SQLite），表：
  dict_en(word PK, phonetic, pos, translation, definition, tag, collins, oxford, frq, bnc)
                                                                      -- 英汉词典（v4 新增 definition/collins/oxford）
  dict_en_forms(form PK, lemma)                                      -- 英文词形变换反查表
  dict_cn_char(word PK, pinyin, radicals, strokes, explanation)     -- 汉语单字
  dict_cn_ci(word PK, explanation)                                   -- 汉语词语
  dict_cn_idiom(word PK, pinyin, explanation, derivation, example)  -- 成语
  meta(key PK, value)                                                -- 版本号、各表条数、数据来源说明

App 侧查英文单词时：先精确匹配 dict_en；查不到再查 dict_en_forms 把变形还原成原形，
再查一次 dict_en（见 DictionaryLookup.kt 的 lookupEnglishWithForms）。查词弹窗用
collins 显示星级、oxford 显示"牛津3000核心词"标记（见 DictionaryPopup.kt）。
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

OUT_PATH = os.environ.get("DICT_OUT_PATH", "booknext_dict_v4.db")

# exchange 字段里指向"变形"的类型（p/d/i/3/r/t/s）；0/1 是指向 lemma 本身的反向标注，
# 只会出现在"变形词自己也单独成词条"那一行上，不需要我们处理（那种情况精确匹配本来就查得到）。
FORM_TYPES = {"p", "d", "i", "3", "r", "t", "s"}


def fetch(url: str) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": "BookNext-Reader-dict-builder"})
    with urllib.request.urlopen(req, timeout=180) as resp:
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


def _intval(row: dict, key: str) -> int:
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
            word TEXT PRIMARY KEY, phonetic TEXT, pos TEXT, translation TEXT, definition TEXT,
            tag TEXT, collins INTEGER, oxford INTEGER, frq INTEGER, bnc INTEGER
        )"""
    )
    cur.execute("CREATE INDEX idx_dict_en_word_lower ON dict_en(word COLLATE NOCASE)")

    rows = []
    forms: dict[str, str] = {}
    reader = csv.DictReader(ecdict_csv.splitlines())
    for row in reader:
        word = (row.get("word") or "").strip()
        if not word:
            continue
        translation = (row.get("translation") or "").strip()
        definition = (row.get("definition") or "").strip()
        # v3 起不再按考试标记/频率排名过滤——只要有中文或英文释义，就收进词典，
        # 覆盖面不再局限于中高考/四级/六级/雅思/托福/GRE 范围内的词。
        if not translation and not definition:
            continue
        tag = (row.get("tag") or "").strip()
        collins = _intval(row, "collins")
        oxford = _intval(row, "oxford")
        frq = _intval(row, "frq")
        bnc = _intval(row, "bnc")
        tags = set(tag.split()) if tag else set()
        if word.lower() in tem8_words:
            tags.add("tem8")
        rows.append(
            (
                word,
                (row.get("phonetic") or "").strip(),
                (row.get("pos") or "").strip(),
                translation,
                definition,
                " ".join(sorted(tags)),
                collins,
                oxford,
                frq,
                bnc,
            )
        )
        exch = (row.get("exchange") or "").strip()
        if exch:
            for part in exch.split("/"):
                if ":" not in part:
                    continue
                ftype, fword = part.split(":", 1)
                fword = fword.strip()
                if ftype in FORM_TYPES and fword and fword.lower() != word.lower():
                    forms.setdefault(fword.lower(), word)
    print(f"英汉词典条目数：{len(rows)}", flush=True)
    cur.executemany("INSERT OR REPLACE INTO dict_en VALUES (?,?,?,?,?,?,?,?,?,?)", rows)

    cur.execute("CREATE TABLE dict_en_forms (form TEXT PRIMARY KEY, lemma TEXT)")
    form_rows = [(f, lemma) for f, lemma in forms.items()]
    print(f"英文词形变换反查条目数：{len(form_rows)}", flush=True)
    cur.executemany("INSERT OR REPLACE INTO dict_en_forms VALUES (?,?)", form_rows)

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
            ("version", "4"),
            ("en_words", str(len(rows))),
            ("en_forms", str(len(form_rows))),
            ("cn_chars", str(len(char_rows))),
            ("cn_idioms", str(len(idiom_rows))),
            ("cn_ci", str(len(ci_rows))),
            (
                "sources",
                "ECDICT(skywind3000,MIT,full+collins+oxford+definition) + mahavivo/english-wordlists TEM4/8 + pwxcoo/chinese-xinhua(word+idiom+ci)",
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
