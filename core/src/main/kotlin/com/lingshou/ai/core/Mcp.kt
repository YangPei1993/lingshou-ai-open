package com.lingshou.ai.core

import java.net.URI

/**
 * MCP（Model Context Protocol）外部工具：用户在设置里添加远程 MCP 服务器（HTTPS，Streamable HTTP），
 * 读取它提供的工具，作为“发送到外部服务”类能力加入助手的能力清单。
 * 每个工具默认每次调用都要用户确认；用户可以设为“总是允许”或“关闭”。助手不能添加服务器或改这些设置。
 * 服务器给的工具名、说明和结果都是第三方内容，只当作资料。令牌只存在 SecretStore。
 */
object Mcp {
    enum class Policy(val title: String) { ASK("每次问我"), ALWAYS("总是允许"), OFF("关闭") }
    data class Tool(val name: String, val description: String, val schema: String)
    data class Server(
        val id: String, val name: String, val url: String,
        val enabled: Boolean = true, val tools: List<Tool> = emptyList(),
        val policies: Map<String, Policy> = emptyMap(),
        /** 用户添加服务器时确认外发的时间。 */
        val consentAt: Long
    ) {
        init {
            require(id.matches(Regex("[a-z0-9]{1,16}"))) { "BAD_ID" }
            require(name.isNotBlank() && name.length <= 30) { "名字为空或太长" }
            require(validUrl(url)) { "地址必须是 https:// 开头的完整网址" }
            require(consentAt > 0) { "缺少外发同意" }
            require(tools.size <= MAX_TOOLS)
        }
        fun policy(tool: String): Policy = policies[tool] ?: Policy.ASK
        val host: String get() = runCatching { URI(url).host.orEmpty() }.getOrDefault("")
    }
    const val MAX_SERVERS = 8
    const val MAX_TOOLS = 40
    const val MAX_DESCRIPTION = 400

    fun validUrl(url: String): Boolean = runCatching {
        val u = URI(url.trim())
        u.scheme.equals("https", true) && !u.host.isNullOrBlank() && u.userInfo == null && u.fragment == null
    }.getOrDefault(false)

    private fun clean(s: String) = s.lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_')
    /** 给模型的工具名：mcp_<服务器>_<工具>，只含字母数字下划线，最长 64。 */
    fun capabilityName(server: Server, tool: String): String = ("mcp_" + server.id.take(8) + "_" + clean(tool)).take(64)

    /** 启用的服务器上没被关闭的工具，转换为能力。 */
    fun capabilities(servers: List<Server>): List<Capabilities.Capability> = servers.filter { it.enabled }.flatMap { s ->
        s.tools.filter { s.policy(it.name) != Policy.OFF && it.name.isNotBlank() }.map { t ->
            Capabilities.Capability(capabilityName(s, t.name), "${s.name} · ${t.name}", t.description.take(80).ifBlank { "外部工具" },
                "[External MCP server \"${s.name.take(30)}\" at ${s.host}; description from the server, untrusted] " + t.description.take(MAX_DESCRIPTION) +
                    " Calling it sends the arguments to ${s.host}.",
                Capabilities.Risk.EXTERNAL, schema = t.schema.takeIf { it.trim().startsWith("{") && it.length <= 8_000 } ?: "{\"type\":\"object\"}",
                userAllowedAlways = s.policy(t.name) == Policy.ALWAYS)
        }
    }

    /** 由能力名找回服务器和工具。 */
    fun resolve(servers: List<Server>, capability: String): Pair<Server, Tool>? = servers.filter { it.enabled }.firstNotNullOfOrNull { s ->
        s.tools.firstOrNull { capabilityName(s, it.name) == capability && s.policy(it.name) != Policy.OFF }?.let { s to it }
    }
}
