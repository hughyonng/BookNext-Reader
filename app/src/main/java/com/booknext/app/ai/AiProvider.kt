package com.booknext.app.ai

/**
 * AI 服务预设（设计文档第三节）。都用 OpenAI 兼容的 /chat/completions，开流式输出。
 * 地址和默认模型 2026-11-26 逐个对照各家官方文档核对（核对记录见 开发进度.md「第 3 轮 · 第二批」）：
 *  - 硅基流动：docs.siliconflow.cn「快速上手」，https://api.siliconflow.cn/v1；默认模型保留 Qwen/Qwen2.5-7B-Instruct（小模型免费），连接后可从列表换
 *  - DeepSeek：api-docs.deepseek.com，base_url https://api.deepseek.com；官方示例模型已改为 deepseek-flash（旧的 deepseek-chat 不再出现在文档里）
 *  - 智谱：docs.bigmodel.cn「OpenAI API 兼容」，https://open.bigmodel.cn/api/paas/v4；免费模型 glm-4.7-flash（文档「免费模型」栏目）
 *  - 阿里云百炼：help.aliyun.com「通过 OpenAI 接口调用」，https://dashscope.aliyuncs.com/compatible-mode/v1（官方推荐迁到业务空间专属域名，现有域名仍可用）；qwen-plus 仍在模型列表里
 *  - Kimi：platform.moonshot.cn「快速开始」，https://api.moonshot.cn/v1；示例模型 kimi-k3.1-pro
 *  - 豆包（火山方舟）：volcengine.com/docs/82379/1330626，https://ark.cn-beijing.volces.com/api/v3，「模型」填模型 ID（如 doubao-seed-2-1-pro-260915）或推理接入点 ID（ep-…）
 *  - Ollama：电脑上运行，http://<电脑局域网地址>:11434/v1，不需要 Key
 *  - 腾讯混元：TokenHub OpenAI 兼容接口，https://tokenhub.tencentmaas.com/v1；控制台 console.cloud.tencent.com/hunyuan/start 建 API Key
 *  - 阶跃星辰：platform.stepfun.com 开放平台，https://api.stepfun.com/v1（OpenAI 兼容）；控制台同一域名下建 Key
 *  - 小米 MiMo：mimo.mi.com/docs 开放平台，https://api.xiaomimimo.com/v1（OpenAI 兼容）；控制台 API Keys 页建 Key
 *  - 商汤日日新：platform.sensenova.cn（Token Plan），https://token.sensenova.cn/v1（OpenAI 兼容）；需中国大陆手机号注册
 * 以上四家均为 2026-12-02 新增，核对记录见《A项目测试日志索引-20261202.md》附带的在线 AI 测试清单。
 */
data class AiProvider(
    val id: String,
    val name: String,
    val baseUrl: String,
    val defaultModel: String,
    /** 去哪里获取 API Key */
    val keyUrl: String,
    val needsKey: Boolean = true,
    /** 「模型」一栏的名称（豆包叫「接入点」） */
    val modelLabel: String = "模型",
    val hint: String = "",
    /** 面板里三步配置时，常用的 4 个排在前面 */
    val common: Boolean = false,
    /** 知识库结构化抽取的单批章数上限 */
    val knowledgeBatchSize: Int = 2,
    /** 一个知识块包含的章节数；块内再按批次拆调用。 */
    val knowledgeBlockChapters: Int = 10,
    /** 知识库结构化抽取的输入字符预算 */
    val knowledgeInputCharLimit: Int = 12_000,
    /** 知识库结构化抽取并发；默认单路，只有明确验证过的模型才提高 */
    val knowledgeConcurrency: Int = 1,
    /** 每章结构化输出预算 */
    val knowledgeOutputTokensPerChapter: Int = 1_500,
    /** 该模型允许的 completion token 上限 */
    val knowledgeOutputTokenLimit: Int = 6_000,
    /** 请求“开启思考”时合并到请求体的 JSON */
    val thinkingEnabledBody: String = "",
    /** 请求“关闭思考/最低思考”时合并到请求体的 JSON */
    val thinkingDisabledBody: String = "",
    val defaultThinkingMode: AiThinkingMode = AiThinkingMode.ENABLED,
    val thinkingDisabledLabel: String = "关闭思考",
    val thinkingNote: String = "",
)

object AiProviders {
    val SILICONFLOW = AiProvider(
        "siliconflow", "硅基流动", "https://api.siliconflow.cn/v1", "Qwen/Qwen2.5-7B-Instruct",
        "https://cloud.siliconflow.cn/account/ak", hint = "注册送额度，Qwen2.5-7B 等小模型免费", common = true,
    )
    val DEEPSEEK = AiProvider(
        "deepseek", "DeepSeek", "https://api.deepseek.com", "deepseek-flash",
        "https://platform.deepseek.com/api_keys", hint = "按用量付费，价格低", common = true,
        knowledgeBatchSize = 4, knowledgeConcurrency = 2,
        knowledgeOutputTokensPerChapter = 1_200, knowledgeOutputTokenLimit = 6_000,
        thinkingEnabledBody = """{"thinking":{"type":"enabled"}}""",
        thinkingDisabledBody = """{"thinking":{"type":"disabled"}}""",
        defaultThinkingMode = AiThinkingMode.DISABLED,
        thinkingNote = "DeepSeek 支持完全关闭思考。",
    )
    val ZHIPU = AiProvider(
        "zhipu", "智谱 GLM", "https://open.bigmodel.cn/api/paas/v4", "glm-4.7-flash",
        "https://open.bigmodel.cn/usercenter/apikeys", hint = "glm-4.7-flash 免费", common = true,
    )
    val QWEN = AiProvider(
        "qwen", "阿里云千问", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus",
        "https://bailian.console.aliyun.com/?tab=model#/api-key", hint = "阿里云百炼，新用户有免费额度", common = true,
    )
    val KIMI = AiProvider(
        "kimi", "Kimi", "https://api.moonshot.cn/v1", "kimi-k3.1-pro",
        "https://platform.moonshot.cn/console/api-keys", hint = "月之暗面",
    )
    val DOUBAO = AiProvider(
        "doubao", "豆包", "https://ark.cn-beijing.volces.com/api/v3", "",
        "https://console.volcengine.com/ark/region:ark+cn-beijing/apiKey", modelLabel = "接入点",
        hint = "火山方舟：「接入点」填模型 ID（如 doubao-seed-2-1-pro-260915）或推理接入点 ID（ep- 开头）",
    )
    val OLLAMA = AiProvider(
        "ollama", "Ollama（电脑上的模型）", "http://192.168.1.2:11434/v1", "qwen2.5",
        "https://ollama.com/download", needsKey = false,
        hint = "把地址里的 192.168.1.2 换成电脑的局域网地址；电脑上要设置 OLLAMA_HOST=0.0.0.0",
    )
    val HUNYUAN = AiProvider(
        "hunyuan", "腾讯混元", "https://tokenhub.tencentmaas.com/v1", "hy4-flash",
        "https://console.cloud.tencent.com/hunyuan/start", hint = "腾讯云账号；按量付费，部分模型有免费额度",
        knowledgeBatchSize = 3, knowledgeConcurrency = 1,
        knowledgeOutputTokensPerChapter = 1_200, knowledgeOutputTokenLimit = 6_000,
        thinkingEnabledBody = """{"thinking":{"type":"enabled"}}""",
        thinkingDisabledBody = """{"thinking":{"type":"disabled"}}""",
        defaultThinkingMode = AiThinkingMode.DISABLED,
        thinkingNote = "Hy4 flash 默认开启深度思考，关闭后可避免推理耗尽输出额度。",
    )
    val STEPFUN = AiProvider(
        "stepfun", "阶跃星辰", "https://api.stepfun.com/v1", "step-3.5-flash",
        "https://platform.stepfun.com/", hint = "阶跃星辰开放平台",
        thinkingEnabledBody = """{"reasoning_effort":"high"}""",
        thinkingDisabledBody = """{"reasoning_effort":"low"}""",
        defaultThinkingMode = AiThinkingMode.ENABLED,
        thinkingDisabledLabel = "低思考（省 Token）",
        thinkingNote = "阶跃星辰最低只能使用 low，不支持完全关闭思考。",
    )
    val MIMO = AiProvider(
        "mimo", "小米 MiMo", "https://api.xiaomimimo.com/v1", "mimo-v2.6-flash",
        "https://mimo.mi.com/", hint = "小米 MiMo 开放平台",
        knowledgeBatchSize = 4, knowledgeInputCharLimit = 24_000, knowledgeConcurrency = 1,
        knowledgeOutputTokensPerChapter = 3_000, knowledgeOutputTokenLimit = 14_000,
        thinkingEnabledBody = """{"thinking":{"type":"enabled"}}""",
        thinkingDisabledBody = """{"thinking":{"type":"disabled"}}""",
        defaultThinkingMode = AiThinkingMode.ENABLED,
        thinkingNote = "小米 MiMo 支持完全关闭思考。",
    )
    val SENSENOVA = AiProvider(
        "sensenova", "商汤日日新", "https://token.sensenova.cn/v1", "sensenova-6.8-flash-lite",
        "https://platform.sensenova.cn/", hint = "商汤日日新开放平台（Token Plan）；注册需要中国大陆手机号",
    )
    val CUSTOM = AiProvider(
        "custom", "自定义服务", "", "",
        "", hint = "任何兼容 OpenAI 格式的接口：填地址（到 /v1 为止）、Key 和模型",
    )

    val ALL: List<AiProvider> = listOf(
        SILICONFLOW, DEEPSEEK, ZHIPU, QWEN, KIMI, DOUBAO, OLLAMA,
        HUNYUAN, STEPFUN, MIMO, SENSENOVA, CUSTOM,
    )

    fun byId(id: String?): AiProvider? = ALL.firstOrNull { it.id == id }
}
