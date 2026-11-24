package com.lingshou.ai.core

fun usabilityChecks(case: (String, () -> Unit) -> Unit) {
    case("model presets are valid HTTPS chat/completions configs and match by endpoint") {
        check(ModelPresets.all.map { it.id }.toSet().size == ModelPresets.all.size)
        ModelPresets.all.forEach { p -> RunConfig("test.app", aiEnabled = true, aiEndpoint = p.endpoint, aiModel = p.model) }
        check(ModelPresets.match("https://api.deepseek.com/chat/completions/")?.supportsImages == false)
        check(ModelPresets.match("https://example.com/v1/chat/completions") == null)
    }
    case("parameter profiles produce valid configs and keep target, rules and allowlist") {
        val c = RunConfig("test.app", aiEnabled = true, rulesText = "点击“下一关”", allowLabels = setOf("下一关"), visionGesturesEnabled = true, durationMinutes = 30)
        for (p in ParameterProfile.values()) {
            val applied = p.apply(c)
            check(applied.targetPackage == c.targetPackage && applied.rulesText == c.rulesText && applied.allowLabels == c.allowLabels)
            check(applied.aiEnabled && applied.visionGesturesEnabled && applied.durationMinutes == 30 && applied.aiEndpoint == c.aiEndpoint)
            check(ParameterProfile.detect(applied) == p)
        }
        check(ParameterProfile.STRICT.apply(c).visionConfidenceMin >= c.visionConfidenceMin)
        check(ParameterProfile.detect(c.copy(tickMs = 2_500)) == null)
    }
    case("default and every profile's request quota covers the whole duration at its minimum interval") {
        check(RunConfig("test.app").aiMaxRequests == RequestQuota.forDuration(120, 15_000))
        check(RequestQuota.forDuration(120, 15_000) == 481 && RequestQuota.forDuration(0, 15_000) == 0)
        check(RequestQuota.forDuration(1440, 5_000) == RequestQuota.MAX)
        for (minutes in listOf(1, 30, 120, 240, 1440)) for (p in ParameterProfile.values()) {
            val c = p.apply(RunConfig("test.app", aiEnabled = true, durationMinutes = minutes))
            val covered = c.aiMaxRequests.toLong() * c.aiMinIntervalMs >= minutes * 60_000L || c.aiMaxRequests == RequestQuota.MAX
            check(covered) { "$p @ $minutes min: ${c.aiMaxRequests} × ${c.aiMinIntervalMs} ms" }
            check(ParameterProfile.estimatedRequests(minutes, c.aiMinIntervalMs, c.aiMaxRequests) == c.aiMaxRequests)
        }
    }
    case("request estimate is bounded by duration/interval and quota") {
        check(ParameterProfile.estimatedRequests(120, 15_000, 120) == 120)
        check(ParameterProfile.estimatedRequests(120, 15_000, 10_000) == 481)
        check(ParameterProfile.estimatedRequests(10, 30_000, 120) == 21)
        check(ParameterProfile.estimatedRequests(10, 30_000, 0) == 0)
    }
    case("rule hints extract quoted labels and flag risky words") {
        val rules = "同时有“开始游戏”和“查看详情”时点击“开始游戏”\n出现\"下一关\"时点击「下一关」\n不要点击“领取奖励”"
        val hints = RuleHints.quotedLabels(rules)
        check(hints.map { it.label } == listOf("开始游戏", "查看详情", "下一关", "领取奖励"))
        check(hints.single { it.risky }.label == "领取奖励")
        check(RuleHints.missingFrom(listOf("开始游戏", " 下一关 "), hints).map { it.label } == listOf("查看详情", "领取奖励"))
        check(RuleHints.quotedLabels("没有引号的规则").isEmpty())
    }
    case("timeline is bounded, merges repeated waits and keeps no text") {
        val t = Timeline(capacity = 3)
        t.add(TimelineEntry(0, "decision", "RULE_AWAIT_MODEL"))
        t.add(TimelineEntry(2000, "decision", "RULE_AWAIT_MODEL"))
        check(t.snapshot().size == 1)
        t.add(TimelineEntry(4000, "action", "RULE_DECISION_2", "CLICK", Timeline.ruleOf("RULE_DECISION_2"), true))
        t.add(TimelineEntry(4100, "action", "RULE_DECISION_2", "CLICK", 2, true)) // 每次派发都保留
        t.add(TimelineEntry(6000, "vision", "AI_HTTP_RATE_LIMITED"))
        val s = t.snapshot()
        check(s.size == 3 && s.first().elapsedMs == 4000L && s.first().rule == 2 && s.last().code == "AI_HTTP_RATE_LIMITED")
    }
}
