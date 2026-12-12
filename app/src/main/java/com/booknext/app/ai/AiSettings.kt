package com.booknext.app.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/** 当前生效的 AI 设置（不含 Key 明文） */
data class AiConfig(
    val provider: AiProvider = AiProviders.SILICONFLOW,
    val baseUrl: String = provider.baseUrl,
    val model: String = provider.defaultModel,
    /** 翻译单独用的模型；空 = 跟随上面的模型 */
    val translateModel: String = "",
    val hasKey: Boolean = false,
    /** 上次「连接并测试」成功 */
    val connected: Boolean = false,
    /** concise / medium / detailed */
    val detail: String = "medium",
    val customPrompt: String = "",
    /** 设置里选好的本机模型（离线 AI）已经下载 / 导入好、校验过 */
    val localReady: Boolean = false,
    /** 选的本机模型名字，例如「Gemma 4 E4B」 */
    val localLabel: String = "",
    /** 当前在线服务的知识库建库参数；null 以外的旧配置自动使用服务默认值 */
    val knowledgeTuning: KnowledgeTuning = KnowledgeTuning.defaultsFor(provider),
    /** 当前本机模型的知识库建库参数；按模型和实际上下文分别保存 */
    val localKnowledgeTuning: KnowledgeTuning = KnowledgeTuning.defaultsForLocal(8_192),
    /** 当前在线服务的思考模式与请求参数覆盖 */
    val thinkingMode: AiThinkingMode = provider.defaultThinkingMode,
    val thinkingEnabledBody: String = provider.thinkingEnabledBody,
    val thinkingDisabledBody: String = provider.thinkingDisabledBody,
) {
    /** 在线服务配置齐不齐（不保证一定能连上） */
    val cloudUsable: Boolean get() = baseUrl.isNotBlank() && model.isNotBlank() && (hasKey || !provider.needsKey)

    /** 页面上选的那一类（在线 AI / 离线 AI）现在能不能用：在线看配置齐不齐，离线看模型下载好没有（第八批） */
    fun usable(src: AiSource): Boolean = if (src == AiSource.LOCAL) localReady else cloudUsable
    val effectiveTranslateModel: String get() = translateModel.ifBlank { model }
    val effectiveThinkingBody: String
        get() = when (thinkingMode) {
            AiThinkingMode.ENABLED -> thinkingEnabledBody
            AiThinkingMode.DISABLED -> thinkingDisabledBody
        }.trim()

    /** 给用户看的「这一类用的是谁」，例如「硅基流动 · Qwen…」或「本机 Gemma 4 E4B」 */
    fun label(src: AiSource): String = if (src == AiSource.LOCAL) "本机 $localLabel" else "${provider.name} · $model"
}

/**
 * AI 助手设置（设计文档第三节）。
 * - 普通设置存 SharedPreferences「ai_assistant」；每个服务各记各的地址、模型，来回切换不丢。
 * - API Key 用 Android Keystore 里的 AES 密钥（不可导出）加密后存「ai_keys」，只在本机。
 * - 两个文件都**不在**系统自动备份（backup_rules.xml / data_extraction_rules.xml 只列了数据库和阅读设置）
 *   和备份 zip（BackupService 只导出书目、笔记、阅读外观）里。
 */
@Singleton
class AiSettings @Inject constructor(@ApplicationContext private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val keys = ctx.getSharedPreferences(KEY_PREFS, Context.MODE_PRIVATE)

    init {
        migrateOnline()
        migrateEngines()
        migrateLocalKnowledgeBasicMode()
    }

    /** 本地建库首轮改为“摘要+实体”基础模式，一次性收口旧的 1500/3596 大输出配置。 */
    private fun migrateLocalKnowledgeBasicMode() {
        if (prefs.getBoolean("local.knowledge.basic.v1", false)) return
        val editor = prefs.edit()
        com.booknext.app.localai.LocalModels.ALL.forEach { model ->
            editor.putInt("local.${model.id}.knowledge.batch", 1)
            editor.putInt("local.${model.id}.knowledge.output_per_chapter", 1_000)
            editor.putInt("local.${model.id}.knowledge.output_limit", 1_600)
        }
        editor.putBoolean("local.knowledge.basic.v1", true).apply()
    }

    /**
     * 一次性迁移（11-27，在线翻译加了微软翻译）：老用户升级后也默认用微软翻译；
     * 原来在阅读助手面板里选了「谷歌翻译」的，改成「在线翻译」（在线翻译里默认微软，不行自动换谷歌）。
     */
    private fun migrateOnline() {
        if (prefs.getBoolean("online.migrated", false)) return
        val e = prefs.edit()
        if (prefs.getString("engine", null) == "google") e.putString("engine", "online")
        e.putString("online.service", "microsoft").putBoolean("online.migrated", true).apply()
    }

    /**
     * 一次性迁移（第八批，11-27）：去掉「用本机模型（代替在线服务）」和「优先用离线翻译」两个开关，改成页面上选。
     * 按原来的开关和实际在用的引擎换算（见 [EngineMigration]），换算完删掉两个旧开关。
     */
    private fun migrateEngines() {
        if (prefs.getBoolean("engine.v2", false)) return
        val useLocal = prefs.getBoolean("local.use", false)
        val c = configFor(AiProviders.byId(prefs.getString("provider", null)) ?: AiProviders.SILICONFLOW)
        val e = EngineMigration.translateEngine(prefs.getString("engine", null), useLocal, c.localReady, c.cloudUsable,
            prefs.getBoolean("offline.prefer", false))
        val src = EngineMigration.aiSource(useLocal)
        prefs.edit().putString("engine", e).putString("src.explain", src).putString("src.book", src)
            .remove("local.use").remove("offline.prefer").putBoolean("engine.v2", true).apply()
    }

    private val _config = MutableStateFlow(load())
    val config: StateFlow<AiConfig> = _config

    private fun load(): AiConfig {
        val id = prefs.getString("provider", null)
        val p = AiProviders.byId(id) ?: loadCustomProviders().firstOrNull { it.id == id } ?: AiProviders.SILICONFLOW
        return configFor(p)
    }

    /** 某个服务记住的设置（切换卡片时用） */
    fun configFor(p: AiProvider): AiConfig {
        val localModel = com.booknext.app.localai.LocalModels.chosen(localModelId)
        val localContext = com.booknext.app.localai.LocalModels.effectiveContextTokens(
            localModel,
            qwenContextMode,
        )
        return AiConfig(
            provider = p,
            // 空串要当成「没填过」，回退到服务默认值；否则模型名会显示成空白，连接测试却还能通过
            baseUrl = AiStoredText.orDefault(prefs.getString("p.${p.id}.base", null), p.baseUrl),
            model = AiStoredText.orDefault(prefs.getString("p.${p.id}.model", null), p.defaultModel),
            translateModel = prefs.getString("p.${p.id}.tmodel", "") ?: "",
            hasKey = keys.contains("k.${p.id}"),
            connected = prefs.getBoolean("p.${p.id}.ok", false),
            detail = prefs.getString("detail", "medium") ?: "medium",
            customPrompt = prefs.getString("custom", "") ?: "",
            localReady = localReadyIds().contains(localModel.id),
            localLabel = localModel.label,
            knowledgeTuning = KnowledgeTuning(
                blockChapters = prefs.getInt(
                    "p.${p.id}.knowledge.block",
                    p.knowledgeBlockChapters,
                ),
                batchChapters = prefs.getInt(
                    "p.${p.id}.knowledge.batch",
                    p.knowledgeBatchSize,
                ),
                inputCharLimit = prefs.getInt(
                    "p.${p.id}.knowledge.input",
                    p.knowledgeInputCharLimit,
                ),
                concurrency = prefs.getInt(
                    "p.${p.id}.knowledge.concurrency",
                    p.knowledgeConcurrency,
                ),
                outputTokensPerChapter = prefs.getInt(
                    "p.${p.id}.knowledge.output_per_chapter",
                    p.knowledgeOutputTokensPerChapter,
                ),
                outputTokenLimit = prefs.getInt(
                    "p.${p.id}.knowledge.output_limit",
                    p.knowledgeOutputTokenLimit,
                ),
            ).normalized(),
            localKnowledgeTuning = localKnowledgeTuning(localModel.id, localContext),
            thinkingMode = AiThinkingMode.of(
                prefs.getString("p.${p.id}.thinking.mode", p.defaultThinkingMode.key),
            ),
            thinkingEnabledBody = prefs.getString(
                "p.${p.id}.thinking.enabled",
                p.thinkingEnabledBody,
            ) ?: p.thinkingEnabledBody,
            thinkingDisabledBody = prefs.getString(
                "p.${p.id}.thinking.disabled",
                p.thinkingDisabledBody,
            ) ?: p.thinkingDisabledBody,
        )
    }

    private fun localKnowledgeTuning(modelId: String, contextTokens: Int): KnowledgeTuning {
        val defaults = KnowledgeTuning.defaultsForLocal(contextTokens)
        return KnowledgeTuning(
            blockChapters = prefs.getInt(
                "local.$modelId.knowledge.block",
                defaults.blockChapters,
            ),
            batchChapters = prefs.getInt(
                "local.$modelId.knowledge.batch",
                defaults.batchChapters,
            ),
            inputCharLimit = prefs.getInt(
                "local.$modelId.knowledge.input",
                defaults.inputCharLimit,
            ),
            concurrency = 1,
            outputTokensPerChapter = prefs.getInt(
                "local.$modelId.knowledge.output_per_chapter",
                defaults.outputTokensPerChapter,
            ),
            outputTokenLimit = prefs.getInt(
                "local.$modelId.knowledge.output_limit",
                defaults.outputTokenLimit,
            ),
        ).normalizedForLocal(contextTokens)
    }

    fun selectProvider(p: AiProvider) {
        prefs.edit().putString("provider", p.id).apply()
        _config.value = configFor(p)
    }

    fun save(baseUrl: String, model: String, translateModel: String) {
        val id = _config.value.provider.id
        val changed = baseUrl.trim() != _config.value.baseUrl || model.trim() != _config.value.model
        val e = prefs.edit()
        // 留空时删掉这一项，让 configFor 回退到服务默认值，而不是把空串存进去
        if (baseUrl.isBlank()) e.remove("p.$id.base") else e.putString("p.$id.base", baseUrl.trim())
        if (model.isBlank()) e.remove("p.$id.model") else e.putString("p.$id.model", model.trim())
        e.putString("p.$id.tmodel", translateModel.trim())
        if (changed) e.putBoolean("p.$id.ok", false)
        e.apply()
        _config.value = configFor(_config.value.provider)
    }

    /** 保存当前在线服务的知识库运行参数；不改变正在运行的任务。 */
    fun setKnowledgeTuning(value: KnowledgeTuning) {
        setKnowledgeTuning(_config.value.provider.id, value)
    }

    /** 按服务保存知识库参数，不要求先切换当前服务。 */
    fun setKnowledgeTuning(providerId: String, value: KnowledgeTuning) {
        val provider = providerById(providerId)
            ?: throw IllegalArgumentException("Unknown provider: $providerId")
        val id = provider.id
        val normalized = value.normalized()
        prefs.edit()
            .putInt("p.$id.knowledge.block", normalized.blockChapters)
            .putInt("p.$id.knowledge.batch", normalized.batchChapters)
            .putInt("p.$id.knowledge.input", normalized.inputCharLimit)
            .putInt("p.$id.knowledge.concurrency", normalized.concurrency)
            .putInt("p.$id.knowledge.output_per_chapter", normalized.outputTokensPerChapter)
            .putInt("p.$id.knowledge.output_limit", normalized.outputTokenLimit)
            .apply()
        if (_config.value.provider.id == id) {
            _config.value = _config.value.copy(knowledgeTuning = normalized)
        }
    }

    /** 回到当前服务内置的安全默认值，并删除该服务的参数覆盖。 */
    fun resetKnowledgeTuning() {
        val id = _config.value.provider.id
        prefs.edit()
            .remove("p.$id.knowledge.block")
            .remove("p.$id.knowledge.batch")
            .remove("p.$id.knowledge.input")
            .remove("p.$id.knowledge.concurrency")
            .remove("p.$id.knowledge.output_per_chapter")
            .remove("p.$id.knowledge.output_limit")
            .apply()
        _config.value = configFor(_config.value.provider)
    }

    /** 保存当前本机模型的知识库参数；上下文或模型变化时会再次自动限幅。 */
    fun setLocalKnowledgeTuning(value: KnowledgeTuning) {
        val model = com.booknext.app.localai.LocalModels.chosen(localModelId)
        val context = com.booknext.app.localai.LocalModels.effectiveContextTokens(model, qwenContextMode)
        val normalized = value.normalizedForLocal(context)
        prefs.edit()
            .putInt("local.${model.id}.knowledge.block", normalized.blockChapters)
            .putInt("local.${model.id}.knowledge.batch", normalized.batchChapters)
            .putInt("local.${model.id}.knowledge.input", normalized.inputCharLimit)
            .putInt("local.${model.id}.knowledge.output_per_chapter", normalized.outputTokensPerChapter)
            .putInt("local.${model.id}.knowledge.output_limit", normalized.outputTokenLimit)
            .apply()
        _config.value = configFor(_config.value.provider)
    }

    /** 恢复当前本机模型随上下文自动计算的默认参数。 */
    fun resetLocalKnowledgeTuning() {
        val model = com.booknext.app.localai.LocalModels.chosen(localModelId)
        prefs.edit()
            .remove("local.${model.id}.knowledge.block")
            .remove("local.${model.id}.knowledge.batch")
            .remove("local.${model.id}.knowledge.input")
            .remove("local.${model.id}.knowledge.concurrency")
            .remove("local.${model.id}.knowledge.output_per_chapter")
            .remove("local.${model.id}.knowledge.output_limit")
            .apply()
        _config.value = configFor(_config.value.provider)
    }

    fun setThinkingMode(value: AiThinkingMode) {
        val id = _config.value.provider.id
        prefs.edit().putString("p.$id.thinking.mode", value.key).apply()
        _config.value = _config.value.copy(thinkingMode = value)
    }

    fun setThinkingBody(mode: AiThinkingMode, body: String) {
        val id = _config.value.provider.id
        val normalized = body.trim()
        prefs.edit()
            .putString(
                when (mode) {
                    AiThinkingMode.ENABLED -> "p.$id.thinking.enabled"
                    AiThinkingMode.DISABLED -> "p.$id.thinking.disabled"
                },
                normalized,
            )
            .apply()
        _config.value = when (mode) {
            AiThinkingMode.ENABLED -> _config.value.copy(thinkingEnabledBody = normalized)
            AiThinkingMode.DISABLED -> _config.value.copy(thinkingDisabledBody = normalized)
        }
    }

    fun resetThinkingSettings() {
        val id = _config.value.provider.id
        prefs.edit()
            .remove("p.$id.thinking.mode")
            .remove("p.$id.thinking.enabled")
            .remove("p.$id.thinking.disabled")
            .apply()
        _config.value = configFor(_config.value.provider)
    }

    /** 页面级模型选择：设置页只负责配置，页面自己决定使用哪一个。 */
    fun modelSelection(surface: AiSurface): AiModelSelection {
        val fallback = defaultModelSelection(surface)
        return AiModelSelection.parse(prefs.getString("surface.${surface.key}.model", null), fallback)
    }

    fun setModelSelection(surface: AiSurface, value: AiModelSelection) {
        prefs.edit().putString("surface.${surface.key}.model", value.key).apply()
    }

    fun knowledgeBuildMode(): KnowledgeBuildMode =
        KnowledgeBuildMode.parse(prefs.getString("knowledge.build.mode", null))

    fun setKnowledgeBuildMode(value: KnowledgeBuildMode) {
        prefs.edit().putString("knowledge.build.mode", value.key).apply()
    }

    fun knowledgeTarget(bookId: String): KnowledgeCoverageTarget? =
        prefs.getString("knowledge.target.${bookId}", null)?.let { value ->
            KnowledgeCoverageTarget.entries.firstOrNull { it.name == value }
        }

    fun setKnowledgeTarget(bookId: String, target: KnowledgeCoverageTarget) {
        prefs.edit().putString("knowledge.target.${bookId}", target.name).apply()
    }

    fun onlineModelOptions(): List<AiModelOption> = allProviders().mapNotNull { provider ->
        val config = configFor(provider)
        if (config.baseUrl.isBlank() || config.model.isBlank()) return@mapNotNull null
        AiModelOption(
            selection = AiModelSelection(
                source = AiSource.CLOUD,
                providerId = provider.id,
                model = config.model,
            ),
            label = "${provider.name} · ${config.model}",
            shortLabel = provider.name,
            available = config.cloudUsable,
            unavailableReason = if (config.cloudUsable) "" else "还没有配置 Key",
        )
    }

    fun localModelOptions(): List<AiModelOption> {
        val ready = localReadyIds()
        return com.booknext.app.localai.LocalModels.ALL.map { model ->
            val available = model.id in ready && com.booknext.app.localai.LocalModels.usable(model)
            AiModelOption(
                selection = AiModelSelection(
                    source = AiSource.LOCAL,
                    localModelId = model.id,
                ),
                label = model.label,
                shortLabel = model.label,
                available = available,
                unavailableReason = if (available) "" else "还没有下载这个模型",
            )
        }
    }

    fun providerById(id: String): AiProvider? = allProviders().firstOrNull { it.id == id }

    private fun allProviders(): List<AiProvider> {
        val custom = _customProviders.value
        return (AiProviders.ALL.filter { it.id != AiProviders.CUSTOM.id } + custom).distinctBy { it.id }
    }

    private fun defaultModelSelection(surface: AiSurface): AiModelSelection {
        val onlineProvider = providerById(prefs.getString("provider", null) ?: "")
            ?: AiProviders.SILICONFLOW
        val onlineConfig = configFor(onlineProvider)
        val localModel = com.booknext.app.localai.LocalModels.chosen(localModelId)
        val localReady = localModel.id in localReadyIds()
        val preferLocal = surface == AiSurface.KNOWLEDGE && localReady
        return AiModelSelection(
            source = if (preferLocal) AiSource.LOCAL else AiSource.CLOUD,
            providerId = onlineProvider.id,
            model = onlineConfig.model,
            localModelId = localModel.id,
        )
    }

    // ── 自定义服务：支持新增很多个（原来只有一个 custom 槛位，新填的会把上一个顶掉）──
    // 每新增一个生成一个独一无二的 id（custom_ 前缀），复用现有「每个 provider.id 各记各的」
    // 存储格式（p.<id>.base/model/tmodel/ok、k.<id> 加密 Key），不需要新建数据库表，
    // configFor/save/saveKey/setConnected 等现有方法原样复用，不用改。
    private val _customProviders = MutableStateFlow(loadCustomProviders())
    val customProviders: StateFlow<List<AiProvider>> = _customProviders

    private fun loadCustomProviders(): List<AiProvider> =
        (prefs.getString("custom.ids", "") ?: "").split('|').filter { it.isNotBlank() }.mapNotNull { id ->
            val name = prefs.getString("custom.$id.name", null) ?: return@mapNotNull null
            AiProvider(id, name, prefs.getString("p.$id.base", "") ?: "", prefs.getString("p.$id.model", "") ?: "", "", hint = "自定义服务")
        }

    /** 新增一个自定义服务：起个名字、填地址和默认模型；马上保存并切换过去，Key 另外调 [saveKey] */
    fun addCustomProvider(name: String, baseUrl: String, defaultModel: String): AiProvider {
        val id = "custom_" + System.currentTimeMillis().toString(36) + (100..999).random()
        val display = name.trim().ifBlank { "自定义服务" }
        val ids = prefs.getString("custom.ids", "") ?: ""
        prefs.edit()
            .putString("custom.ids", if (ids.isBlank()) id else "$ids|$id")
            .putString("custom.$id.name", display)
            .apply()
        val p = AiProvider(id, display, baseUrl.trim(), defaultModel.trim(), "", hint = "自定义服务")
        _customProviders.value = _customProviders.value + p
        selectProvider(p)
        save(baseUrl, defaultModel, "")
        return p
    }

    /** 删除一个自定义服务（连它记住的地址/模型/Key 一起删）；正删掉当前选的那个就退回硅基流动 */
    fun removeCustomProvider(id: String) {
        val ids = (prefs.getString("custom.ids", "") ?: "").split('|').filter { it.isNotBlank() && it != id }
        prefs.edit().putString("custom.ids", ids.joinToString("|"))
            .remove("custom.$id.name").remove("p.$id.base").remove("p.$id.model").remove("p.$id.tmodel").remove("p.$id.ok")
            .apply()
        keys.edit().remove("k.$id").apply()
        _customProviders.value = _customProviders.value.filter { it.id != id }
        if (_config.value.provider.id == id) selectProvider(AiProviders.SILICONFLOW)
    }

    fun setDetail(v: String) { prefs.edit().putString("detail", v).apply(); _config.value = _config.value.copy(detail = v) }
    fun setCustomPrompt(v: String) { prefs.edit().putString("custom", v).apply(); _config.value = _config.value.copy(customPrompt = v) }

    fun setConnected(ok: Boolean) {
        val id = _config.value.provider.id
        prefs.edit().putBoolean("p.$id.ok", ok).apply()
        _config.value = _config.value.copy(connected = ok)
    }

    // ── API Key（加密） ──
    fun saveKey(key: String) {
        val id = _config.value.provider.id
        val k = key.trim()
        if (k.isEmpty()) keys.edit().remove("k.$id").apply()
        else keys.edit().putString("k.$id", KeyCrypto.encrypt(k)).apply()
        prefs.edit().putBoolean("p.$id.ok", false).apply()
        _config.value = configFor(_config.value.provider)
    }

    /** 读出明文 Key；解不开（换机、密钥被系统清掉）时当作没有 Key */
    fun key(providerId: String = _config.value.provider.id): String =
        keys.getString("k.$providerId", null)?.let { runCatching { KeyCrypto.decrypt(it) }.getOrNull() } ?: ""

    // ── 阅读助手面板的选项 ──
    /** 译成：auto 或语言代码 */
    var targetLang: String
        get() = prefs.getString("target", "auto") ?: "auto"
        set(v) { prefs.edit().putString("target", v).apply() }

    /** 翻译 / 查词页的 AI 引擎：cloud / hunyuan / local / general（见 TrEngine；老版本的值在 migrateEngines 里换算） */
    var engine: String
        get() = prefs.getString("engine", "general") ?: "general"
        set(v) { prefs.edit().putString("engine", v).apply() }

    /** 双语对照自己的 AI 引擎，和翻译页分开记（C2）。 */
    var bilingualEngine: String
        get() = prefs.getString("bilingual.engine", "general") ?: "general"
        set(v) { prefs.edit().putString("bilingual.engine", v).apply() }

    /** 双语对照自己的目标语言；auto 时按段落自动判断（外文译中文、中文译英文）。 */
    var bilingualTargetLang: String
        get() = prefs.getString("bilingual.target", "auto") ?: "auto"
        set(v) { prefs.edit().putString("bilingual.target", v).apply() }

    /** 自动翻译下一页允许的网络：off / wifi / any（用户主动选择，默认关闭）。 */
    var bilingualPrefetch: String
        get() = prefs.getString("bilingual.prefetch", "off") ?: "off"
        set(v) { prefs.edit().putString("bilingual.prefetch", v).apply() }

    /** 译文外观，只影响双语译文，不影响原书正文。 */
    var bilingualFontScale: Float
        get() = prefs.getFloat("bilingual.font_scale", 0.90f)
        set(v) { prefs.edit().putFloat("bilingual.font_scale", v.coerceIn(0.80f, 1.05f)).apply() }

    var bilingualOpacity: Float
        get() = prefs.getFloat("bilingual.opacity", 0.72f)
        set(v) { prefs.edit().putFloat("bilingual.opacity", v.coerceIn(0.60f, 1f)).apply() }

    /** inherit / serif / sans-serif */
    var bilingualFontFamily: String
        get() = prefs.getString("bilingual.font_family", "inherit") ?: "inherit"
        set(v) {
            val family = v.takeIf { it in setOf("inherit", "serif", "sans-serif") } ?: "inherit"
            prefs.edit().putString("bilingual.font_family", family).apply()
        }

    var bilingualLineHeight: Float
        get() = prefs.getFloat("bilingual.line_height", 1.5f)
        set(v) { prefs.edit().putFloat("bilingual.line_height", v.coerceIn(1.4f, 1.7f)).apply() }

    /** auto / warm / blue / sage / clay / plum */
    var bilingualColor: String
        get() = prefs.getString("bilingual.color", "auto") ?: "auto"
        set(v) {
            val color = v.takeIf { it in setOf("auto", "warm", "blue", "sage", "clay", "plum") } ?: "auto"
            prefs.edit().putString("bilingual.color", color).apply()
        }

    /**
     * D6～D7：翻译单元——段（paragraph，默认，即发布版本一直在用的行为）或句（sentence，
     * 研究中的新排版）。默认必须是 paragraph，保证这个开关不存在时，所有既有用户的体验
     * 和发布版本完全一致。
     */
    var bilingualUnitMode: String
        get() = prefs.getString("bilingual.unit_mode", "paragraph") ?: "paragraph"
        set(v) {
            val mode = v.takeIf { it in setOf("paragraph", "sentence") } ?: "paragraph"
            prefs.edit().putString("bilingual.unit_mode", mode).apply()
        }

    /**
     * 句级译文的外观，和上面的段级外观（bilingualFontScale 等）是完全独立的一套，不共用同一份
     * 配置——这是设计原则第 3 条「段级和句级是两套完全独立的显示通道」在设置层的落地。
     */
    var bilingualSentenceFontScale: Float
        get() = prefs.getFloat("bilingual.sentence_font_scale", 0.90f)
        set(v) { prefs.edit().putFloat("bilingual.sentence_font_scale", v.coerceIn(0.80f, 1.05f)).apply() }

    var bilingualSentenceOpacity: Float
        get() = prefs.getFloat("bilingual.sentence_opacity", 0.72f)
        set(v) { prefs.edit().putFloat("bilingual.sentence_opacity", v.coerceIn(0.60f, 1f)).apply() }

    /** inherit / serif / sans-serif */
    var bilingualSentenceFontFamily: String
        get() = prefs.getString("bilingual.sentence_font_family", "inherit") ?: "inherit"
        set(v) {
            val family = v.takeIf { it in setOf("inherit", "serif", "sans-serif") } ?: "inherit"
            prefs.edit().putString("bilingual.sentence_font_family", family).apply()
        }

    var bilingualSentenceLineHeight: Float
        get() = prefs.getFloat("bilingual.sentence_line_height", 1.5f)
        set(v) { prefs.edit().putFloat("bilingual.sentence_line_height", v.coerceIn(1.4f, 1.7f)).apply() }

    /** auto / warm / blue / sage / clay / plum */
    var bilingualSentenceColor: String
        get() = prefs.getString("bilingual.sentence_color", "auto") ?: "auto"
        set(v) {
            val color = v.takeIf { it in setOf("auto", "warm", "blue", "sage", "clay", "plum") } ?: "auto"
            prefs.edit().putString("bilingual.sentence_color", color).apply()
        }

    /** 解读页的 AI 引擎：cloud（在线 AI）/ local（离线 AI），和 AI 读书各记各的 */
    var explainSource: String
        get() = prefs.getString("src.explain", "cloud") ?: "cloud"
        set(v) { prefs.edit().putString("src.explain", v).apply() }

    /** AI 读书（问这本书、本章要点、前情提要、人物关系）的 AI 引擎：cloud / local */
    var bookSource: String
        get() = prefs.getString("src.book", "cloud") ?: "cloud"
        set(v) { prefs.edit().putString("src.book", v).apply() }

    /** 全屏 AI 助手和 AI 读书内的通用聊天共用这个引擎选择。 */
    var generalSource: String
        get() = prefs.getString("src.general_chat", "cloud") ?: "cloud"
        set(v) { prefs.edit().putString("src.general_chat", v).apply() }

    /** 在线翻译先用哪一家：microsoft（默认，国内一般不用代理）/ google（要能访问 Google） */
    var onlineService: String
        get() = prefs.getString("online.service", "microsoft") ?: "microsoft"
        set(v) { prefs.edit().putString("online.service", v).apply() }

    // ── 混元翻译（离线，第 3 轮第 7 项）──
    /** 允许用移动数据下载离线模型（默认只在 Wi-Fi 下载） */
    var offlineAllowMetered: Boolean
        get() = prefs.getBoolean("offline.metered", false)
        set(v) { prefs.edit().putBoolean("offline.metered", v).apply() }

    /** 混元翻译选用的版本 id（见 OfflineModels）：页面上选「混元翻译」时用它 */
    var offlineModelId: String?
        get() = prefs.getString("offline.model", null)
        set(v) { prefs.edit().putString("offline.model", v).apply() }

    // ── 本机 AI（离线 AI，第 3 轮第 8 项）──
    /** 离线 AI 选用的本机模型 id（见 LocalModels）；改了以后刷新「能不能用」 */
    var localModelId: String?
        get() = prefs.getString("local.model", null)
        set(v) { prefs.edit().putString("local.model", v).apply(); _config.value = configFor(_config.value.provider) }

    /** 已经下载 / 导入好、校验过的本机模型（由本机模型管理器维护） */
    fun localReadyIds(): Set<String> = (prefs.getString("local.ready", "") ?: "").split('|').filter { it.isNotBlank() }.toSet()

    fun setLocalReady(id: String, ready: Boolean) {
        val cur = localReadyIds()
        val next = if (ready) cur + id else cur - id
        if (next == cur) return
        prefs.edit().putString("local.ready", next.sorted().joinToString("|")).apply()
        _config.value = configFor(_config.value.provider)
    }

    /** 允许用移动数据下载本机模型（默认只在 Wi-Fi 下载；模型有 2～4 GB） */
    var localAllowMetered: Boolean
        get() = prefs.getBoolean("local.metered", false)
        set(v) { prefs.edit().putBoolean("local.metered", v).apply() }

    /** 显卡算不了（之前试过失败）：之后直接用处理器，不再每次先试显卡；设置里可以「再试显卡」 */
    var localGpuBroken: Boolean
        get() = prefs.getBoolean("local.gpu_broken", false)
        set(v) { prefs.edit().putBoolean("local.gpu_broken", v).apply() }

    /** Gemma 的计算方式：默认处理器（稳定），在设置里可主动选择显卡（高速）。 */
    var localComputeMode: com.booknext.app.localai.LocalComputeMode
        get() = com.booknext.app.localai.LocalComputeMode.of(prefs.getString("local.compute", null))
        set(v) { prefs.edit().putString("local.compute", v.key).apply() }

    /** Qwen3.5 的上下文大小：默认标准 4096，在设置里可主动切换到大上下文 8192（A0 第②步摸底新增）。 */
    var qwenContextMode: com.booknext.app.localai.QwenContextMode
        get() = com.booknext.app.localai.QwenContextMode.of(prefs.getString("local.qwen_ctx", null))
        set(v) {
            prefs.edit().putString("local.qwen_ctx", v.key).apply()
            _config.value = configFor(_config.value.provider)
        }

    /** 「用其他应用」里固定到前面的 App（组件名） */
    var pinnedApps: List<String>
        get() = (prefs.getString("pinned", "") ?: "").split('|').filter { it.isNotBlank() }
        set(v) { prefs.edit().putString("pinned", v.distinct().joinToString("|")).apply() }

    /** 解读面板里的「简要 / 详细」：没选过时按旧的「解读详细程度」推一个 */
    var explainDepth: String
        get() = prefs.getString("depth", null)
            ?: if (prefs.getString("detail", "medium") == "detailed") "detailed" else "brief"
        set(v) { prefs.edit().putString("depth", v).apply() }

    // ── A3：每本书的 AI 策略（只管 AI 读书 / 解读，范围见 BookAiPolicy 注释）──
    /** 按书的键做 SHA-1 哈希存键名，和 AiChatStore 存对话记录的方式一致，不需要新建数据库表 */
    private fun bookPolicyPrefKey(bookKey: String): String =
        "book_policy." + MessageDigest.getInstance("SHA-1").digest(bookKey.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    fun bookPolicy(bookKey: String): BookAiPolicy =
        if (bookKey.isBlank()) BookAiPolicy.FOLLOW_GLOBAL else BookAiPolicy.of(prefs.getString(bookPolicyPrefKey(bookKey), null))

    fun setBookPolicy(bookKey: String, policy: BookAiPolicy) {
        if (bookKey.isBlank()) return
        prefs.edit().putString(bookPolicyPrefKey(bookKey), policy.key).apply()
    }

    fun spoilerGuardEnabled(): Boolean = prefs.getBoolean("spoiler_guard", true)

    companion object {
        const val PREFS = "ai_assistant"
        const val KEY_PREFS = "ai_keys"
    }
}

/**
 * 本地存的文本框：null 或空白都当成「没填过」，回退到服务默认值。
 * 之前只把 null 当成没填过，模型被存成空串后名字会一直空白，连接测试却还能通过。
 */
object AiStoredText {
    fun orDefault(stored: String?, fallback: String): String =
        stored?.takeUnless { it.isBlank() } ?: fallback
}

/** Android Keystore 里的 AES-GCM 密钥：只在这台手机上能解开 */
object KeyCrypto {
    private const val ALIAS = "booknext_ai_keys"
    private const val TRANSFORM = "AES/GCM/NoPadding"

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = c.iv
        val out = c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(out, Base64.NO_WRAP)
    }

    fun decrypt(stored: String): String {
        val (ivB, dataB) = stored.split(':', limit = 2).let { it[0] to it[1] }
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, Base64.decode(ivB, Base64.NO_WRAP)))
        return String(c.doFinal(Base64.decode(dataB, Base64.NO_WRAP)), Charsets.UTF_8)
    }
}
