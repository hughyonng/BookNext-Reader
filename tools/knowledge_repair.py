"""BookNext 历史关联治理。默认只读报告。--output 仅创建全新副本，--undo 在新副本中撤销指定批次。"""
import argparse
import hashlib
import json
import sqlite3
import uuid
from pathlib import Path


def audit(db, book):
    rows = db.execute("""
        SELECT p.* FROM event_participants p JOIN knowledge_events e USING(eventId)
        LEFT JOIN canonical_entities c ON c.bookId=e.bookId AND c.entityId=p.entityId
        WHERE e.bookId=? AND c.entityId IS NULL ORDER BY p.id
    """, (book,)).fetchall()
    names = {}
    for m in db.execute("""
        SELECT DISTINCT m.stableChapterId, m.normalizedAlias, m.entityId, m.rawNameInChapter
        FROM chapter_entity_mentions m JOIN canonical_entities c
          ON m.entityId=c.entityId AND m.bookId=c.bookId
        WHERE m.bookId=? AND m.status='RESOLVED' AND c.entityType='PERSON'
          AND m.rawNameInChapter=c.canonicalName AND NOT EXISTS (
            SELECT 1 FROM chapter_entity_mentions n WHERE n.bookId=m.bookId AND n.normalizedAlias=m.normalizedAlias
            AND n.entityId<>m.entityId) AND length(m.normalizedAlias)>=2 AND c.entityId NOT LIKE 'legacy_%'
    """, (book,)):
        digest = hashlib.sha256('\0'.join(('entity', book, 'PERSON', m[1])).encode()).hexdigest()[:28]
        names.setdefault((m[0], 'v2_' + digest), set()).add((m[2], m[3]))
    for row in rows:
        ev = db.execute("""
            SELECT s.stableChapterId,k.quoteText,k.contentHash,s.evidenceId FROM event_sources s
            JOIN knowledge_evidence k ON k.evidenceId=s.evidenceId AND k.bookId=s.bookId
              AND k.stableChapterId=s.stableChapterId AND k.chapterIndex=s.chapterIndex
            JOIN chapter_identity_map i ON i.stableChapterId=s.stableChapterId
              AND i.bookId=s.bookId AND i.chapterIndex=s.chapterIndex
            WHERE s.bookId=? AND s.eventId=? AND k.charStart>=0 AND k.charEnd>k.charStart AND
                k.offsetBasis='raw_chapter' AND k.sourceContentHash!=''
        """, (book, row['eventId'])).fetchall()
        record = dict(row)
        record.update(target=None, status='待复核')
        if len(ev) == 1 and ev[0][3] == row['evidenceId']:
            stable, quote, checksum, _ = ev[0]
            candidates = names.get((stable, row['entityId']), set())
            if len(candidates) == 1 and hashlib.sha256(quote.encode()).hexdigest() == checksum:
                target, name = next(iter(candidates))
                conflict = db.execute("SELECT 1 FROM event_participants WHERE eventId=? AND entityId=?",
                                      (row['eventId'], target)).fetchone()
                rejected = db.execute("""SELECT 1 FROM entity_suspected_links WHERE bookId=? AND aliasText=?
                    AND (status='rejected' OR status='pending')""", (book, name)).fetchone()
                if name in quote and not conflict and not rejected and not target.startswith('manual_'):
                    record.update(target=target, status='可修复')
        yield record


def apply(db, book, items):
    op = uuid.uuid4().hex
    db.execute("""CREATE TABLE IF NOT EXISTS kb_repair_log(
        op TEXT, book TEXT, participant INTEGER, beforeJson TEXT, afterJson TEXT,
        PRIMARY KEY(op,participant))""")
    for item in items:
        if not item['target']:
            continue
        before = dict(db.execute("SELECT * FROM event_participants WHERE id=?", (item['id'],)).fetchone())
        change = db.execute("""UPDATE event_participants SET entityId=? WHERE id=? AND entityId=?
            AND NOT EXISTS(SELECT 1 FROM event_participants WHERE eventId=? AND entityId=?)""",
            (item['target'], item['id'], item['entityId'], item['eventId'], item['target']))
        if change.rowcount != 1:
            item.update(status='并发或目标冲突，待复核')
            continue
        after = dict(before, entityId=item['target'])
        db.execute("INSERT INTO kb_repair_log VALUES (?,?,?,?,?)",
                   (op, book, item['id'], json.dumps(before), json.dumps(after)))
        item.update(status='副本已改绑')
    return op


def undo(db, book, op):
    records = db.execute("SELECT * FROM kb_repair_log WHERE op=? AND book=?", (op, book)).fetchall()
    restored = restore_held(db, book, op)
    if not records and not restored:
        raise ValueError("找不到该书的指定批次")
    for entry in records:
        old = json.loads(entry['beforeJson'])
        current = db.execute("""SELECT p.* FROM event_participants p JOIN knowledge_events e USING(eventId)
            WHERE p.id=? AND e.bookId=?""", (entry['participant'], book)).fetchone()
        if current is None or dict(current) != json.loads(entry['afterJson']):
            raise ValueError("参与记录已改变，已取消整批撤销")
        db.execute("UPDATE event_participants SET entityId=? WHERE id=?", (old['entityId'], old['id']))
    db.execute("DELETE FROM kb_repair_log WHERE op=? AND book=?", (op, book))


def hold(db, book, items, op):
    """副本模式隔离有问题的关系，保留行、书、事件、证据及批次，拒绝覆盖已有的人工处理。"""
    db.execute("""CREATE TABLE IF NOT EXISTS kb_history_hold(
        op TEXT, book TEXT, tab TEXT, key TEXT, reason TEXT, saved TEXT,
        PRIMARY KEY(op,tab,key))""")
    def archive(tab, key, reason):
        pk = {'chapter_facts':'factId', 'knowledge_evidence':'evidenceId'}.get(tab, 'id')
        row = db.execute(f"SELECT * FROM {tab} WHERE {pk}=?", (key,)).fetchone()
        if not row:
            raise ValueError('待复核记录已变化')
        db.execute("INSERT INTO kb_history_hold VALUES(?,?,?,?,?,?)",
                   (op, book, tab, str(key), reason, json.dumps(dict(row), ensure_ascii=False)))
        db.execute(f"DELETE FROM {tab} WHERE {pk}=?", (key,))
    for item in items:
        if item['status'] != '副本已改绑':
            archive('event_participants', item['id'], '旧实体缺失，身份待确认')
            item['status'] = '副本已隔离'
    author = db.execute("""
        SELECT DISTINCT m.entityId,c.canonicalName FROM chapter_entity_mentions m
        JOIN chapter_identity_map i USING(bookId,stableChapterId,chapterIndex)
        JOIN canonical_entities c USING(bookId,entityId)
        WHERE m.bookId=? AND i.title IN ('作者简介','作者介绍','著者简介')
        AND m.roleInChapter='全书第一人称叙述者' AND c.entityType='PERSON'
        AND NOT EXISTS (SELECT 1 FROM chapter_entity_mentions n WHERE n.bookId=m.bookId
            AND n.entityId=m.entityId AND n.stableChapterId<>m.stableChapterId)
        AND NOT EXISTS (SELECT 1 FROM entity_aliases a WHERE a.bookId=m.bookId
            AND a.entityId=m.entityId AND a.confidence='MANUAL')
        """, (book,)).fetchall()
    for entity, name in author:
        rows = db.execute("""SELECT p.id FROM event_participants p JOIN knowledge_events e USING(eventId)
            JOIN knowledge_evidence k ON k.evidenceId=p.evidenceId AND k.bookId=e.bookId
            JOIN chapter_identity_map i ON i.bookId=k.bookId AND i.stableChapterId=k.stableChapterId
            WHERE e.bookId=? AND p.entityId=? AND instr(k.quoteText,?)=0 AND i.title NOT IN ('前言','自序','序言')
            AND p.resolutionMethod IN ('evidence_name','model_hint','evidence_and_text_hint')""",
            (book, entity, name)).fetchall()
        for row in rows:
            archive('event_participants', row[0], '作者身份仅来自简介，叙述视角待确认')
    bad = db.execute("""SELECT k.evidenceId FROM knowledge_evidence k
        JOIN chapter_identity_map i USING(bookId,stableChapterId,chapterIndex)
        WHERE k.bookId=? AND k.charEnd<=k.charStart AND i.title IN ('作者简介','作者介绍','著者简介')""", (book,)).fetchall()
    for key, in bad:
        if any(db.execute(f"SELECT 1 FROM {tab} WHERE evidenceId=? LIMIT 1", (key,)).fetchone()
               for tab in ('event_sources','event_participants','entity_aliases','entity_attributes','event_links','entity_suspected_links')):
            continue
        for tab, pk in [('chapter_facts','factId'), ('chapter_entity_mentions','id')]:
            for row in db.execute(f"SELECT {pk} FROM {tab} WHERE bookId=? AND evidenceId=?", (book, key)).fetchall():
                archive(tab, row[0], '无效简介引文的从属记录')
        archive('knowledge_evidence', key, '非正文且无有效定位')
    return dict(db.execute("SELECT reason,count(*) FROM kb_history_hold WHERE op=? GROUP BY reason", (op,)))


def restore_held(db, book, op):
    if not db.execute("SELECT 1 FROM sqlite_master WHERE name='kb_history_hold'").fetchone():
        return 0
    rows = db.execute("SELECT tab,saved FROM kb_history_hold WHERE book=? AND op=? ORDER BY rowid DESC",
                      (book, op)).fetchall()
    for table, raw in rows:
        if table not in ('event_participants','chapter_facts','chapter_entity_mentions','knowledge_evidence'):
            raise ValueError('未知表')
        data = json.loads(raw)
        cols = [row[1] for row in db.execute(f"PRAGMA table_info({table})")]
        if list(data) != cols:
            raise ValueError("副本结构已改变")
        if table == 'event_participants' and not db.execute(
                "SELECT 1 FROM knowledge_events WHERE bookId=? AND eventId=?", (book, data['eventId'])).fetchone():
            raise ValueError("事件已经改变，整批撤销已取消")
        db.execute(f"INSERT INTO {table} VALUES({','.join('?' for _ in cols)})", tuple(data.values()))
    db.execute("DELETE FROM kb_history_hold WHERE book=? AND op=?", (book, op))
    return len(rows)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("--book", required=True, help="精确 bookId")
    parser.add_argument("--output", type=Path)
    parser.add_argument("--undo", metavar="OP")
    parser.add_argument("--quarantine", action="store_true", help="在新副本中隔离不确定记录并保存原始行")
    args = parser.parse_args()
    if args.quarantine and (not args.output or args.undo):
        parser.error("隔离须指定独立输出副本，不能与撤销同时使用")
    if args.undo and not args.output:
        parser.error("撤销也必须指定新副本")
    wal = Path(str(args.source) + '-wal')
    flags = '?mode=ro' if wal.exists() else '?mode=ro&immutable=1'
    source = sqlite3.connect(args.source.resolve(strict=True).as_uri() + flags, uri=True)
    source.row_factory = sqlite3.Row
    source.execute("PRAGMA query_only=ON")
    db = source
    if args.output:
        with args.output.open('xb'):
            pass
        db = sqlite3.connect(args.output)
        db.row_factory = sqlite3.Row
        source.backup(db)
        source.close()
    try:
        with db:
            db.execute("BEGIN IMMEDIATE" if args.output else "BEGIN")
            if not db.execute("SELECT 1 FROM books WHERE bookId=?", (args.book,)).fetchone():
                raise ValueError("书籍不存在")
            if args.undo:
                undo(db, args.book, args.undo)
            items = list(audit(db, args.book))
            op = apply(db, args.book, items) if args.output and not args.undo else None
            changed = sum(x['status'] == '副本已改绑' for x in items)
            held = hold(db, args.book, items, op) if args.quarantine else {}
            if changed or held or args.undo:
                db.execute("CREATE TABLE IF NOT EXISTS kb_dirty(book TEXT,chapter INTEGER,token TEXT,PRIMARY KEY(book,chapter))")
                db.execute("INSERT OR REPLACE INTO kb_dirty SELECT bookId,chapterIndex,? FROM chapter_identity_map WHERE bookId=?",
                           (uuid.uuid4().hex, args.book))
                db.execute("UPDATE book_knowledge_revision SET revision=revision+1 WHERE bookId=?", (args.book,))
            if args.output and db.execute("PRAGMA integrity_check").fetchone()[0] != 'ok':
                raise ValueError("副本完整性异常")
        print(json.dumps(dict(book=args.book, operation=op, changed=changed, unresolved=len(items)-changed, held=held,
                              records=items), ensure_ascii=False, indent=2))
    finally:
        db.close()


if __name__ == "__main__":
    main()
