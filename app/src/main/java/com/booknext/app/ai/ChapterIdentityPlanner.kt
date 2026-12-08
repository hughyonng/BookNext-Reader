package com.booknext.app.ai

import com.booknext.app.data.local.db.ChapterIdentityEntity
import java.security.MessageDigest
import java.text.Normalizer
import java.util.UUID

/**
 * 规划稳定章节身份。stableChapterId 首次分配后通过正文哈希和保守标题匹配继承，
 * 不从哈希直接推导；无法可靠确认时新建 ID，避免错误复用旧知识。
 */
object ChapterIdentityPlanner {
    private val chapterNumberPrefix = Regex("^第\\s*[0-9〇一二三四五六七八九十百千两]+\\s*[章节回卷部篇].*?[：:、\\s]*")

    fun plan(
        bookId: String,
        previous: List<ChapterIdentityEntity>,
        chapters: List<BookChapter>,
        newId: () -> String = { UUID.randomUUID().toString() },
        now: Long = System.currentTimeMillis(),
    ): List<ChapterIdentityEntity> {
        if (chapters.isEmpty()) return emptyList()
        val old = previous.sortedBy { it.chapterIndex }
        val fresh = chapters.sortedBy { it.index }
        val normalized = fresh.map { normalizeForIdentity(it.text) }
        val hashes = normalized.map { sha256(it) }
        val oldTitleKeys = old.map { normalizeTitle(it.title) }
        val newTitleKeys = fresh.map { normalizeTitle(it.title) }

        val exact = exactHashAlignment(old, hashes)
        val usedOld = exact.values.map { it.chapterIndex }.toMutableSet()
        val result = ArrayList<ChapterIdentityEntity>(fresh.size)
        var charCursor = 0L

        fresh.forEachIndexed { newIndex, chapter ->
            val body = normalized[newIndex]
            val charStart = charCursor
            charCursor += body.length.toLong()
            val inherited = exact[newIndex] ?: compatibleTitleCandidate(
                old = old,
                oldTitleKeys = oldTitleKeys,
                newTitleKey = newTitleKeys[newIndex],
                newCharCount = body.length,
                usedOld = usedOld,
            )
            if (inherited != null) usedOld += inherited.chapterIndex
            result += ChapterIdentityEntity(
                bookId = bookId,
                stableChapterId = inherited?.stableChapterId ?: newId(),
                chapterIndex = chapter.index,
                title = chapter.title,
                normalizedContentHash = hashes[newIndex],
                normalizedCharCount = body.length,
                sourceHref = chapter.href,
                charStart = charStart,
                charEnd = charCursor,
                identityVersion = if (inherited == null) 1 else if (inherited.normalizedContentHash == hashes[newIndex]) inherited.identityVersion else inherited.identityVersion + 1,
                updatedAt = now,
            )
        }
        return result
    }

    fun normalizeForIdentity(text: String): String {
        val nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase()
        val out = StringBuilder(nfkc.length)
        var i = 0
        while (i < nfkc.length) {
            val cp = nfkc.codePointAt(i)
            if (Character.isLetterOrDigit(cp)) out.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return out.toString()
    }

    fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** 精确正文哈希的保序对齐：避免同一书重复章节/位移时把 stableChapterId 乱配。 */
    private fun exactHashAlignment(
        old: List<ChapterIdentityEntity>,
        newHashes: List<String>,
    ): Map<Int, ChapterIdentityEntity> {
        if (old.isEmpty() || newHashes.isEmpty()) return emptyMap()
        if (old.size > MAX_LCS_CELLS || newHashes.size > MAX_LCS_CELLS) {
            return greedyHashAlignment(old, newHashes)
        }
        val n = old.size
        val m = newHashes.size
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = if (old[i].normalizedContentHash == newHashes[j]) {
                    dp[i + 1][j + 1] + 1
                } else {
                    maxOf(dp[i + 1][j], dp[i][j + 1])
                }
            }
        }
        val mapped = HashMap<Int, ChapterIdentityEntity>()
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                old[i].normalizedContentHash == newHashes[j] -> {
                    mapped[j] = old[i]
                    i++
                    j++
                }
                dp[i + 1][j] >= dp[i][j + 1] -> i++
                else -> j++
            }
        }
        return mapped
    }

    private fun greedyHashAlignment(
        old: List<ChapterIdentityEntity>,
        newHashes: List<String>,
    ): Map<Int, ChapterIdentityEntity> {
        val byHash = old.groupBy { it.normalizedContentHash }
        val used = HashMap<String, Int>()
        val mapped = HashMap<Int, ChapterIdentityEntity>()
        newHashes.forEachIndexed { index, hash ->
            val candidates = byHash[hash].orEmpty()
            val pos = used[hash] ?: 0
            if (pos < candidates.size) {
                mapped[index] = candidates[pos]
                used[hash] = pos + 1
            }
        }
        return mapped
    }

    /**
     * 正文有修订但标题稳定时，才允许保守继承。要求标题非空、全书唯一，且字数比在 0.85～1.18。
     * 阈值后续用同书修订版标定集再调整。
     */
    private fun compatibleTitleCandidate(
        old: List<ChapterIdentityEntity>,
        oldTitleKeys: List<String>,
        newTitleKey: String,
        newCharCount: Int,
        usedOld: Set<Int>,
    ): ChapterIdentityEntity? {
        if (newTitleKey.isBlank()) return null
        val newChars = newCharCount.coerceAtLeast(1)
        val candidates = old.filterIndexed { index, entity ->
            entity.chapterIndex !in usedOld &&
                oldTitleKeys[index] == newTitleKey &&
                entity.normalizedCharCount > 0 &&
                newChars.toDouble() / entity.normalizedCharCount in MIN_LENGTH_RATIO..MAX_LENGTH_RATIO
        }
        if (candidates.size != 1) return null
        return candidates.first()
    }

    private fun normalizeTitle(title: String): String =
        Normalizer.normalize(title, Normalizer.Form.NFKC)
            .trim()
            .replace(chapterNumberPrefix, "")
            .replace(Regex("\\s+"), "")
            .lowercase()

    private const val MAX_LCS_CELLS = 4_000_000
    private const val MIN_LENGTH_RATIO = 0.85
    private const val MAX_LENGTH_RATIO = 1.18
}
