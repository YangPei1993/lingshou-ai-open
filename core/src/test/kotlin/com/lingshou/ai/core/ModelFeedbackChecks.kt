package com.lingshou.ai.core

fun modelFeedbackChecks(case: (String, () -> Unit) -> Unit) {
    val c = RunConfig("test.app", aiEnabled = true, rulesText = "点击开始游戏", aiMinIntervalMs = 15_000)
    val o = Observation("test.app", "p", "c", listOf("标题"), listOf(Target("start", "", "开始游戏")))
    fun eval(at: Long, kind: ActionKind = ActionKind.CLICK, key: String = "start", content: String = "c") =
        RuleEvaluation(RuleDecision(1, kind, key, confidence = 1.0), "p", content, at, at)

    case("model HTTP failures are classified; auth and request errors are not retryable") {
        check(!ModelErrorPolicy.forHttpStatus(401).retryable && !ModelErrorPolicy.forHttpStatus(403).retryable)
        check(ModelErrorPolicy.forHttpStatus(401).code == "AI_HTTP_AUTH_REJECTED")
        check(!ModelErrorPolicy.forHttpStatus(400).retryable && !ModelErrorPolicy.forHttpStatus(404).retryable)
        check(ModelErrorPolicy.forHttpStatus(429).retryable && ModelErrorPolicy.forHttpStatus(429).code == "AI_HTTP_RATE_LIMITED")
        check(ModelErrorPolicy.forHttpStatus(503).retryable && ModelErrorPolicy.forHttpStatus(503).kind == ModelFailureKind.SERVER_ERROR)
        check(!ModelErrorPolicy.KEY_MISSING.retryable)
    }
    case("Retry-After accepts bounded integer seconds only") {
        check(ModelErrorPolicy.retryAfterMs("30") == 30_000L)
        check(ModelErrorPolicy.retryAfterMs(" 9999999 ") == ModelErrorPolicy.MAX_RETRY_AFTER_MS)
        check(ModelErrorPolicy.retryAfterMs("Wed, 21 Oct 2015 07:28:00 GMT") == null)
        check(ModelErrorPolicy.retryAfterMs("-5") == null && ModelErrorPolicy.retryAfterMs(null) == null)
    }
    case("retryable failures back off exponentially from the minimum interval, capped") {
        check(ModelErrorPolicy.backoffMs(c, 1) == 15_000L && ModelErrorPolicy.backoffMs(c, 2) == 30_000L)
        check(ModelErrorPolicy.backoffMs(c, 3) == 60_000L && ModelErrorPolicy.backoffMs(c, 50) == ModelErrorPolicy.MAX_BACKOFF_MS)
        check(ModelErrorPolicy.backoffMs(c, 1, retryAfterMs = 90_000) == 90_000L)
        check(ModelErrorPolicy.backoffMs(c, 3, retryAfterMs = 1_000) == 60_000L) // Retry-After 只能延长
    }
    case("backoff state waits, resets on success and locks on non-retryable failure") {
        val b = ModelBackoff(c)
        b.onFailure(ModelErrorPolicy.forHttpStatus(500), now = 1_000)
        check(b.waiting(15_999) && !b.waiting(16_000) && b.consecutiveFailures == 1)
        b.onFailure(ModelErrorPolicy.NETWORK, now = 16_000)
        check(b.waiting(45_999) && !b.waiting(46_000))
        b.onSuccess(); check(!b.waiting(16_001) && b.consecutiveFailures == 0 && b.lockedCode == null)
        b.onFailure(ModelErrorPolicy.forHttpStatus(401), now = 50_000)
        check(b.lockedCode == "AI_HTTP_AUTH_REJECTED" && !b.waiting(50_001))
    }
    case("rule outcomes are fed back as bounded, text-free recent facts") {
        val e = ExplorerEngine(SessionState(c, "facts", 0, 0, 1))
        val a = e.next(o, 0, ruleEvaluation = eval(0))
        check(a.kind == ActionKind.CLICK); e.onDispatched(a, true, 0)
        check(e.next(o, 4000).kind == ActionKind.WAIT) // 超过 settle 仍未变化
        check(e.recentFacts() == listOf("t=4s:CLICK#1=UNCHANGED"))
        // 步骤历史带目标文字（本就随界面发给模型），只在内存中；不含目标键。
        val ctx = e.modelContext()
        check(ctx.contains(";history=#1 CLICK「开始游戏」→UNCHANGED") && ctx.contains(";advice=") && !ctx.contains("start"))
        val blocked = e.next(o, 5000, ruleEvaluation = eval(5000, key = "missing"))
        check(blocked.reason == "RULE_TARGET_NOT_ALLOWED" && e.recentFacts().last() == "t=5s:CLICK#1=TARGET_NOT_ALLOWED")
        repeat(10) { i ->
            val at = 6000L + i * 1000
            e.next(o, at, ruleEvaluation = eval(at, key = "missing"))
        }
        // 反复被拒视为没有进展：达到上限后体面结束，事实与历史随之清空。
        check(e.state.finished && e.state.endReason == "RULE_STUCK" && e.modelContext().length < 4000)
        check(e.recentFacts().isEmpty() && !e.modelContext().contains("recent=") && !e.modelContext().contains("history="))
    }
    case("observed change is recorded as a fact and dispatch failures are recorded once") {
        val e = ExplorerEngine(SessionState(c, "facts2", 0, 0, 1))
        var a = e.next(o, 0, ruleEvaluation = eval(0)); e.onDispatched(a, false, 0)
        check(e.recentFacts() == listOf("t=0s:CLICK#1=DISPATCH_FAILED"))
        a = e.next(o, 1000, ruleEvaluation = eval(1000)); e.onDispatched(a, true, 1000)
        e.next(o.copy(contentId = "next"), 2000)
        check(e.recentFacts().last() == "t=2s:CLICK#1=OBSERVED_CHANGE" && e.recentFacts().size == 2)
    }
    case("protocol corrections do not add a second interval or erase server backoff") {
        val b = ModelBackoff(c)
        repeat(5) { b.onFailure(ModelErrorPolicy.PROTOCOL.copy(code = "AI_PROTOCOL_INVALID:TARGET_MISMATCH"), now = 1_000) }
        check(!b.waiting(1_000) && b.consecutiveFailures == 0 && b.lockedCode == null)
        b.onFailure(ModelErrorPolicy.forHttpStatus(429), now = 2_000, retryAfterMs = 90_000)
        b.onFailure(ModelErrorPolicy.PROTOCOL, now = 3_000)
        check(b.waiting(91_999) && !b.waiting(92_000) && b.consecutiveFailures == 1)
        b.onFailure(ModelErrorPolicy.PROTOCOL, now = 92_000, retryAfterMs = 30_000)
        check(b.waiting(121_999) && !b.waiting(122_000))
    }
}
