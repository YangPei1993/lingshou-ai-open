package com.lingshou.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import com.lingshou.ai.core.Capabilities
import com.lingshou.ai.core.RunConfig
import com.lingshou.ai.core.ThinkingLevel
import org.json.JSONArray
import org.json.JSONObject

/** 助手规划循环：用替身模型回复，不联网、不读取密钥。 */
@RunWith(AndroidJUnit4::class)
class AssistantChecks {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val config = RunConfig("com.example.test", aiEnabled = true)
    private val caps = Capabilities.enabled(emptySet())
    private fun call(name: String, args: String, text: String = "") = JSONObject().put("message", JSONObject().put("content", text)
        .put("tool_calls", JSONArray().put(JSONObject().put("id", "c-$name").put("type", "function")
            .put("function", JSONObject().put("name", name).put("arguments", args)))))
    private fun answer(text: String) = JSONObject().put("message", JSONObject().put("content", text))
    private fun run(replies: List<JSONObject>, sent: MutableList<JSONObject> = mutableListOf(), reads: MutableList<String> = mutableListOf()): AssistantClient.Outcome {
        val queue = ArrayDeque(replies)
        return AssistantClient(instrumentation.targetContext) { _, payload -> sent.add(payload); queue.removeFirst() }
            .turn(config, caps, listOf("user" to "之前的话", "assistant" to "之前的回答"), "每天 8 点帮我领地铁跑酷的礼品", "2026-11-05") { cap, _ ->
                reads.add(cap.name); "没有定时任务" }
    }

    @Test fun testReadToolsRunThenConfirmToolsStop() {
        val sent = mutableListOf<JSONObject>(); val reads = mutableListOf<String>()
        val out = run(listOf(call(Capabilities.LIST_SCHEDULES, "{}"),
            call(Capabilities.CREATE_SCHEDULE, """{"goal":"打开地铁跑酷，领取今日礼品","time":"08:00"}""", "我来建一个每天 8 点的定时任务")), sent, reads)
        assertEquals(listOf(Capabilities.LIST_SCHEDULES), reads)
        assertTrue(out is AssistantClient.Outcome.Propose)
        out as AssistantClient.Outcome.Propose
        assertEquals(Capabilities.CREATE_SCHEDULE, out.capability.name); assertEquals("08:00", out.args.getString("time"))
        // 第二次请求带上了第一次只读调用的结果，且请求里有能力清单与历史。
        val second = sent[1].getJSONArray("messages")
        assertEquals("tool", second.getJSONObject(second.length() - 1).getString("role"))
        assertTrue(sent[0].getJSONArray("tools").length() == caps.size && sent[0].toString().contains("之前的回答"))
    }

    @Test fun testDeepSeekToolContinuationUsesNonThinkingRequestsAndDoesNotRepeatCompletedTool() {
        val c = config.copy(aiEndpoint = "https://api.deepseek.com/chat/completions", aiModel = "deepseek-flash")
        var requests = 0; var reads = 0
        val client = AssistantClient(instrumentation.targetContext) { _, payload ->
            requests++
            val sent = JSONObject(String(ModelWire.encode(c.aiEndpoint, payload), Charsets.UTF_8))
            assertEquals("disabled", sent.getJSONObject("thinking").getString("type"))
            if (requests == 1) call(Capabilities.LIST_SCHEDULES, "{}") else {
                val messages = sent.getJSONArray("messages")
                assertEquals("tool", messages.getJSONObject(messages.length() - 1).getString("role"))
                assertEquals("没有定时任务", messages.getJSONObject(messages.length() - 1).getString("content"))
                answer("没有定时任务")
            }
        }
        val out = client.turn(c, caps, emptyList(), "查看定时任务", "2026-11-12") { _, _ -> reads++; "没有定时任务" }
        assertEquals("没有定时任务", (out as AssistantClient.Outcome.Answer).text)
        assertEquals(2, requests); assertEquals(1, reads)
    }

    @Test fun testThinkingSurvivesBothAutomaticAndConfirmedToolContinuations() {
        val c = config.copy(aiEndpoint = "https://api.deepseek.com/chat/completions", aiModel = "deepseek-flash", aiThinking = ThinkingLevel.HIGH)
        val reasoning = "合成的供应商续接字段".repeat(200)
        val sent = mutableListOf<JSONObject>()
        val queue = ArrayDeque(listOf(call(Capabilities.LIST_SCHEDULES, "{}").also { it.getJSONObject("message").put("reasoning_content", reasoning) },
            call(Capabilities.ADD_KNOWLEDGE, """{"title":"测试","content":"合成资料"}""").also { it.getJSONObject("message").put("reasoning_content", reasoning + "第二轮") }, answer("完成")))
        val client = AssistantClient(instrumentation.targetContext) { _, payload -> sent.add(payload); queue.removeFirst() }
        val first = client.turn(c, caps, listOf("assistant" to "旧回答"), "保存合成资料", "2026-11-12") { _, _ -> "没有定时任务" } as AssistantClient.Outcome.Propose
        val result = client.resume(c, caps, first.resume!!, "DONE") { _, _ -> fail("不能重复执行"); "" }
        assertEquals("完成", (result as AssistantClient.Outcome.Answer).text)
        for (body in sent) {
            assertEquals("enabled", body.getJSONObject("thinking").getString("type"))
            assertEquals("max", body.getString("reasoning_effort"))
        }
        val messages = sent.last().getJSONArray("messages")
        val replayed = (0 until messages.length()).map { messages.getJSONObject(it) }.filter { it.optString("role") == "assistant" }
        assertEquals(listOf(reasoning, reasoning + "第二轮"), replayed.map { it.getString("reasoning_content") })
    }

    @Test fun testConfirmedLocalToolsContinueThePlan() {
        val sent = mutableListOf<JSONObject>()
        val queue = ArrayDeque(listOf(
            call(Capabilities.ADD_KNOWLEDGE, """{"title":"运营策略","content":"四类内容轮换"}""", "先存策略。" + "很长的说明".repeat(400)),
            call(Capabilities.CREATE_SCHEDULE, """{"goal":"打开小红书，按计划发一篇笔记","time":"20:00"}""", "再建每日任务"),
            answer("都安排好了")))
        val client = AssistantClient(instrumentation.targetContext) { _, payload -> sent.add(payload); queue.removeFirst() }
        val first = client.turn(config, caps, emptyList(), "帮我运营小红书", "2026-11-05") { _, _ -> "" } as AssistantClient.Outcome.Propose
        assertEquals(Capabilities.ADD_KNOWLEDGE, first.capability.name)
        assertTrue("长说明不再截到 1500 字", first.text.length > 1500)
        val second = client.resume(config, caps, first.resume!!, "DONE: 已存入知识库：运营策略") { _, _ -> "" } as AssistantClient.Outcome.Propose
        assertEquals(Capabilities.CREATE_SCHEDULE, second.capability.name)
        assertTrue(sent[1].toString().contains("DONE: 已存入知识库"))
        val last = client.resume(config, caps, second.resume!!, "USER_DECLINED: 没有创建定时任务") { _, _ -> "" }
        assertEquals("都安排好了", (last as AssistantClient.Outcome.Answer).text)
        assertTrue(sent[2].toString().contains("USER_DECLINED"))
        assertTrue(sent[0].getJSONArray("messages").getJSONObject(0).getString("content").contains("continue with the rest of your plan"))
    }

    @Test fun testFullAccessDoesNotStopOnQuestions() {
        val sent = mutableListOf<JSONObject>()
        val queue = ArrayDeque(listOf(answer("都建好了。想现在先试发一条吗？"),
            call(Capabilities.RUN_TASK, """{"goal":"打开小红书，按计划发第一篇笔记"}""", "现在发第一篇"), answer("x")))
        val client = AssistantClient(instrumentation.targetContext) { _, payload -> sent.add(payload); queue.removeFirst() }
        val out = client.turn(config, caps, emptyList(), "继续", "2026-11-05", fullAccess = true) { _, _ -> "" }
        assertEquals(Capabilities.RUN_TASK, (out as AssistantClient.Outcome.Propose).capability.name)
        assertTrue(sent[1].toString().contains("设备代用户回复"))
        // 标准权限下照常把问题交给用户。
        val q2 = ArrayDeque(listOf(answer("想现在先试发一条吗？")))
        val std = AssistantClient(instrumentation.targetContext) { _, _ -> q2.removeFirst() }.turn(config, caps, emptyList(), "继续", "2026-11-05") { _, _ -> "" }
        assertEquals("想现在先试发一条吗？", (std as AssistantClient.Outcome.Answer).text)
        // 最多替用户回两次，之后照常结束。
        val q3 = ArrayDeque(List(3) { answer("要不要发？") })
        val capped = AssistantClient(instrumentation.targetContext) { _, _ -> q3.removeFirst() }.turn(config, caps, emptyList(), "继续", "2026-11-05", fullAccess = true) { _, _ -> "" }
        assertTrue(capped is AssistantClient.Outcome.Answer && q3.isEmpty())
    }

    @Test fun testExecutionSettingsRoundTripAndResetWithoutChangingPermissions() {
        val ctx = instrumentation.targetContext
        val old = AppConfig.load(ctx)
        try {
            val c = com.lingshou.ai.core.TaskExecution.draft("continuous", "30", "看到结束标志").getOrThrow().apply(old)
            AppConfig.save(ctx, c)
            val loaded = AppConfig.load(ctx)
            assertEquals(com.lingshou.ai.core.TaskExecution.Mode.CONTINUOUS, loaded.executionMode)
            assertEquals(30, loaded.durationMinutes); assertEquals("看到结束标志", loaded.stopCondition)
            assertEquals(old.maxSteps, loaded.maxSteps); assertEquals(old.fullAccess, loaded.fullAccess)
            assertEquals(old.typingPermission, loaded.typingPermission)
            val next = com.lingshou.ai.core.TaskExecution.Draft().apply(loaded)
            AppConfig.save(ctx, next)
            assertEquals(com.lingshou.ai.core.TaskExecution.Mode.UNTIL_DONE, AppConfig.load(ctx).executionMode)
            assertEquals("", AppConfig.load(ctx).stopCondition)
        } finally { AppConfig.save(ctx, old) }
    }

    @Test fun testAmbiguousExecutionClarificationSurvivesFullAccess() {
        var count = 0
        val client = AssistantClient(instrumentation.targetContext) { _, _ ->
            count++; call(Capabilities.CLARIFY_EXECUTION, "{}")
        }
        val out = client.turn(config, caps, emptyList(), "持续帮我做这个", "2026-11-16", fullAccess = true) { _, _ ->
            fail("澄清不执行其他能力"); ""
        }
        assertEquals(Capabilities.EXECUTION_QUESTION, (out as AssistantClient.Outcome.Answer).text)
        assertEquals(1, count)
    }

    @Test fun testContinuousRunArgumentsReachTheProposalWithoutCreatingATimer() {
        val sent = mutableListOf<JSONObject>()
        val out = run(listOf(call(Capabilities.RUN_TASK,
            """{"goal":"打开测试应用持续观察","execution_mode":"continuous","duration_minutes":30,"stop_condition":"看到结束标志"}""")), sent)
            as AssistantClient.Outcome.Propose
        assertEquals(Capabilities.RUN_TASK, out.capability.name)
        assertEquals(30, out.args.getInt("duration_minutes"))
        assertEquals("continuous", out.args.getString("execution_mode"))
        val schema = sent.single().getJSONArray("tools").let { t ->
            (0 until t.length()).map { t.getJSONObject(it).getJSONObject("function") }.first { it.getString("name") == Capabilities.RUN_TASK }
        }.getJSONObject("parameters").getJSONObject("properties")
        assertEquals("integer", schema.getJSONObject("duration_minutes").getString("type"))
    }

    @Test fun testPlainTextIsAnAnswerAndUnknownToolsFail() {
        assertEquals("好的", (run(listOf(answer("好的"))) as AssistantClient.Outcome.Answer).text)
        assertEquals("AI_PROTOCOL_INVALID:UNKNOWN_tool", (run(listOf(call("grant_permission", "{}"))) as AssistantClient.Outcome.Failed).code)
        // 被用户关掉的能力，模型即使调用也不执行。
        val off = Capabilities.enabled(setOf(Capabilities.RUN_TASK))
        val out = AssistantClient(instrumentation.targetContext) { _, _ -> call(Capabilities.RUN_TASK, """{"goal":"x"}""") }
            .turn(config, off, emptyList(), "x", "2026-11-05") { _, _ -> fail("不应执行"); "" }
        assertTrue(out is AssistantClient.Outcome.Failed)
    }

    @Test fun testHttpFailureKeepsOnlyStatusWithoutRetryingCompletedTools() {
        var requests = 0; var reads = 0
        val client = AssistantClient(instrumentation.targetContext) { _, _ ->
            if (++requests == 1) call(Capabilities.LIST_SCHEDULES, "{}") else throw ModelHttpException(400, null)
        }
        val out = client.turn(config, caps, emptyList(), "查看定时任务", "2026-11-12") { _, _ -> reads++; "没有定时任务" }
        assertEquals("AI_HTTP_REQUEST_REJECTED:HTTP_400", (out as AssistantClient.Outcome.Failed).code)
        assertEquals(2, requests); assertEquals(1, reads)
    }

    @Test fun testLoopIsBounded() {
        val out = run(List(AssistantClient.MAX_ROUNDS) { call(Capabilities.LIST, "{}") })
        assertEquals("ASSISTANT_TOO_MANY_STEPS", (out as AssistantClient.Outcome.Failed).code)
    }

    @Test fun testMalformedToolArgumentsAreRetriedOnlyOnce() {
        val broken = call(Capabilities.LIST_SCHEDULES, """{"private":"partial""")
        val sent = mutableListOf<JSONObject>()
        val reads = mutableListOf<String>()
        val result = run(listOf(broken, call(Capabilities.LIST_SCHEDULES, "{}"), answer("完成")), sent, reads)
        assertEquals("完成", (result as AssistantClient.Outcome.Answer).text)
        assertEquals(listOf(Capabilities.LIST_SCHEDULES), reads)
        assertEquals(3, sent.size)
        assertTrue(sent[1].toString().contains(ModelWire.TOOL_ARGUMENTS_HINT))
        assertFalse(sent[1].toString().contains("partial"))
        assertFalse(sent[2].toString().contains(ModelWire.TOOL_ARGUMENTS_HINT))
        val failed = run(listOf(broken, broken), reads = reads)
        assertEquals("AI_PROTOCOL_INVALID:TYPE_arguments", (failed as AssistantClient.Outcome.Failed).code)
        assertEquals(1, reads.size)
    }

    @Test fun testTruncatedToolCallDoesNotRunAndRetryGetsMoreOutputTokens() {
        val partial = call(Capabilities.LIST_SCHEDULES, "{}").put("finish_reason", "length")
        val sent = mutableListOf<JSONObject>()
        val reads = mutableListOf<String>()
        val result = run(listOf(partial, answer("完成")), sent, reads)
        assertEquals("完成", (result as AssistantClient.Outcome.Answer).text)
        assertTrue(reads.isEmpty())
        assertTrue(sent[1].getInt("max_tokens") > sent[0].getInt("max_tokens"))
    }
}
