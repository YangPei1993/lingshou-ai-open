package com.lingshou.ai.core

/** 非秘密的模型目录。服务端的目录只是数据，不改变任何权限或安全策略。 */
object ModelCatalog {
    data class Option(val id: String, val name: String = id, val images: Boolean? = null) {
        val title: String get() = if (name == id) id else "$name · $id"
    }

    const val MAX_MODELS = 2000
    private val identifier = Regex("[a-zA-Z0-9_.:/\\-]{1,120}")
    fun validId(id: String): Boolean = identifier.matches(id)

    /** 只从已校验的推理地址推导同源的目录地址，不接受服务端提供的任意下一页 URL。 */
    fun listEndpoint(endpoint: String): String {
        val protocol = requireNotNull(ModelProtocol.of(endpoint)) { "MODEL_LIST_INVALID_ENDPOINT" }
        val base = endpoint.trim().trimEnd('/')
        return when (protocol) {
            ModelProtocol.OPENAI_CHAT -> base.removeSuffix("/chat/completions") + "/models"
            ModelProtocol.ANTHROPIC_MESSAGES -> base.removeSuffix("/messages") + "/models"
        }
    }

    /** 未填 Key、离线或供应商不提供目录时的常用选项；不代表账号权限或当前服务可用性。 */
    fun fallback(endpoint: String, current: String = ""): List<Option> {
        val p = ModelPresets.match(endpoint)
        val common = when (p?.id) {
            "deepseek" -> listOf(Option("deepseek-chat", images = false), Option("deepseek-reasoner", images = false))
            "qwen" -> listOf(Option("qwen-vl-plus", images = true), Option("qwen-vl-max", images = true),
                Option("qwen-plus", images = false), Option("qwen-turbo", images = false), Option("qwen-max", images = false))
            "kimi" -> listOf(Option("moonshot-v1-8k-vision-preview", images = true), Option("moonshot-v1-8k", images = false),
                Option("moonshot-v1-32k", images = false), Option("moonshot-v1-128k", images = false))
            "zhipu" -> listOf(Option("glm-4v-flash", images = true), Option("glm-4-plus", images = false), Option("glm-4-flash", images = false))
            "siliconflow" -> listOf(Option("Qwen/Qwen2.5-VL-72B-Instruct", images = true),
                Option("deepseek-ai/DeepSeek-V3", images = false), Option("deepseek-ai/DeepSeek-R1", images = false))
            "openrouter" -> listOf(Option("openai/gpt-4.1-mini", images = true), Option("openai/gpt-4.1", images = true))
            "openai" -> listOf(Option("gpt-4.1-mini", images = true), Option("gpt-4.1", images = true), Option("gpt-4o-mini", images = true))
            "anthropic" -> listOf(Option("claude-sonnet-4-5", images = true), Option("claude-haiku-4-5", images = true))
            else -> emptyList()
        }
        // 兼容旧配置与自定义服务：保留已保存的选择，但不要求用户重新抄写模型名。
        return if (validId(current) && common.none { it.id == current }) listOf(Option(current)) + common else common
    }

    /** 过滤明确属于嵌入、重排、图像生成或音频专用的模型；未知模型保持可选，避免猜测能力。 */
    fun chatCandidate(id: String, outputModalities: List<String> = emptyList()): Boolean {
        if (!validId(id) || outputModalities.isNotEmpty() && "text" !in outputModalities) return false
        val s = id.lowercase()
        return listOf("embedding", "rerank", "whisper", "dall-e", "gpt-image", "stable-diffusion", "flux", "moderation",
            "tts-", "sora-", "-realtime", "-transcribe", "-audio").none { s.contains(it) }
    }
}
