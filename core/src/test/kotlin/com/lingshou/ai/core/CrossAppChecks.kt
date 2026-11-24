package com.lingshou.ai.core

fun crossAppChecks(case: (String, () -> Unit) -> Unit) {
    applicationPlanChecks(case)
    val base = RunConfig("a.notes", aiEnabled = true, rulesText = "在笔记里找到地址，再到地图里搜索", agentMode = true,
        extraPackages = listOf("b.maps"))
    fun obs(pkg: String, page: String = "p", content: String = "c") =
        Observation(pkg, page, content, listOf("首页"), listOf(Target("k", "", "首页")))
    fun open(pkg: String, content: String = "c") = RuleEvaluation(RuleDecision(1, ActionKind.OPEN_APP, confidence = 1.0, text = pkg), "p", content, 0, 0)

    case("extra apps are an exact, bounded allowlist that needs a goal") {
        check(base.allowedPackages == listOf("a.notes", "b.maps"))
        check(runCatching { base.copy(rulesText = "", agentMode = false) }.isFailure)
        check(runCatching { base.copy(extraPackages = listOf("a.notes")) }.isFailure)          // 不能重复当前应用
        check(runCatching { base.copy(extraPackages = listOf("b.maps", "b.maps")) }.isFailure)
        check(runCatching { base.copy(extraPackages = listOf("x.a", "x.b", "x.c", "x.d", "x.e", "x.f", "x.g")) }.isFailure)
        check(runCatching { base.copy(extraPackages = listOf("not a package")) }.isFailure)
        val switched = base.switchedTo("b.maps")!!
        check(switched.targetPackage == "b.maps" && switched.extraPackages == listOf("a.notes"))
        check(base.switchedTo("c.bank") == null && base.switchedTo("a.notes") == null)
    }
    case("open_app is issued only for an allowed other app") {
        val e = ExplorerEngine(SessionState(base, "t", 0, 0, 1))
        val a = e.next(obs("a.notes"), 0, ruleEvaluation = open("b.maps"))
        check(a.kind == ActionKind.OPEN_APP && a.text == "b.maps" && a.targetKey.isEmpty()) { a.reason }
        val e2 = ExplorerEngine(SessionState(base, "t2", 0, 0, 1))
        val denied = e2.next(obs("a.notes"), 0, ruleEvaluation = open("c.bank"))
        check(denied.kind == ActionKind.WAIT && denied.reason == "RULE_TARGET_NOT_ALLOWED") { denied.reason }
        check(e2.modelContext().contains("b.maps"))                                            // 提示可打开的应用
        val e3 = ExplorerEngine(SessionState(base, "t3", 0, 0, 1))
        check(e3.next(obs("a.notes"), 0, ruleEvaluation = open("a.notes")).kind == ActionKind.WAIT) // 当前应用不算
        // 单应用任务没有可打开的应用
        val single = ExplorerEngine(SessionState(base.copy(extraPackages = emptyList()), "t4", 0, 0, 1))
        check(single.next(obs("a.notes"), 0, ruleEvaluation = open("b.maps")).kind == ActionKind.WAIT)
        check(!GamePolicy.permits(Action(ActionKind.OPEN_APP, "x", pageId = "p", purpose = "explore", text = "b.maps"), obs("a.notes"), base))
    }
    case("following an allowed app switches the current app and completes the open step") {
        val s = SessionState(base, "t", 0, 0, 1)
        val e = ExplorerEngine(s)
        val a = e.next(obs("a.notes"), 0, ruleEvaluation = open("b.maps"))
        e.onDispatched(a, true, 100)
        check(!e.followApp("c.bank", 500) && s.config.targetPackage == "a.notes")             // 不在允许列表
        check(e.followApp("b.maps", 600) && s.config.targetPackage == "b.maps" && s.config.extraPackages == listOf("a.notes"))
        check(e.stepHistory().last().let { it.contains("OPEN_APP") && it.endsWith("→CHANGED") }) { e.stepHistory().toString() }
        // 新应用里旧决策作废，按新应用继续；外部应用仍然只等待。
        check(e.next(obs("b.maps", "m", "m1"), 700).kind == ActionKind.WAIT)
        check(e.next(obs("c.bank", "x", "x"), 800).reason == "RULE_EXTERNAL_PACKAGE")
        check(e.followApp("a.notes", 900) && s.config.targetPackage == "a.notes")             // 可以切回
    }
    case("exploration mode and paused runs never switch apps") {
        val e = ExplorerEngine(SessionState(base, "t", 0, 0, 1))
        e.setPaused(true, 0)
        check(!e.followApp("b.maps", 10))
    }
    case("checkpoint keeps the extra apps") {
        val s = SessionState(base, "run-x", 0, 0, 1)
        check(CheckpointCodec.decode(CheckpointCodec.encode(s)).config.extraPackages == listOf("b.maps"))
    }
    val apps = listOf(AppMatcher.App("小红书", "com.xingin.xhs"), AppMatcher.App("备忘录", "com.miui.notes"),
        AppMatcher.App("地图", "com.map.a"), AppMatcher.App("高德地图", "com.autonavi.minimap"), AppMatcher.App("设置", "com.android.settings"),
        AppMatcher.App("软件包安装程序", "com.android.packageinstaller"), AppMatcher.App("X", "x.one"))
    case("apps mentioned in the goal are found locally in order, longest name wins") {
        check(AppMatcher.inGoal("先在小红书搜 iPhone 评测，再记到备忘录", apps) == listOf("com.xingin.xhs", "com.miui.notes"))
        check(AppMatcher.inGoal("用高德地图查路线", apps) == listOf("com.autonavi.minimap"))   // 不再额外匹配“地图”
        check(AppMatcher.inGoal("打开软件包安装程序", apps).isEmpty())                       // 安装器永不选择
        check(AppMatcher.inGoal("X 光片", apps).isEmpty())                                 // 一个字的名字不匹配
    }
    case("model app names resolve only when unambiguous and never to blocked apps") {
        check(AppMatcher.resolve("小红书", apps) == "com.xingin.xhs")
        check(AppMatcher.resolve("com.miui.notes", apps) == "com.miui.notes")
        check(AppMatcher.resolve("高德", apps) == "com.autonavi.minimap")
        check(AppMatcher.resolve("地图", apps) == "com.map.a")                             // 精确名优先
        check(AppMatcher.resolve("软件包安装程序", apps) == null && AppMatcher.resolve("银行", apps) == null)
    }
    case("new apps join the allowlist only through explicit authorization, bounded") {
        val ask = base.copy(askForApps = true)
        check(runCatching { base.copy(agentMode = false, askForApps = true) }.isFailure)
        val e = ExplorerEngine(SessionState(ask, "t", 0, 0, 1))
        check(e.followApp("com.xingin.xhs", 0).not())                                    // 未授权不跟随
        check(e.authorizeApp("com.xingin.xhs") && e.state.config.extraPackages == listOf("b.maps", "com.xingin.xhs"))
        check(e.followApp("com.xingin.xhs", 10) && e.state.config.targetPackage == "com.xingin.xhs")
        check(!e.authorizeApp("com.android.packageinstaller") && !e.authorizeApp("a.notes"))
        check(!ExplorerEngine(SessionState(base, "t2", 0, 0, 1)).authorizeApp("com.xingin.xhs"))  // 未开启时不能加入
        check(CheckpointCodec.decode(CheckpointCodec.encode(SessionState(ask, "run-y", 0, 0, 1))).config.askForApps)
    }
    case("system settings cannot be resolved or launched even from a prior allowlist") {
        val settings = "com.android.settings"
        val full = base.copy(fullAccess = true, extraPackages = listOf(settings))
        val engine = ExplorerEngine(SessionState(full, "settings", 0, 0, 1))
        check(AppMatcher.inGoal("打开设置", apps).isEmpty())
        check(AppMatcher.resolve("设置", apps) == null)
        check(ExplorerEngine(SessionState(base.copy(fullAccess = true), "settings-auth", 0, 0, 1)).authorizeApp(settings).not())
        check(engine.next(obs("a.notes"), 0, ruleEvaluation = open(settings)).kind == ActionKind.WAIT)
        check(!GamePolicy.permits(Action(ActionKind.OPEN_APP, "RULE", pageId = "p", purpose = "rule", text = settings),
            obs("a.notes"), full, atDispatch = true))
    }
}
