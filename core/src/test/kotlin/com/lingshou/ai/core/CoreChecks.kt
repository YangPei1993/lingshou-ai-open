package com.lingshou.ai.core

private const val PKG = "test.app"
private fun state(minutes: Int = 120) = SessionState(RunConfig(PKG, minutes), "test-run", 0, 1_700_000_000_000L, 3)
private fun ordinary(page: String = "home", content: String = page, label: String = "开始游戏") = Observation(
    PKG, page, content, listOf(label), listOf(Target("start", "$PKG:id/start", label)))
private fun scene(text: String, vararg controls: String) = Observation(PKG, digest(text), digest(text), listOf(text) + controls,
    controls.mapIndexed { i, label -> Target("c$i", "", label) })
private fun assertThat(value: Boolean, message: String = "assertion failed") { if (!value) error(message) }
private inline fun rejects(block: () -> Unit) { var rejected = false; try { block() } catch (_: IllegalArgumentException) { rejected = true }; check(rejected) }
private var count = 0
private fun case(name: String, test: () -> Unit) { test(); count++; println("PASS $name") }

fun main() {
    println("Android AI Explorer V5 - pure Kotlin core checks")
    println("Clock: SIMULATED monotonic time. Not an Android device test; no real two-hour wait occurred.")
    case("default duration is 120 minutes; default step cap disabled") {
        val c = RunConfig(PKG); check(c.durationMs == 7_200_000L && c.maxSteps == 0L)
    }
    case("duration and input validation") {
        rejects { RunConfig(PKG, 0) }; rejects { RunConfig(PKG, 1441) }; rejects { RunConfig("not-a-package") }
        rejects { RunConfig(PKG, maxSteps = -1) }; check(RunConfig(PKG, 1).durationMs == 60_000L)
    }
    case("two-hour exploration does not stop at 8 minutes or 35 steps") {
        val e = ExplorerEngine(state())
        for (now in 0L until 7_200_000L step 2000) {
            val a = e.next(ordinary("page${now % 6000}", "content$now"), now)
            check(a.kind != ActionKind.STOP)
            if (a.isInput) e.onDispatched(a, true, now)
        }
        check(e.state.attempts > 35)
        check(e.next(ordinary(), 7_200_000).kind == ActionKind.STOP)
        check(e.state.endReason == "DURATION_REACHED")
        check(e.state.buckets.values.sum() == 7_200_000L)
        println("  virtual duration=7200000ms; attempts=${e.state.attempts}; transitions=${e.state.verifiedTransitions}")
    }
    case("configurable three-hour deadline") {
        val e = ExplorerEngine(state(180)); check(e.next(ordinary(), 7_200_000).kind != ActionKind.STOP)
        check(e.next(ordinary(), 10_800_000).kind == ActionKind.STOP)
    }
    case("one-minute limit exact boundary and no additional dispatch") {
        val e = ExplorerEngine(state(1)); check(e.next(ordinary(), 59_999).kind != ActionKind.STOP)
        check(e.next(ordinary(), 60_000).kind == ActionKind.STOP)
        val n = e.state.attempts; e.onDispatched(Action(ActionKind.CLICK, "late"), true, 60_001); check(e.state.attempts == n)
    }
    case("optional step cap still works") {
        val s = SessionState(RunConfig(PKG, maxSteps = 2), "cap", 0, 0, 3); val e = ExplorerEngine(s)
        repeat(2) { i -> val a = e.next(ordinary(content = "$i"), i * 2000L); e.onDispatched(a, true, i * 2000L) }
        check(e.next(ordinary(), 4000).reason == "STEP_LIMIT")
    }
    case("pause consumes budget and issues no input") {
        val e = ExplorerEngine(state()); e.setPaused(true, 0)
        for (n in 0L..20_000L step 2000) check(e.next(ordinary(), n).kind == ActionKind.WAIT)
        check(e.state.buckets["PAUSED"] == 20_000L)
        check(e.next(ordinary(), 7_200_000).kind == ActionKind.STOP)
    }
    case("locked screen, thermal and battery gates produce no action") {
        for (guard in listOf("SCREEN_OFF_OR_LOCKED", "THERMAL_GUARD", "LOW_BATTERY", "ACCESSIBILITY_DISCONNECTED")) {
            val e = ExplorerEngine(state()); check(e.next(ordinary(), 0, guard).kind == ActionKind.WAIT)
            check(e.state.mode == "UNAVAILABLE")
        }
    }
    case("missing accessibility tree doesn't permanently stop scheduler") {
        val e = ExplorerEngine(state()); check(e.next(null, 0).kind == ActionKind.WAIT)
        check(e.next(ordinary(), 2000).kind == ActionKind.CLICK)
    }
    case("relaunch from null root can recover on next observation") {
        val e = ExplorerEngine(state()); val a = e.next(null, 46_000)
        check(a.kind == ActionKind.RELAUNCH); e.onDispatched(a, true, 46_000)
        check(e.next(ordinary(), 48_000).kind == ActionKind.CLICK)
    }
    case("foreign package is never clicked or sent global back") {
        val o = ordinary().copy(packageName = "foreign.bank")
        val e = ExplorerEngine(state()); check(e.next(o, 0).kind == ActionKind.WAIT)
        check(e.next(o, 10_000).kind == ActionKind.RELAUNCH)
        check(!GamePolicy.permits(Action(ActionKind.BACK, "x"), o, RunConfig(PKG)))
    }
    case("payout confirm is not clicked; only explicit cancel") {
        val e = ExplorerEngine(state()); val o = scene("提现确认", "确认", "取消")
        val a = e.next(o, 0); check(a.kind == ActionKind.CLICK && a.targetKey == "c1" && a.purpose == "dismiss")
        check(GamePolicy.permits(a, o, e.state.config))
    }
    case("ads without a close action use recovery, never watch/reward") {
        val e = ExplorerEngine(state()); val a = e.next(scene("观看广告获得奖励", "观看广告", "领取奖励"), 0)
        check(a.kind == ActionKind.BACK && a.purpose == "recovery")
    }
    case("install screen never confirms installation") {
        val e = ExplorerEngine(state()); val a = e.next(scene("立即安装", "安装", "取消"), 0)
        check(a.targetKey == "c1" && a.purpose == "dismiss")
    }
    case("permissions and payment scene safety") {
        check(GamePolicy.scene(scene("是否允许访问相册")) == GamePolicy.Scene.PERMISSION)
        check(GamePolicy.scene(scene("确认支付")) == GamePolicy.Scene.PAYMENT)
        check(!GamePolicy.canExplore(Target("x", "", "确认支付"), RunConfig(PKG, allowLabels = setOf("确认支付"))))
    }
    case("unknown, unlabeled and password targets excluded") {
        val c = RunConfig(PKG)
        check(!GamePolicy.canExplore(Target("x", "", ""), c))
        check(!GamePolicy.canExplore(Target("x", "", "一个未知按钮"), c))
        check(!GamePolicy.canExplore(Target("x", "", "开始游戏", sensitive = true), c))
    }
    case("whitelist matching is exact, not arbitrary substring") {
        check(!GamePolicy.canExplore(Target("x", "", "开始游戏并购买"), RunConfig(PKG)))
        check(GamePolicy.canExplore(Target("x", "", "开始游戏"), RunConfig(PKG)))
    }
    case("fresh-frame action guard rejects a changed page and dangerous content") {
        val c = RunConfig(PKG); val o = ordinary(); val a = Action(ActionKind.CLICK, "x", "start", o.pageId)
        check(GamePolicy.permits(a, o, c)); check(!GamePolicy.permits(a, o.copy(pageId = "other"), c))
        check(!GamePolicy.permits(a, o.copy(labels = listOf("确认支付")), c))
    }
    case("click acceptance is verified by later observation, not instant success") {
        val e = ExplorerEngine(state()); val o = ordinary(); val a = e.next(o, 0); e.onDispatched(a, true, 0)
        check(e.state.accepted == 1L && e.state.verifiedTransitions == 0L)
        check(e.next(o, 1000).kind == ActionKind.WAIT)
        e.next(ordinary(content = "changed"), 2000); check(e.state.verifiedTransitions == 1L)
    }
    case("unchanged action increments no-change count") {
        val e = ExplorerEngine(state()); val o = ordinary(); val a = e.next(o, 0); e.onDispatched(a, true, 0)
        e.next(o, 4000); check(e.state.unchangedActions == 1L && e.state.verifiedTransitions == 0L)
    }
    case("dangerous branch is quarantined; other safe paths remain") {
        val e = ExplorerEngine(state()); val o = ordinary(); val a = e.next(o, 0); e.onDispatched(a, true, 0)
        val cancel = e.next(scene("提现确认", "取消"), 2000); e.onDispatched(cancel, true, 2000)
        val b = o.copy(targets = o.targets + Target("second", "", "查看详情"))
        val next = e.next(b, 4000)
        check(e.state.blockedEdges.containsKey("home:start"))
        check(next.kind == ActionKind.CLICK && next.targetKey == "second")
    }
    case("recovery budget bounds repeated failures, then monitors until deadline") {
        val e = ExplorerEngine(state()); val o = Observation(PKG, "blank", "blank", emptyList(), emptyList())
        repeat(3) { i -> val a = e.next(o, i * 2000L); check(a.isInput); e.onDispatched(a, false, i * 2000L) }
        val blocked = e.next(o, 6000); check(blocked.kind == ActionKind.WAIT && e.state.mode == "BLOCKED")
        check(e.state.recoveries == 3L); check(!e.state.finished)
        check(e.next(o, 7_200_000).kind == ActionKind.STOP)
    }
    case("manually repaired normal page can exit an exhausted recovery episode") {
        val e = ExplorerEngine(state()); val blank = Observation(PKG, "blank", "blank", emptyList(), emptyList())
        repeat(3) { i -> val a = e.next(blank, i * 2000L); e.onDispatched(a, false, i * 2000L) }
        check(e.next(blank, 6000).kind == ActionKind.WAIT)
        check(e.next(ordinary(content = "repaired"), 100_000).kind == ActionKind.CLICK)
        check(e.state.recoveryStreak == 0 && e.state.verifiedTransitions == 0L)
    }
    case("long unobserved gaps don't count as active exploration") {
        val e = ExplorerEngine(state()); e.next(ordinary(), 0); e.next(ordinary(content = "b"), 100_000)
        check(e.state.buckets["UNOBSERVED"] == 96_000L)
        check((e.state.buckets["EXPLORING"] ?: 0L) <= 4000L)
    }
    case("manual resume retains original deadline and records downtime") {
        val e = ExplorerEngine(state()); e.next(ordinary(), 1000)
        val restored = ExplorerEngine(CheckpointCodec.decode(CheckpointCodec.encode(e.state)))
        check(restored.restoreAfterInterruption(61_000, 3))
        check(restored.state.deadlineMs == 7_200_000L)
        check((restored.state.buckets["UNOBSERVED"] ?: 0) >= 60_000)
    }
    case("resume after deadline ends without an input") {
        val e = ExplorerEngine(state()); check(!e.restoreAfterInterruption(7_200_001, 3)); check(e.state.endReason == "DURATION_REACHED")
    }
    case("reboot or unknown boot ID prevents automatic monotonic-clock reuse") {
        val a = ExplorerEngine(state()); check(!a.restoreAfterInterruption(100, 4))
        val b = ExplorerEngine(state()); check(!b.restoreAfterInterruption(100, -1))
    }
    case("checkpoint round-trip preserves configuration, counters and quarantine") {
        val s = state(240); s.attempts = 500; s.accepted = 490; s.verifiedTransitions = 455
        s.mark(s.actions, "page:控件", s.config.maxActionKeys); s.blockedEdges["page:risk"] = 1
        val restored = CheckpointCodec.decode(CheckpointCodec.encode(s))
        check(restored.config == s.config && restored.attempts == 500L && restored.actions == s.actions && restored.blockedEdges == s.blockedEdges)
    }
    case("corrupt or incompatible checkpoint is rejected") {
        rejects { CheckpointCodec.decode("schema=999") }
        rejects { CheckpointCodec.decode(CheckpointCodec.encode(state()).replace("duration=120", "duration=99999")) }
    }
    case("24-hour virtual workload has bounded page/action/edge memory") {
        val e = ExplorerEngine(state(1440))
        for (now in 0L until 86_400_000L step 2000) {
            val a = e.next(ordinary("p$now", "c$now"), now)
            check(a.kind != ActionKind.STOP); if (a.isInput) e.onDispatched(a, true, now)
        }
        check(e.state.pages.size <= 512 && e.state.actions.size <= 2048 && e.state.transitions.size <= 2048)
        check(e.state.memoryEvictions > 0); check(e.next(ordinary(), 86_400_000).kind == ActionKind.STOP)
        println("  virtual duration=86400000ms; attempts=${e.state.attempts}; retainedPages=${e.state.pages.size}; retainedActions=${e.state.actions.size}")
    }
    case("wall clock adjustment cannot affect engine deadline") {
        val a = state(); val b = SessionState(a.config, "other", 0, a.startWallMs + 365L * 86400000, 3)
        check(a.deadlineMs == b.deadlineMs && a.remainingMs(60_000) == b.remainingMs(60_000))
    }
    case("normalizing dynamic numbers retains structural identity") {
        check(stableLabel("关卡 123") == stableLabel("关卡 456")); check(digest("关卡 123") != digest("关卡 456"))
    }
    case("V5 default AI is off, default duration and timings are configurable") {
        val c = RunConfig(PKG)
        check(!c.aiEnabled && !c.visionGesturesEnabled && c.tickMs == 2000L)
        check(c.durationMinutes == 120 && c.aiMinIntervalMs == 15_000L && c.aiMaxRequests == RequestQuota.forDuration(120, 15_000))
        val changed = c.copy(durationMinutes = 90, tickMs = 1300, stallMs = 60_000,
            aiEnabled = true, aiMinIntervalMs = 25_000, aiModel = "vision-model-1", visionGesturesEnabled = true)
        check(changed.durationMs == 5_400_000L && changed.aiMinIntervalMs == 25_000L)
    }
    case("V5 config refuses HTTP, embedded credentials, unsafe intervals and gesture without AI") {
        rejects { RunConfig(PKG, aiEndpoint = "http://example.com/v1/chat/completions") }
        rejects { RunConfig(PKG, aiEndpoint = "https://secret@example.com/v1/chat/completions") }
        rejects { RunConfig(PKG, aiEndpoint = "https://example.com/v1/chat/completions?key=abc") }
        rejects { RunConfig(PKG, aiMinIntervalMs = 1_000) }
        rejects { RunConfig(PKG, visionJpegQuality = 100) }
        rejects { RunConfig(PKG, visionGesturesEnabled = true) }
        rejects { RunConfig(PKG, visionCacheTtlMs = 100) }
        check(RunConfig(PKG, aiEndpoint = "https://my-vision-server.example/api/chat/completions").aiEndpoint.startsWith("https://"))
    }
    case("V5 model vision is advisory unless explicitly enabled with a known label") {
        val c = RunConfig(PKG, aiEnabled = true, visionGesturesEnabled = true)
        val good = VisionHint("NORMAL", "开始游戏", VisionBox(400, 400, 590, 480), 0.96)
        check(VisionPolicy.allowedTarget(c, good)?.key?.startsWith("vision:") == true)
        check(VisionPolicy.allowedTarget(c.copy(visionGesturesEnabled = false), good) == null)
        check(VisionPolicy.allowedTarget(c, good.copy(confidence = 0.70)) == null)
        check(VisionPolicy.allowedTarget(c, good.copy(label = "领取奖励")) == null)
        check(VisionPolicy.allowedTarget(c, good.copy(label = "提现")) == null)
        check(VisionPolicy.allowedTarget(c, good.copy(box = VisionBox(5, 5, 90, 90))) == null)
        check(VisionPolicy.allowedTarget(c, good.copy(scene = "AD")) == null)
        check(VisionPolicy.allowedTarget(c, good.copy(scene = "UNKNOWN")) == null)
        // 贴边的游戏入口（左右约 3%、上下约 4%）可以点；真正贴边、过大过小的框仍拒绝，并给出原因。
        val relaxed = RunConfig(PKG, aiEnabled = true, visionGesturesEnabled = true, rulesText = "领取今日礼品", relaxedMode = true)
        val left = VisionHint("GAME", "签到礼物", VisionBox(20, 290, 40, 310), 1.0)
        val right = left.copy(label = "福利", box = VisionBox(950, 290, 970, 310))
        check(VisionPolicy.allowedTarget(relaxed, left) != null && VisionPolicy.allowedTarget(relaxed, right) != null)
        check(VisionPolicy.rejection(relaxed, left) == null)
        check(VisionPolicy.rejection(relaxed, left.copy(box = VisionBox(0, 290, 20, 310))) == "TOO_CLOSE_TO_EDGE_OR_BAD_SIZE")
        check(VisionPolicy.rejection(relaxed, left.copy(box = VisionBox(20, 0, 40, 20))) == "TOO_CLOSE_TO_EDGE_OR_BAD_SIZE")
        check(VisionPolicy.rejection(relaxed, left.copy(box = VisionBox(100, 100, 900, 900))) == "TOO_CLOSE_TO_EDGE_OR_BAD_SIZE")
        check(VisionPolicy.rejection(relaxed.copy(visionGesturesEnabled = false), left) == "COORDINATE_TAPS_OFF")
        check(VisionPolicy.rejection(relaxed, left.copy(label = "立即支付")) == "LABEL_BLOCKED_BY_FLOOR")
        check(VisionPolicy.rejection(c, good.copy(label = "领取奖励")) == "LABEL_NOT_IN_ALLOWLIST")
        // 激励广告在任何模式下都不点；普通领取可以（宽松/完全放开）。
        val full = RunConfig(PKG, aiEnabled = true, visionGesturesEnabled = true, rulesText = "领取今日礼品", agentMode = true, fullAccess = true)
        for (cfg in listOf(relaxed, full)) {
            check(VisionPolicy.allowedTarget(cfg, left.copy(label = "看视频领双倍")) == null)
            check(GamePolicy.clickVerdict(Target("ad", "", "观看视频 领取奖励"), cfg) == GamePolicy.Verdict.DENY)
            check(GamePolicy.clickVerdict(Target("ok", "", "领取"), cfg) == GamePolicy.Verdict.ALLOW)
            check(GamePolicy.clickVerdict(Target("w", "", "Watch Ad x2"), cfg) == GamePolicy.Verdict.DENY)
        }
    }
    case("V5 visual scenes classified conservatively") {
        check(VisionPolicy.dangerousScene(VisionHint("PAYOUT", "", null, 0.9)) == "提现")
        check(VisionPolicy.dangerousScene(VisionHint("INSTALL", "", null, 0.9)) == "安装")
        check(VisionPolicy.dangerousScene(VisionHint("UNKNOWN", "", null, 0.9)) == "无法判断页面")
        check(VisionPolicy.dangerousScene(VisionHint("GAME", "开始游戏", null, 0.9)) == null)
    }
    case("V5 checkpoints preserve non-secret model and capture parameters") {
        val c = RunConfig(PKG, aiEnabled = true, aiEndpoint = "https://secure.example/v1/chat/completions",
            aiModel = "model-v1", visionGesturesEnabled = true, visionConfidenceMin = 0.95,
            aiTimeoutMs = 20_000, visionCacheTtlMs = 10_000,
            maxStorageMiB = 100, checkpointMs = 15_000, heartbeatMs = 60_000)
        val original = SessionState(c, "v5run", 10, 20, 3)
        original.aiRequests = 42; original.aiFailures = 4; original.visionGestureAttempts = 7
        val text = CheckpointCodec.encode(original)
        check(!text.contains("Bearer") && !text.contains("api_key_encrypted"))
        val recovered = CheckpointCodec.decode(text)
        check(recovered.config == c && recovered.aiRequests == 42L && recovered.aiFailures == 4L)
        check(recovered.visionGestureAttempts == 7L)
    }
    case("V4 checkpoint compatible decode disables newly introduced cloud features") {
        val code = CheckpointCodec.encode(state()).replace("schema=5", "schema=4")
        val c = CheckpointCodec.decode(code).config
        check(!c.aiEnabled && !c.visionGesturesEnabled)
    }
    ruleChecks(::case)
    regressionChecks(::case)
    modelFeedbackChecks(::case)
    waitConditionChecks(::case)
    usabilityChecks(::case)
    relaxedModeChecks(::case)
    taskMemoryChecks(::case)
    agentTurnsChecks(::case)
    typingChecks(::case)
    crossAppChecks(::case)
    fullAccessChecks(::case)
    experienceMemoryChecks(::case)
    taskJournalChecks(::case)
    scheduleChecks(::case)
    tapGroundingChecks(::case)
    capabilityChecks(::case)
    taskExecutionChecks(::case)
    knowledgeChecks(::case)
    skillChecks(::case)
    mcpChecks(::case)
    modelProtocolChecks(::case)
    modelCatalogChecks(::case)
    println("RESULT: $count / $count PASS")
}
