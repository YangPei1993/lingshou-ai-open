package com.lingshou.ai

import com.lingshou.ai.core.ModelProtocol
import java.net.URI

/** 表单接受兼容接口的基础地址；运行配置始终保存完整请求地址。 */
internal object ModelEndpointInput {
    private const val ERROR = "服务地址须为有效 HTTPS 基础地址，或完整的 /chat/completions、/v1/messages 地址，不能包含用户名、密码、查询参数或 #片段"

    fun normalize(value: String): String {
        val input = value.trim()
        // 不将 URI 解析器的异常原文显示出来，避免回显误填在地址里的凭据。
        val uri = runCatching { URI(input) }.getOrNull()
        require(uri != null && uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() &&
            uri.userInfo == null && uri.query == null && uri.fragment == null &&
            (uri.port == -1 || uri.port in 1..65535)) { ERROR }
        val base = input.trimEnd('/')
        val known = ModelProtocol.entries.any { uri.path.trimEnd('/').endsWith(it.pathSuffix) }
        val endpoint = if (known) base else "$base/chat/completions"
        require(endpoint.length <= 512 && ModelProtocol.of(endpoint) != null) { "服务地址过长，补全后最多 512 个字符" }
        return endpoint
    }
}
