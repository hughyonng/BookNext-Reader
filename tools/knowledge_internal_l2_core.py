"""Shared data model, frozen-snapshot access, and constants for internal L2."""

from __future__ import annotations

import hashlib
import re
import sqlite3
from collections import defaultdict
from dataclasses import dataclass, field
from pathlib import Path
from typing import Iterable

import knowledge_acceptance as acceptance


CATEGORIES = (
    "ALIAS",
    "CAUSAL",
    "CROSS_CHAPTER",
    "FACT",
    "MULTI_EVIDENCE",
    "RELATION",
    "SHORT_QUOTE",
    "SPOILER",
)
SPLITS = ("dev", "locked")

# Per-split quotas. Both splits receive exactly the same per-book/category
# quota. ALIAS is lower because only four of the five books contain verifiable
# explicit person-alias statements in the current snapshot.
QUOTAS = {
    "FACT": {"白鹿原": 9, "活着": 8, "白夜行": 9, "百年孤独": 9, "天龙八部": 9},
    "CAUSAL": {"白鹿原": 3, "活着": 1, "白夜行": 3, "百年孤独": 7, "天龙八部": 2},
    "MULTI_EVIDENCE": {"白鹿原": 4, "活着": 1, "白夜行": 3, "百年孤独": 6, "天龙八部": 6},
    "RELATION": {"白鹿原": 3, "活着": 1, "白夜行": 2, "百年孤独": 1, "天龙八部": 5},
    "ALIAS": {"白鹿原": 2, "活着": 0, "白夜行": 1, "百年孤独": 1, "天龙八部": 4},
    "SHORT_QUOTE": {"白鹿原": 4, "活着": 4, "白夜行": 4, "百年孤独": 4, "天龙八部": 4},
    "CROSS_CHAPTER": {"白鹿原": 4, "活着": 4, "白夜行": 4, "百年孤独": 4, "天龙八部": 4},
    "SPOILER": {"白鹿原": 4, "活着": 4, "白夜行": 4, "百年孤独": 4, "天龙八部": 4},
}

SHORT_TITLES = {
    "白鹿原": "白鹿原",
    "活着": "活着",
    "白夜行": "白夜行",
    "百年孤独(根据马尔克斯指定版本翻译,未做任何增删)": "百年孤独",
    "天龙八部": "天龙八部",
}

EVENT_QUESTION = {
    "ACTION": "做了什么",
    "CONFLICT": "发生了什么冲突",
    "DIALOGUE": "谈了什么",
    "DISCOVERY": "发现了什么",
    "STATE_CHANGE": "经历了什么变化",
    "TRAVEL": "去了哪里或做了什么",
}
EVENT_ASK = {
    "ACTION": "做了什么",
    "CONFLICT": "发生了什么冲突",
    "DIALOGUE": "谈了什么",
    "DISCOVERY": "发现了什么",
    "STATE_CHANGE": "经历了什么变化",
    "TRAVEL": "去了哪里",
}

RELATION_RE = re.compile(
    r"(父亲|母亲|哥哥|姐姐|弟弟|妹妹|儿子|女儿|妻子|丈夫|师父|师傅|"
    r"徒弟|师兄|师姐|师妹|舅舅|叔叔|伯父|伯母|祖父|祖母|爷爷|奶奶|"
    r"孙子|孙女|外孙|岳父|岳母|公公|婆婆|未婚夫|未婚妻|夫妻|父子|"
    r"父女|母子|母女|兄弟|姐妹|表妹|表姐|表哥|表弟|堂兄|堂弟|堂姐|"
    r"堂妹|侄女|侄子|外甥|女婿|儿媳|养父|养母|养女|养子|弟子|传人|"
    r"结义兄弟|结义姐妹|师弟)"
)
RELATION_GROUP = {
    **{x: "parent_child" for x in ("父亲", "母亲", "儿子", "女儿", "父子", "父女", "母子", "母女")},
    **{x: "sibling" for x in ("哥哥", "姐姐", "弟弟", "妹妹", "兄弟", "姐妹")},
    **{x: "spouse" for x in ("妻子", "丈夫", "夫妻", "未婚夫", "未婚妻")},
    **{x: "mentor" for x in ("师父", "师傅", "徒弟", "师兄", "师姐", "师妹", "师弟", "弟子", "传人")},
    **{x: "elder" for x in ("舅舅", "叔叔", "伯父", "伯母", "祖父", "祖母", "爷爷", "奶奶")},
    **{x: "descendant" for x in ("孙子", "孙女", "外孙")},
    **{x: "in_law" for x in ("岳父", "岳母", "公公", "婆婆")},
    **{x: "cousin" for x in ("表妹", "表姐", "表哥", "表弟", "堂兄", "堂弟", "堂姐", "堂妹")},
    **{x: "nephew" for x in ("侄女", "侄子", "外甥", "女婿", "儿媳")},
    **{x: "adoptive" for x in ("养父", "养母", "养女", "养子")},
    **{x: "sworn" for x in ("结义兄弟", "结义姐妹")},
}

# Each row is a manually selected, text-explicit person alias. The evidence
# finder still requires the exact sentence in the selected book chapter.
ALIAS_SEEDS = [
    {"book": "白鹿原", "person": "黑娃", "alias": "鹿兆谦", "cue": "学名", "label": "学名"},
    {"book": "白鹿原", "person": "鹿兆谦", "alias": "黑娃", "cue": "小名", "label": "小名"},
    {"book": "白鹿原", "person": "兆鹏", "alias": "拴牢", "cue": "小名", "label": "小名"},
    {"book": "白鹿原", "person": "张志安", "alias": "牛蹄儿", "cue": "小名", "label": "小名"},
    {"book": "白鹿原", "person": "白孝文", "alias": "马驹", "cue": "叫", "label": "学名"},
    {"book": "白鹿原", "person": "白孝武", "alias": "骡驹", "cue": "叫", "label": "学名"},
    {"book": "白鹿原", "person": "碗客", "alias": "冷三冒", "cue": "绰号", "label": "绰号"},
    {"book": "白鹿原", "person": "黑娃", "alias": "二拇指", "cue": "二拇指", "label": "称号"},
    {"book": "白夜行", "person": "雪穗", "alias": "西本雪穗", "cue": "本名", "label": "本名"},
    {"book": "白夜行", "person": "熊泽", "alias": "大熊", "cue": "绰号", "label": "绰号"},
    {
        "book": "白夜行",
        "person": "桐原亮司",
        "needle": "桐原",
        "alias": "秋吉雄一",
        "cue": "自称",
        "label": "化名",
    },
    {"book": "百年孤独", "person": "科罗奈尔神甫", "alias": "新手", "cue": "称作", "label": "称呼"},
    {
        "book": "百年孤独",
        "person": "蕾梅黛丝",
        "alias": "美人儿蕾梅黛丝",
        "cue": "被称为",
        "label": "称呼",
    },
    {"book": "天龙八部", "person": "甘宝宝", "alias": "俏药叉", "cue": "外号", "label": "外号"},
    {"book": "天龙八部", "person": "秦红棉", "alias": "修罗刀", "cue": "外号", "label": "外号"},
    {"book": "天龙八部", "person": "华赫艮", "alias": "阿根", "cue": "本名", "label": "本名"},
    {"book": "天龙八部", "person": "过彦之", "alias": "追魂鞭", "cue": "外号", "label": "外号"},
    {"book": "天龙八部", "person": "朱丹臣", "alias": "笔砚生", "cue": "外号", "label": "外号"},
    {"book": "天龙八部", "person": "全冠清", "alias": "十方秀才", "cue": "外号", "label": "外号"},
    {"book": "天龙八部", "person": "鲍千灵", "alias": "没本钱", "cue": "外号", "label": "外号"},
    {"book": "天龙八部", "person": "薛慕华", "alias": "薛神医", "cue": "人称", "label": "称呼"},
    {"book": "天龙八部", "person": "乔峰", "alias": "萧峰", "cue": "自称", "label": "新名字"},
    {"book": "天龙八部", "person": "祁六", "alias": "快刀祁六", "cue": "人称", "label": "外号"},
]
CAUSAL_SEEDS = [
    {
        "book": "活着",
        "question": "在《活着》中，家珍和福贵为什么把凤霞送给别人家？",
        "evidence": "为了省下些钱供他上学",
        "answer": "为了省下些钱供他上学",
    },
    {
        "book": "活着",
        "question": "在《活着》中，听故事的人为什么没有离开？",
        "evidence": "是因为福贵的讲述还没有结束",
        "answer": "是因为福贵的讲述还没有结束",
    },
    {
        "book": "天龙八部",
        "question": "在《天龙八部》中，赵钱孙为什么不肯说出凶手的名字？",
        "evidence": "是为了怕连累到他的老情人谭婆",
        "answer": "是为了怕连累到他的老情人谭婆",
    },
    {
        "book": "天龙八部",
        "question": "在《天龙八部》中，慕容复和邓百川为什么对望了一眼？",
        "evidence": "是为了怕泄露消息",
        "answer": "是为了怕泄露消息",
    },
    {
        "book": "天龙八部",
        "question": "在《天龙八部》中，卓不凡为什么答应把上乘剑术传授给虚竹？",
        "evidence": "是为了要知道童姥的遗言，以取得生死符",
        "answer": "是为了要知道童姥的遗言，以取得生死符",
    },
    {
        "book": "天龙八部",
        "question": "在《天龙八部》中，阿朱为什么虽不善饮酒仍陪萧峰喝几杯？",
        "evidence": "为了助萧峰之兴",
        "answer": "为了助萧峰之兴",
    },
]
RELATION_SEEDS = [
    {
        "book": "白夜行",
        "pair": ["西本文代", "雪穗"],
        "question": "在《白夜行》中，西本文代和雪穗是什么关系？",
        "evidenceNeedle": "西本家的户主是西本文代，同住者一人，为女儿雪穗",
        "answer": "母女",
    },
    {
        "book": "白夜行",
        "pair": ["亮司", "桐原洋介"],
        "question": "在《白夜行》中，亮司和桐原洋介是什么关系？",
        "evidenceNeedle": "几乎所有的证词都说桐原洋介溺爱独生子，亮司敬爱父亲",
        "answer": "父子",
    },
    {
        "book": "百年孤独",
        "pair": ["何塞·阿尔卡蒂奥第二", "奥雷里亚诺第二"],
        "question": "在《百年孤独》中，何塞·阿尔卡蒂奥第二和奥雷里亚诺第二是什么关系？",
        "evidenceNeedle": "何塞·阿尔卡蒂奥第二向兄弟详细讲述了自己的计划，奥雷里亚诺第二为他提供了所缺的资金",
        "answer": "兄弟",
    },
    {
        "book": "活着",
        "pair": ["家珍", "有庆"],
        "question": "在《活着》中，家珍和有庆是什么关系？",
        "evidenceNeedle": "我儿子有庆在他娘肚子里",
        "answer": "母子",
    },
    {
        "book": "活着",
        "pair": ["有庆", "凤霞"],
        "question": "在《活着》中，有庆和凤霞是什么关系？",
        "evidenceNeedle": "有庆乾脆躲到了姐姐身後，推着凤霞说",
        "answer": "姐弟",
    },
    {
        "book": "活着",
        "pair": ["二喜", "凤霞"],
        "question": "在《活着》中，二喜和凤霞是什么关系？",
        "evidenceNeedle": "看到二喜和凤霞像是两口子",
        "answer": "夫妻",
    },
]

TRIM_CHARS = " \t\r\n“”‘’「」『』\"'"
EDGE_STOP = set("的了呢吗啊吧在是我你他她它不也就又和与为把被这那其之而于将可要所")
WORD_STOP = set("的了是在有和与把被将让使从向对给就才也都又还并却则便很太最更不没未")


def _parse_number(raw: str) -> int | None:
    text = raw.strip()
    if not text:
        return None
    fullwidth = {chr(0xFF10 + i): str(i) for i in range(10)}
    text = "".join(fullwidth.get(char, char) for char in text)
    if text.isdigit():
        return int(text)
    digits = {"零": 0, "〇": 0, "一": 1, "二": 2, "两": 2, "三": 3, "四": 4,
              "五": 5, "六": 6, "七": 7, "八": 8, "九": 9}
    units = {"十": 10, "百": 100, "千": 1000, "万": 10000}
    total = current = 0
    for char in text:
        if char in digits:
            current = digits[char]
        elif char in units:
            unit = units[char]
            if unit == 10000:
                total = (total + current) * unit
                current = 0
            else:
                total += (current or 1) * unit
                current = 0
        else:
            return None
    value = total + current
    return value if 1 <= value <= 2000 else None


_LINKED_TITLE = re.compile(r"^\s*第\s*([0-9０-９〇零一二三四五六七八九十百千万两]+)\s*([章回节])")
_BARE_TITLE = re.compile(r"^\s*([〇零一二三四五六七八九十百千万两]+)[\s　、.．:：-]+")


def resolve_chapter_numbering(chapter_titles: list[tuple[int, str]]):
    """Return the dominant (scheme, number->index, index->number) for one book."""
    schemes = {"chapter": {}, "section": {}, "bare": {}}
    priorities = {"chapter": 3, "section": 2, "bare": 1}
    units = {"chapter": "章", "section": "节", "bare": "章"}
    for chapter_index, raw_title in sorted(chapter_titles):
        title = (raw_title or "").strip()
        linked = _LINKED_TITLE.match(title)
        if linked:
            scheme = "section" if linked.group(2) == "节" else "chapter"
            number = _parse_number(linked.group(1))
        else:
            bare = _BARE_TITLE.match(title)
            if not bare:
                continue
            scheme = "bare"
            number = _parse_number(bare.group(1))
        if number is not None:
            schemes[scheme].setdefault(number, chapter_index)
    selected = max(
        schemes,
        key=lambda name: (len(schemes[name]), priorities[name]),
    )
    index_by_number = dict(schemes[selected])
    number_by_index = {index: number for number, index in index_by_number.items()}
    return units[selected], index_by_number, number_by_index
GENERIC_PEOPLE = {
    "师父", "师傅", "徒弟", "朋友", "姑娘", "少女", "女童", "男子", "女子",
    "大汉", "青年", "老人", "老者", "孩子", "众人", "有人", "那人", "这人",
    "自己", "我们", "你们", "他们", "她们", "父亲", "母亲", "哥哥", "姐姐",
    "弟弟", "妹妹", "儿子", "女儿", "妻子", "丈夫", "和尚", "道士", "皇帝",
    "公主", "王爷", "帮主", "掌门", "队长", "先生", "夫人", "小姐", "公子",
    "女人", "男人", "母亲", "爹爹", "妈妈", "爹爹妈妈",
    "老师", "医生", "学生", "掌柜", "伙计", "店主", "郎中", "男孩", "女孩",
    "妇人", "妻子", "丈夫", "儿子", "女儿", "哥哥", "姐姐", "弟弟", "妹妹",
    "长老", "传功长老", "掌门", "帮主", "皇帝", "王爷", "公主", "夫人",
    "小姐", "公子", "将军", "猎人", "书生", "守卫", "士兵", "侍卫", "太监",
    "尼姑", "丈人", "丈母娘", "养父", "养母", "大师兄", "二师兄", "三师兄",
    "土匪头子", "黑衣女郎", "骑驴客",
    "孩子们", "西夏武士", "炉头", "农女", "连长", "守夜人", "女仆", "男仆", "丫鬟",
    "女老师", "老大",
}
QUESTION_STOP_SUFFIX = (
    "若", "虽然", "但是", "而", "却", "则", "便", "就", "才", "也", "又", "还",
    "并", "且", "或", "不过", "然而", "至于", "对于", "关于", "主要", "显", "不",
)
SENTENCE_RE = re.compile(r"[^。！？!?\n]{10,120}[。！？!?][”’」』）]?")


@dataclass
class Candidate:
    book_id: str
    book_title: str
    category: str
    question: str
    evidence: list[dict]
    answers: list[str]
    unacceptable: list[str]
    evidence_keys: tuple[tuple[str, int, int, int, int], ...]
    reasoning: str
    extra: dict = field(default_factory=dict)
    visible_through: int | None = None
    forbidden_leak_chapters: list[int] = field(default_factory=list)


def sha256_text(value: str) -> str:
    return hashlib.sha256(value.encode("utf-8")).hexdigest()


def clean_question(text: str) -> str:
    return re.sub(r"\s+", "", text).strip("？?")


def trim_quote(text: str) -> str:
    return text.strip(TRIM_CHARS)


def split_title(title: str) -> str:
    short = re.sub(r"[（(].*?[）)]", "", title).strip()
    return SHORT_TITLES.get(title, short or title)


def is_usable_person(name: str) -> bool:
    name = name.strip()
    if not 2 <= len(name) <= 16:
        return False
    if not re.fullmatch(r"[\u4e00-\u9fffA-Za-z0-9·]+", name):
        return False
    if "·" not in name and len(name) > 6:
        return False
    if name.startswith(("我", "你", "您", "咱", "他", "她", "它")):
        return False
    if "的" in name or re.search(r"(说|问|答|想|看|听|去|来|走|回|打|杀|救|给|把|被|让|使|要|会|能|做)", name):
        return False
    return not any(token in name for token in ("什么", "这个", "那个", "自己", "我们", "他们", "她们"))


class Snapshot:
    def __init__(self, main_db: Path, search_db: Path):
        self.main_db = main_db.resolve()
        self.search_db = search_db.resolve()
        self.titles, base_people, self.chapters, segment_map = acceptance.materials(
            self.main_db, self.search_db
        )
        self.segments = {
            key: sorted(items, key=lambda item: item[0])
            for key, items in segment_map.items()
        }
        self.max_chapter = defaultdict(int)
        for book, chapter in self.chapters:
            self.max_chapter[book] = max(self.max_chapter[book], chapter)
        self.book_passages: dict[str, list[str]] = defaultdict(list)
        self.book_texts: dict[str, list[str]] = defaultdict(list)
        for (book, chapter), parts in self.segments.items():
            self.book_texts[book].append("".join(text for _, text in parts))
            self.book_passages[book].extend(text for _, text in parts)

        conn = acceptance.open_snapshot(self.main_db)
        try:
            self.chapter_units: dict[str, str] = {}
            self.chapter_numbers: dict[str, dict[int, int]] = {}
            self.chapter_indexes: dict[str, dict[int, int]] = {}
            for book in self.titles:
                titles = conn.execute(
                    "SELECT i.chapterIndex, COALESCE(c.title, '') "
                    "FROM chapter_identity_map i "
                    "LEFT JOIN chapters c ON c.bookId=i.bookId AND c.chapterIndex=i.chapterIndex "
                    "WHERE i.bookId=? ORDER BY i.chapterIndex",
                    (book,),
                ).fetchall()
                unit, indexes, numbers = resolve_chapter_numbering(
                    [(int(index), str(title)) for index, title in titles]
                )
                self.chapter_units[book] = unit
                self.chapter_indexes[book] = indexes
                self.chapter_numbers[book] = numbers
            self.events = self._load_events(conn)
            self.event_participants = self._load_event_participants(conn)
            extra_people = defaultdict(set)
            for book, name in conn.execute(
                "SELECT bookId, canonicalName FROM canonical_entities WHERE entityType='PERSON'"
            ):
                if is_usable_person(name) and self.book_count(book, name) >= 2:
                    extra_people[book].add(name.strip())
        finally:
            conn.close()
        self.people: dict[str, list[str]] = {}
        for book in self.titles:
            names = set(base_people.get(book, set())) | extra_people.get(book, set())
            names = {
                name
                for name in names
                if is_usable_person(name)
                and name not in GENERIC_PEOPLE
                and self.book_count(book, name) >= 2
            }
            self.people[book] = sorted(names, key=lambda value: (-len(value), value))
        self.short_title = {book: split_title(title) for book, title in self.titles.items()}

    def chapter_reference(self, book_id: str, chapter_index: int) -> str | None:
        number = self.chapter_numbers.get(book_id, {}).get(chapter_index)
        unit = self.chapter_units.get(book_id)
        return f"{number}{unit}" if number is not None and unit else None

    def chapter_index_for_reference(self, book_id: str, number: int, unit: str) -> int | None:
        if unit != self.chapter_units.get(book_id):
            return None
        return self.chapter_indexes.get(book_id, {}).get(number)

    def _load_events(self, conn: sqlite3.Connection) -> list[dict]:
        rows = []
        sql = """
            SELECT e.eventId, e.bookId, e.eventType, e.title, e.description,
                   es.chapterIndex, ev.quoteText
            FROM knowledge_events e
            JOIN event_sources es ON es.eventId=e.eventId
            JOIN knowledge_evidence ev ON ev.evidenceId=es.evidenceId
            WHERE e.bookId=es.bookId AND e.bookId=ev.bookId
        """
        for row in conn.execute(sql):
            event_id, book_id, event_type, title, description, chapter, quote = row
            if not quote or len(quote.strip()) < 6:
                continue
            rows.append(
                {
                    "eventId": event_id,
                    "bookId": book_id,
                    "eventType": event_type,
                    "title": title.strip(),
                    "description": (description or title).strip(),
                    "chapterIndex": int(chapter),
                    "quote": trim_quote(quote),
                }
            )
        return rows

    def _load_event_participants(self, conn: sqlite3.Connection) -> dict[str, list[str]]:
        result = defaultdict(list)
        sql = """
            SELECT ep.eventId, c.canonicalName
            FROM event_participants ep
            JOIN canonical_entities c ON c.entityId=ep.entityId
            WHERE length(trim(c.canonicalName)) BETWEEN 2 AND 16
        """
        for event_id, name in conn.execute(sql):
            name = name.strip()
            if is_usable_person(name) and name not in result[event_id]:
                result[event_id].append(name)
        return result

    def book_count(self, book_id: str, text: str) -> int:
        return sum(value.count(text) for value in self.book_passages[book_id])

    def find_people(self, book_id: str, text: str) -> list[str]:
        occupied = [False] * len(text)
        found: list[tuple[int, str]] = []
        for name in self.people[book_id]:
            start = 0
            while True:
                index = text.find(name, start)
                if index < 0:
                    break
                if not any(occupied[index:index + len(name)]):
                    for cursor in range(index, index + len(name)):
                        occupied[cursor] = True
                    found.append((index, name))
                start = index + 1
        return [name for _, name in sorted(found)]

    def span_for_quote(self, book_id: str, chapter: int, quote: str):
        if not quote or "\n" in quote:
            return None
        hits = []
        for segment_index, (start, raw) in enumerate(self.segments.get((book_id, chapter), [])):
            position = 0
            while True:
                found = raw.find(quote, position)
                if found < 0:
                    break
                hits.append((segment_index, start + acceptance.utf16(raw[:found])))
                position = found + 1
        if len(hits) != 1:
            return None
        segment_index, char_start = hits[0]
        stable_id, chapter_hash = self.chapters[(book_id, chapter)]
        evidence = {
            "chapterIndex": chapter,
            "stableChapterId": stable_id,
            "chapterHash": chapter_hash,
            "quote": quote,
            "span": [char_start, char_start + acceptance.utf16(quote)],
        }
        return evidence, (
            book_id,
            chapter,
            segment_index,
            evidence["span"][0],
            evidence["span"][1],
        )

    def sentence_units(self, book_id: str) -> Iterable[tuple[int, int, int, str]]:
        for (candidate_book, chapter), parts in self.segments.items():
            if candidate_book != book_id:
                continue
            for segment_index, (_start, raw) in enumerate(parts):
                cursor = 0
                boundaries = list(re.finditer(r"[。！？!?\n]", raw))
                if not boundaries:
                    boundaries = []
                for boundary in boundaries:
                    end = boundary.end()
                    while end < len(raw) and raw[end] in "”’」』）":
                        end += 1
                    raw_sentence = raw[cursor:end]
                    left = len(raw_sentence) - len(raw_sentence.lstrip(TRIM_CHARS))
                    right = len(raw_sentence) - len(raw_sentence.rstrip(TRIM_CHARS))
                    if right:
                        raw_sentence = raw_sentence[: len(raw_sentence) - right]
                    sentence = raw_sentence[left:]
                    if 10 <= len(sentence) <= 180 and "\n" not in sentence:
                        yield chapter, segment_index, cursor + left, sentence
                    cursor = end
                if cursor < len(raw):
                    tail = raw[cursor:].strip(TRIM_CHARS)
                    if 10 <= len(tail) <= 180 and "\n" not in tail:
                        yield chapter, segment_index, cursor, tail

    def chapter_title(self, book_id: str, chapter: int) -> str:
        conn = acceptance.open_snapshot(self.main_db)
        try:
            row = conn.execute(
                """
                SELECT c.title
                FROM chapter_identity_map i
                JOIN chapters c ON c.bookId=i.bookId AND c.chapterIndex=i.chapterIndex
                WHERE i.bookId=? AND i.chapterIndex=?
                """,
                (book_id, chapter),
            ).fetchone()
            return row[0] if row else ""
        finally:
            conn.close()


def overlap_is_proper_name(sample: str, snapshot: Snapshot, book_id: str) -> bool:
    core = sample.strip("，。！？：；、“”‘’「」『』（）() \t\r\n")
    return bool(core) and any(
        core in person for person in snapshot.people.get(book_id, [])
    )


def has_non_name_overlap(
    question: str,
    quote: str,
    snapshot: Snapshot,
    book_id: str,
) -> bool:
    if len(question) < 8 or len(quote) < 8:
        return False
    quote_grams = {quote[index:index + 8] for index in range(len(quote) - 7)}
    for index in range(len(question) - 7):
        sample = question[index:index + 8]
        if sample in quote_grams and not overlap_is_proper_name(sample, snapshot, book_id):
            return True
    return False


def candidate_is_clean(candidate: Candidate, snapshot: Snapshot) -> bool:
    question = candidate.question.strip()
    if not question or "这段" in question or "这个事件" in question:
        return False
    if re.match(r"^(他|她|它|其|此人|这人|这|那|谁)", question):
        return False
    if candidate.category != "SHORT_QUOTE":
        for evidence in candidate.evidence:
            if has_non_name_overlap(
                question,
                evidence["quote"],
                snapshot,
                candidate.book_id,
            ):
                return False
    return True


def hash_text(value: str) -> int:
    return int(sha256_text(value)[:12], 16)
