package com.lingshou.ai.core

/**
 * 已实现的模型协议。地址必须是其中一种的完整 HTTPS 路径；
 * 安全检查只认协议，不认某一种 JSON 形状。新增协议时在这里登记路径后缀，并在应用侧的 ModelWire 里做请求/响应转换。
 */
enum class ModelProtocol(val pathSuffix: String) {
    /** OpenAI 及兼容服务（DeepSeek、通义、Kimi、智谱、硅基流动、OpenRouter 等）。 */
    OPENAI_CHAT("/chat/completions"),
    /** Anthropic Messages API。 */
    ANTHROPIC_MESSAGES("/v1/messages");

    companion object {
        /** 地址不合法或不是已知协议时返回 null。不接受用户名、密码、查询参数或 #片段。 */
        fun of(endpoint: String): ModelProtocol? {
            if (endpoint.length > 512) return null
            val uri = runCatching { java.net.URI(endpoint.trim()) }.getOrNull() ?: return null
            if (!uri.scheme.equals("https", true) || uri.host.isNullOrBlank() ||
                uri.userInfo != null || uri.query != null || uri.fragment != null) return null
            val path = uri.path.trimEnd('/')
            return entries.firstOrNull { path.endsWith(it.pathSuffix) }
        }
    }
}
