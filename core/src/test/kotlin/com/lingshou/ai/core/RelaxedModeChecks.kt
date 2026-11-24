package com.lingshou.ai.core

fun relaxedModeChecks(case: (String, () -> Unit) -> Unit) {
    val strict = RunConfig("com.tencent.mm", aiEnabled = true, rulesText = "打开第一个有未读的会话", allowLabels = setOf("下一关"))
    val relaxed = strict.copy(relaxedMode = true)
    // 消息预览里带“验证码”“支付”，页面上有搜索输入框。
    val chats = Observation("com.tencent.mm", "chats", "c1",
        listOf("微信", "张三", "你的验证码是 1234", "微信支付", "李四"),
        listOf(Target("t1", "", "张三"), Target("t2", "", "微信支付"), Target("s", "", "", sensitive = true),
            Target("send", "", "发送"), Target("rp", "", "红包"), Target("del", "", "删除")),
        hasSensitiveInput = true)
    fun eval(at: Long, key: String, kind: ActionKind = ActionKind.CLICK) =
        RuleEvaluation(RuleDecision(1, kind, key, confidence = 1.0), "chats", "c1", at, at)

    case("strict mode blocks the page on message-preview keywords and input boxes") {
        check(GamePolicy.ruleBlock(chats, strict) == "RULE_SENSITIVE_INPUT")
        check(!GamePolicy.pageSafe(chats, strict) && PerceptionPolicy.plan(strict, chats) == null)
        check(ExplorerEngine(SessionState(strict, "s", 0, 0, 1)).next(chats, 0, ruleEvaluation = eval(0, "t1")).reason == "RULE_SENSITIVE_INPUT")
    }
    case("relaxed mode removes page blocks and the allowlist for ordinary buttons") {
        check(relaxed.relaxed && GamePolicy.ruleBlock(chats, relaxed) == null && GamePolicy.pageSafe(chats, relaxed))
        check(PerceptionPolicy.plan(relaxed, chats) != null)
        val a = ExplorerEngine(SessionState(relaxed, "r", 0, 0, 1)).next(chats, 0, ruleEvaluation = eval(0, "t1"))
        check(a.kind == ActionKind.CLICK && a.targetKey == "t1" && GamePolicy.permits(a, chats, relaxed))
    }
    case("relaxed mode still never clicks pay, send, red packet, delete or input targets") {
        for (key in listOf("t2", "send", "rp", "del", "s")) {
            val e = ExplorerEngine(SessionState(relaxed, "r-$key", 0, 0, 1))
            check(e.next(chats, 0, ruleEvaluation = eval(0, key)).reason == "RULE_TARGET_NOT_ALLOWED") { key }
            check(!GamePolicy.permits(Action(ActionKind.CLICK, "RULE_DECISION_1", key, "chats", "rule"), chats, relaxed)) { key }
        }
        listOf("转账", "立即登录", "允许访问", "安装", "Send", "Pay now", "清空聊天记录").forEach { check(GamePolicy.irreversible(it)) { it } }
        listOf("张三", "通讯录", "发现", "我", "返回").forEach { check(!GamePolicy.irreversible(it)) { it } }
    }
    case("unlabeled controls (photo thumbnails) are tappable only in relaxed/full access on pages with no risky text") {
        val picker = Observation("com.xingin.xhs", "picker", "p1", listOf("关闭", "全部", "草稿箱", "照片", "下一步"),
            listOf(Target("close", "", "关闭"), Target("e21", "", ""), Target("e22", "", ""), Target("next", "", "下一步")))
        val xhs = relaxed.copy(targetPackage = "com.xingin.xhs")
        val tap = Action(ActionKind.CLICK, "RULE_DECISION_1", "e21", "picker", "rule")
        check(GamePolicy.permits(tap, picker, xhs) && GamePolicy.permits(tap, picker, xhs, atDispatch = true))
        check(GamePolicy.permits(tap, picker, xhs.copy(relaxedMode = false, fullAccess = true, agentMode = true)))
        val a = ExplorerEngine(SessionState(xhs, "u1", 0, 0, 1)).next(picker, 0,
            ruleEvaluation = RuleEvaluation(RuleDecision(1, ActionKind.CLICK, "e21", confidence = 1.0), "picker", "p1", 0, 0))
        check(a.kind == ActionKind.CLICK && a.targetKey == "e21") { a.reason }
        // 严格模式、非规则用途、探索模式：仍然不点无字控件。
        check(!GamePolicy.permits(tap, picker, xhs.copy(relaxedMode = false, allowLabels = setOf("关闭"))))
        check(!GamePolicy.permits(tap.copy(purpose = "explore"), picker, xhs))
        check(!GamePolicy.canExplore(Target("e21", "", ""), xhs))
        // 页面上出现付款、发送、删除、登录、广告等任一文字，无字控件一律不点（可能就是那个图标）。
        for (word in listOf("立即支付", "发送", "删除", "登录", "看视频领奖励", "安装", "红包", "立即购买")) {
            val risky = picker.copy(labels = picker.labels + word)
            check(!GamePolicy.permits(tap, risky, xhs)) { word }
            val riskyTarget = picker.copy(targets = picker.targets + Target("x", "", word))
            check(!GamePolicy.permits(tap, riskyTarget, xhs)) { "target $word" }
        }
        check(!GamePolicy.permits(tap, picker.copy(targets = picker.targets + Target("in", "", "", editable = true, hint = "输入支付密码")), xhs))
        // 输入框、敏感控件、截断的控件树、几乎没有文字的页面（如纯画布）都不行。
        check(!GamePolicy.permits(tap, picker.copy(targets = listOf(Target("e21", "", "", editable = true))), xhs))
        check(!GamePolicy.permits(tap, picker.copy(targets = listOf(Target("e21", "", "", sensitive = true))), xhs))
        check(!GamePolicy.permits(tap, picker.copy(complete = false), xhs))
        check(!GamePolicy.permits(tap, picker.copy(labels = listOf("关闭")), xhs))
        check(!GamePolicy.permits(tap, picker.copy(hasSensitiveInput = true), xhs))
        // 被拒时告诉模型原因：控件没有文字。
        val e = ExplorerEngine(SessionState(xhs, "u2", 0, 0, 1))
        val denied = e.next(picker.copy(labels = picker.labels + "发送"), 0,
            ruleEvaluation = RuleEvaluation(RuleDecision(1, ActionKind.CLICK, "e21", confidence = 1.0), "picker", "p1", 0, 0))
        check(denied.reason == "RULE_TARGET_NOT_ALLOWED")
    }
    case("relaxed mode applies only to rule mode; exploration keeps the strict allowlist") {
        val explore = relaxed.copy(rulesText = "")
        check(!explore.relaxed && !GamePolicy.pageSafe(chats, explore))
        check(!GamePolicy.canExplore(Target("t1", "", "张三"), explore))
        check(GamePolicy.canExplore(Target("t1", "", "张三"), relaxed))
    }
    case("relaxed visual clicks ignore model page scenes but keep the target floor") {
        val c = relaxed.copy(visionGesturesEnabled = true)
        val box = VisionBox(100, 200, 300, 260)
        check(VisionPolicy.dangerousScene(VisionHint("LOGIN", "张三", box, 0.99), c) == null)
        check(VisionPolicy.allowedTarget(c, VisionHint("UNKNOWN", "张三", box, 0.99)) != null)
        check(VisionPolicy.allowedTarget(c, VisionHint("NORMAL", "发送", box, 0.99)) == null)
        check(VisionPolicy.dangerousScene(VisionHint("LOGIN", "张三", box, 0.99), strict.copy(visionGesturesEnabled = true)) == "登录")
    }
    case("truncated UI trees block strict rule mode but relaxed mode uses what was read") {
        val partial = chats.copy(complete = false, hasSensitiveInput = false, targets = listOf(Target("t1", "", "张三")), labels = listOf("张三"))
        check(ExplorerEngine(SessionState(strict.copy(allowLabels = setOf("张三")), "p1", 0, 0, 1)).next(partial, 0, ruleEvaluation = eval(0, "t1")).reason == "RULE_INCOMPLETE_OBSERVATION")
        val a = ExplorerEngine(SessionState(relaxed, "p2", 0, 0, 1)).next(partial, 0, ruleEvaluation = eval(0, "t1"))
        check(a.kind == ActionKind.CLICK && GamePolicy.permits(a, partial, relaxed) && PerceptionPolicy.plan(relaxed, partial) != null)
        check(!GamePolicy.permits(a, partial, strict) && PerceptionPolicy.plan(strict, partial) == null)
    }
    case("relaxed flag survives checkpoints and old checkpoints default to strict") {
        val s = SessionState(relaxed, "ck", 0, 0, 1)
        check(CheckpointCodec.decode(CheckpointCodec.encode(s)).config.relaxedMode)
        check(!CheckpointCodec.decode(CheckpointCodec.encode(s).replace("relaxedMode=true", "")).config.relaxedMode)
    }
}
