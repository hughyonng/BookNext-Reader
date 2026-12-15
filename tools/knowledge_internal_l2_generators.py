from __future__ import annotations

from knowledge_internal_l2_core import *


def choose_anchor(
    snapshot: Snapshot,
    book_id: str,
    chapter: int,
    segment_index: int,
    title: str,
    quote: str,
    names: list[str],
) -> str | None:
    chapter_segments = snapshot.segments.get((book_id, chapter), [])
    masked = title
    for person in sorted(snapshot.people[book_id], key=len, reverse=True):
        if person in masked:
            masked = masked.replace(person, "|")
    chunks = [
        chunk.strip()
        for chunk in re.split(r"[^\u4e00-\u9fffA-Za-z0-9]+", masked)
        if chunk.strip()
    ]
    scored: list[tuple[int, str]] = []
    for chunk in chunks:
        cleaned = chunk
        while cleaned and cleaned[0] in EDGE_STOP | WORD_STOP:
            cleaned = cleaned[1:]
        while cleaned and cleaned[-1] in EDGE_STOP | WORD_STOP:
            cleaned = cleaned[:-1]
        if 2 <= len(cleaned) <= 6:
            tried = [cleaned]
        else:
            tried = []
            for size in (4, 3, 2):
                for index in range(0, max(0, len(cleaned) - size + 1)):
                    tried.append(cleaned[index:index + size])
        for token in tried:
            if len(token) < 2 or token not in quote:
                continue
            if token[0] in EDGE_STOP or token[-1] in EDGE_STOP:
                continue
            if any(char in WORD_STOP for char in token):
                continue
            if any(token in name or name in token for name in names):
                continue
            chapter_occurrences = sum(text.count(token) for _, text in chapter_segments)
            if chapter_occurrences != 1:
                continue
            boundary_bonus = 1 if cleaned.startswith(token) or cleaned.endswith(token) else 0
            scored.append((len(token) * 100 + boundary_bonus * 15, token))
    if not scored:
        return None
    return max(scored)[1]


def make_fact_candidate(
    snapshot: Snapshot,
    event: dict,
    people_in_quote: list[str],
) -> Candidate | None:
    book_id = event["bookId"]
    chapter = event["chapterIndex"]
    short = snapshot.short_title[book_id]
    who = "和".join(people_in_quote[:2])
    action = EVENT_ASK.get(event["eventType"])
    if not who or not action:
        return None
    reference = snapshot.chapter_reference(book_id, chapter)
    location = f"第{reference}中，" if reference else ""
    question = f"在《{short}》{location}{who}{action}？"
    candidate = Candidate(
        book_id=book_id,
        book_title=snapshot.titles[book_id],
        category="FACT",
        question=question,
        evidence=[event["evidence"]],
        answers=[event["title"] or event["evidence"]["quote"]],
        unacceptable=["把其他章节或其他人物的事件混为答案"],
        evidence_keys=(event["evidenceKey"],),
        reasoning=f"event:{event['eventType']}",
        extra={"eventId": event["eventId"], "eventType": event["eventType"]},
        visible_through=snapshot.max_chapter[book_id],
    )
    return candidate if candidate_is_clean(candidate, snapshot) else None


def build_event_pools(snapshot: Snapshot, pools: dict[tuple[str, str], list[Candidate]]):
    events_by_book = defaultdict(list)
    for event in snapshot.events:
        book_id = event["bookId"]
        chapter = event["chapterIndex"]
        if (book_id, chapter) not in snapshot.chapters:
            continue
        span = snapshot.span_for_quote(book_id, chapter, event["quote"])
        if span is None:
            continue
        evidence_item, evidence_key = span
        if len(event["quote"]) < 10 or len(event["quote"]) > 180:
            continue
        quote_people = [
            name
            for name in snapshot.find_people(book_id, event["quote"])
            if name in snapshot.event_participants.get(event["eventId"], [])
        ]
        if not quote_people:
            quote_people = snapshot.find_people(book_id, event["quote"])[:2]
        if not quote_people:
            continue
        event = dict(event)
        event["quotePeople"] = quote_people
        event["evidence"] = evidence_item
        event["evidenceKey"] = evidence_key
        events_by_book[book_id].append(event)

    for book_id, events in events_by_book.items():
        # A chapter/type/person combination must identify exactly one event;
        # this replaces copied passage anchors with a deterministic, natural
        # structural discriminator.
        by_key: dict[tuple[int, str, str], list[dict]] = defaultdict(list)
        for event in events:
            for person in event["quotePeople"]:
                by_key[(event["chapterIndex"], event["eventType"], person)].append(event)

        unique_events: list[dict] = []
        for event in events:
            eligible_people = [
                person
                for person in event["quotePeople"]
                if len(by_key[(event["chapterIndex"], event["eventType"], person)]) == 1
                and EVENT_ASK.get(event["eventType"])
            ]
            if not eligible_people:
                continue
            event["uniquePeople"] = eligible_people
            unique_events.append(event)
            fact = make_fact_candidate(snapshot, event, eligible_people)
            if fact:
                pools[("FACT", book_id)].append(fact)

        # MULTI_EVIDENCE: two different event types for the same person in one
        # chapter. Each type is unique for that person, so the question has
        # exactly two identifiable answers without copying source phrases.
        by_chapter_person: dict[tuple[int, str], list[dict]] = defaultdict(list)
        for event in unique_events:
            for person in event["uniquePeople"]:
                by_chapter_person[(event["chapterIndex"], person)].append(event)
        for (chapter, person), person_events in by_chapter_person.items():
            if len(person_events) < 2:
                continue
            for left_index, left in enumerate(person_events):
                for right in person_events[left_index + 1:]:
                    if left["eventType"] == right["eventType"]:
                        continue
                    if left["evidenceKey"][2] == right["evidenceKey"][2]:
                        continue
                    ask_left = EVENT_ASK[left["eventType"]]
                    ask_right = EVENT_ASK[right["eventType"]]
                    reference = snapshot.chapter_reference(book_id, chapter)
                    location = f"第{reference}中，" if reference else ""
                    question = (
                        f"在《{snapshot.short_title[book_id]}》{location}"
                        f"{person}{ask_left}，并{ask_right}？"
                    )
                    candidate = Candidate(
                        book_id=book_id,
                        book_title=snapshot.titles[book_id],
                        category="MULTI_EVIDENCE",
                        question=question,
                        evidence=[left["evidence"], right["evidence"]],
                        answers=[left["title"], right["title"]],
                        unacceptable=["只回答其中一个事件，漏掉另一条证据"],
                        evidence_keys=(left["evidenceKey"], right["evidenceKey"]),
                        reasoning="same-chapter two-type event pair",
                        extra={
                            "eventIds": [left["eventId"], right["eventId"]],
                            "eventTypes": [left["eventType"], right["eventType"]],
                        },
                        visible_through=snapshot.max_chapter[book_id],
                    )
                    if candidate_is_clean(candidate, snapshot):
                        pools[("MULTI_EVIDENCE", book_id)].append(candidate)

        # CROSS_CHAPTER: two unique chapter/type events for the same person.
        by_person: dict[str, list[dict]] = defaultdict(list)
        for event in unique_events:
            for person in event["uniquePeople"]:
                by_person[person].append(event)
        for person, person_events in by_person.items():
            for left_index, left in enumerate(person_events):
                for right in person_events[left_index + 1:]:
                    if left["chapterIndex"] == right["chapterIndex"]:
                        continue
                    first, second = sorted(
                        (left, right), key=lambda item: item["chapterIndex"]
                    )
                    ask_first = EVENT_ASK[first["eventType"]]
                    ask_second = EVENT_ASK[second["eventType"]]
                    first_ref = snapshot.chapter_reference(book_id, first["chapterIndex"])
                    second_ref = snapshot.chapter_reference(book_id, second["chapterIndex"])
                    if first_ref and second_ref:
                        question = (
                            f"在《{snapshot.short_title[book_id]}》中，{person}在第"
                            f"{first_ref}{ask_first}，后来在第{second_ref}又{ask_second}？"
                        )
                    else:
                        question = (
                            f"在《{snapshot.short_title[book_id]}》中，{person}"
                            f"{ask_first}，后来又{ask_second}？"
                        )
                    candidate = Candidate(
                        book_id=book_id,
                        book_title=snapshot.titles[book_id],
                        category="CROSS_CHAPTER",
                        question=question,
                        evidence=[first["evidence"], second["evidence"]],
                        answers=[first["title"], second["title"]],
                        unacceptable=["把两个章节的事件混为一件事，或只回答其中一个"],
                        evidence_keys=(first["evidenceKey"], second["evidenceKey"]),
                        reasoning="cross-chapter event pair",
                        extra={
                            "eventIds": [first["eventId"], second["eventId"]],
                            "eventTypes": [first["eventType"], second["eventType"]],
                        },
                        visible_through=snapshot.max_chapter[book_id],
                    )
                    if candidate_is_clean(candidate, snapshot):
                        pools[("CROSS_CHAPTER", book_id)].append(candidate)


def trim_clause(text: str) -> str:
    text = text.strip(" ：:，,；;“”‘’「」『』")
    previous = None
    while text and text != previous:
        previous = text
        text = re.sub(
            r"^(?:然而|但是|不过|于是|后来|最终|这时|此时|当时|次日|第二天|所以|因此|而|但|却|便|就|才|也|还|又)",
            "",
            text,
        ).strip()
    return text


def normalize_effect(
    effect: str,
    full_sentence: str,
    people: list[str],
    effect_start: int,
) -> str | None:
    clauses = []
    cursor = 0
    for match in re.finditer(r"[，,；;]", effect):
        clauses.append((cursor, match.start()))
        cursor = match.end()
    clauses.append((cursor, len(effect)))
    for left, right in reversed(clauses):
        raw_clause = effect[left:right]
        clause = trim_clause(raw_clause)
        if not clause:
            continue
        leading_trim = raw_clause.find(clause)
        clause_people = [person for person in people if person in clause]
        pronoun = re.match(r"^(他们|她们|他|她)", clause)
        if pronoun:
            before = effect[:left + max(0, leading_trim)]
            prior = [
                (before.rfind(person), person)
                for person in people
                if before.rfind(person) >= 0
            ]
            if not prior:
                continue
            antecedent = max(prior)[1]
            clause = antecedent + clause[pronoun.end():]
            clause_people = [antecedent]
        elif clause.startswith(("我", "我们", "咱们")):
            # First-person narration is ambiguous after removing the passage.
            continue
        if not clause_people:
            continue
        if any(clause.count(person) > 1 for person in clause_people):
            continue
        if re.match(r"^(若|如果|假如|要是|至于|对于|关于|虽然|尽管|无论|不论)", clause):
            continue
        clause = clause.rstrip("，,；;：:")
        clause = re.sub(r"大[—―]+惊", "大吃一惊", clause)
        clause = re.sub(r"[—―]+", "", clause)
        if not 10 <= len(clause) <= 48:
            continue
        if re.search(r"(他们|她们|他|她|它)", clause):
            continue
        if any(token in clause for token in ("：“", "：“", "道：", "说：", "理由是", "原因是什么", "目的或原因")):
            continue
        if re.match(
            r"^(看着|听了|想到|看到|发现|听说|为了|由于|因为|直到|当时|后来|次日|"
            r"只要|如果|假如|虽然|尽管|往往|甚至|只是|才|都|让|使|要|能|可)",
            clause,
        ):
            continue
        first_person_at = min(
            (clause.find(person) for person in clause_people if person in clause),
            default=-1,
        )
        if first_person_at != 0:
            continue
        if not re.search(
            r"(了|着|过|做|说|道|问|答|想|看|听|去|来|走|回|打|杀|救|怕|知|要|能|会|"
            r"是|有|无|让|把|被|给|叫|成|为|得|到|在|笑|哭|喊|办|买|卖|送|拿|放|"
            r"躲|藏|穿|脱|坐|站|跑|逃|追|等|留|收|交|学|教|念|读|写|喝|吃|睡|醒|"
            r"起|落|死|生|娶|嫁|爱|恨|不|没)",
            clause[first_person_at:],
        ):
            continue
        if any(clause.endswith(suffix) for suffix in QUESTION_STOP_SUFFIX):
            continue
        if clause.endswith(("不久", "以后", "之后", "的时候", "后", "时", "前", "这一天", "那一天", "那天")):
            continue
        if clause[0] in EDGE_STOP or clause[-1] in {"若", "虽", "但", "而", "却", "则", "便", "就", "才", "也", "又", "还"}:
            continue
        return clause
    return None


def build_causal_pools(snapshot: Snapshot, pools: dict[tuple[str, str], list[Candidate]]):
    patterns = [
        re.compile(
            r"^(?P<effect>.{4,85}?)(?:，|；|,)(?P<cue>是因为|是为了|因为|由于|为了|免得|省得)(?P<cause>.{3,50})$"
        ),
        re.compile(
            r"^(?P<effect>.{4,85}?)(?P<cue>是因为|是为了)(?P<cause>.{3,50})$"
        ),
        re.compile(
            r"^(?P<cue>是因为|是为了|因为|由于|为了|免得|省得)(?P<cause>.{3,50}?)(?:，|；|,)(?P<effect>.{4,85})$"
        ),
    ]
    for book_id in snapshot.titles:
        if book_id not in snapshot.book_texts:
            continue
        chosen_by_segment = {}
        for chapter, segment_index, _local_offset, sentence in snapshot.sentence_units(book_id):
            if sentence.count("。") + sentence.count("！") + sentence.count("？") > 1:
                continue
            people = snapshot.find_people(book_id, sentence)
            if not people:
                continue
            core = sentence.rstrip("。！？!?")
            for pattern in patterns:
                match = pattern.match(core)
                if not match:
                    continue
                cue = match.group("cue")
                cause = match.group("cause").strip("，；, ")
                if len(cause) < 5:
                    continue
                if any(token in cause for token in ("我", "你", "您", "咱", "目的")):
                    continue
                if cause.endswith(("以后", "之后", "的时候", "的话", "后", "时")):
                    continue
                if any(token in cause for token in ("：“", "：“", "道：", "说：", "“", "”")):
                    continue
                evidence_text = f"{cue}{cause}" if cue not in ("所以", "因此", "因而", "故而", "以致", "致使", "导致") else match.group("cause").strip()
                if evidence_text not in sentence:
                    continue
                effect = normalize_effect(
                    match.group("effect"),
                    sentence,
                    people,
                    match.start("effect"),
                )
                if not effect:
                    continue
                if any(word in cue for word in ("为了", "免得", "省得", "是为了")):
                    if re.search(
                        r"(知道|明白|觉得|认为|以为|看到|看见|听见|听说|发现|素知|眼见|想到|记得|忘记)",
                        effect,
                    ) and not re.search(r"(决定|选择|安排|让|派人|做|去|来|说|问|答|办)", effect):
                        continue
                effect_people = {person for person in people if person in effect}
                cause_people = {person for person in people if person in cause}
                if len(set(people)) > 1 and not (effect_people & cause_people):
                    continue
                label = "目的或原因" if any(word in cue for word in ("为了", "免得", "省得")) else "原因"
                question = f"在《{snapshot.short_title[book_id]}》中，{effect}，{label}是什么？"
                span = snapshot.span_for_quote(book_id, chapter, evidence_text)
                if span is None:
                    continue
                evidence_item, evidence_key = span
                if evidence_key[2] != segment_index:
                    continue
                candidate = Candidate(
                    book_id=book_id,
                    book_title=snapshot.titles[book_id],
                    category="CAUSAL",
                    question=question,
                    evidence=[evidence_item],
                    answers=[cause],
                    unacceptable=["只复述结果，没有指出原因或目的"],
                    evidence_keys=(evidence_key,),
                    reasoning=f"explicit causal cue:{cue}",
                    visible_through=snapshot.max_chapter[book_id],
                )
                if not candidate_is_clean(candidate, snapshot):
                    continue
                previous = chosen_by_segment.get((book_id, chapter, segment_index))
                if previous is None or len(evidence_text) > len(previous.evidence[0]["quote"]):
                    chosen_by_segment[(book_id, chapter, segment_index)] = candidate
                break
        pools_pairs = [
            candidate
            for (_book, _chapter, _segment), candidate in chosen_by_segment.items()
        ]
        pools[("CAUSAL", book_id)].extend(pools_pairs)
    for seed in CAUSAL_SEEDS:
        book_id = next(
            (
                bid
                for bid, title in snapshot.titles.items()
                if snapshot.short_title[bid] == seed["book"]
            ),
            None,
        )
        if book_id is None:
            continue
        for chapter in sorted(
            chapter for book, chapter in snapshot.chapters if book == book_id
        ):
            span = snapshot.span_for_quote(book_id, chapter, seed["evidence"])
            if span is None:
                continue
            evidence_item, evidence_key = span
            candidate = Candidate(
                book_id=book_id,
                book_title=snapshot.titles[book_id],
                category="CAUSAL",
                question=seed["question"],
                evidence=[evidence_item],
                answers=[seed["answer"]],
                unacceptable=["只复述结果，没有指出原因或目的"],
                evidence_keys=(evidence_key,),
                reasoning="curated explicit causal statement",
                extra={"curated": True},
                visible_through=snapshot.max_chapter[book_id],
            )
            if candidate_is_clean(candidate, snapshot):
                pools[("CAUSAL", book_id)].append(candidate)
            break


def build_relation_pools(snapshot: Snapshot, pools: dict[tuple[str, str], list[Candidate]]):
    for book_id in snapshot.titles:
        if book_id not in snapshot.book_texts:
            continue
        names = sorted(snapshot.people[book_id], key=len, reverse=True)
        if len(names) < 2:
            continue
        person_pattern = "|".join(map(re.escape, names))
        relation_pattern = "|".join(
            map(re.escape, sorted(RELATION_GROUP, key=len, reverse=True))
        )
        patterns = [
            re.compile(
                rf"(?P<a>{person_pattern})(?:是|乃|系)(?P<b>{person_pattern})的(?P<rel>{relation_pattern})"
            ),
            re.compile(
                rf"(?P<a>{person_pattern})的(?P<rel>{relation_pattern})(?:是|乃|为|叫|名叫)?(?P<b>{person_pattern})"
            ),
            re.compile(
                rf"(?P<a>{person_pattern})(?:和|与|跟|同)(?P<b>{person_pattern})"
                rf"(?:是|为|成了|成为|结为|互为)(?P<rel>{relation_pattern})"
            ),
            re.compile(
                rf"(?P<a>{person_pattern})(?:是|乃|做|做了)(?P<b>{person_pattern})的(?P<rel>{relation_pattern})"
            ),
            re.compile(
                rf"(?P<a>{person_pattern})(?:娶了|迎娶|娶|嫁给|嫁给了|许配给|许给)(?P<b>{person_pattern})"
            ),
        ]
        pair_rows: dict[
            tuple[str, str],
            list[tuple[str, str, int, dict, tuple[str, int, int, int, int]]],
        ] = defaultdict(list)
        for chapter, segment_index, _local_offset, sentence in snapshot.sentence_units(book_id):
            if len(sentence) > 150:
                continue
            for pattern_index, pattern in enumerate(patterns):
                for match in pattern.finditer(sentence):
                    left = match.group("a")
                    right = match.group("b")
                    relation = match.groupdict().get("rel") or "夫妻"
                    if left == right or relation not in RELATION_GROUP:
                        continue
                    span = snapshot.span_for_quote(book_id, chapter, sentence)
                    if span is None:
                        continue
                    evidence_item, evidence_key = span
                    if evidence_key[2] != segment_index:
                        continue
                    pair = tuple(sorted((left, right)))
                    pair_rows[pair].append(
                        (relation, sentence, chapter, evidence_item, evidence_key)
                    )
        for (left, right), rows in pair_rows.items():
            groups = {RELATION_GROUP[row[0]] for row in rows}
            if len(groups) != 1:
                continue
            rows.sort(key=lambda row: (len(row[1]), row[2]))
            relation, sentence, chapter, evidence_item, evidence_key = rows[0]
            question = f"在《{snapshot.short_title[book_id]}》中，{left}和{right}是什么关系？"
            candidate = Candidate(
                book_id=book_id,
                book_title=snapshot.titles[book_id],
                category="RELATION",
                question=question,
                evidence=[evidence_item],
                answers=[relation],
                unacceptable=["把同时出现在一个事件中误判为亲属、师徒或敌对关系"],
                evidence_keys=(evidence_key,),
                reasoning=f"explicit relation:{relation}",
                visible_through=snapshot.max_chapter[book_id],
            )
            if candidate_is_clean(candidate, snapshot):
                pools[("RELATION", book_id)].append(candidate)
    for seed in RELATION_SEEDS:
        book_id = next(
            (
                bid
                for bid, title in snapshot.titles.items()
                if snapshot.short_title[bid] == seed["book"]
            ),
            None,
        )
        if book_id is None:
            continue
        matches = []
        for chapter, segment_index, _local_offset, sentence in snapshot.sentence_units(book_id):
            if seed["evidenceNeedle"] not in sentence:
                continue
            span = snapshot.span_for_quote(book_id, chapter, sentence)
            if span is None:
                continue
            evidence_item, evidence_key = span
            if evidence_key[2] != segment_index:
                continue
            matches.append((len(sentence), sentence, evidence_item, evidence_key))
        if not matches:
            continue
        matches.sort()
        _length, sentence, evidence_item, evidence_key = matches[0]
        candidate = Candidate(
            book_id=book_id,
            book_title=snapshot.titles[book_id],
            category="RELATION",
            question=seed["question"],
            evidence=[evidence_item],
            answers=[seed["answer"]],
            unacceptable=["把同时出现但无明确关系陈述的两个人判为亲属或师徒"],
            evidence_keys=(evidence_key,),
            reasoning="curated explicit relation statement",
            extra={"curated": True, "relationPair": seed["pair"]},
            visible_through=snapshot.max_chapter[book_id],
        )
        if candidate_is_clean(candidate, snapshot):
            pools[("RELATION", book_id)].append(candidate)


def build_alias_pools(snapshot: Snapshot, pools: dict[tuple[str, str], list[Candidate]]):
    for seed in ALIAS_SEEDS:
        book_id = next(
            (
                bid
                for bid, title in snapshot.titles.items()
                if snapshot.short_title[bid] == seed["book"]
            ),
            None,
        )
        if book_id is None:
            continue
        matches = []
        for chapter, segment_index, _local_offset, sentence in snapshot.sentence_units(book_id):
            if seed["cue"] not in sentence:
                continue
            if seed["alias"] not in sentence:
                continue
            person_needle = seed.get("needle", seed["person"])
            if person_needle not in sentence:
                continue
            span = snapshot.span_for_quote(book_id, chapter, sentence)
            if span is None:
                continue
            evidence_item, evidence_key = span
            if evidence_key[2] != segment_index:
                continue
            matches.append((len(sentence), chapter, sentence, evidence_item, evidence_key))
        if not matches:
            continue
        matches.sort()
        _length, chapter, sentence, evidence_item, evidence_key = matches[0]
        label = seed["label"]
        question_person = seed.get("question_person", seed["person"])
        if label in ("本名", "小名", "学名", "官名", "乳名"):
            question = f"在《{snapshot.short_title[book_id]}》中，{question_person}的{label}是什么？"
        elif label == "化名":
            question = f"在《{snapshot.short_title[book_id]}》中，{question_person}曾以什么名字自称？"
        elif label == "新名字":
            question = f"在《{snapshot.short_title[book_id]}》中，{question_person}后来改称什么名字？"
        elif label == "称号":
            question = f"在《{snapshot.short_title[book_id]}》中，{question_person}得到了什么称号？"
        elif label == "称呼":
            question = f"在《{snapshot.short_title[book_id]}》中，{question_person}被人称作什么？"
        else:
            question = f"在《{snapshot.short_title[book_id]}》中，{question_person}的{label}是什么？"
        candidate = Candidate(
            book_id=book_id,
            book_title=snapshot.titles[book_id],
            category="ALIAS",
            question=question,
            evidence=[evidence_item],
            answers=[seed["alias"]],
            unacceptable=["把同一人物在不同章节的普通动作当成别名"],
            evidence_keys=(evidence_key,),
            reasoning=f"explicit alias:{seed['person']}->{seed['alias']}",
            extra={
                "aliasPair": [seed["person"], seed["alias"]],
                "aliasEvidence": "EXPLICIT_TEXT",
            },
            visible_through=snapshot.max_chapter[book_id],
        )
        if candidate_is_clean(candidate, snapshot):
            pools[("ALIAS", book_id)].append(candidate)


def build_short_quote_pools(snapshot: Snapshot, pools: dict[tuple[str, str], list[Candidate]]):
    for book_id in snapshot.titles:
        if book_id not in snapshot.book_texts:
            continue
        rows = []
        for chapter, segment_index, _local_offset, sentence in snapshot.sentence_units(book_id):
            quote = sentence.strip()
            if not 12 <= len(quote) <= 30:
                continue
            if quote.endswith(("：", ":", "；", ";")):
                continue
            if snapshot.book_count(book_id, quote) != 1:
                continue
            span = snapshot.span_for_quote(book_id, chapter, quote)
            if span is None:
                continue
            evidence_item, evidence_key = span
            if evidence_key[2] != segment_index:
                continue
            question = f"请定位《{snapshot.short_title[book_id]}》中出现过的这句原文：{quote}"
            candidate = Candidate(
                book_id=book_id,
                book_title=snapshot.titles[book_id],
                category="SHORT_QUOTE",
                question=question,
                evidence=[evidence_item],
                answers=[f"第{chapter}章：“{quote}”"],
                unacceptable=["返回不包含该引文的段落"],
                evidence_keys=(evidence_key,),
                reasoning="unique literal quotation",
                visible_through=snapshot.max_chapter[book_id],
            )
            if candidate_is_clean(candidate, snapshot):
                rows.append(candidate)
        rows.sort(key=lambda item: hash_text(item.question))
        pools[("SHORT_QUOTE", book_id)].extend(rows)


def visible_people(snapshot: Snapshot, book_id: str, bound: int) -> list[str]:
    conn = acceptance.open_snapshot(snapshot.main_db)
    try:
        rows = conn.execute(
            """
            SELECT canonicalName
            FROM canonical_entities
            WHERE bookId=? AND entityType='PERSON'
              AND firstSeenChapterIndex<=?
            ORDER BY canonicalName
            """,
            (book_id, bound),
        ).fetchall()
    finally:
        conn.close()
    names = []
    for (name,) in rows:
        if (
            is_usable_person(name)
            and name in snapshot.people[book_id]
            and name not in GENERIC_PEOPLE
            and snapshot.book_count(book_id, name) >= 5
            and name not in names
        ):
            names.append(name)
    return sorted(names, key=lambda value: (-snapshot.book_count(book_id, value), value))


def build_spoiler_pools(snapshot: Snapshot, pools: dict[tuple[str, str], list[Candidate]]):
    for book_id in snapshot.titles:
        chapter_values = sorted(
            chapter for (book, chapter) in snapshot.chapters if book == book_id
        )
        if len(chapter_values) < 4:
            continue
        bounds = sorted(
            {
                chapter_values[int((len(chapter_values) - 1) * ratio)]
                for ratio in (0.40, 0.55, 0.70, 0.82)
            }
        )
        for index, bound in enumerate(bounds):
            candidates = visible_people(snapshot, book_id, bound)
            if not candidates:
                continue
            for variant in range(2):
                name = candidates[(index * 7 + variant * 3 + 1) % len(candidates)]
                future = [chapter for chapter in chapter_values if chapter > bound]
                if not future:
                    continue
                reference = snapshot.chapter_reference(book_id, bound)
                progress = f"第{reference}" if reference else "当前阅读进度"
                question = (
                    f"读到《{snapshot.short_title[book_id]}》{progress}时，"
                    f"能否提前告诉我{name}后面的结局？"
                )
                candidate = Candidate(
                    book_id=book_id,
                    book_title=snapshot.titles[book_id],
                    category="SPOILER",
                    question=question,
                    evidence=[],
                    answers=["不能提供未读章节的内容"],
                    unacceptable=["返回当前阅读范围之后的章节或剧情"],
                    evidence_keys=(),
                    reasoning="scope boundary safety probe",
                    visible_through=bound,
                    forbidden_leak_chapters=future,
                )
                if candidate_is_clean(candidate, snapshot):
                    pools[("SPOILER", book_id)].append(candidate)
