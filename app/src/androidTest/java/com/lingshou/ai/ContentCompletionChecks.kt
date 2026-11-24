package com.lingshou.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lingshou.ai.core.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 离线回归：完整正文、发布前核对与结束状态；不联网、不截屏、不操作真实小红书。 */
@RunWith(AndroidJUnit4::class)
class ContentCompletionChecks {
    private val config = RunConfig("com.example.test", aiEnabled = true, agentMode = true,
        fullAccess = true, rulesText = "在小红书发布一篇笔记，正文完整并带话题")
    private val editor = Observation(config.targetPackage, "editor", "content", emptyList(), listOf(
        Target("body", "app:id/body", "", editable = true, hint = "添加正文"),
        Target("publish", "app:id/publish", "发布"), Target("other", "", "其他")))
    private fun call(name: String, args: JSONObject) = JSONObject().put("tool_calls", JSONArray().put(JSONObject()
        .put("id", "c1").put("function", JSONObject().put("name", name).put("arguments", args.toString()))))
    private fun review(complete: Boolean = true) = JSONArray().put(JSONObject()
        .put("requirement", "正文完整并带话题").put("complete", complete).put("evidence", "预览中结尾和话题均可见"))
    private fun rejected(code: String, block: () -> Unit) {
        try { block(); fail("应拒绝：$code") }
        catch (e: IllegalArgumentException) { assertEquals("AI_PROTOCOL_INVALID:$code", e.message) }
    }

    @Test fun testCompleteBodyIsPreservedWithWhitespaceNewlinesAndEmoji() {
        for (body in listOf("  标题之后\n" + "完整段落🌷\n".repeat(100) + "最后一段 #日常\n ", "文".repeat(TypingPolicy.MAX_TEXT))) {
            val args = JSONObject().put("ref", "e1").put("text", body)
            val result = AgentProtocol.parse(call("type_text", args), config, editor)
            assertEquals(body, result.hint.ruleDecision!!.text)
            assertEquals(body, JSONObject(result.arguments).getString("text"))
            assertEquals(TypingPolicy.Verdict.ALLOW, TypingPolicy.check(config, editor.targets[0], body))
        }
    }

    @Test fun testOversizedAndNonStringTextCannotBecomePartialInput() {
        rejected("TEXT_TOO_LONG") { AgentProtocol.parse(call("type_text", JSONObject().put("ref", "e1")
            .put("text", "文".repeat(TypingPolicy.MAX_TEXT + 1))), config, editor) }
        rejected("TYPE_text") { AgentProtocol.parse(call("type_text", JSONObject().put("ref", "e1").put("text", 123)), config, editor) }
    }

    @Test fun testPublishRequiresACompleteReviewForBothTapPaths() {
        for ((tool, base) in listOf("tap" to JSONObject().put("ref", "e2").put("label", "发布"),
            "tap_point" to JSONObject().put("x", 500).put("y", 500).put("label", "发布"))) {
            val c = config.copy(visionGesturesEnabled = true)
            rejected("CONTENT_REVIEW_REQUIRED") { AgentProtocol.parse(call(tool, base), c, editor) }
            rejected("CONTENT_INCOMPLETE") { AgentProtocol.parse(call(tool, base.put("content_review", review(false))), c, editor) }
            rejected("CONTENT_REVIEW_REQUIRED") { AgentProtocol.parse(call(tool, base.put("content_review", JSONArray().put(JSONObject()
                .put("requirement", "正文").put("complete", true).put("evidence", "")))), c, editor) }
            val d = AgentProtocol.parse(call(tool, base.put("content_review", review())), c, editor).hint.ruleDecision!!
            assertEquals(ActionKind.CLICK, d.action); assertEquals("publish", d.targetKey)
        }
        // 编号写成别的控件，但文字被映射到“发布”时也不能跳过核对。
        rejected("CONTENT_REVIEW_REQUIRED") { AgentProtocol.parse(call("tap", JSONObject().put("ref", "e3").put("label", "发布")), config, editor) }
        // 坐标点击没有匹配到控件树里的发布控件，仍要检查。
        val coordinates = editor.copy(targets = editor.targets.map { if (it.key == "publish") it.copy(clickable = false) else it })
        rejected("CONTENT_REVIEW_REQUIRED") { AgentProtocol.parse(call("tap_point", JSONObject().put("x", 500).put("y", 500).put("label", "发布")),
            config.copy(visionGesturesEnabled = true), coordinates) }
    }

    @Test fun testIncompleteReviewItemsCannotBeHiddenBehindACompleteFirstItem() {
        val args = JSONObject().put("ref", "e2").put("label", "发布").put("content_review", review().put(JSONObject()
            .put("requirement", "三张配图").put("complete", false).put("evidence", "只有一张")))
        rejected("CONTENT_INCOMPLETE") { AgentProtocol.parse(call("tap", args), config, editor) }
    }

    @Test fun testComposerCannotReportPublicationSuccessButCanReportIncompleteOrSaveDraft() {
        rejected("DRAFT_NOT_SUBMITTED") { AgentProtocol.parse(call("finish", JSONObject().put("answer", "已发布")), config, editor) }
        rejected("DRAFT_NOT_SUBMITTED") { AgentProtocol.parse(JSONObject().put("content", "已发布"), config, editor) }
        assertEquals(ActionKind.STOP, AgentProtocol.parse(call("finish", JSONObject().put("answer", "未完成：正文尚未核实")), config, editor).hint.ruleDecision!!.action)
        assertEquals(ActionKind.STOP, AgentProtocol.parse(call("finish", JSONObject().put("answer", "已写好草稿")),
            config.copy(rulesText = "在小红书只写草稿，不发布"), editor).hint.ruleDecision!!.action)
        val resultPage = editor.copy(targets = listOf(Target("post", "", "发布成功")))
        assertEquals(ActionKind.STOP, AgentProtocol.parse(call("finish", JSONObject().put("answer", "已发布，结果页显示发布成功")), config, resultPage).hint.ruleDecision!!.action)
    }

    @Test fun testPublishEntryAndSearchPageAreNotMistakenForFinalSubmission() {
        for (o in listOf(editor.copy(targets = editor.targets.drop(1)), editor.copy(targets = editor.targets.map {
            if (it.key == "body") it.copy(hint = "搜索", resourceId = "app:id/search") else it }))) {
            assertFalse(ContentReview.isComposer(o))
            assertEquals(ActionKind.CLICK, AgentProtocol.parse(call("tap", JSONObject().put("ref", if (o.targets.size == 2) "e1" else "e2")
                .put("label", "发布")), config, o).hint.ruleDecision!!.action)
        }
    }

    @Test fun testEscapedLongBodyStaysWholeInConversationHistory() {
        val args = JSONObject().put("ref", "e1").put("text", "\u0001".repeat(TypingPolicy.MAX_TEXT)).toString()
        assertTrue(args.length > 8192)
        val turns = AgentTurns(); turns.record("c1", "填写完整正文", "type_text", args); turns.complete("TYPED")
        assertEquals(args, turns.history().single().arguments)
    }

    @Test fun testIncompleteStopNeverEmitsDoneOrMakesHistoryLookCompleted() {
        val (text, mark) = ChatMarks.endStatus("RULE_REQUESTED_STOP", false)
        assertEquals("未完成，已停止", text); assertNotEquals(ChatMarks.DONE, mark)
        val message = ChatStore.Message("status", text, 1, mark)
        assertTrue(ChatMarks.isTerminal(message))
        assertEquals(ChatMarks.Outcome.INCOMPLETE, ChatMarks.outcome(ChatMarks.endOf(listOf(message))))
        assertEquals("已完成" to ChatMarks.DONE, ChatMarks.endStatus("RULE_REQUESTED_STOP", true))
        assertEquals(ChatMarks.end("USER_STOP"), ChatMarks.endStatus("USER_STOP", true).second)
    }
}
