package com.lingshou.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import com.lingshou.ai.core.*
import org.json.JSONArray
import org.json.JSONObject

/** Agent 协议离线检查：对话与工具调用的组装和解析；不联网、不读取密钥。 */
@RunWith(AndroidJUnit4::class)
class AgentProtocolChecks {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val config = RunConfig("com.example.test", aiEnabled = true, rulesText = "打开设置并说出版本号", agentMode = true)
    private val observation = Observation(config.targetPackage, "p", "c", listOf("开始", "设置"), listOf(
        Target("k1", "id1", "开始"), Target("k2", "", "设置", box = VisionBox(0, 100, 1000, 160)),
        Target("list", "", "", clickable = false, scrollable = true)))
    private val frame = VisionFrame(byteArrayOf(), 0, 0, 0, "p", "c", 100, FrameKind.UI_TREE, config.targetPackage)
    private fun call(name: String, args: String, id: String = "c1") = JSONObject().put("content", "先打开设置")
        .put("tool_calls", JSONArray().put(JSONObject().put("id", id).put("type", "function")
            .put("function", JSONObject().put("name", name).put("arguments", args))))

    @Test fun testContinuousTasksCannotFinishOnPlainTextOrIdleCompletion() {
        val c = config.copy(executionMode = TaskExecution.Mode.CONTINUOUS)
        for (message in listOf(JSONObject().put("content", "已完成"), call("finish", """{"answer":"暂无新内容","stop_reason":"completed"}"""),
            call("finish", """{"answer":"条件已满足","stop_reason":"stop_condition_met"}"""))) {
            try { AgentProtocol.parse(message, c, observation); fail("连续观察不能因暂时空闲而结束") }
            catch (e: IllegalArgumentException) { assertEquals("AI_PROTOCOL_INVALID:CONTINUOUS_TASK_PENDING", e.message) }
        }
        assertEquals(ActionKind.WAIT, AgentProtocol.parse(call("wait", """{"seconds":30}"""), c, observation).hint.ruleDecision!!.action)
        assertEquals(ActionKind.STOP, AgentProtocol.parse(call("finish", """{"answer":"未完成：需要用户登录","stop_reason":"blocked"}"""), c, observation).hint.ruleDecision!!.action)
        assertEquals(ActionKind.STOP, AgentProtocol.parse(call("finish", """{"answer":"已看到结束标志","stop_reason":"stop_condition_met"}"""),
            c.copy(stopCondition = "看到结束标志"), observation).hint.ruleDecision!!.action)
    }

    @Test fun testPayloadIsConversationWithToolsAndPairedHistory() {
        val turns = AgentTurns()
        turns.record("c1", "先打开设置", "tap", """{"ref":"e2","label":"设置"}"""); turns.complete("CHANGED")
        val p = AgentProtocol.payload(config, frame, observation, "", turns)
        val msgs = p.getJSONArray("messages")
        assertEquals(listOf("system", "user", "assistant", "tool", "user"), (0 until msgs.length()).map { msgs.getJSONObject(it).getString("role") })
        assertEquals("c1", msgs.getJSONObject(3).getString("tool_call_id"))
        assertEquals(5, p.getJSONArray("tools").length())
        val screen = msgs.getJSONObject(4).getString("content")
        assertTrue(screen.contains("e2") && !screen.contains("\"key\""))
    }
    @Test fun testMultipleApplicationsArePlannedForOneGoalBeforeReadingTheNewApp() {
        val c = config.copy(fullAccess = true, perceptionMode = PerceptionMode.HYBRID)
        val candidate = ApplicationCandidate("next.game", "滑雪大冒险")
        val o = candidate.planningObservation(c.targetPackage)
        val savedLabels = AgentProtocol.appLabels; val savedResolver = AgentProtocol.appResolver; val savedPlan = AgentProtocol.applicationPlan
        try {
            AgentProtocol.appLabels = mapOf(c.targetPackage to "游戏中心")
            AgentProtocol.appResolver = { if (it == "滑雪大冒险") "next.game" else null }
            AgentProtocol.applicationPlan = listOf(PlannedApplication(c.targetPackage, "发现游戏"))
            val metadata = frame.copy(pageId = o.pageId, contentId = o.contentId, applicationCandidate = candidate)
            val payload = AgentProtocol.payload(c, metadata, o, "", AgentTurns())
            val messages = payload.getJSONArray("messages")
            val text = messages.getJSONObject(messages.length() - 1).getString("content")
            assertTrue(text.contains("\"currentScreenAvailable\":false")); assertFalse(payload.toString().contains("image_url"))
            assertEquals(setOf("plan_apps", "finish"), payload.getJSONArray("tools").let { t ->
                (0 until t.length()).map { t.getJSONObject(it).getJSONObject("function").getString("name") }.toSet() })
            val args = JSONObject().put("apps", JSONArray().put(JSONObject().put("app", "游戏中心").put("purpose", "发现游戏"))
                .put(JSONObject().put("app", "滑雪大冒险").put("purpose", "执行游戏任务")))
            val parsed = AgentProtocol.parse(call("plan_apps", args.toString()), c, o, planningOnly = true)
            assertEquals(listOf(c.targetPackage, "next.game"), parsed.hint.ruleDecision!!.applications.map { it.packageName })
            assertEquals(ActionKind.WAIT, parsed.hint.ruleDecision!!.action)
            for (invalid in listOf(call("tap", """{"ref":"e1","label":"启动"}"""), call("finish", """{"answer":"已完成"}"""), JSONObject().put("content", "已完成"))) {
                try { AgentProtocol.parse(invalid, c, o, planningOnly = true); fail("规划轮不能操作未授权界面或声称完成") }
                catch (e: IllegalArgumentException) { assertEquals("AI_PROTOCOL_INVALID:APP_PLAN_REQUIRED", e.message) }
            }
            assertEquals(ActionKind.STOP, AgentProtocol.parse(call("finish", """{"answer":"未完成：此应用与任务无关"}"""), c, o, true).hint.ruleDecision!!.action)
        } finally { AgentProtocol.appLabels = savedLabels; AgentProtocol.appResolver = savedResolver; AgentProtocol.applicationPlan = savedPlan }
    }
    @Test fun testThinkingAgentPreservesProviderReasoningAlongsideToolResults() {
        val c = config.copy(aiEndpoint = "https://api.deepseek.com/chat/completions", aiModel = "deepseek-flash", aiThinking = ThinkingLevel.MEDIUM)
        val reasoning = "合成续接字段".repeat(200)
        val turns = AgentTurns(); turns.record("c1", "点击设置", "tap", """{"ref":"e2","label":"设置"}""", reasoning); turns.complete("CHANGED")
        val payload = AgentProtocol.payload(c, frame, observation, "", turns)
        assertEquals("high", payload.getString("reasoning_effort"))
        assertEquals(reasoning, payload.getJSONArray("messages").getJSONObject(2).getString("reasoning_content"))
        assertEquals("CHANGED", payload.getJSONArray("messages").getJSONObject(3).getString("content"))
    }
    @Test fun testScopedPermissionPromptIsGivenToModelWithBothAllowAndDenyChoices() {
        val c = config.copy(fullAccess = true, targetPackage = "com.miui.securitycenter",
            permissionPrompt = PermissionPrompts.Scope(config.targetPackage, "com.miui.permcenter.settings.InstalledPermissionDialog"))
        val o = Observation(c.targetPackage, "p", "c", listOf("是否允许访问"), listOf(Target("yes", "", "允许"), Target("no", "", "拒绝")))
        val p = AgentProtocol.payload(c, frame.copy(packageName = c.targetPackage), o, "", AgentTurns())
        val names = p.getJSONArray("tools").let { t -> (0 until t.length()).map { t.getJSONObject(it).getJSONObject("function").getString("name") } }
        assertFalse(names.contains("type_text")); assertFalse(names.contains("open_app"))
        for (tool in listOf("type_text", "open_app")) {
            try { AgentProtocol.parse(call(tool, "{}"), c, o); fail("隐藏工具不能执行") }
            catch (e: IllegalArgumentException) { assertEquals("AI_PROTOCOL_INVALID:BAD_action", e.message) }
        }
        val messages = p.getJSONArray("messages")
        val data = JSONObject(messages.getJSONObject(messages.length() - 1).getString("content").removePrefix("Current screen: "))
        assertTrue(data.getJSONObject("permissionPrompt").getBoolean("systemVerified"))
        for ((ref, label, key) in listOf(Triple("e1", "允许", "yes"), Triple("e2", "拒绝", "no"))) {
            val decision = AgentProtocol.parse(call("tap", JSONObject().put("ref", ref).put("label", label).toString()), c, o).hint.ruleDecision!!
            assertEquals(key, decision.targetKey)
        }
    }
    @Test fun testCurrentScreenListsOnlyUsableInputAndScrollRefsAndSupportsWholeDrafts() {
        val c = config.copy(relaxedMode = true)
        val screen = observation.copy(targets = observation.targets + listOf(
            Target("input", "", "", editable = true, hint = "正文"),
            Target("disabled", "", "", editable = true, scrollable = true, enabled = false),
            Target("private", "", "", scrollable = true, sensitive = true)))
        val payload = AgentProtocol.payload(c, frame, screen, "", AgentTurns())
        val messages = payload.getJSONArray("messages")
        val data = JSONObject(messages.getJSONObject(messages.length() - 1).getString("content").removePrefix("Current screen: "))
        assertEquals("[\"e4\"]", data.getJSONArray("editableRefs").toString())
        assertEquals("[\"e3\"]", data.getJSONArray("scrollableRefs").toString())
        assertEquals(2400, payload.getInt("max_tokens"))
        assertEquals(4000, AgentProtocol.payload(c, frame, screen, "", AgentTurns(), 4000).getInt("max_tokens"))
        // 编号必须与实际发送的控件一致，包括长列表筛选后保留下来的输入框。
        val long = observation.copy(targets = (1..100).map { Target("f$it", "", "", enabled = false) } +
            Target("last", "", "", editable = true, hint = "正文"))
        val p = AgentProtocol.payload(c, frame, long, "", AgentTurns()).getJSONArray("messages")
        val d = JSONObject(p.getJSONObject(p.length() - 1).getString("content").removePrefix("Current screen: "))
        val ref = d.getJSONArray("editableRefs").getString(0)
        assertEquals("last", VisionProtocol.refKey(long, ref))
        assertEquals(0, d.getJSONArray("scrollableRefs").length())
    }
    @Test fun testParseToolsIntoEngineDecisions() {
        val tap = AgentProtocol.parse(call("tap", """{"ref":"e2","label":"设置"}"""), config, observation)
        assertEquals(ActionKind.CLICK, tap.hint.ruleDecision!!.action); assertEquals("k2", tap.hint.ruleDecision!!.targetKey)
        assertEquals("先打开设置", tap.thought); assertEquals(1, tap.hint.ruleDecision!!.ruleIndex)
        // 编号抄错但文字唯一指向另一个控件：改点它。
        assertEquals("k1", AgentProtocol.parse(call("tap", """{"ref":"e2","label":"开始"}"""), config, observation).hint.ruleDecision!!.targetKey)
        val scroll = AgentProtocol.parse(call("scroll", """{"direction":"down"}"""), config, observation).hint.ruleDecision!!
        assertEquals(ActionKind.SCROLL_FORWARD, scroll.action); assertEquals("list", scroll.targetKey)
        assertEquals(ActionKind.BACK, AgentProtocol.parse(call("back", "{}"), config, observation).hint.ruleDecision!!.action)
        assertEquals(5000L, AgentProtocol.parse(call("wait", """{"seconds":5}"""), config, observation).hint.ruleDecision!!.waitMs)
        val fin = AgentProtocol.parse(call("finish", """{"answer":"版本 1.0"}"""), config, observation).hint.ruleDecision!!
        assertEquals(ActionKind.STOP, fin.action); assertEquals("版本 1.0", fin.answer)
        // 没有工具调用：文字作为最终回答（仍要经过结束前复核）。
        val text = AgentProtocol.parse(JSONObject().put("content", "版本是 1.0"), config, observation)
        assertEquals(ActionKind.STOP, text.hint.ruleDecision!!.action); assertEquals("版本是 1.0", text.hint.ruleDecision!!.answer)
    }
    @Test fun testHistoryKeepsLongArgumentsWholeAndSkipsOversizedTurns() {
        val turns = AgentTurns()
        val args = JSONObject().put("answer", "结果\n".repeat(350)).toString()
        turns.record("c1", "已整理", "finish", args)
        turns.complete("请复核")
        turns.record("c2", "", "finish", JSONObject().put("answer", "x".repeat(AgentTurns.MAX_ARGS)).toString())
        turns.complete("不会写入历史")

        val messages = AgentProtocol.payload(config, frame, observation, "", turns).getJSONArray("messages")
        val function = messages.getJSONObject(2).getJSONArray("tool_calls").getJSONObject(0).getJSONObject("function")
        assertEquals(args, function.getString("arguments"))
        assertEquals("c1", messages.getJSONObject(3).getString("tool_call_id"))
        assertEquals(5, messages.length())
    }
    @Test fun testOpenAppOnlyForTaskApps() {
        val multi = config.copy(extraPackages = listOf("com.example.maps"))
        val saved = AgentProtocol.appLabels
        try {
            AgentProtocol.appLabels = mapOf("com.example.test" to "笔记", "com.example.maps" to "地图")
            val tools = AgentProtocol.payload(multi, frame, observation, "", AgentTurns()).getJSONArray("tools")
            val names = (0 until tools.length()).map { tools.getJSONObject(it).getJSONObject("function").getString("name") }
            assertTrue(names.contains("open_app"))
            assertFalse((0 until AgentProtocol.tools(config).length()).any { AgentProtocol.tools(config).getJSONObject(it).toString().contains("open_app") })
            val p = AgentProtocol.payload(multi, frame, observation, "", AgentTurns())
            val msgs = p.getJSONArray("messages")
            assertTrue(msgs.getJSONObject(msgs.length() - 1).getString("content").contains("\"app\":\"笔记\""))
            for (arg in listOf("com.example.maps", "地图")) {
                val d = AgentProtocol.parse(call("open_app", JSONObject().put("app", arg).toString()), multi, observation).hint.ruleDecision!!
                assertEquals(ActionKind.OPEN_APP, d.action); assertEquals("com.example.maps", d.text)
            }
            for ((c, arg) in listOf(multi to "com.example.bank", multi to "com.example.test", config to "com.example.maps")) {
                try { AgentProtocol.parse(call("open_app", JSONObject().put("app", arg).toString()), c, observation); fail(arg) }
                catch (e: IllegalArgumentException) { assertEquals("AI_PROTOCOL_INVALID:UNKNOWN_app", e.message) }
            }
        } finally { AgentProtocol.appLabels = saved }
    }
    @Test fun testAskForAppsResolvesNamesLocally() {
        val ask = config.copy(askForApps = true)
        val saved = AgentProtocol.appResolver
        try {
            val apps = listOf(AppMatcher.App("小红书", "com.xingin.xhs"), AppMatcher.App("安装程序", "com.android.packageinstaller"))
            AgentProtocol.appResolver = { AppMatcher.resolve(it, apps) }
            val tool = AgentProtocol.tools(ask).let { t -> (0 until t.length()).map { t.getJSONObject(it) }.first { it.toString().contains("open_app") } }
            assertFalse(tool.toString().contains("\"enum\""))                       // 可以按名字请求任意应用
            val d = AgentProtocol.parse(call("open_app", """{"app":"小红书"}"""), ask, observation).hint.ruleDecision!!
            assertEquals(ActionKind.OPEN_APP, d.action); assertEquals("com.xingin.xhs", d.text)
            for ((arg, code) in listOf("不存在的应用" to "APP_NOT_FOUND", "安装程序" to "APP_NOT_FOUND")) {
                try { AgentProtocol.parse(call("open_app", JSONObject().put("app", arg).toString()), ask, observation); fail(arg) }
                catch (e: IllegalArgumentException) { assertEquals("AI_PROTOCOL_INVALID:$code", e.message) }
            }
        } finally { AgentProtocol.appResolver = saved }
    }
    @Test fun testRejectsUnknownToolsAndTargets() {
        for ((msg, code) in listOf(call("type_text", "{}") to "BAD_action", call("tap", """{"ref":"e9","label":"x"}""") to "UNKNOWN_target",
            call("scroll", """{"direction":"left"}""") to "BAD_direction", JSONObject().put("content", "") to "EMPTY_content")) {
            try { AgentProtocol.parse(msg, config, observation); fail(code) } catch (e: IllegalArgumentException) { assertEquals("AI_PROTOCOL_INVALID:$code", e.message) }
        }
    }
    @Test fun testTapArgumentsAcceptOnlyOneCompleteObject() {
        val json = """{"ref":"e2","label":"设置"}"""
        for (args in listOf(json, JSONObject.quote(json), "```json\n$json\n```", "\uFEFF$json")) {
            val result = AgentProtocol.parse(call("tap", args), config, observation)
            assertEquals("k2", result.hint.ruleDecision!!.targetKey)
            assertEquals("e2", JSONObject(result.arguments).getString("ref"))
        }
        for (args in listOf(json.dropLast(1), "$json$json", "$json extra", "[$json]", "说明\n$json")) {
            try { AgentProtocol.parse(call("tap", args), config, observation); fail(args) }
            catch (e: IllegalArgumentException) { assertEquals("AI_PROTOCOL_INVALID:TYPE_arguments", e.message) }
        }
        val badCall = JSONObject().put("content", "先打开设置").put("tool_calls", JSONArray().put("tap"))
        try { AgentProtocol.parse(badCall, config, observation); fail("错误的工具调用不能被当成任务完成") }
        catch (e: IllegalArgumentException) { assertEquals("AI_PROTOCOL_INVALID:TYPE_tool_calls", e.message) }
    }
    @Test fun testTypeTextOnlyWhenPermittedAndOnlyIntoEditableFields() {
        val withBox = observation.copy(targets = observation.targets + Target("q", "app:id/search", "", sensitive = true, editable = true, hint = "搜索"))
        try { AgentProtocol.parse(call("type_text", """{"ref":"e4","text":"版本"}"""), config, withBox); fail("权限关闭必须拒绝") }
        catch (e: IllegalArgumentException) { assertEquals("AI_PROTOCOL_INVALID:BAD_action", e.message) }
        val allowed = config.copy(typingPermission = TypingPermission.SEARCH_ONLY)
        assertEquals(6, AgentProtocol.tools(allowed).length()); assertEquals(5, AgentProtocol.tools(config).length())
        val d = AgentProtocol.parse(call("type_text", """{"ref":"e4","text":"版本","submit":true}"""), allowed, withBox).hint.ruleDecision!!
        assertEquals(ActionKind.TYPE, d.action); assertEquals("q", d.targetKey); assertEquals("版本", d.text); assertTrue(d.submit)
        try { AgentProtocol.parse(call("type_text", """{"ref":"e1","text":"x"}"""), allowed, withBox); fail("非输入框必须拒绝") }
        catch (e: IllegalArgumentException) { assertEquals("AI_PROTOCOL_INVALID:NOT_EDITABLE", e.message) }
        assertTrue(VisionProtocol.targetsJson(withBox).toString().contains("\"editable\":true"))
    }
    @Test fun testShortLabelsDoNotRedirectToAnotherTarget() {
        val tabs = observation.copy(targets = listOf(Target("me", "", "我"), Target("orders", "", "我的订单"), Target("msg", "", "消息 · 3")))
        // “我”只是“我的订单”的一部分：不能据此把 e1 改点成 e2。
        assertEquals("me", AgentProtocol.parse(call("tap", """{"ref":"e1","label":"我"}"""), config, tabs).hint.ruleDecision!!.targetKey)
        // 标点与空白差异不算矛盾。
        assertEquals("msg", AgentProtocol.parse(call("tap", """{"ref":"e3","label":"消息3"}"""), config, tabs).hint.ruleDecision!!.targetKey)
        // 编号错但文字完全等于另一个控件：改点它。
        assertEquals("orders", AgentProtocol.parse(call("tap", """{"ref":"e3","label":"我的订单"}"""), config, tabs).hint.ruleDecision!!.targetKey)
    }
    @Test fun testLongListsKeepLabelledButtons() {
        val filler = (1..100).map { Target("f$it", "", "", enabled = false) }
        val big = observation.copy(targets = filler + Target("tab", "", "首页"))
        val sent = VisionProtocol.targetsJson(big)
        assertEquals(VisionProtocol.MAX_TARGETS, sent.length())
        val ref = (0 until sent.length()).map { sent.getJSONObject(it) }.first { it.getString("label") == "首页" }.getString("ref")
        assertEquals("tab", AgentProtocol.parse(call("tap", JSONObject().put("ref", ref).put("label", "首页").toString()), config, big).hint.ruleDecision!!.targetKey)
    }
    @Test fun testTapPointOnlyWithScreenshotAndGestures() {
        val gestures = config.copy(visionGesturesEnabled = true)
        fun names(c: RunConfig, image: Boolean) = AgentProtocol.tools(c, image).let { t -> (0 until t.length()).map { t.getJSONObject(it).getJSONObject("function").getString("name") } }
        assertFalse("tap_point" in names(config, true)); assertFalse("tap_point" in names(gestures, false)); assertTrue("tap_point" in names(gestures, true))
        try { AgentProtocol.parse(call("tap_point", """{"x":500,"y":500,"label":"开始"}"""), config, observation); fail("坐标点击关闭必须拒绝") }
        catch (e: IllegalArgumentException) { assertEquals("AI_PROTOCOL_INVALID:BAD_action", e.message) }
        val p = AgentProtocol.parse(call("tap_point", """{"x":500,"y":600,"label":"领取"}"""), gestures, observation).hint
        assertEquals("", p.ruleDecision!!.targetKey); assertEquals(VisionBox(490, 590, 510, 610), p.box)
        // 截图框仍要过视觉门禁：“领取”不在白名单，不产生可点目标。
        assertNull(VisionPolicy.allowedTarget(gestures, p))
        // 文字唯一对应控件树里的按钮时，改点控件。
        assertEquals("k1", AgentProtocol.parse(call("tap_point", """{"x":10,"y":10,"label":"开始"}"""), gestures, observation).hint.ruleDecision!!.targetKey)
        try { AgentProtocol.parse(call("tap_point", """{"x":1500,"y":10,"label":"开始游戏"}"""), gestures, observation); fail("越界坐标必须拒绝") }
        catch (e: IllegalArgumentException) { assertEquals("AI_PROTOCOL_INVALID:RANGE_point", e.message) }
    }
    @Test fun testJournalGoesWithGoalAndFinishCarriesProgress() {
        try {
            AgentProtocol.journalFor = { "Task journal: this same goal has run 2 time(s) before" }
            val goal = AgentProtocol.payload(config, frame, observation, "", AgentTurns()).getJSONArray("messages").getJSONObject(1).getString("content")
            assertTrue(goal.startsWith("Goal: 打开设置并说出版本号") && goal.contains("Task journal: this same goal has run 2"))
        } finally { AgentProtocol.journalFor = null }
        assertFalse(AgentProtocol.payload(config, frame, observation, "", AgentTurns()).getJSONArray("messages").getJSONObject(1).getString("content").contains("Task journal"))
        assertTrue(AgentProtocol.systemPrompt(config).contains("Long-running goals"))
        val finish = (0 until AgentProtocol.tools(config).length()).map { AgentProtocol.tools(config).getJSONObject(it) }
            .single { it.getJSONObject("function").getString("name") == "finish" }.getJSONObject("function").getJSONObject("parameters").getJSONObject("properties")
        assertTrue(finish.has("done") && finish.has("next") && finish.has("plan"))
        val fin = AgentProtocol.parse(call("finish", """{"answer":"已完成","done":"写了第一篇","next":"写第二篇","plan":"系列三篇"}"""), config, observation).hint.ruleDecision!!
        assertEquals(Triple("写了第一篇", "写第二篇", "系列三篇"), Triple(fin.journalDone, fin.journalNext, fin.journalPlan))
        val plain = AgentProtocol.parse(call("finish", """{"answer":"好"}"""), config, observation).hint.ruleDecision!!
        assertTrue(plain.journalDone.isEmpty() && plain.journalNext.isEmpty() && plain.journalPlan.isEmpty())
    }
    @Test fun testMemoryGoesWithGoalAndFinishCarriesLessons() {
        val saved = VisionProtocol.memoryFor
        try {
            VisionProtocol.memoryFor = { pkg -> if (pkg == config.targetPackage) "Experience from your earlier tasks in this app:\n- [tip] 版本号在 设置 → 关于" else "" }
            val goal = AgentProtocol.payload(config, frame, observation, "", AgentTurns()).getJSONArray("messages").getJSONObject(1).getString("content")
            assertTrue(goal.startsWith("Goal: ") && goal.contains("版本号在 设置 → 关于"))
            VisionProtocol.memoryFor = null
            assertFalse(AgentProtocol.payload(config, frame, observation, "", AgentTurns()).toString().contains("Experience from"))
        } finally { VisionProtocol.memoryFor = saved }
        val fin = AgentProtocol.parse(call("finish", """{"answer":"版本 1.0","lessons":["版本号在 设置 → 关于","b","c","d"]}"""), config, observation).hint.ruleDecision!!
        assertEquals(listOf("版本号在 设置 → 关于", "b", "c"), fin.lessons)
        assertTrue(AgentProtocol.parse(call("finish", """{"answer":"好"}"""), config, observation).hint.ruleDecision!!.lessons.isEmpty())
        assertTrue(AgentProtocol.parse(call("tap", """{"ref":"e1","label":"开始","lessons":["x"]}"""), config, observation).hint.ruleDecision!!.lessons.isEmpty())
        val rule = config.copy(agentMode = false)
        val stop = VisionProtocol.parse("""{"scene":"NORMAL","confidence":0.9,"action":"STOP","ruleIndex":1,"answer":"1.0","lessons":["关于页在设置底部"]}""", rule, frame, observation)
        assertEquals(listOf("关于页在设置底部"), stop.ruleDecision!!.lessons)
    }
}
