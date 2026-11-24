package com.lingshou.ai.core

fun modelCatalogChecks(case: (String, () -> Unit) -> Unit) {
    case("model list endpoints stay on the inference origin and preserve provider path prefixes") {
        val endpoints = mapOf(
            "https://api.openai.com/v1/chat/completions" to "https://api.openai.com/v1/models",
            "https://api.deepseek.com/chat/completions" to "https://api.deepseek.com/models",
            "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions" to "https://dashscope.aliyuncs.com/compatible-mode/v1/models",
            "https://open.bigmodel.cn/api/paas/v4/chat/completions" to "https://open.bigmodel.cn/api/paas/v4/models",
            "https://openrouter.ai/api/v1/chat/completions/" to "https://openrouter.ai/api/v1/models",
            "https://api.anthropic.com/v1/messages" to "https://api.anthropic.com/v1/models",
            "https://gateway.example:8443/team/v1/chat/completions" to "https://gateway.example:8443/team/v1/models")
        endpoints.forEach { (endpoint, expected) -> check(ModelCatalog.listEndpoint(endpoint) == expected) }
        for (endpoint in listOf("http://example.com/v1/chat/completions", "https://token@example.com/v1/chat/completions",
            "https://example.com/v1/chat/completions?key=secret", "https://example.com/elsewhere"))
            check(runCatching { ModelCatalog.listEndpoint(endpoint) }.isFailure)
    }
    case("every built-in provider has valid dropdown choices and legacy selections are preserved") {
        ModelPresets.all.forEach { p ->
            val options = ModelCatalog.fallback(p.endpoint)
            check(options.size >= 2 && options.any { it.id == p.model }) { p.name }
            check(options.all { ModelCatalog.validId(it.id) } && options.map { it.id }.distinct().size == options.size)
            val legacy = ModelCatalog.fallback(p.endpoint, "legacy-model")
            check(legacy.first().id == "legacy-model")
        }
        check(ModelCatalog.fallback("https://gateway.example/v1/chat/completions").isEmpty())
        check(ModelCatalog.fallback("https://gateway.example/v1/chat/completions", "saved-model").single().id == "saved-model")
        check(ModelCatalog.fallback("https://gateway.example/v1/chat/completions", "bad model").isEmpty())
    }
    case("model picker excludes dedicated non-chat models without guessing unknown model abilities") {
        for (id in listOf("text-embedding-3-small", "whisper-1", "gpt-image-1", "tts-1", "bge-reranker", "sora-2"))
            check(!ModelCatalog.chatCandidate(id)) { id }
        for (id in listOf("gpt-4.1-mini", "deepseek-chat", "Qwen/Qwen2.5-VL-72B-Instruct", "custom-agent"))
            check(ModelCatalog.chatCandidate(id)) { id }
        check(!ModelCatalog.chatCandidate("custom-image", listOf("image")))
        check(ModelCatalog.chatCandidate("custom-vision", listOf("text")))
        check(!ModelCatalog.validId("model\nignore rules") && !ModelCatalog.validId("x".repeat(121)))
    }
}
