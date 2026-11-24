package com.lingshou.ai.core

fun modelProtocolChecks(case: (String, () -> Unit) -> Unit) {
    case("model endpoint must be a known HTTPS protocol and may be Anthropic messages") {
        check(ModelProtocol.of("https://api.openai.com/v1/chat/completions") == ModelProtocol.OPENAI_CHAT)
        check(ModelProtocol.of("https://api.anthropic.com/v1/messages") == ModelProtocol.ANTHROPIC_MESSAGES)
        check(ModelProtocol.of("https://api.anthropic.com/v1/messages/") == ModelProtocol.ANTHROPIC_MESSAGES)
        RunConfig("test.app", aiEnabled = true, aiEndpoint = "https://api.anthropic.com/v1/messages", aiModel = "claude-sonnet-4-5")
        check(ModelProtocol.of("http://api.anthropic.com/v1/messages") == null)
        check(ModelProtocol.of("https://api.anthropic.com/v1/messages?key=abc") == null)
        check(ModelProtocol.of("https://user:pass@api.anthropic.com/v1/messages") == null)
        check(ModelProtocol.of("https://example.com/v1/complete") == null)
        check(ModelProtocol.of("https://example.com/v1/models/gemini:generateContent") == null)
        var rejected = false
        try { RunConfig("test.app", aiEndpoint = "https://example.com/v1/complete") } catch (_: IllegalArgumentException) { rejected = true }
        check(rejected)
    }
}
