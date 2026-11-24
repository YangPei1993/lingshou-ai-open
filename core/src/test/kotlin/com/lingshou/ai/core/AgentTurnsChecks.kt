package com.lingshou.ai.core

fun agentTurnsChecks(case: (String, () -> Unit) -> Unit) {
    case("thinking strength is non-secret, defaults off and survives old and new checkpoints") {
        val base = RunConfig("test.app")
        check(base.aiThinking == ThinkingLevel.OFF && ThinkingLevel.parse("invalid") == ThinkingLevel.OFF)
        for (level in ThinkingLevel.entries) {
            val c = base.copy(aiThinking = level)
            val encoded = CheckpointCodec.encode(SessionState(c, "thinking", 0, 0, 1))
            check(CheckpointCodec.decode(encoded).config.aiThinking == level)
            check(CheckpointCodec.decode(encoded.lineSequence().filterNot { it.startsWith("aiThinking=") }.joinToString("\n")).config.aiThinking == ThinkingLevel.OFF)
        }
        check(ThinkingLevel.supported("https://api.deepseek.com/chat/completions", "deepseek-flash"))
        check(!ThinkingLevel.supported("https://api.deepseek.com.evil.example/chat/completions", "deepseek-flash"))
        check(!ThinkingLevel.supported("https://api.deepseek.com/anthropic/v1/messages", "deepseek-flash"))
    }
    case("agent tool reasoning is retained whole in bounded in-memory history") {
        val turns = AgentTurns(2)
        val reasoning = "仅用于合成测试。".repeat(300)
        turns.record("c1", "下一步", "tap", "{}", reasoning); turns.complete("ok")
        check(turns.history().single().reasoning == reasoning)
        turns.record("c2", "下一步", "tap", "{}", reasoning); turns.complete("ok")
        turns.record("c3", "下一步", "tap", "{}", reasoning)
        check(turns.size() == 2)
        var rejected = false
        try { turns.record("oversized", "", "tap", "{}", "x".repeat(128_001)) } catch (_: IllegalArgumentException) { rejected = true }
        check(rejected && turns.size() == 2)
        turns.clear(); check(turns.history().isEmpty())
    }
    case("agent turns pair each tool call with its result and stay bounded") {
        val t = AgentTurns(maxTurns = 3)
        t.record("c1", "先看列表", "tap", """{"ref":"e1"}""")
        check(t.pending?.callId == "c1" && t.history().isEmpty())
        t.complete("CHANGED")
        check(t.pending == null && t.history().single().result == "CHANGED")
        // 未补结果就又来一次调用：上一轮以“not executed”收尾，仍成对。
        t.record(null, "", "back", "{}"); t.record("", "", "scroll", "{}")
        check(t.history().last().result == "not executed" && t.pending?.callId?.startsWith("call_") == true)
        repeat(5) { t.complete("ok"); t.record("x$it", "x".repeat(2000), "tap", "{}") }
        check(t.size() == 3 && t.pending!!.thought.length == AgentTurns.MAX_THOUGHT)
        t.clear(); check(t.size() == 0 && t.pending == null)
    }
    case("agent mode requires a goal and survives checkpoints") {
        var rejected = false
        try { RunConfig("test.app", aiEnabled = true, agentMode = true) } catch (_: IllegalArgumentException) { rejected = true }
        check(rejected)
        val c = RunConfig("test.app", aiEnabled = true, rulesText = "整理设置页里所有开关的状态", agentMode = true, relaxedMode = true)
        check(CheckpointCodec.decode(CheckpointCodec.encode(SessionState(c, "a", 0, 0, 1))).config.agentMode)
    }
}
