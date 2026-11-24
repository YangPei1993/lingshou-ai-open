package com.lingshou.ai.core

fun ruleChecks(case: (String, () -> Unit) -> Unit) {
    runtimeHardeningChecks(case)
    val c = RunConfig("test.app", aiEnabled = true, rulesText = "选择下一步", ruleWaitTimeoutMs = 1000)
    val o = Observation("test.app", "p", "c", listOf("开始", "下一步"), listOf(Target("a", "", "开始"), Target("z", "", "下一步")))
    fun engine() = ExplorerEngine(SessionState(c, "rules", 0, 0, 1))
    fun evaluation(action: ActionKind = ActionKind.CLICK, index: Int = 1, key: String = "z", confidence: Double = 1.0, at: Long = 0) =
        RuleEvaluation(RuleDecision(index, action, key, confidence = confidence), "p", "c", at, at)
    case("rule mode waits without falling back to least visited") {
        check(engine().next(o, 0).kind == ActionKind.WAIT)
    }
    case("rule model selects a different exact allowed target") {
        check(engine().next(o, 0, ruleEvaluation = evaluation()).targetKey == "z")
    }
    case("rule WAIT and no match do not explore and time out") {
        val e = engine()
        check(e.next(o, 0, ruleEvaluation = evaluation(ActionKind.WAIT, 0)).kind == ActionKind.WAIT)
        check(e.next(o, 1000).reason.contains("TIMEOUT"))
    }
    case("rule validation refuses unknown low confidence stale and unsafe targets") {
        for (v in listOf(evaluation(index = 2), evaluation(confidence = 0.1), evaluation(key = "missing"), evaluation(at = -1)))
            check(engine().next(o, 0, ruleEvaluation = v).kind == ActionKind.WAIT)
        check(engine().next(o.copy(hasSensitiveInput = true), 0, ruleEvaluation = evaluation()).kind == ActionKind.WAIT)
        check(engine().next(o.copy(complete = false), 0, ruleEvaluation = evaluation()).kind == ActionKind.WAIT)
        check(engine().next(o.copy(labels = listOf("广告")), 0, ruleEvaluation = evaluation()).kind == ActionKind.WAIT)
    }
    case("rule response consumed once and pause invalidates old responses") {
        val e = engine(); val v = evaluation()
        val a = e.next(o, 0, ruleEvaluation = v); e.onDispatched(a, true, 0)
        check(e.next(o, 4000, ruleEvaluation = v).kind == ActionKind.WAIT)
        e.setPaused(true, 5000); e.setPaused(false, 6000)
        check(e.next(o, 6000, ruleEvaluation = v).kind == ActionKind.WAIT)
    }
    case("rule checkpoint restores encoded rules and old checkpoints default empty") {
        val encoded = CheckpointCodec.encode(engine().state)
        check(!encoded.contains(c.rulesText))
        check(CheckpointCodec.decode(encoded).config == c)
        val old = encoded.lineSequence().filterNot { it.startsWith("rulesText=") || it.startsWith("ruleWaitTimeoutMs=") }.joinToString("\n")
        check(CheckpointCodec.decode(old).config.rulesText.isEmpty())
    }
    case("rule stop reports model requested stop only") {
        val e = engine()
        check(e.next(o, 0, ruleEvaluation = evaluation(ActionKind.STOP)).reason == "RULE_REQUESTED_STOP")
        check(e.state.lastReason == "RULE_REQUESTED_STOP")
    }
    case("rule BACK binds the dispatch page while recovery BACK stays compatible") {
        val back = Action(ActionKind.BACK, "rule back", pageId = o.pageId, purpose = "rule")
        check(GamePolicy.permits(back, o, c))
        check(!GamePolicy.permits(back, o.copy(pageId = "new-page"), c))
        check(GamePolicy.permits(back.copy(purpose = "recovery"), o.copy(pageId = "new-page"), c))
    }
    case("rule back and scroll cannot cross package or unsafe scene") {
        for (kind in listOf(ActionKind.BACK, ActionKind.SCROLL_FORWARD, ActionKind.SCROLL_BACKWARD)) {
            check(engine().next(o.copy(packageName = "other.app"), 0, ruleEvaluation = evaluation(kind)).kind == ActionKind.WAIT)
            check(engine().next(o.copy(labels = listOf("确认支付")), 0, ruleEvaluation = evaluation(kind)).kind == ActionKind.WAIT)
        }
    }
    case("rule unchanged retries are bounded and each dispatch is accepted once") {
        val e = engine()
        repeat(c.maxRecoveryAttempts) { i ->
            val at = i * 4000L
            val a = e.next(o, at, ruleEvaluation = evaluation(at = at))
            check(a.kind == ActionKind.CLICK)
            e.onDispatched(a, true, at); e.onDispatched(a, true, at)
        }
        check(e.state.attempts == c.maxRecoveryAttempts.toLong())
        check(e.next(o, 12000, ruleEvaluation = evaluation(at = 12000)).reason == "RULE_UNCHANGED_RETRY_EXHAUSTED")
    }
    case("rule context retains action kind after observed change without page text") {
        val e = engine(); val a = e.next(o, 0, ruleEvaluation = evaluation())
        e.onDispatched(a, true, 0)
        e.next(o.copy(contentId = "changed"), 100)
        check(e.modelContext().contains("action=CLICK"))
        check(e.modelContext().contains("OBSERVED_CHANGE"))
        check(e.state.transitions.values.sum() == 1L && e.state.pages.size == 1)
        check(!e.modelContext().contains(c.rulesText))
    }
    case("rule deadline ignores all late dispatch and evaluations") {
        val e = engine(); val a = e.next(o, 0, ruleEvaluation = evaluation())
        check(e.next(o, c.durationMs, ruleEvaluation = evaluation(at = c.durationMs)).kind == ActionKind.STOP)
        e.onDispatched(a, true, c.durationMs)
        check(e.state.attempts == 0L)
    }

    case("rule visual dispatch can verify pixel change once and updates report maps") {
        val vc = c.copy(visionGesturesEnabled = true)
        val e = ExplorerEngine(SessionState(vc, "visual_rules", 0, 0, 1))
        val vo = o.copy(targets = listOf(Target("vision:test", "", "下一步")))
        val a = e.next(vo, 0, ruleEvaluation = evaluation(key = "vision:test"))
        e.onDispatched(a, true, 0)
        check(e.onVisualProgress(a, vo, 0, -1, 1, 100))
        check(e.modelContext().contains("OBSERVED_PIXEL_CHANGE"))
        check(!e.onVisualProgress(a, vo, 0, -1, 1, 100))
        e.next(vo.copy(contentId = "changed", pageId = "p2"), 200)
        check(e.state.pages.size == 2 && e.state.visionObservedChanges == 1L)
    }

    case("rule wait timeout latches until explicit manual resume") {
        val e = engine()
        check(e.next(o, 0, ruleEvaluation = evaluation(ActionKind.WAIT, 0)).kind == ActionKind.WAIT)
        check(e.next(o, 1000).reason == "RULE_WAIT_TIMEOUT")
        check(e.next(o, 1001, ruleEvaluation = evaluation(at = 1001)).let {
            it.kind == ActionKind.WAIT && it.reason == "RULE_WAIT_TIMEOUT"
        })
        e.setPaused(false, 1002)
        check(e.next(o, 1003, ruleEvaluation = evaluation(at = 1003)).kind == ActionKind.CLICK)
    }
    case("rule wait deadline rejects a fresh decision even without intervening timeout tick") {
        val e = engine()
        e.next(o, 0, ruleEvaluation = evaluation(ActionKind.WAIT, 0))
        check(e.next(o, 1000, ruleEvaluation = evaluation(at = 1000)).reason == "RULE_WAIT_TIMEOUT")
    }

    case("alternating rule targets retain their own failure budget") {
        val cfg = c.copy(ruleWaitTimeoutMs = 60000, maxRecoveryAttempts = 1)
        val e = ExplorerEngine(SessionState(cfg, "alternating", 0, 0, 1))
        for ((i, key) in listOf("a", "z").withIndex()) {
            val at = i * 10L
            val a = e.next(o, at, ruleEvaluation = evaluation(key = key, at = at))
            check(a.kind == ActionKind.CLICK)
            e.onDispatched(a, false, at)
        }
        check(e.next(o, 20, ruleEvaluation = evaluation(key = "a", at = 20)).reason == "RULE_UNCHANGED_RETRY_EXHAUSTED")
    }

}
