package com.lingshou.ai.core

fun waitConditionChecks(case: (String, () -> Unit) -> Unit) {
    val c = RunConfig("test.app", aiEnabled = true, rulesText = "等待下一关出现后点击", settleMs = 3_000, ruleWaitTimeoutMs = 60_000)
    val loading = Observation("test.app", "p", "loading", listOf("加载中"), emptyList())
    val ready = Observation("test.app", "p", "ready", listOf("关卡完成"), listOf(Target("next", "", "下一关")))
    fun engine() = ExplorerEngine(SessionState(c, "wait-cond", 0, 0, 1))
    fun waitFor(at: Long, cond: WaitCondition?, waitMs: Long = 20_000, content: String = "loading", kind: ActionKind = ActionKind.WAIT) =
        RuleEvaluation(RuleDecision(1, kind, confidence = 1.0, waitMs = waitMs, waitFor = cond), "p", content, at, at)

    case("wait conditions validate exact labels and label-free kinds") {
        check(WaitCondition(WaitConditionKind.APPEAR, "下一关").valid && !WaitCondition(WaitConditionKind.APPEAR, " ").valid)
        check(WaitCondition(WaitConditionKind.STABLE).valid && !WaitCondition(WaitConditionKind.PAGE_CHANGE, "x").valid)
        check(!WaitCondition(WaitConditionKind.ENABLED, "x".repeat(81)).valid)
    }
    case("APPEAR ends the wait early on exact label without producing input") {
        val e = engine()
        val w = e.next(loading, 0, ruleEvaluation = waitFor(0, WaitCondition(WaitConditionKind.APPEAR, "下一关")))
        check(w.kind == ActionKind.WAIT && w.reason == "RULE_WAIT_CONDITION")
        check(e.next(loading, 2_000).reason == "RULE_WAIT_CONDITION")
        check(e.next(loading.copy(contentId = "near", labels = listOf("下一关卡")), 4_000).reason == "RULE_WAIT_CONDITION") // 不做子串匹配
        val met = e.next(ready, 6_000)
        check(met.kind == ActionKind.WAIT && met.reason == "RULE_AWAIT_MODEL" && e.state.attempts == 0L)
        check(e.recentFacts().last() == "t=6s:WAIT#1=CONDITION_MET")
        // 条件满足前采集的旧响应不能被复用。
        val stale = RuleEvaluation(RuleDecision(1, ActionKind.CLICK, "next", confidence = 1.0), "p", "ready", 5_999, 6_000)
        check(e.next(ready, 6_100, ruleEvaluation = stale).reason == "RULE_STALE_DECISION")
        val fresh = RuleEvaluation(RuleDecision(1, ActionKind.CLICK, "next", confidence = 1.0), "p", "ready", 6_200, 6_300)
        check(e.next(ready, 6_400, ruleEvaluation = fresh).kind == ActionKind.CLICK)
    }
    case("condition wait gives up at its own maximum and records a timeout fact") {
        val e = engine()
        e.next(loading, 0, ruleEvaluation = waitFor(0, WaitCondition(WaitConditionKind.APPEAR, "下一关"), waitMs = 5_000))
        check(e.next(loading, 4_999).reason == "RULE_WAIT_CONDITION")
        check(e.next(loading, 5_000).reason == "RULE_AWAIT_MODEL")
        check(e.recentFacts().last() == "t=5s:WAIT#1=CONDITION_TIMEOUT")
    }
    case("DISAPPEAR, ENABLED, PAGE_CHANGE and CONTENT_CHANGE are judged on fresh observations") {
        val start = Observation("test.app", "p", "c", listOf("加载中"), listOf(Target("next", "", "下一关", enabled = false)))
        fun met(cond: WaitCondition, o: Observation) = WaitConditions.satisfied(cond, o, "p", "c", 0, 0, 100, 3_000)
        check(!met(WaitCondition(WaitConditionKind.DISAPPEAR, "加载中"), start) && met(WaitCondition(WaitConditionKind.DISAPPEAR, "加载中"), ready))
        check(!met(WaitCondition(WaitConditionKind.ENABLED, "下一关"), start) && met(WaitCondition(WaitConditionKind.ENABLED, "下一关"), ready))
        check(!met(WaitCondition(WaitConditionKind.ENABLED, "下一关"), ready.copy(targets = listOf(Target("next", "", "下一关", sensitive = true)))))
        check(!met(WaitCondition(WaitConditionKind.PAGE_CHANGE), start) && met(WaitCondition(WaitConditionKind.PAGE_CHANGE), start.copy(pageId = "q")))
        check(!met(WaitCondition(WaitConditionKind.CONTENT_CHANGE), start) && met(WaitCondition(WaitConditionKind.CONTENT_CHANGE), ready))
    }
    case("STABLE requires unchanged content for settleMs after the wait began") {
        val e = engine()
        e.next(loading, 0, ruleEvaluation = waitFor(0, WaitCondition(WaitConditionKind.STABLE)))
        check(e.next(loading.copy(contentId = "anim1"), 1_000).reason == "RULE_WAIT_CONDITION")
        check(e.next(loading.copy(contentId = "anim2"), 2_000).reason == "RULE_WAIT_CONDITION")
        check(e.next(loading.copy(contentId = "anim2"), 4_999).reason == "RULE_WAIT_CONDITION")
        check(e.next(loading.copy(contentId = "anim2"), 5_000).reason == "RULE_AWAIT_MODEL")
    }
    case("invalid conditions are rejected and unsafe scenes still block during a condition wait") {
        val e = engine()
        check(e.next(loading, 0, ruleEvaluation = waitFor(0, WaitCondition(WaitConditionKind.APPEAR, ""))).reason == "RULE_INVALID_DECISION")
        check(e.next(loading, 10, ruleEvaluation = waitFor(10, WaitCondition(WaitConditionKind.STABLE), waitMs = 0)).reason == "RULE_INVALID_DECISION")
        check(e.next(loading, 20, ruleEvaluation = waitFor(20, WaitCondition(WaitConditionKind.STABLE), kind = ActionKind.CLICK)).reason == "RULE_INVALID_DECISION")
        check(e.next(loading, 30, ruleEvaluation = waitFor(30, WaitCondition(WaitConditionKind.APPEAR, "下一关"))).reason == "RULE_WAIT_CONDITION")
        val risky = Observation("test.app", "p", "ad", listOf("观看广告领取奖励", "下一关"), emptyList())
        check(GamePolicy.scene(risky) != GamePolicy.Scene.NORMAL)
        check(e.next(risky, 1_000).reason == "RULE_UNSAFE_SCENE")
        e.setPaused(true, 2_000); e.setPaused(false, 2_001)
        check(e.next(ready, 2_002).reason == "RULE_AWAIT_MODEL" && e.recentFacts().isEmpty())
    }
    case("time spent awaiting the model does not count toward the rule wait timeout") {
        val e = engine()
        // 70 秒都在等模型回复（含请求间隔、退避），不应触发 60 秒等待超时。
        for (t in 0L..70_000L step 2_000) check(e.next(loading, t).reason == "RULE_AWAIT_MODEL") { "t=$t" }
        // 模型明确要求等待（无匹配）后才开始计时。
        val w = RuleEvaluation(RuleDecision(0, ActionKind.WAIT, confidence = 1.0, waitMs = 60_000), "p", "loading", 70_000, 70_000)
        check(e.next(loading, 70_000, ruleEvaluation = w).reason == "RULE_NO_MATCH")
        check(e.next(loading, 100_000).reason == "RULE_WAIT_DURATION")
        check(e.next(loading, 130_001).reason == "RULE_WAIT_TIMEOUT")
    }
}
