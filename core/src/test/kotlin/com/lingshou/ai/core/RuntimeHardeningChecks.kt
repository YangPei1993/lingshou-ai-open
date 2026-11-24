package com.lingshou.ai.core

fun runtimeHardeningChecks(case: (String, () -> Unit) -> Unit) {
    val c = RunConfig("test.app", aiEnabled = true, rulesText = "下一步", maxRecoveryAttempts = 1)
    val o = Observation("test.app", "p", "c", listOf("标题"), listOf(Target("a", "", "下一步", scrollable = true)))
    fun engine(config: RunConfig = c) = ExplorerEngine(SessionState(config, "hardening", 0, 0, 1))
    fun eval(at: Long, kind: ActionKind = ActionKind.CLICK, key: String = "a", content: String = "c") =
        RuleEvaluation(RuleDecision(1, kind, key, confidence = 1.0), "p", content, at, at)
    case("rule CLICK and SCROLL alternate without renewing failure budgets") {
        val e = engine()
        listOf(ActionKind.CLICK, ActionKind.SCROLL_FORWARD).forEachIndexed { i, kind ->
            val at = i * 4000L
            val a = e.next(o, at, ruleEvaluation = eval(at, kind))
            check(a.kind == kind); e.onDispatched(a, true, at)
        }
        check(e.next(o, 8000, ruleEvaluation = eval(8000)).reason == "RULE_UNCHANGED_RETRY_EXHAUSTED")
    }
    case("observed change and manual resume reset failed rule episode") {
        val e = engine()
        var a = e.next(o, 0, ruleEvaluation = eval(0)); e.onDispatched(a, false, 0)
        val changed = o.copy(contentId = "new")
        a = e.next(changed, 10, ruleEvaluation = eval(10, content = "new"))
        check(a.kind == ActionKind.CLICK); e.onDispatched(a, false, 10)
        check(e.next(changed, 20, ruleEvaluation = eval(20, content = "new")).kind == ActionKind.WAIT)
        e.setPaused(false, 21)
        check(e.next(changed, 22, ruleEvaluation = eval(22, content = "new")).kind == ActionKind.CLICK)
    }
    case("rule BACK ignores arbitrary model target keys in its failure identity") {
        val e = engine()
        val first = e.next(o, 0, ruleEvaluation = eval(0, ActionKind.BACK, "A"))
        check(first.kind == ActionKind.BACK)
        e.onDispatched(first, false, 0)
        for ((i, key) in listOf("B", "C").withIndex()) {
            val at = 10L + i
            check(e.next(o, at, ruleEvaluation = eval(at, ActionKind.BACK, key)).reason == "RULE_UNCHANGED_RETRY_EXHAUSTED")
        }
        check(first.targetKey.isEmpty())
        val changed = o.copy(contentId = "new")
        val renewed = e.next(changed, 20, ruleEvaluation = eval(20, ActionKind.BACK, "D", "new"))
        check(renewed.kind == ActionKind.BACK && renewed.targetKey.isEmpty())
        e.onDispatched(renewed, false, 20)
        e.setPaused(false, 21)
        check(e.next(changed, 22, ruleEvaluation = eval(22, ActionKind.BACK, "E", "new")).kind == ActionKind.BACK)
    }
    case("visual label shares failure budget across safe box jitter and normalized aliases") {
        val cfg = c.copy(visionGesturesEnabled = true, allowLabels = setOf("Next"))
        val hint = VisionHint("NORMAL", "Next", VisionBox(100, 200, 200, 300), 1.0)
        val firstTarget = requireNotNull(VisionPolicy.allowedTarget(cfg, hint))
        for (variant in listOf(hint.copy(box = VisionBox(101, 200, 201, 300)),
            hint.copy(label = " next "), hint.copy(label = "NEXT"))) {
            val e = engine(cfg)
            val initial = o.copy(targets = listOf(firstTarget))
            val action = e.next(initial, 0, ruleEvaluation = eval(0, key = firstTarget.key))
            check(action.kind == ActionKind.CLICK)
            e.onDispatched(action, false, 0)
            val target = requireNotNull(VisionPolicy.allowedTarget(cfg, variant))
            val samePage = o.copy(targets = listOf(target))
            check(e.next(samePage, 10, ruleEvaluation = eval(10, key = target.key)).reason == "RULE_UNCHANGED_RETRY_EXHAUSTED")
            check(target.key == firstTarget.key)
            val changed = samePage.copy(contentId = "new")
            val renewed = e.next(changed, 20, ruleEvaluation = eval(20, key = target.key, content = "new"))
            check(renewed.kind == ActionKind.CLICK)
            e.onDispatched(renewed, false, 20)
            e.setPaused(false, 21)
            check(e.next(changed, 22, ruleEvaluation = eval(22, key = target.key, content = "new")).kind == ActionKind.CLICK)
        }
    }
    case("rule ledger saturation refuses new keys and retains exhausted keys") {
        val cfg = c.copy(maxActionKeys = 32)
        val e = engine(cfg)
        val many = o.copy(targets = (0..32).map { Target("k$it", "", "下一步") })
        repeat(32) { i ->
            val at = i * 10L
            val a = e.next(many, at, ruleEvaluation = eval(at, key = "k$i"))
            check(a.kind == ActionKind.CLICK); e.onDispatched(a, false, at)
        }
        check(e.next(many, 400, ruleEvaluation = eval(400, key = "k32")).reason == "RULE_RETRY_CAPACITY_EXHAUSTED")
        check(e.next(many, 410, ruleEvaluation = eval(410, key = "k0")).reason == "RULE_UNCHANGED_RETRY_EXHAUSTED")
    }
    case("terminal decision beats epoch revocation for stop deadline and step cap") {
        val stop = engine(); val action = stop.next(o, 0, ruleEvaluation = eval(0, ActionKind.STOP))
        check(TickPolicy.afterDecision(stop.state, action, false) == TickDisposition.FINALIZE)
        val deadline = engine(); val end = deadline.next(o, c.durationMs)
        check(TickPolicy.afterDecision(deadline.state, end, false) == TickDisposition.FINALIZE)
        val capped = engine(c.copy(maxSteps = 1)); capped.state.attempts = 1
        check(TickPolicy.afterDecision(capped.state, capped.next(o, 0), false) == TickDisposition.FINALIZE)
        check(TickPolicy.afterDecision(engine().state, Action(ActionKind.WAIT, "x"), false) == TickDisposition.REVOKED)
        check(TickPolicy.onFinally(stop.state, false, true) == TickDisposition.FINALIZE)
        check(TickPolicy.onFinally(stop.state, true, false) == TickDisposition.REVOKED)
        check(TickPolicy.onFinally(engine().state, false, true) == TickDisposition.REVOKED)
    }
    case("perception modes filter tree and AUTO canvas title requires image") {
        val canvas = o.copy(targets = emptyList())
        check(PerceptionPolicy.plan(c, canvas) == PerceptionPlan(true, true))
        check(PerceptionPolicy.plan(c, o) == PerceptionPlan(false, true))
        // 无文字的图标按钮、无文字的大块画布（游戏/WebView）：AUTO 也附截图，但控件本身仍不可直接点击。
        val icon = o.copy(targets = o.targets + Target("icon", "", ""))
        check(PerceptionPolicy.plan(c, icon) == PerceptionPlan(true, true) && !GamePolicy.canExplore(icon.targets.last(), c))
        val surface = o.copy(targets = o.targets + Target("gl", "", "", clickable = false, box = VisionBox(0, 0, 1000, 900)))
        check(PerceptionPolicy.plan(c, surface) == PerceptionPlan(true, true))
        val small = o.copy(targets = o.targets + Target("deco", "", "", clickable = false, box = VisionBox(0, 0, 100, 100)))
        check(PerceptionPolicy.plan(c, small) == PerceptionPlan(false, true))
        // 卡住兜底：AUTO 改附截图；仅文本从不截图；图像帧只在兜底可用时被接受。
        check(PerceptionPolicy.plan(c, o, fallback = true) == PerceptionPlan(true, true) && PerceptionPolicy.fallbackAddsImage(c, o))
        val textOnly = c.copy(perceptionMode = PerceptionMode.TEXT_ONLY)
        check(PerceptionPolicy.plan(textOnly, o, fallback = true) == PerceptionPlan(false, true) && !PerceptionPolicy.fallbackAddsImage(textOnly, o))
        check(PerceptionPolicy.frameAllowed(c, o, image = true) && PerceptionPolicy.frameAllowed(c, o, image = false))
        check(!PerceptionPolicy.frameAllowed(textOnly, o, image = true) && PerceptionPolicy.frameAllowed(c, canvas, image = false))
        check(!PerceptionPolicy.frameAllowed(c.copy(perceptionMode = PerceptionMode.WINDOW_ONLY), o, image = false))
        check(!PerceptionPolicy.fallbackAddsImage(c, canvas))
        check(PerceptionPolicy.plan(c.copy(perceptionMode = PerceptionMode.TEXT_ONLY), canvas) == PerceptionPlan(false, true))
        check(PerceptionPolicy.plan(c.copy(perceptionMode = PerceptionMode.WINDOW_ONLY), o) == PerceptionPlan(true, false))
        check(PerceptionPolicy.plan(c.copy(perceptionMode = PerceptionMode.HYBRID), o) == PerceptionPlan(true, true))
        for (bad in listOf(o.copy(complete = false), o.copy(packageName = "other.app"),
            o.copy(hasSensitiveInput = true), o.copy(labels = listOf("广告")),
            o.copy(targets = listOf(Target("s", "", "下一步", sensitive = true)))))
            check(PerceptionPolicy.plan(c, bad) == null)
    }
    case("six second inference uses receive TTL while total and ordered timing stay bounded") {
        check(DecisionTiming.usable(c, 0, 6000, 6000))
        check(DecisionTiming.usable(c, 0, 6000, 11000))
        check(!DecisionTiming.usable(c, 0, 6000, 11001))
        check(!DecisionTiming.usable(c, 0, 17001, 17001))
        check(!DecisionTiming.usable(c, 2, 1, 3))
        check(!DecisionTiming.usable(c, 0, 3, 2))
        val v = eval(0).copy(receivedElapsedMs = 6000)
        check(engine().next(o, 6000, ruleEvaluation = v).kind == ActionKind.CLICK)
        check(engine().next(o, 11001, ruleEvaluation = v).reason == "RULE_STALE_DECISION")
        check(engine().next(o.copy(contentId = "changed"), 6000, ruleEvaluation = v).reason == "RULE_STALE_DECISION")
    }
    case("new config checkpoint fields roundtrip and old schema five defaults") {
        val cfg = c.copy(perceptionMode = PerceptionMode.HYBRID, captureMaxAgeMs = 750)
        val text = CheckpointCodec.encode(engine(cfg).state)
        check(CheckpointCodec.decode(text).config == cfg)
        val legacy = text.lineSequence().filterNot { it.startsWith("perceptionMode=") || it.startsWith("captureMaxAgeMs=") }.joinToString("\n")
        check(CheckpointCodec.decode(legacy).config.perceptionMode == PerceptionMode.AUTO)
        check(CheckpointCodec.decode(legacy).config.captureMaxAgeMs == 5000L)
    }
    case("pixel confirmed rule progress revokes responses captured before confirmation") {
        val e = engine(c.copy(visionGesturesEnabled = true))
        val visual = o.copy(targets = listOf(Target("vision:test", "", "下一步")))
        val action = e.next(visual, 0, ruleEvaluation = eval(0, key = "vision:test"))
        check(action.kind == ActionKind.CLICK)
        e.onDispatched(action, true, 0)
        val beforeChange = eval(50, key = "vision:test").copy(receivedElapsedMs = 110)
        check(e.onVisualProgress(action, visual, 0, -1, 90, 100))
        check(e.next(visual, 110, ruleEvaluation = beforeChange).reason == "RULE_STALE_DECISION")
        check(e.next(visual, 111, ruleEvaluation = eval(111, key = "vision:test")).kind == ActionKind.CLICK)
    }

}
