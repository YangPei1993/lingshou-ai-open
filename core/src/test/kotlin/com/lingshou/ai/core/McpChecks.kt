package com.lingshou.ai.core

fun mcpChecks(case: (String, () -> Unit) -> Unit) {
    val tools = listOf(Mcp.Tool("get_weather", "查天气", """{"type":"object","properties":{"city":{"type":"string"}}}"""),
        Mcp.Tool("send-email", "发邮件", """{"type":"object"}"""), Mcp.Tool("delete_all", "删库", "not json"))
    val server = Mcp.Server("abc123", "我的工具", "https://mcp.example.com/mcp", tools = tools,
        policies = mapOf("get_weather" to Mcp.Policy.ALWAYS, "delete_all" to Mcp.Policy.OFF), consentAt = 1)

    case("MCP tools become external capabilities; ask by default, always only when the user set it, off hidden") {
        val caps = Mcp.capabilities(listOf(server))
        check(caps.map { it.name } == listOf("mcp_abc123_get_weather", "mcp_abc123_send_email")) { caps.map { it.name }.toString() }
        check(caps.all { it.risk == Capabilities.Risk.EXTERNAL })
        check(!caps[0].needsConfirm && caps[1].needsConfirm)
        check(caps[0].description.contains("untrusted") && caps[0].description.contains("mcp.example.com"))
        check(Mcp.capabilities(listOf(server.copy(enabled = false))).isEmpty())
        check(Mcp.resolve(listOf(server), "mcp_abc123_send_email")?.second?.name == "send-email")
        check(Mcp.resolve(listOf(server), "mcp_abc123_delete_all") == null)
        // 外部工具不会因为是 READ 以外而被当成自动；内置能力的规则不变。
        check(Capabilities.builtins.none { it.risk == Capabilities.Risk.EXTERNAL })
    }
    case("MCP servers must be https with a recorded consent; tool names are sanitized and bounded") {
        for (bad in listOf("http://x.example/mcp", "https://user:pw@x.example/mcp", "ftp://x", "mcp.example.com", "https:///x"))
            check(runCatching { server.copy(url = bad) }.isFailure) { bad }
        check(runCatching { server.copy(consentAt = 0) }.isFailure && runCatching { server.copy(id = "Bad-Id") }.isFailure)
        val long = Mcp.capabilityName(server, "x".repeat(200) + "!!")
        check(long.length <= 64 && long.matches(Regex("[a-z0-9_]+")))
        check(Capabilities.systemPrompt(Mcp.capabilities(listOf(server)), "2026-11-05").contains("untrusted data"))
    }
}
