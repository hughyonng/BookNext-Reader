package com.booknext.app.ai

/**
 * AI 服务预设（设计文档第三节）。都用 OpenAI 兼容的 /chat/completions，开流式输出。
 * 地址和默认模型按各家官方文档核对（2026-11）：
 *  - 硅基流动：docs.siliconflow.cn 快速开始，国内站 https://api.siliconflow.cn/v1
 *  - DeepSeek：api-docs.deepseek.com，base_url https://api.deepseek.com（/v1 同样可用），模型 deepseek-chat
 *  - 智谱：open.bigmodel.cn 文档，https://open.bigmodel.cn/api/paas/v4，免费模型 glm-4-flash
 *  - 阿里云百炼：OpenAI 兼容模式 https://dashscope.aliyuncs.com/compatible-mode/v1，qwen-plus
 *  - Kimi：platform.moonshot.cn，中国区 https://api.moonshot.cn/v1，moonshot-v1-8k
 *  - 豆包（火山方舟）：https://ark.cn-beijing.volces.com/api/v3，「模型」填推理接入点 ID（ep-…）或模型 ID
 *  - Ollama：电脑上运行，http://<电脑局域网地址>:11434/v1，不需要 Key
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
)

object AiProviders {
    val SILICONFLOW = AiProvider(
        "siliconflow", "硅基流动", "https://api.siliconflow.cn/v1", "Qwen/Qwen2.5-7B-Instruct",
        "https://cloud.siliconflow.cn/account/ak", hint = "注册送额度，Qwen2.5-7B 等小模型免费", common = true,
    )
    val DEEPSEEK = AiProvider(
        "deepseek", "DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat",
        "https://platform.deepseek.com/api_keys", hint = "按用量付费，价格低", common = true,
    )
    val ZHIPU = AiProvider(
        "zhipu", "智谱 GLM", "https://open.bigmodel.cn/api/paas/v4", "glm-4-flash",
        "https://open.bigmodel.cn/usercenter/apikeys", hint = "glm-4-flash 免费", common = true,
    )
    val QWEN = AiProvider(
        "qwen", "阿里云千问", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus",
        "https://bailian.console.aliyun.com/?tab=model#/api-key", hint = "阿里云百炼，新用户有免费额度", common = true,
    )
    val KIMI = AiProvider(
        "kimi", "Kimi", "https://api.moonshot.cn/v1", "moonshot-v1-8k",
        "https://platform.moonshot.cn/console/api-keys", hint = "月之暗面",
    )
    val DOUBAO = AiProvider(
        "doubao", "豆包", "https://ark.cn-beijing.volces.com/api/v3", "",
        "https://console.volcengine.com/ark/region:ark+cn-beijing/apiKey", modelLabel = "接入点",
        hint = "火山方舟：「接入点」填推理接入点 ID（ep- 开头）或模型 ID",
    )
    val OLLAMA = AiProvider(
        "ollama", "Ollama（电脑上的模型）", "http://192.168.1.2:11434/v1", "qwen2.5",
        "https://ollama.com/download", needsKey = false,
        hint = "把地址里的 192.168.1.2 换成电脑的局域网地址；电脑上要设置 OLLAMA_HOST=0.0.0.0",
    )
    val CUSTOM = AiProvider(
        "custom", "自定义服务", "", "",
        "", hint = "任何兼容 OpenAI 格式的接口：填地址（到 /v1 为止）、Key 和模型",
    )

    val ALL: List<AiProvider> = listOf(SILICONFLOW, DEEPSEEK, ZHIPU, QWEN, KIMI, DOUBAO, OLLAMA, CUSTOM)

    fun byId(id: String?): AiProvider? = ALL.firstOrNull { it.id == id }
}
