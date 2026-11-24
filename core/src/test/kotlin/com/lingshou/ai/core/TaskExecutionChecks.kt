package com.lingshou.ai.core

fun taskExecutionChecks(case: (String, () -> Unit) -> Unit) {
    case("continuous tasks preserve user limits and never acquire permissions") {
        val base = RunConfig("test.app", aiEnabled = true, rulesText = "持续观察", agentMode = true,
            maxSteps = 75, aiMaxRequests = 100, durationMinutes = 120)
        val c = TaskExecution.draft("continuous", "30", "看到结束标志").getOrThrow().apply(base)
        check(c.executionMode == TaskExecution.Mode.CONTINUOUS && c.durationMinutes == 30)
        check(c.maxSteps == 75L && c.aiMaxRequests == 100 && !c.fullAccess && !c.visionGesturesEnabled)
        check(c.allowedPackages == base.allowedPackages && c.typingPermission == TypingPermission.OFF)
        check(TaskExecution.draft().getOrThrow().apply(c).let {
            it.executionMode == TaskExecution.Mode.UNTIL_DONE && it.stopCondition.isEmpty() && it.durationMinutes == 30
        })
    }
    case("single-run duration is validated independently of schedule cadence") {
        for (bad in listOf("0", "1441", "-1", "30.5", "2147483648", "forever"))
            check(TaskExecution.draft("continuous", bad).isFailure)
        check(TaskExecution.draft("unknown", "30").isFailure)
        check(TaskExecution.draft("continuous", "30", "x".repeat(201)).isFailure)
        check(TaskExecution.draft("continuous", "30", "结束\n再开始").isFailure)
        val run = TaskExecution.draft("continuous", "30").getOrThrow()
        val schedule = Capabilities.scheduleDraft("打开测试应用持续观察", "09:00", "").getOrThrow().copy(execution = run)
        check(schedule.hour == 9 && schedule.execution.durationMinutes == 30)
        check(TaskExecution.draft("continuous", "1440").isSuccess)
    }
    case("continuous tasks reject idle completion but can stop at a condition or a real block") {
        val c = TaskExecution.draft("continuous", "30").getOrThrow().apply(RunConfig("test.app"))
        check(!TaskExecution.canFinish(c, "", "已完成"))
        check(!TaskExecution.canFinish(c, "completed", "当前没有新内容"))
        check(!TaskExecution.canFinish(c, "stop_condition_met", "达到条件"))
        check(!TaskExecution.canFinish(c, "blocked", "已完成"))
        check(TaskExecution.canFinish(c, "blocked", "未完成：需要用户登录"))
        check(TaskExecution.canFinish(c.copy(stopCondition = "看到结束标志"), "stop_condition_met", "看到结束标志"))
        check(TaskExecution.canFinish(c.copy(executionMode = TaskExecution.Mode.UNTIL_DONE), "", "全部完成"))
    }
    case("continuous task checkpoint preserves mode and stop condition with legacy defaults") {
        val c = TaskExecution.draft("continuous", "90", "完成本场直播").getOrThrow().apply(RunConfig("test.app"))
        val text = CheckpointCodec.encode(SessionState(c, "longtask", 0, 0, 1))
        check(CheckpointCodec.decode(text).config == c)
        val old = text.lines().filterNot { it.startsWith("executionMode=") || it.startsWith("stopCondition=") }.joinToString("\n")
        check(CheckpointCodec.decode(old).config.let { it.executionMode == TaskExecution.Mode.UNTIL_DONE && it.stopCondition.isEmpty() })
    }
    case("continuous tasks wait through idle observations and stop at the deadline") {
        val c = TaskExecution.draft("continuous", "2").getOrThrow().apply(
            RunConfig("test.app", aiEnabled = true, rulesText = "持续观察", agentMode = true))
        val e = ExplorerEngine(SessionState(c, "watch", 0, 0, 1))
        val o = Observation("test.app", "p", "c", listOf("暂无新内容"), emptyList())
        // 模型主动 WAIT 不应变成卡住或恢复动作；这只是虚拟时间回归，不是实机耐久测试。
        for (now in 0L until c.durationMs step 10_000L) {
            val evaluation = RuleEvaluation(
                RuleDecision(1, ActionKind.WAIT, confidence = 1.0, waitMs = 10_000), "p", "c", now, now)
            check(e.next(o, now, null, evaluation).kind == ActionKind.WAIT)
            check(!e.state.finished)
        }
        check(e.next(o, c.durationMs).reason == "DURATION_REACHED")
    }
}
