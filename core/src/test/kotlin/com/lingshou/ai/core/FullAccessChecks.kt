package com.lingshou.ai.core

fun fullAccessChecks(case: (String, () -> Unit) -> Unit) {
    permissionPromptChecks(case)
    val full = RunConfig("a.chat", aiEnabled = true, rulesText = "给小王回复：明天见", agentMode = true, fullAccess = true)
    val send = Target("s", "", "发送"); val del = Target("d", "", "删除"); val pay = Target("p", "", "确认支付")
    val chat = Target("m", "a:id/chat_input", "", editable = true, hint = "说点什么")
    val o = Observation("a.chat", "p", "c", listOf("聊天", "密码"), listOf(send, del, pay, chat.copy(sensitive = true)), hasSensitiveInput = true)
    fun click(t: Target, confirmed: Boolean = false) = Action(ActionKind.CLICK, "RULE_DECISION_1", t.key, "p", "rule",
        confirmed = confirmed, confirmedContentId = if (confirmed) o.contentId else "")

    case("tapping an input field is refused with advice to type into it instead") {
        val title = Target("t", "", "", sensitive = true, editable = true, hint = "填写标题会有更多赞哦")
        val page = Observation("a.chat", "pub", "c1", listOf("发布笔记"), listOf(title, Target("go", "", "发布笔记")), hasSensitiveInput = true)
        val e = ExplorerEngine(SessionState(full, "run-in", 0, 0, 1))
        val a = e.next(page, 0, ruleEvaluation = RuleEvaluation(RuleDecision(1, ActionKind.CLICK, "t", confidence = 1.0), "pub", "c1", 0, 0))
        check(a.reason == "RULE_TARGET_NOT_ALLOWED") { a.reason }
        check(e.modelContext().contains("type_text") && e.modelContext().contains("填写标题")) { e.modelContext() }
        // 没开放输入时只说明不能点，不提示 type_text。
        val strict = RunConfig("a.chat", aiEnabled = true, rulesText = "发布笔记", agentMode = true, relaxedMode = true)
        val s = ExplorerEngine(SessionState(strict, "run-in2", 0, 0, 1))
        s.next(page, 0, ruleEvaluation = RuleEvaluation(RuleDecision(1, ActionKind.CLICK, "t", confidence = 1.0), "pub", "c1", 0, 0))
        check(s.modelContext().contains("输入框不能点击") && !s.modelContext().contains("type_text")) { s.modelContext() }
    }
    case("full access needs Agent mode and implies relaxed, typing and apps on request") {
        check(runCatching { full.copy(agentMode = false) }.isFailure)
        check(full.relaxed && full.effectiveTyping == TypingPermission.ALLOW && full.appsOnRequest)
        check(CheckpointCodec.decode(CheckpointCodec.encode(SessionState(full, "run-f", 0, 0, 1))).config.fullAccess)
    }
    case("full access taps send and delete directly; money taps need a confirmed action at dispatch") {
        check(GamePolicy.clickVerdict(send, full) == GamePolicy.Verdict.ALLOW && GamePolicy.clickVerdict(del, full) == GamePolicy.Verdict.ALLOW)
        check(GamePolicy.clickVerdict(pay, full) == GamePolicy.Verdict.ASK)
        check(GamePolicy.permits(click(send), o, full, atDispatch = true))           // 页面上的“密码”字样和输入框不阻塞
        check(GamePolicy.permits(click(pay), o, full))                              // 引擎可以发出，等待确认
        check(!GamePolicy.permits(click(pay), o, full, atDispatch = true))          // 未确认不能派发
        check(GamePolicy.permits(click(pay, confirmed = true), o, full, atDispatch = true))
        check(!GamePolicy.permits(click(pay, confirmed = true), o.copy(contentId = "changed"), full, atDispatch = true))
        check(!GamePolicy.permits(click(pay, confirmed = true).copy(confirmedContentId = ""), o, full, atDispatch = true))
        // 没开完全放开时，发送/删除仍是底线
        val relaxed = full.copy(fullAccess = false, relaxedMode = true)
        check(!GamePolicy.permits(click(send), o, relaxed) && !GamePolicy.permits(click(del), o, relaxed))
    }
    case("full access types and submits in ordinary fields but never credentials") {
        check(TypingPolicy.check(full, chat, "明天见") == TypingPolicy.Verdict.ALLOW)
        check(TypingPolicy.submitAllowed(full, chat) && !TypingPolicy.submitAllowed(chat))
        check(TypingPolicy.check(full, chat, "13800138000") == TypingPolicy.Verdict.ALLOW)          // 手机号可以
        check(TypingPolicy.check(full, chat, "6222020200112233445") == TypingPolicy.Verdict.DENY)   // 卡号不行
        check(TypingPolicy.check(full, Target("w", "", "", editable = true, hint = "请输入密码"), "x") == TypingPolicy.Verdict.DENY)
        check(!TypingPolicy.submitAllowed(full, Target("v", "a:id/sms_code", "", editable = true)))
    }
    case("full access opens apps without per-app confirmation but never installers") {
        val e = ExplorerEngine(SessionState(full, "t", 0, 0, 1))
        check(e.authorizeApp("com.miui.notes") && !e.authorizeApp("com.android.packageinstaller"))
    }
    case("only outgoing-money taps ask; viewing and receiving money do not") {
        val outgoing = listOf("确认支付", "立即付款", "转账", "发红包", "塞钱进红包", "充值", "立即购买", "提交订单", "去结算",
            "提现", "开通免密支付", "Pay", "Pay now", "Transfer", "Checkout", "Withdraw", "Top up", "Place order",
            "账单明细 · 立即付款", "支付宝付款", "收款方：小王 · 转账", "View payment history · Pay now")
        val relaxed = full.copy(fullAccess = false, relaxedMode = true)
        val boxes = full.copy(visionGesturesEnabled = true)
        for (label in outgoing) {
            val target = pay.copy(label = label)
            val page = o.copy(targets = listOf(target))
            check(GamePolicy.money(label)) { label }
            check(GamePolicy.clickVerdict(target, full) == GamePolicy.Verdict.ASK) { label }
            check(!GamePolicy.permits(click(target), page, full, atDispatch = true)) { label }
            check(GamePolicy.permits(click(target, confirmed = true), page, full, atDispatch = true)) { label }
            check(!GamePolicy.permits(click(target), page, relaxed)) { label }
            check(VisionPolicy.allowedTarget(boxes, VisionHint("NORMAL", label, VisionBox(100, 100, 200, 200), 1.0)) == null) { label }
        }
        for (label in listOf("支付宝", "购买记录", "账单明细", "已支付", "领红包", "拆红包", "查看红包", "收款", "发送",
            "删除", "搜索", "Payment history", "View transfer details", "Transfer history", "账单明细 · 支付宝")) {
            check(!GamePolicy.money(label)) { label }
            check(GamePolicy.clickVerdict(pay.copy(label = label), full) == GamePolicy.Verdict.ALLOW) { label }
        }
    }
}
