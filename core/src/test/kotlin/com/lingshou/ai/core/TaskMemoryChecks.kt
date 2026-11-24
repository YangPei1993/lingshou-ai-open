package com.lingshou.ai.core

fun taskMemoryChecks(case: (String, () -> Unit) -> Unit) {
    fun ev(at: Long, d: RuleDecision) = RuleEvaluation(d, "p", "c", at, at)
    case("task memory carries plan and notes forward between steps") {
        val m = TaskMemory()
        check(m.admit(ev(1, RuleDecision(1, ActionKind.CLICK, "a", confidence = 1.0, plan = "打开下一个未读", notes = "张三：明天见"))))
        check(m.context().contains(";plan=打开下一个未读") && m.context().contains(";notes=张三：明天见"))
        // 后续响应没带笔记时保留上一份。
        check(m.admit(ev(2, RuleDecision(1, ActionKind.BACK, confidence = 1.0))))
        check(m.notes == "张三：明天见")
        check(m.admit(ev(3, RuleDecision(1, ActionKind.CLICK, "b", confidence = 1.0, notes = "x".repeat(5000)))) && m.notes.length == TaskMemory.MAX_NOTES)
    }
    case("first STOP is held for verification; a second STOP after re-check is admitted") {
        val m = TaskMemory()
        val stop1 = ev(10, RuleDecision(1, ActionKind.STOP, confidence = 1.0, answer = "只有张三一条未读"))
        check(!m.admit(stop1) && m.verifying && m.context().contains("verify="))
        check(!m.admit(stop1)) // 同一响应再出现仍被拦下
        val stop2 = ev(20, RuleDecision(1, ActionKind.STOP, confidence = 1.0, answer = "张三、李四各一条"))
        check(m.admit(stop2) && m.finalAnswer(stop2.decision) == "张三、李四各一条")
    }
    case("editing after a completion proposal invalidates the earlier verification") {
        val m = TaskMemory()
        check(!m.admit(ev(1, RuleDecision(1, ActionKind.STOP, confidence = 1.0))))
        check(m.admit(ev(2, RuleDecision(1, ActionKind.TYPE, "body", confidence = 1.0, text = "完整正文"))))
        check(!m.verifying)
        check(!m.admit(ev(3, RuleDecision(1, ActionKind.STOP, confidence = 1.0))))
        check(m.admit(ev(4, RuleDecision(1, ActionKind.STOP, confidence = 1.0))))
    }
    case("publication verification can stay on the result page instead of returning to the editor") {
        val m = TaskMemory()
        m.admit(ev(1, RuleDecision(1, ActionKind.CLICK, "publish", confidence = 1.0)), "editor")
        check(!m.admit(ev(2, RuleDecision(1, ActionKind.STOP, confidence = 1.0)), "result", returnToHub = false))
        check(!m.context().contains("go BACK"))
        check(m.admit(ev(3, RuleDecision(1, ActionKind.STOP, confidence = 1.0)), "result", returnToHub = false))
    }
    case("opening a new item cancels verification; back and scroll keep it; answer falls back to notes") {
        val m = TaskMemory()
        check(!m.admit(ev(1, RuleDecision(1, ActionKind.STOP, confidence = 1.0, notes = "条目A：内容"))))
        check(m.admit(ev(2, RuleDecision(1, ActionKind.SCROLL_FORWARD, "list", confidence = 1.0))) && m.verifying)
        check(m.admit(ev(3, RuleDecision(1, ActionKind.CLICK, "b", confidence = 1.0))) && !m.verifying)
        check(!m.admit(ev(4, RuleDecision(1, ActionKind.STOP, confidence = 1.0))))
        val final = ev(5, RuleDecision(1, ActionKind.STOP, confidence = 1.0))
        check(m.admit(final) && m.finalAnswer(final.decision) == "条目A：内容")
        m.reset(); check(m.notes.isEmpty() && m.context().isEmpty() && m.hubLayout == null)
    }
    case("finishing away from the starting list requires going back there first, bounded") {
        val m = TaskMemory()
        // 两次从列表布局 L 打开条目，L 成为起始列表。
        check(m.admit(ev(1, RuleDecision(1, ActionKind.CLICK, "a", confidence = 1.0)), "L"))
        check(m.admit(ev(2, RuleDecision(1, ActionKind.CLICK, "b", confidence = 1.0)), "L") && m.hubLayout == "L")
        // 在详情页 D 说完成：拦下并要求回列表。
        check(!m.admit(ev(3, RuleDecision(1, ActionKind.STOP, confidence = 1.0)), "D") && m.context().contains("go BACK to that list"))
        check(!m.admit(ev(4, RuleDecision(1, ActionKind.STOP, confidence = 1.0)), "D"))
        check(m.admit(ev(5, RuleDecision(1, ActionKind.BACK, confidence = 1.0)), "D"))
        // 回到 L 后再次完成：通过。
        check(m.admit(ev(6, RuleDecision(1, ActionKind.STOP, confidence = 1.0, answer = "两项")), "L"))
        // 上限：一直不回列表时最多拦 3 次。
        val n = TaskMemory()
        n.admit(ev(1, RuleDecision(1, ActionKind.CLICK, "a", confidence = 1.0)), "L")
        repeat(TaskMemory.MAX_HOLDS) { i -> check(!n.admit(ev(10L + i, RuleDecision(1, ActionKind.STOP, confidence = 1.0)), "D")) }
        check(n.admit(ev(20, RuleDecision(1, ActionKind.STOP, confidence = 1.0)), "D"))
    }
    case("loop guard refuses re-opening the same item and stops after repeated no-progress") {
        val c = RunConfig("test.app", aiEnabled = true, rulesText = "逐个打开条目", relaxedMode = true)
        val list = Observation("test.app", "list", "l", listOf("列表"), listOf(Target("a", "", "条目A"), Target("b", "", "条目B")))
        val detail = Observation("test.app", "detail", "d", listOf("详情"), listOf(Target("back", "", "返回")))
        val e = ExplorerEngine(SessionState(c, "loop", 0, 0, 1))
        var t = 0L
        fun ev(kind: ActionKind, key: String, o: Observation) = RuleEvaluation(RuleDecision(1, kind, key, confidence = 1.0), o.pageId, o.contentId, t, t)
        fun open(key: String) { val a = e.next(list, t, ruleEvaluation = ev(ActionKind.CLICK, key, list)); check(a.kind == ActionKind.CLICK) { a.reason }
            e.onDispatched(a, true, t); t += 4000; e.next(detail, t); t += 100
            val b = e.next(detail, t, ruleEvaluation = ev(ActionKind.BACK, "", detail)); check(b.kind == ActionKind.BACK); e.onDispatched(b, true, t); t += 4000
            e.next(list.copy(contentId = "l$t"), t); t += 100 }
        open("a"); open("a")
        val third = e.next(list, t, ruleEvaluation = ev(ActionKind.CLICK, "a", list))
        check(third.reason == "RULE_REPEATED_TARGET" && e.modelContext().contains("不要再点它"))
        check(e.stepHistory().any { it.contains("CLICK「条目A」→CHANGED") })
        check(e.openedKeys() == setOf("a"))
        t += 100; check(e.next(list, t, ruleEvaluation = ev(ActionKind.CLICK, "b", list)).kind == ActionKind.CLICK) // 换下一个可以
    }
    case("history is bounded and cleared on manual pause") {
        val c = RunConfig("test.app", aiEnabled = true, rulesText = "点下一步", relaxedMode = true)
        val e = ExplorerEngine(SessionState(c, "h", 0, 0, 1))
        for (i in 0 until 20) {
            val o = Observation("test.app", "p$i", "c$i", listOf("x"), listOf(Target("k", "", "下一步")))
            val at = i * 5000L
            val a = e.next(o, at, ruleEvaluation = RuleEvaluation(RuleDecision(1, ActionKind.CLICK, "k", confidence = 1.0), "p$i", "c$i", at, at))
            check(a.kind == ActionKind.CLICK) { a.reason }; e.onDispatched(a, true, at)
        }
        check(e.stepHistory().size == ExplorerEngine.MAX_STEP_HISTORY)
        e.setPaused(true, 200_000); check(e.stepHistory().isEmpty() && e.openedKeys().isEmpty())
    }
    case("persistent repeats end the task gracefully instead of blocking forever") {
        val c = RunConfig("test.app", aiEnabled = true, rulesText = "逐个打开条目", relaxedMode = true)
        val list = Observation("test.app", "list", "l", listOf("列表"), listOf(Target("a", "", "条目A")))
        val detail = Observation("test.app", "detail", "d", listOf("详情"), listOf(Target("x", "", "x")))
        val e = ExplorerEngine(SessionState(c, "stuck", 0, 0, 1))
        var t = 0L
        fun ev(kind: ActionKind, key: String, o: Observation) = RuleEvaluation(RuleDecision(1, kind, key, confidence = 1.0), o.pageId, o.contentId, t, t)
        repeat(2) {
            val a = e.next(list, t, ruleEvaluation = ev(ActionKind.CLICK, "a", list)); e.onDispatched(a, true, t); t += 4000; e.next(detail, t); t += 100
            val b = e.next(detail, t, ruleEvaluation = ev(ActionKind.BACK, "", detail)); e.onDispatched(b, true, t); t += 4000; e.next(list.copy(contentId = "l$t"), t); t += 100
        }
        check(e.stuckCount == 0) // 一直在到达新页面或回到列表，还没卡住
        var last = ""
        t += 100; last = e.next(list, t, ruleEvaluation = ev(ActionKind.CLICK, "a", list)).reason
        check(e.stuckCount > 0) { "重复点击被拦后应计为卡住，供截图兜底使用" }
        repeat(ExplorerEngine.MAX_STUCK - 1) { t += 100; last = e.next(list, t, ruleEvaluation = ev(ActionKind.CLICK, "a", list)).reason }
        check(e.state.finished && e.state.endReason == "RULE_STUCK") { last }
    }
    case("goal is fixed from the first statement and verification does not ask to scroll everything") {
        val m = TaskMemory()
        m.admit(ev(1, RuleDecision(1, ActionKind.CLICK, "a", confidence = 1.0, goal = "打开带未读标记的条目，记下内容，没有未读即结束")))
        m.admit(ev(2, RuleDecision(1, ActionKind.BACK, confidence = 1.0, goal = "换一个目标")))
        check(m.goal.startsWith("打开带未读标记") && m.context().contains(";goal=打开带未读标记"))
        check(!m.admit(ev(3, RuleDecision(1, ActionKind.STOP, confidence = 1.0))))
        check(!m.context().contains("top to bottom") && m.context().contains("Scroll only as far as the goal needs"))
        check(m.context().contains("cover every item you handled"))
    }
    case("three scrolls in a row produce stop-scrolling advice") {
        val c = RunConfig("test.app", aiEnabled = true, rulesText = "查看列表", relaxedMode = true)
        val e = ExplorerEngine(SessionState(c, "scroll", 0, 0, 1))
        for (i in 0 until 3) {
            val o = Observation("test.app", "p$i", "c$i", listOf("x"), listOf(Target("list", "", "", clickable = false, scrollable = true)))
            val at = i * 5000L
            val a = e.next(o, at, ruleEvaluation = RuleEvaluation(RuleDecision(1, ActionKind.SCROLL_FORWARD, "list", confidence = 1.0), "p$i", "c$i", at, at))
            check(a.kind == ActionKind.SCROLL_FORWARD) { a.reason }; e.onDispatched(a, true, at)
        }
        check(e.modelContext().contains("已连续滚动 3 次"))
    }
}
