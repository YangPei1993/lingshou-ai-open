package com.lingshou.ai.core

fun typingChecks(case: (String, () -> Unit) -> Unit) {
    val base = RunConfig("test.app", aiEnabled = true, rulesText = "在小红书搜索 iPhone duo 评测并整理", relaxedMode = true, agentMode = true)
    val search = Target("s", "app:id/search_input", "", editable = true, hint = "搜索笔记")
    val chat = Target("m", "app:id/chat_input", "", editable = true, hint = "说点什么")
    val pwd = Target("p", "", "", editable = true, hint = "请输入密码")
    val code = Target("v", "app:id/sms_code", "", editable = true, hint = "短信验证码")
    case("typing is off by default and requires relaxed mode") {
        check(TypingPolicy.check(base, search, "iPhone duo") == TypingPolicy.Verdict.DENY)
        val strict = base.copy(relaxedMode = false, typingPermission = TypingPermission.ALLOW)
        check(TypingPolicy.check(strict, search, "iPhone duo") == TypingPolicy.Verdict.DENY)
    }
    case("search-only allows goal words into search boxes only") {
        val c = base.copy(typingPermission = TypingPermission.SEARCH_ONLY)
        check(TypingPolicy.check(c, search, "iPhone duo") == TypingPolicy.Verdict.ALLOW)
        check(TypingPolicy.check(c, search, "别的东西") == TypingPolicy.Verdict.DENY)   // 目标里没有
        check(TypingPolicy.check(c, chat, "iPhone duo") == TypingPolicy.Verdict.DENY)    // 不是搜索框
        check(TypingPolicy.submitAllowed(search) && !TypingPolicy.submitAllowed(chat))
    }
    case("ask-each and allow widen fields but the floor never moves") {
        val ask = base.copy(typingPermission = TypingPermission.ASK_EACH)
        val allow = base.copy(typingPermission = TypingPermission.ALLOW)
        check(TypingPolicy.check(ask, chat, "你好") == TypingPolicy.Verdict.ASK)
        check(TypingPolicy.check(allow, chat, "你好") == TypingPolicy.Verdict.ALLOW)
        for (c in listOf(ask, allow)) {
            check(TypingPolicy.check(c, pwd, "abc") == TypingPolicy.Verdict.DENY)
            check(TypingPolicy.check(c, code, "1234") == TypingPolicy.Verdict.DENY)
            check(TypingPolicy.check(c, chat, "6222020200112233") == TypingPolicy.Verdict.DENY) // 长数字串
            check(TypingPolicy.check(c, Target("x", "", "", editable = false), "a") == TypingPolicy.Verdict.DENY)
        }
    }
    case("engine executes TYPE with text, counts it as typed, and submit only on search boxes") {
        val c = base.copy(typingPermission = TypingPermission.ALLOW)
        val o = Observation("test.app", "p", "c", listOf("搜索"), listOf(search.copy(sensitive = true), chat.copy(sensitive = true)), hasSensitiveInput = true)
        val e = ExplorerEngine(SessionState(c, "t", 0, 0, 1))
        val a = e.next(o, 0, ruleEvaluation = RuleEvaluation(RuleDecision(1, ActionKind.TYPE, "s", confidence = 1.0, text = "iPhone duo", submit = true), "p", "c", 0, 0))
        check(a.kind == ActionKind.TYPE && a.text == "iPhone duo" && a.submit) { a.reason }
        e.onDispatched(a, true, 0); e.next(o, 4000)
        check(e.stepHistory().last().endsWith("→TYPED"))
        val e2 = ExplorerEngine(SessionState(c, "t2", 0, 0, 1))
        val b = e2.next(o, 0, ruleEvaluation = RuleEvaluation(RuleDecision(1, ActionKind.TYPE, "m", confidence = 1.0, text = "你好", submit = true), "p", "c", 0, 0))
        check(b.kind == ActionKind.TYPE && b.submit)   // 聊天框可以输入；是否回车由执行器判断（只对搜索框回车）
        check(!TypingPolicy.submitAllowed(chat))
    }
    case("field detection uses hint words and whole id words, and denials explain why") {
        val c = base.copy(typingPermission = TypingPermission.ALLOW)
        val inputId = Target("i", "com.app:id/mSearchInputEt", "", editable = true, hint = "大家都在搜")
        check(TypingPolicy.fieldAllowed(inputId) && TypingPolicy.isSearchField(inputId))       // “input” 不再误中 “pin”
        check(TypingPolicy.isSearchField(Target("q", "app:id/query_box", "", editable = true)))
        check(TypingPolicy.denial(c, Target("o", "app:id/sms_code", "", editable = true), "1") == "SENSITIVE_FIELD")
        check(TypingPolicy.denial(c, Target("h", "", "", editable = true, hint = "请输入密码"), "x") == "SENSITIVE_FIELD")
        check(TypingPolicy.denial(base, inputId, "x") == "TYPING_OFF")
        check(TypingPolicy.denial(base.copy(typingPermission = TypingPermission.SEARCH_ONLY), inputId, "别的") == "SEARCH_ONLY_TEXT_NOT_IN_GOAL")
    }
    case("earlier conversation helps intent but does not widen search-only words") {
        val c = base.copy(typingPermission = TypingPermission.SEARCH_ONLY,
            rulesText = "再搜一下第二个" + RunConfig.CONTEXT_MARK + "以下是本会话之前的对话）\n· 你说：搜 iPhone duo 评测；结果：华为 Mate 80")
        check(c.primaryGoal == "再搜一下第二个")
        check(TypingPolicy.check(c, search, "华为 Mate 80") == TypingPolicy.Verdict.DENY)   // 只来自之前结果的词
        check(TypingPolicy.check(c, search, "第二个") == TypingPolicy.Verdict.ALLOW)
    }
    case("long bodies fit in one replacement but search bounds and sensitive floors stay enforced") {
        val allowed = base.copy(typingPermission = TypingPermission.ALLOW)
        val body = "完整段落\n".repeat(150) + "结尾与话题 #日常"
        check(body.length > 200)
        for (c in listOf(allowed, allowed.copy(fullAccess = true))) {
            check(TypingPolicy.check(c, chat, body) == TypingPolicy.Verdict.ALLOW)
            check(TypingPolicy.check(c, chat, "文".repeat(TypingPolicy.MAX_TEXT)) == TypingPolicy.Verdict.ALLOW)
            check(TypingPolicy.denial(c, chat, "文".repeat(TypingPolicy.MAX_TEXT + 1)) == "TEXT_TOO_LONG")
            check(TypingPolicy.check(c, search, "词".repeat(TypingPolicy.MAX_SEARCH_TEXT)) == TypingPolicy.Verdict.ALLOW)
            check(TypingPolicy.denial(c, search, "词".repeat(TypingPolicy.MAX_SEARCH_TEXT + 1)) == "TEXT_TOO_LONG")
            check(TypingPolicy.check(c, pwd, body) == TypingPolicy.Verdict.DENY)
            check(TypingPolicy.check(c, code, body) == TypingPolicy.Verdict.DENY)
            check(TypingPolicy.check(c, chat, body + "6222020200112233445") == TypingPolicy.Verdict.DENY)
        }
        check(TypingPolicy.check(allowed.copy(typingPermission = TypingPermission.ASK_EACH), chat, body) == TypingPolicy.Verdict.ASK)
        check(TypingPolicy.check(base, chat, body) == TypingPolicy.Verdict.DENY)
    }
}
