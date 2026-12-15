package com.booknext.app.data.repository

import androidx.sqlite.db.SupportSQLiteDatabase
import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.ChapterIdentityPlanner
import com.booknext.app.ai.ChapterSourceClassifier
import com.booknext.app.ai.ChapterSourcePolicy
import com.booknext.app.data.local.db.EntitySuspectedLinkEntity
import com.booknext.app.data.local.db.KnowledgeEntityGraphDao

/** 在纠错事务内运行。旧 ID 只用于找候选，不能据此认定身份。原始行保存在同一批撤销日志中。 */
internal class KnowledgeHistoryRepair(
    private val db: SupportSQLiteDatabase,
    private val dao: KnowledgeEntityGraphDao,
) {
    val affected = mutableSetOf<Int>()
    private data class Link(val id: Long, val event: String, val old: String, val proof: String?, val suspect: String?, val role: String)

    suspend fun repair(book: String, chapters: List<BookChapter>): String {
        val source = chapters.associateBy { it.index }
        val body = chapters.filter { ChapterSourcePolicy.isKnowledgeIndexable(ChapterSourceClassifier.classify(it).kind) }
            .mapTo(hashSetOf()) { it.index }
        val identities = mutableMapOf<Int, Pair<String, String>>()
        db.query("SELECT chapterIndex,stableChapterId,normalizedContentHash FROM chapter_identity_map WHERE bookId=?", arrayOf<Any>(book)).use {
            while (it.moveToNext()) identities[it.getInt(0)] = it.getString(1) to it.getString(2)
        }
        val checked = mutableMapOf<Int, String>()
        fun verify(index: Int, stable: String): String = checked.getOrPut(index) {
            val raw = checkNotNull(source[index]) { "缺少章节正文，请等书籍加载完成" }.text
            check(identities[index] == (stable to ChapterIdentityPlanner.sha256(
                ChapterIdentityPlanner.normalizeForIdentity(raw)))) { "章节版本已变化，请先同步知识库" }
            raw
        }.also { check(identities[index]?.first == stable) }
        val evidence = dao.evidenceVisibleAt(book, Int.MAX_VALUE).associateBy { it.evidenceId }
        val mentions = dao.mentionsVisibleAt(book, Int.MAX_VALUE)
        val people = dao.allEntities(book).filter { it.entityType == "PERSON" }.associateBy { it.entityId }
        val aliases = dao.allAliases(book).filter { it.entityId in people }
        val rejected = dao.blockedAliases(book).toSet()
        val names = (aliases.map { it.normalizedAlias } + mentions.map { it.normalizedAlias }).distinct()
            .associateBy { "v2_" + ChapterIdentityPlanner.sha256(listOf("entity", book, "PERSON", it).joinToString("\u0000")).take(28) }
        val authorOnly = mentions.groupBy { it.entityId }.filter { (id, rows) ->
            id in people && rows.all { source[it.chapterIndex]?.title?.trim() in setOf("作者简介", "作者介绍", "著者简介") } &&
                rows.any { it.roleInChapter == "全书第一人称叙述者" } && aliases.none { it.entityId == id && it.confidence == "MANUAL" }
        }.keys
        val links = mutableListOf<Link>()
        db.query("""SELECT p.id,p.eventId,p.entityId,p.evidenceId,c.entityId,p.resolutionMethod,p.role FROM event_participants p
            JOIN knowledge_events e ON e.eventId=p.eventId LEFT JOIN canonical_entities c
            ON c.bookId=e.bookId AND c.entityId=p.entityId WHERE e.bookId=?""", arrayOf<Any>(book)).use { c ->
            while (c.moveToNext()) {
                val old = c.getString(2)
                val proof = c.getString(3)
                val author = people[old]?.canonicalName
                val ev = evidence[proof]
                if (c.isNull(4) || (c.getString(5) in setOf("evidence_name","model_hint","evidence_and_text_hint") && old in authorOnly && author != null && ev != null &&
                    source[ev.chapterIndex]?.title?.trim() !in setOf("前言", "自序", "序言") &&
                    author !in ev.quoteText && ev.chapterIndex in body)) {
                    links += Link(c.getLong(0), c.getString(1), old, proof, if (c.isNull(4)) null else author, c.getString(6))
                }
            }
        }
        var moved = 0
        var held = 0
        for (p in links) {
            val ev = evidence[p.proof]
            ev?.let { affected += it.chapterIndex }
            val key = p.suspect ?: names[p.old]
            val direct = mentions.filter { it.normalizedAlias == key && it.entityId in people && it.status == "RESOLVED" }
            val ids = (direct.mapNotNull { it.entityId } + aliases.filter { it.normalizedAlias == key }.map { it.entityId }).distinct()
            val target = ids.singleOrNull()
            val exact = ev != null && ev.chapterIndex in body && ev.charStart >= 0 && ev.charEnd > ev.charStart &&
                verify(ev.chapterIndex, ev.stableChapterId).let { raw -> ev.charEnd <= raw.length &&
                    raw.substring(ev.charStart.toInt(), ev.charEnd.toInt()) == ev.quoteText } &&
                db.query("""SELECT 1 FROM event_sources WHERE bookId=? AND eventId=? AND evidenceId=?
                    AND stableChapterId=? AND chapterIndex=?""", arrayOf<Any>(book, p.event, ev.evidenceId,
                    ev.stableChapterId, ev.chapterIndex)).use { it.moveToFirst() }
            if (p.suspect != null) check(exact) { "简介关联的正文或证据已变化，请重新核对" }
            if (p.suspect == null && target != null && !target.startsWith("legacy_") && !target.startsWith("manual_") &&
                key != null && key.length >= 2 && key !in rejected && exact &&
                direct.any { it.stableChapterId == ev.stableChapterId && it.rawNameInChapter in ev.quoteText &&
                    it.rawNameInChapter == people[target]?.canonicalName } &&
                !db.query("SELECT 1 FROM event_participants WHERE eventId=? AND entityId=?", arrayOf<Any>(p.event, target)).use { it.moveToFirst() }) {
                db.execSQL("UPDATE event_participants SET entityId=?,resolutionMethod='verified_history' WHERE id=? AND entityId=?",
                    arrayOf<Any>(target, p.id, p.old))
                moved++
            } else {
                val name = key ?: "未辨识人物"
                val link = dao.insertSuspectedLink(EntitySuspectedLinkEntity(bookId = book, aliasText = name,
                    normalizedAlias = name, candidateEntityId = target, suggestedCanonicalEntityId = null,
                    confidence = "HISTORY", evidenceId = ev?.evidenceId))
                db.execSQL("INSERT INTO kb_held_participant VALUES(?,?,?,?,?,?)",
                    arrayOf<Any?>(link, book, p.event, p.old, p.proof, p.role))
                db.execSQL("DELETE FROM event_participants WHERE id=? AND entityId=?", arrayOf<Any>(p.id, p.old))
                held++
            }
        }
        var fixed = 0
        for (ev in evidence.values.filter { it.charStart < 0 || it.charEnd <= it.charStart }) {
            val raw = verify(ev.chapterIndex, ev.stableChapterId)
            val start = raw.indexOf(ev.quoteText)
            if (ev.chapterIndex in body && ev.quoteText.isNotBlank() && start >= 0 && raw.lastIndexOf(ev.quoteText) == start) {
                val end = start + ev.quoteText.length
                db.execSQL("""UPDATE knowledge_evidence SET charStart=?,charEnd=?,sourceContentHash=?,offsetBasis='raw_chapter',
                    offsetSource='quote_lookup_unique',contentHash=? WHERE bookId=? AND evidenceId=?""",
                    arrayOf<Any>(start, end, ChapterIdentityPlanner.sha256(raw), ChapterIdentityPlanner.sha256(ev.quoteText), book, ev.evidenceId))
                db.execSQL("UPDATE chapter_entity_mentions SET charStart=?,charEnd=? WHERE bookId=? AND evidenceId=?",
                    arrayOf<Any>(start, end, book, ev.evidenceId))
            } else {
                // 未知依赖、正文事件或人工修改不得随简介清除。
                if (ev.chapterIndex in body || listOf("event_sources","event_participants","event_links","entity_aliases",
                        "entity_attributes","entity_suspected_links").any { table ->
                        db.query("SELECT 1 FROM $table WHERE evidenceId=? LIMIT 1", arrayOf<Any>(ev.evidenceId)).use { it.moveToFirst() }
                    }) continue
                db.execSQL("UPDATE chapter_facts SET evidenceId=NULL,knowledgeType='UNCERTAIN' WHERE bookId=? AND evidenceId=? AND knowledgeType!='CONTRADICTED'",
                    arrayOf<Any>(book, ev.evidenceId))
                db.execSQL("UPDATE chapter_facts SET evidenceId=NULL WHERE bookId=? AND evidenceId=?", arrayOf<Any>(book, ev.evidenceId))
                db.execSQL("UPDATE chapter_entity_mentions SET evidenceId=NULL,status='SUSPECTED' WHERE bookId=? AND evidenceId=?", arrayOf<Any>(book, ev.evidenceId))
                db.execSQL("DELETE FROM knowledge_evidence WHERE bookId=? AND evidenceId=?", arrayOf<Any>(book, ev.evidenceId))
            }
            affected += ev.chapterIndex
            fixed++
        }
        check(moved + held + fixed > 0) { "没有可安全处理的历史记录" }
        return "改绑 $moved 条，转待复核 $held 条，校正或隔离证据 $fixed 条"
    }
}
