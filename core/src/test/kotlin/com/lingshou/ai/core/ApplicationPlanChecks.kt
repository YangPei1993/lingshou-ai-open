package com.lingshou.ai.core

fun applicationPlanChecks(case: (String, () -> Unit) -> Unit) {
    val base = RunConfig("a.center", aiEnabled = true, agentMode = true, fullAccess = true,
        rulesText = "先从游戏中心发现游戏，再操作游戏")
    fun engine(c: RunConfig = base) = ExplorerEngine(SessionState(c, "multi-app-plan", 0, 0, 1))
    case("application planning keeps the original goal and execution history continuous") {
        val e = engine()
        val o = Observation(base.targetPackage, "p", "c", listOf("启动"), listOf(Target("launch", "", "启动")))
        val click = e.next(o, 0, ruleEvaluation = RuleEvaluation(RuleDecision(1, ActionKind.CLICK, "launch", "启动", 1.0), "p", "c", 0, 0))
        e.onDispatched(click, true, 10)
        val history = e.stepHistory()
        check(!e.followApp("b.game", 15))
        check(e.registerApplicationPlan(listOf(PlannedApplication("a.center", "发现游戏"), PlannedApplication("b.game", "执行游戏任务")), 20))
        check(e.state.config.targetPackage == "a.center" && e.state.config.rulesText == base.rulesText)
        check(e.stepHistory() == history)
        check(e.followApp("b.game", 30) && "a.center" in e.state.config.allowedPackages)
        check(e.state.config.rulesText == base.rulesText && e.stepHistory().isNotEmpty())
        check(e.followApp("a.center", 40))
    }
    case("application plan registration is atomic and bounded under full access only") {
        val plan = listOf(PlannedApplication("b.game", "执行任务"))
        check(!engine(base.copy(fullAccess = false)).registerApplicationPlan(plan, 10))
        val e = engine()
        check(!e.registerApplicationPlan(plan + PlannedApplication("com.android.packageinstaller", "安装"), 10))
        check(!e.registerApplicationPlan(plan + plan, 10))
        check(!e.registerApplicationPlan(listOf(PlannedApplication("com.android.settings", "修改权限")), 10))
        check(e.state.config == base)
        val full = engine(base.copy(extraPackages = (1..RunConfig.MAX_EXTRA_APPS).map { "other.app$it" }))
        check(!full.registerApplicationPlan(plan, 10) && "b.game" !in full.state.config.allowedPackages)
    }
    case("unplanned foreground metadata does not contain its UI and ambiguous labels are refused") {
        val candidate = ApplicationCandidate("b.game", "游戏")
        val o = candidate.planningObservation(base.targetPackage)
        check(o.packageName == base.targetPackage && o.targets.isEmpty() && o.labels.isEmpty())
        val apps = listOf(AppMatcher.App("同名应用", "one.app"), AppMatcher.App("同名应用", "two.app"))
        check(AppMatcher.resolve("同名应用", apps) == null && AppMatcher.resolve("one.app", apps) == "one.app")
    }
}
