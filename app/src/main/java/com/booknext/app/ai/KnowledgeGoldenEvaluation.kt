package com.booknext.app.ai

import java.text.Normalizer

/**
 * 人工金标评测。金标由正文人工标注，模型输出只作为待测结果。
 *
 * 事件以原文锚点或主题词匹配，并执行一对一分配，避免一个笼统模型事件同时命中多个金标事件。
 */
object KnowledgeGoldenEvaluation {
    enum class EventImportance {
        CORE,
        SCENE,
    }

    enum class ItemImportance {
        KEY,
    }

    data class GoldenEvent(
        val id: String,
        val importance: EventImportance,
        val summary: String,
        val evidenceAnchors: List<String>,
        val matchTerms: List<String> = emptyList(),
        val participantGroups: List<Set<String>> = emptyList(),
    )

    data class GoldenItem(
        val id: String,
        val importance: ItemImportance,
        val name: String,
        val aliases: Set<String> = emptySet(),
    )

    data class GoldenChapter(
        val chapterIndex: Int,
        val title: String,
        val events: List<GoldenEvent>,
        val items: List<GoldenItem> = emptyList(),
    )

    data class ExtractedEvent(
        val index: Int,
        val text: String,
        val evidence: String,
        val participants: List<String> = emptyList(),
        val eventType: String = "",
    )

    data class ExtractedItem(
        val name: String,
        val accepted: Boolean,
    )

    data class ExtractedChapter(
        val chapterIndex: Int,
        val events: List<ExtractedEvent>,
        val items: List<ExtractedItem> = emptyList(),
    )

    data class EventMatch(
        val extractedIndex: Int,
        val goldenEventId: String,
        val importance: EventImportance,
        val participantsComplete: Boolean,
    )

    data class ItemMatch(
        val extractedName: String,
        val goldenItemId: String,
    )

    data class ChapterReport(
        val chapterIndex: Int,
        val extractedEvents: Int,
        val acceptedEvents: Int,
        val expectedCoreEvents: Int,
        val matchedCoreEvents: Int,
        val expectedSceneEvents: Int,
        val matchedSceneEvents: Int,
        val coreRecall: Double,
        val corePrecision: Double,
        val coreF1: Double,
        val eventAcceptancePrecision: Double,
        val eventNoiseRate: Double,
        val microActionCount: Int,
        val microActionRate: Double,
        val requiredParticipantAccuracy: Double,
        val expectedKeyItems: Int,
        val matchedKeyItems: Int,
        val acceptedItems: Int,
        val keyItemRecall: Double,
        val keyItemPrecision: Double,
        val matches: List<EventMatch>,
        val itemMatches: List<ItemMatch>,
        val missedCoreEventIds: List<String>,
        val unmatchedExtractedEvents: List<ExtractedEvent>,
        val unmatchedAcceptedItems: List<String>,
    )

    data class Report(
        val chapters: List<ChapterReport>,
        val extractedEvents: Int,
        val acceptedEvents: Int,
        val expectedCoreEvents: Int,
        val matchedCoreEvents: Int,
        val expectedSceneEvents: Int,
        val matchedSceneEvents: Int,
        val coreRecall: Double,
        val corePrecision: Double,
        val coreF1: Double,
        val eventAcceptancePrecision: Double,
        val eventNoiseRate: Double,
        val microActionCount: Int,
        val microActionRate: Double,
        val requiredParticipantAccuracy: Double,
        val expectedKeyItems: Int,
        val matchedKeyItems: Int,
        val acceptedItems: Int,
        val keyItemRecall: Double,
        val keyItemPrecision: Double,
    )

    fun evaluate(
        goldenChapters: List<GoldenChapter>,
        extractedByChapter: Map<Int, ExtractedChapter>,
    ): Report {
        val chapterReports = goldenChapters.map { golden ->
            evaluateChapter(golden, extractedByChapter[golden.chapterIndex])
        }
        val extractedEvents = chapterReports.sumOf { it.extractedEvents }
        val acceptedEvents = chapterReports.sumOf { it.acceptedEvents }
        val expectedCoreEvents = chapterReports.sumOf { it.expectedCoreEvents }
        val matchedCoreEvents = chapterReports.sumOf { it.matchedCoreEvents }
        val expectedSceneEvents = chapterReports.sumOf { it.expectedSceneEvents }
        val matchedSceneEvents = chapterReports.sumOf { it.matchedSceneEvents }
        val microActionCount = chapterReports.sumOf { it.microActionCount }
        val expectedKeyItems = chapterReports.sumOf { it.expectedKeyItems }
        val matchedKeyItems = chapterReports.sumOf { it.matchedKeyItems }
        val acceptedItems = chapterReports.sumOf { it.acceptedItems }
        val participantChecks = chapterReports.sumOf { it.matches.size }
        val participantHits = chapterReports.sumOf { chapter ->
            chapter.matches.count { it.participantsComplete }
        }
        val coreRecall = ratio(matchedCoreEvents, expectedCoreEvents)
        val corePrecision = ratio(matchedCoreEvents, extractedEvents)
        return Report(
            chapters = chapterReports,
            extractedEvents = extractedEvents,
            acceptedEvents = acceptedEvents,
            expectedCoreEvents = expectedCoreEvents,
            matchedCoreEvents = matchedCoreEvents,
            expectedSceneEvents = expectedSceneEvents,
            matchedSceneEvents = matchedSceneEvents,
            coreRecall = coreRecall,
            corePrecision = corePrecision,
            coreF1 = f1(corePrecision, coreRecall),
            eventAcceptancePrecision = ratio(acceptedEvents, extractedEvents),
            eventNoiseRate = ratio(extractedEvents - acceptedEvents, extractedEvents),
            microActionCount = microActionCount,
            microActionRate = ratio(microActionCount, extractedEvents),
            requiredParticipantAccuracy = ratio(participantHits, participantChecks),
            expectedKeyItems = expectedKeyItems,
            matchedKeyItems = matchedKeyItems,
            acceptedItems = acceptedItems,
            keyItemRecall = ratio(matchedKeyItems, expectedKeyItems),
            keyItemPrecision = ratio(matchedKeyItems, acceptedItems),
        )
    }

    /**
     * 与事件精炼的确定性兜底共用同一判定口径：人物名前缀不掩盖后面的微动作。
     */
    fun isLikelyMicroAction(
        text: String,
        participants: List<String> = emptyList(),
    ): Boolean {
        if (stateChange.containsMatchIn(text)) return false
        var body = text.trim()
        participants
            .map(String::trim)
            .filter(String::isNotBlank)
            .sortedByDescending(String::length)
            .forEach { participant ->
                if (body.startsWith(participant)) body = body.removePrefix(participant).trimStart('，', ',', '：', ':', ' ')
            }
        body = body.trimStart('，', ',', '：', ':', ' ')
        return microActionStart.containsMatchIn(body)
    }

    private fun evaluateChapter(
        golden: GoldenChapter,
        extracted: ExtractedChapter?,
    ): ChapterReport {
        val events = extracted?.events.orEmpty()
        val matches = matchEvents(golden.events, events)
        val matchedGoldenIds = matches.mapTo(HashSet()) { it.goldenEventId }
        val matchedExtractedIndexes = matches.mapTo(HashSet()) { it.extractedIndex }
        val coreIds = golden.events.filter { it.importance == EventImportance.CORE }.mapTo(HashSet()) { it.id }
        val sceneIds = golden.events.filter { it.importance == EventImportance.SCENE }.mapTo(HashSet()) { it.id }
        val matchedCore = matchedGoldenIds.count { it in coreIds }
        val matchedScene = matchedGoldenIds.count { it in sceneIds }
        val coreRecall = ratio(matchedCore, coreIds.size)
        val corePrecision = ratio(matchedCore, events.size)
        val unmatchedEvents = events.filter { it.index !in matchedExtractedIndexes }
        val microActionCount = events.count { isLikelyMicroAction(it.text, it.participants) }

        val acceptedItems = extracted?.items.orEmpty().filter { it.accepted }
        val itemMatches = matchItems(golden.items, acceptedItems)
        val matchedItemIds = itemMatches.mapTo(HashSet()) { it.goldenItemId }
        val matchedAcceptedNames = itemMatches.mapTo(HashSet()) { normalize(it.extractedName) }
        return ChapterReport(
            chapterIndex = golden.chapterIndex,
            extractedEvents = events.size,
            acceptedEvents = matches.size,
            expectedCoreEvents = coreIds.size,
            matchedCoreEvents = matchedCore,
            expectedSceneEvents = sceneIds.size,
            matchedSceneEvents = matchedScene,
            coreRecall = coreRecall,
            corePrecision = corePrecision,
            coreF1 = f1(corePrecision, coreRecall),
            eventAcceptancePrecision = ratio(matches.size, events.size),
            eventNoiseRate = ratio(events.size - matches.size, events.size),
            microActionCount = microActionCount,
            microActionRate = ratio(microActionCount, events.size),
            requiredParticipantAccuracy = ratio(
                matches.count { it.participantsComplete },
                matches.size,
            ),
            expectedKeyItems = golden.items.size,
            matchedKeyItems = matchedItemIds.size,
            acceptedItems = acceptedItems.size,
            keyItemRecall = ratio(matchedItemIds.size, golden.items.size),
            keyItemPrecision = ratio(matchedItemIds.size, acceptedItems.size),
            matches = matches,
            itemMatches = itemMatches,
            missedCoreEventIds = coreIds.filter { it !in matchedGoldenIds }.sorted(),
            unmatchedExtractedEvents = unmatchedEvents,
            unmatchedAcceptedItems = acceptedItems
                .filter { normalize(it.name) !in matchedAcceptedNames }
                .map { it.name },
        )
    }

    private fun matchEvents(
        goldenEvents: List<GoldenEvent>,
        extractedEvents: List<ExtractedEvent>,
    ): List<EventMatch> {
        val candidates = ArrayList<EventCandidate>()
        goldenEvents.forEach { golden ->
            extractedEvents.forEach { extracted ->
                val score = eventScore(golden, extracted)
                if (score > 0) {
                    candidates += EventCandidate(
                        score = score,
                        extracted = extracted,
                        golden = golden,
                        participantsComplete = participantsComplete(golden, extracted),
                    )
                }
            }
        }
        val usedGolden = HashSet<String>()
        val usedExtracted = HashSet<Int>()
        val matches = ArrayList<EventMatch>()
        candidates.sortedWith(
            compareByDescending<EventCandidate> { it.score }
                .thenBy { it.extracted.index }
                .thenBy { it.golden.id },
        ).forEach { candidate ->
            if (candidate.golden.id in usedGolden || candidate.extracted.index in usedExtracted) return@forEach
            usedGolden += candidate.golden.id
            usedExtracted += candidate.extracted.index
            matches += EventMatch(
                extractedIndex = candidate.extracted.index,
                goldenEventId = candidate.golden.id,
                importance = candidate.golden.importance,
                participantsComplete = candidate.participantsComplete,
            )
        }
        return matches.sortedBy { it.extractedIndex }
    }

    private fun eventScore(
        golden: GoldenEvent,
        extracted: ExtractedEvent,
    ): Int {
        val evidence = normalize(extracted.evidence)
        val text = normalize(extracted.text)
        val combined = evidence + text
        val anchorHits = golden.evidenceAnchors.count { anchor ->
            val normalized = normalize(anchor)
            normalized.isNotBlank() && evidence.contains(normalized)
        }
        val termHits = golden.matchTerms.count { term ->
            val normalized = normalize(term)
            normalized.isNotBlank() && text.contains(normalized)
        }
        val participantMentions = golden.participantGroups.count { aliases ->
            aliases.any { alias ->
                val normalized = normalize(alias)
                normalized.isNotBlank() &&
                    extracted.participants.any { normalize(it).contains(normalized) || normalized.contains(normalize(it)) }
            }
        }
        val participantMentionedInSource = golden.participantGroups.count { aliases ->
            aliases.any { combined.contains(normalize(it)) }
        }
        val requiredTerms = minOf(2, golden.matchTerms.size)
        val qualified = anchorHits > 0 ||
            (
                requiredTerms > 0 &&
                    termHits >= requiredTerms &&
                    (golden.participantGroups.isEmpty() || participantMentions > 0 || participantMentionedInSource > 0)
                )
        if (!qualified) return 0
        return anchorHits * 100 + termHits * 10 + participantMentions * 20 + participantMentionedInSource
    }

    private fun participantsComplete(
        golden: GoldenEvent,
        extracted: ExtractedEvent,
    ): Boolean = golden.participantGroups.all { aliases ->
        val normalizedAliases = aliases.map(::normalize).filter(String::isNotBlank)
        normalizedAliases.isEmpty() || extracted.participants.any { participant ->
            val normalized = normalize(participant)
            normalizedAliases.any { alias -> normalized == alias || normalized.contains(alias) || alias.contains(normalized) }
        }
    }

    private fun matchItems(
        goldenItems: List<GoldenItem>,
        extractedItems: List<ExtractedItem>,
    ): List<ItemMatch> {
        val candidates = ArrayList<ItemCandidate>()
        goldenItems.forEach { golden ->
            val names = (golden.aliases + golden.name).map(::normalize).filter(String::isNotBlank)
            extractedItems.forEach { extracted ->
                val candidateName = normalize(extracted.name)
                val score = names.maxOfOrNull { goldenName ->
                    when {
                        candidateName == goldenName -> 3
                        candidateName.length >= 2 &&
                            goldenName.length >= 2 &&
                            (candidateName.contains(goldenName) || goldenName.contains(candidateName)) -> 1
                        else -> 0
                    }
                } ?: 0
                if (score > 0) {
                    candidates += ItemCandidate(score, extracted.name, golden.id)
                }
            }
        }
        val usedGolden = HashSet<String>()
        val usedExtracted = HashSet<String>()
        val matches = ArrayList<ItemMatch>()
        candidates.sortedWith(
            compareByDescending<ItemCandidate> { it.score }
                .thenBy { it.extractedName }
                .thenBy { it.goldenItemId },
        ).forEach { candidate ->
            val extractedKey = normalize(candidate.extractedName)
            if (candidate.goldenItemId in usedGolden || extractedKey in usedExtracted) return@forEach
            usedGolden += candidate.goldenItemId
            usedExtracted += extractedKey
            matches += ItemMatch(candidate.extractedName, candidate.goldenItemId)
        }
        return matches
    }

    private fun normalize(text: String): String {
        val nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase()
        val out = StringBuilder(nfkc.length)
        var index = 0
        while (index < nfkc.length) {
            val codePoint = nfkc.codePointAt(index)
            if (Character.isLetterOrDigit(codePoint)) out.appendCodePoint(codePoint)
            index += Character.charCount(codePoint)
        }
        return out.toString()
    }

    private fun ratio(numerator: Int, denominator: Int): Double =
        if (denominator <= 0) 0.0 else numerator.toDouble() / denominator

    private fun f1(precision: Double, recall: Double): Double =
        if (precision + recall <= 0.0) 0.0 else 2 * precision * recall / (precision + recall)

    private data class EventCandidate(
        val score: Int,
        val extracted: ExtractedEvent,
        val golden: GoldenEvent,
        val participantsComplete: Boolean,
    )

    private data class ItemCandidate(
        val score: Int,
        val extractedName: String,
        val goldenItemId: String,
    )

    private val stateChange = Regex(
        """发现|决定|提出|答应|同意|拒绝|分给|分送|交给|送给|赠送|争夺|抢|偷|藏|毁|打|杀|救|投河|婚事|做媒|承认|追究|暴露|身份|明白|认出|怀疑|证明|离开|返回|封锁|调解|责备|冲突|救上岸|昏迷|死亡|受伤|获得|失去|剩余|散会|恢复|撤销|诬陷|辟谣""",
    )
    private val microActionStart = Regex(
        """^(走进|走入|进入|走出|走到|来到|回到|跑到|坐下|坐在|站起|站住|站着|起身|停下|醒来|起床|穿上|脱下|吃饭|喝水|喝酒|看见|望着|说道|问道|回答|笑道|点头|摇头|招呼|陪同|陪着|打扫|收拾|躺着|送走|拿起|取出|放在|放下|递给|接过|上楼|下楼|上山|开门|关门|敲门|打开|锁门|转身)""",
    )
}
