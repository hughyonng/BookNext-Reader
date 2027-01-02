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
- PronounceHow/pronounce.how.data（PronounceHow/pronounce.how，CC BY-SA 4.0）：34805个英文单词
  的真实英式/美式IPA音标（分开的两套文本，不是同一份音标复制两次）。覆盖面小于ECDICT，
  只给查得到的词补phonetic_uk/phonetic_us两列；查不到的词这两列是空字符串，App侧退回
  原来那一套phonetic字段、配两个locale的喇叭朗读（见离线词典设计说明第八节8.1的"低成本方案"）。

- CloudBytes-Academy/English-Dictionary-Open-Source（v2，CC BY 4.0 + 美国公共领域）：第二份独立
  释义来源，给查词卡片加"韦氏"/"WordNet"两个可切换标签（参考其他词典App的切换式排版）。
  分两部分——韦氏1913版（公共领域，语言偏古早但版权完全没有争议）+ Open English WordNet
  2025+（现代、持续维护、CC BY 4.0，补了韦氏没有的现代词和短语）。一个词可能对应好几条释义
  （不同词性/不同来源各一条），所以这份不能像dict_en那样"一词一行"，单独开一张表。
- mahavivo/english-wordlists 的 CET4_edited.txt / CET6_edited.txt / Highschool_edited.txt /
  中考英语词汇表.txt / TOEFL.txt / GRE_8000_Words.txt（v5新增，替换ECDICT自己的考试标记，见下方
  "考试分级标记改用权威词表"一节）：官方《全国大学英语四、六级考试大纲》2016版等权威来源，
  比ECDICT内部自己攒的tag字段更准确。雅思继续用ECDICT自己的标记（没找到更好的替代）。
  CET6_edited.txt 本身只收录"比四级多出来的新增词"，这里按官方原样直接用，不并四级词表——
  分级显示是"一个词命中多个等级只显示最高色"的逻辑，并了集会让四级词全被顶成六级色。
生成结果：booknext_dict_v5.db（SQLite），表：
  dict_en_alt(id PK, word, pos, wordtype, definition, examples, synset_id, source, base_word)
                                                                      -- 第二份英文释义（v5 新增，一词多行，
                                                                      --   source=webster1913 或 oewn）
  dict_en(word PK, phonetic, pos, translation, definition, tag, collins, oxford, frq, bnc)
                                                                      -- 英汉词典（v4 新增 definition/collins/oxford）
            + phonetic_uk, phonetic_us                                -- 英式/美式真实音标（v5 新增，只有部分词有，见上）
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
import gzip
import hashlib
import io
import json
import os
import re
import sqlite3
import sys
import urllib.request
import zipfile

csv.field_size_limit(sys.maxsize)

ECDICT_URL = "https://raw.githubusercontent.com/skywind3000/ECDICT/master/ecdict.csv"
TEM48_URL = (
    "https://raw.githubusercontent.com/mahavivo/english-wordlists/master/"
    "%E8%8B%B1%E8%AF%AD%E4%B8%93%E4%B8%9A%E5%9B%9B%E5%85%AB%E7%BA%A7%E8%AF%8D%E6%B1%87%E8%A1%A8.txt"
)
# 高考/四级/六级/托福/GRE 这五项考试分级标记，v5 起改用这几份权威词表，不再用 ECDICT 自己的
# tag 字段——ECDICT 那份数据来源不明，核实后发现四级词里90%被顶替显示成六级颜色，质量不可靠。
# 雅思、考研继续用 ECDICT 自己的标记（tag里的ielts/ky），这几份词表里没有对应的雅思/考研词表，
# 找不到更好的替代；中考(zk)这一级已按要求下线，不再判定、不再写进输出。
HIGHSCHOOL_URL = "https://raw.githubusercontent.com/mahavivo/english-wordlists/master/Highschool_edited.txt"
CET4_URL = "https://raw.githubusercontent.com/mahavivo/english-wordlists/master/CET4_edited.txt"
# CET6_edited.txt 只收录"比四级多出来的新增词"（官方《四六级考试大纲》本身就是这么分两张表的）。
# 这里故意不跟CET4_edited.txt取并集——分级显示是"一个词命中多个等级只显示最高那个"的逻辑，
# 并了集反而会让所有四级词都被顶替成六级颜色，变成踩了和ECDICT旧数据一样的坑。按官方原本
# 分开发布的样子用：四级词表管四级色，六级新增词表管六级色，互不覆盖。
CET6_URL = "https://raw.githubusercontent.com/mahavivo/english-wordlists/master/CET6_edited.txt"
TOEFL_TIER_URL = "https://raw.githubusercontent.com/mahavivo/english-wordlists/master/TOEFL.txt"
GRE_TIER_URL = "https://raw.githubusercontent.com/mahavivo/english-wordlists/master/GRE_8000_Words.txt"
XINHUA_WORD_URL = "https://raw.githubusercontent.com/pwxcoo/chinese-xinhua/master/data/word.json"
XINHUA_IDIOM_URL = "https://raw.githubusercontent.com/pwxcoo/chinese-xinhua/master/data/idiom.json"
XINHUA_CI_URL = "https://raw.githubusercontent.com/pwxcoo/chinese-xinhua/master/data/ci.json"
# 整个仓库打包下载（34805个单词各一个小JSON文件，逐个拉取太慢），解压后从 data/words/**/*.json 里读。
PRONOUNCEHOW_ZIP_URL = "https://codeload.github.com/PronounceHow/pronounce.how/zip/refs/heads/main"
# 第二份释义来源：韦氏1913+WordNet合并好的成品，gzip压缩的JSON Lines，一行一条释义。
CLOUDBYTES_DICT_URL = (
    "https://raw.githubusercontent.com/CloudBytes-Academy/English-Dictionary-Open-Source/"
    "main/v2/dictionary.jsonl.gz"
)

OUT_PATH = os.environ.get("DICT_OUT_PATH", "booknext_dict_v5.db")

# exchange 字段里指向"变形"的类型（p/d/i/3/r/t/s）；0/1 是指向 lemma 本身的反向标注，
# 只会出现在"变形词自己也单独成词条"那一行上，不需要我们处理（那种情况精确匹配本来就查得到）。
FORM_TYPES = {"p", "d", "i", "3", "r", "t", "s"}


def fetch(url: str) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": "BookNext-Reader-dict-builder"})
    with urllib.request.urlopen(req, timeout=180) as resp:
        return resp.read()


def parse_pronouncehow_phonetics(zip_bytes: bytes) -> dict:
    """解析 PronounceHow 仓库压缩包，取每个词的英式(UK)/美式(US)真实IPA文本。

    每个词一个 data/words/{首字母}/{词}.json 文件，里面 variants 数组按 region 区分
    US/UK/CA/AU——这里只要 UK 和 US 两种，CA/AU 不需要（App 卡片只做英/美两栏）。
    同一个 region 出现多次只取第一条，没有 UK 或 US 任一项的词直接跳过。
    """
    phonetics: dict[str, tuple[str, str]] = {}
    with zipfile.ZipFile(io.BytesIO(zip_bytes)) as zf:
        for name in zf.namelist():
            if "/data/words/" not in name or not name.endswith(".json"):
                continue
            try:
                entry = json.loads(zf.read(name))
            except (json.JSONDecodeError, KeyError):
                continue
            word = (entry.get("word") or "").strip().lower()
            if not word:
                continue
            uk_ipa = us_ipa = ""
            for variant in entry.get("variants") or []:
                region = (variant.get("region") or "").strip().upper()
                ipa = (variant.get("ipa") or "").strip()
                if not ipa:
                    continue
                if region == "UK" and not uk_ipa:
                    uk_ipa = ipa
                elif region == "US" and not us_ipa:
                    us_ipa = ipa
            if uk_ipa or us_ipa:
                phonetics[word] = (uk_ipa, us_ipa)
    return phonetics


def parse_cloudbytes_dictionary(gz_bytes: bytes):
    """解析 CloudBytes-Academy 的 dictionary.jsonl.gz：一行一个JSON对象，一条释义。

    字段对应关系见该仓库 README 的 Schema 一节：id/word/pos/wordtype/definition/
    examples(数组)/synset_id/source(webster1913|oewn)/base_word。examples 数组里多条
    例句用换行拼成一个字符串存（和其它表的多值字段处理方式一致，比如dict_cn_idiom.example）。
    """
    rows = []
    with gzip.GzipFile(fileobj=io.BytesIO(gz_bytes)) as gz:
        for line in gz:
            line = line.strip()
            if not line:
                continue
            try:
                obj = json.loads(line)
            except json.JSONDecodeError:
                continue
            word = (obj.get("word") or "").strip()
            definition = (obj.get("definition") or "").strip()
            if not word or not definition:
                continue
            examples = obj.get("examples") or []
            rows.append(
                (
                    (obj.get("id") or "").strip(),
                    word,
                    (obj.get("pos") or "").strip(),
                    (obj.get("wordtype") or "").strip(),
                    definition,
                    "\n".join(e.strip() for e in examples if e and e.strip()),
                    (obj.get("synset_id") or "").strip(),
                    (obj.get("source") or "").strip(),
                    (obj.get("base_word") or "").strip(),
                )
            )
    return rows


WORD_LEAD_REGEX = re.compile(r"^([A-Za-z][A-Za-z.'-]*)")


def parse_tier_wordlist(raw_text: str) -> set:
    """解析高考/四级/六级/托福/GRE这几份词表：不管是纯单词一行一个（Highschool_edited.txt），
    还是"单词 [音标] 词性.释义"这种格式（其余几份），每行只取开头那个单词就够了，不需要音标和释义。
    """
    return {m.group(1).lower() for line in raw_text.splitlines() if (m := WORD_LEAD_REGEX.match(line.strip()))}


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
    print("下载 PronounceHow 英美双音标数据…", flush=True)
    phonetics = parse_pronouncehow_phonetics(fetch(PRONOUNCEHOW_ZIP_URL))
    print(f"英美双音标覆盖词数：{len(phonetics)}", flush=True)
    print("下载 CloudBytes 第二份英文释义（韦氏1913+WordNet）…", flush=True)
    alt_rows = parse_cloudbytes_dictionary(fetch(CLOUDBYTES_DICT_URL))
    print(f"第二份释义条目数：{len(alt_rows)}", flush=True)

    tem8_words = parse_tem48(tem48_text)
    print(f"专八补充词数：{len(tem8_words)}", flush=True)

    print("下载高考/四级/六级/托福/GRE权威词表…", flush=True)
    gk_words = parse_tier_wordlist(fetch(HIGHSCHOOL_URL).decode("utf-8", errors="replace"))
    cet4_words = parse_tier_wordlist(fetch(CET4_URL).decode("utf-8", errors="replace"))
    cet6_increment_words = parse_tier_wordlist(fetch(CET6_URL).decode("utf-8", errors="replace"))
    toefl_words = parse_tier_wordlist(fetch(TOEFL_TIER_URL).decode("utf-8", errors="replace"))
    gre_words = parse_tier_wordlist(fetch(GRE_TIER_URL).decode("utf-8", errors="replace"))
    # 故意不和cet4_words取并集——分级显示是"命中多个等级只显示最高色"的逻辑，并了集会让
    # 所有四级词也被顶成六级色，等于重新踩一遍ECDICT旧数据那个坑。按官方原样分开用。
    cet6_words = cet6_increment_words
    print(
        f"高考{len(gk_words)} 四级{len(cet4_words)} 六级新增{len(cet6_words)} "
        f"托福{len(toefl_words)} GRE{len(gre_words)}",
        flush=True,
    )

    if os.path.exists(OUT_PATH):
        os.remove(OUT_PATH)
    conn = sqlite3.connect(OUT_PATH)
    cur = conn.cursor()
    cur.execute(
        """CREATE TABLE dict_en (
            word TEXT PRIMARY KEY, phonetic TEXT, pos TEXT, translation TEXT, definition TEXT,
            tag TEXT, collins INTEGER, oxford INTEGER, frq INTEGER, bnc INTEGER,
            phonetic_uk TEXT, phonetic_us TEXT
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
        # gk/cet4/cet6/toefl/gre 这五项不再信 ECDICT 自己的 tag——先去掉它给的这五个，
        # 雅思(ielts)/考研(ky)等其余标记（没有更好的替代）原样保留，再按新下载的权威词表
        # 重新判一遍；中考(zk)已下线，不管 ECDICT 是否带这个标记，一律从输出里去掉。
        tags = (set(tag.split()) if tag else set()) - {"zk", "gk", "cet4", "cet6", "toefl", "gre"}
        wl = word.lower()
        if wl in gk_words:
            tags.add("gk")
        if wl in cet4_words:
            tags.add("cet4")
        if wl in cet6_words:
            tags.add("cet6")
        if wl in toefl_words:
            tags.add("toefl")
        if wl in gre_words:
            tags.add("gre")
        if wl in tem8_words:
            tags.add("tem8")
        uk_ipa, us_ipa = phonetics.get(word.lower(), ("", ""))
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
                uk_ipa,
                us_ipa,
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
    cur.executemany("INSERT OR REPLACE INTO dict_en VALUES (?,?,?,?,?,?,?,?,?,?,?,?)", rows)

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

    cur.execute(
        """CREATE TABLE dict_en_alt (
            id TEXT PRIMARY KEY, word TEXT, pos TEXT, wordtype TEXT, definition TEXT,
            examples TEXT, synset_id TEXT, source TEXT, base_word TEXT
        )"""
    )
    cur.execute("CREATE INDEX idx_dict_en_alt_word_lower ON dict_en_alt(word COLLATE NOCASE)")
    print(f"第二份释义条目数：{len(alt_rows)}", flush=True)
    cur.executemany("INSERT OR REPLACE INTO dict_en_alt VALUES (?,?,?,?,?,?,?,?,?)", alt_rows)
    alt_webster = sum(1 for r in alt_rows if r[7] == "webster1913")
    alt_oewn = sum(1 for r in alt_rows if r[7] == "oewn")
    print(f"其中韦氏1913：{alt_webster}，WordNet：{alt_oewn}", flush=True)

    cur.execute("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT)")
    cur.executemany(
        "INSERT INTO meta VALUES (?,?)",
        [
            ("version", "5"),
            ("en_words", str(len(rows))),
            ("en_phonetic_uk_us", str(len(phonetics))),
            ("en_forms", str(len(form_rows))),
            ("cn_chars", str(len(char_rows))),
            ("cn_idioms", str(len(idiom_rows))),
            ("cn_ci", str(len(ci_rows))),
            ("en_alt_webster1913", str(alt_webster)),
            ("en_alt_oewn", str(alt_oewn)),
            (
                "sources",
                "ECDICT(skywind3000,MIT,full+collins+oxford+definition) + mahavivo/english-wordlists TEM4/8 + "
                "pwxcoo/chinese-xinhua(word+idiom+ci) + PronounceHow/pronounce.how.data(CC BY-SA 4.0,UK/US phonetic) + "
                "CloudBytes-Academy/English-Dictionary-Open-Source(v2,Webster1913 public domain+OpenEnglishWordNet CC BY 4.0) + "
                "mahavivo/english-wordlists(GK/CET4/CET6/TOEFL/GRE tiers,CET6=official increment-only list,not unioned with CET4;IELTS/KY仍用ECDICT自带标记;ZK中考已下线)",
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
