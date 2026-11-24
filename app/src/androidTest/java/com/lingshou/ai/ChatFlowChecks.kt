package com.lingshou.ai

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import com.lingshou.ai.core.Capabilities
import com.lingshou.ai.core.RunConfig
import org.json.JSONObject

/**
 * 会话页拆分后的逻辑：能力注册表覆盖全部内置能力；会话分组与上下文；ViewModel 的确认卡流程
 * （提议 → 等确认 → 拒绝/出错后把结果交回助手接着规划）。模型用替身，不联网、不读取密钥；
 * 测试前关闭完全放开、结束后恢复，测试会话结束后删除。
 */
@RunWith(AndroidJUnit4::class)
class ChatFlowChecks {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = instrumentation.targetContext
    private val config = RunConfig("com.example.test", aiEnabled = true)
    private val caps = Capabilities.enabled(emptySet())
    private fun cap(name: String) = caps.first { it.name == name }

    @Test fun testEveryBuiltinCapabilityHasAnExecutorOrConfirmation() {
        Capabilities.builtins.forEach { assertTrue("没有执行器：${it.name}", AssistantTools.handles(it)) }
        // 只读能力都有执行器，需要确认的都不在只读执行器里（不能绕过确认自动执行）。
        Capabilities.builtins.filter { it.risk == Capabilities.Risk.READ }.forEach { assertTrue(it.name, it.name in AssistantTools.readers) }
        Capabilities.builtins.filter { it.needsConfirm }.forEach { assertFalse(it.name, it.name in AssistantTools.readers) }
        assertTrue(AssistantTools.read(ctx, cap(Capabilities.LIST), JSONObject(), caps).contains(Capabilities.RUN_TASK))
        assertEquals("UNSUPPORTED", AssistantTools.read(ctx, cap(Capabilities.CREATE_SCHEDULE), JSONObject(), caps))
    }

    @Test fun testHistoryGroupsRunsAndKeepsRecentContext() {
        fun m(role: String, text: String) = ChatStore.Message(role, text, 0)
        val messages = listOf(m("user", "第一件事"), m("status", "开始执行 · 备忘录"), m("answer", "做完了一"),
            m("user", "第二件事"), m("thought", "想一想"), m("user", "第三件事"), m("answer", "做完了三"))
        val blocks = ChatHistory.group(messages)
        assertEquals(3, blocks.size)
        assertTrue(ChatHistory.isBoundary(blocks[0].items[0]))
        val chat = ChatStore.Chat("x", "t", "", 0, messages)
        val task = ChatHistory.forTask(chat, dropLast = true)
        assertTrue(task.contains("第一件事") && task.contains("做完了一") && task.contains("（没有得到结果）"))
        assertFalse(task.contains("第三件事"))
        assertEquals(listOf("user", "assistant", "user", "user", "assistant"), ChatHistory.forAssistant(chat).map { it.first })
        // 新消息靠标记判断，不靠中文句子；没有标记的旧消息仍按原文识别。
        val coded = ChatStore.Message("status", "Started · Notes", 0, ChatMarks.START)
        assertTrue(ChatMarks.isBoundary(coded)); assertEquals("Notes", ChatMarks.apps(coded))
        assertEquals(ChatMarks.Outcome.DONE, ChatMarks.outcome(ChatMarks.resolved(ChatStore.Message("status", "Done", 0, ChatMarks.DONE))))
        assertEquals(ChatMarks.Outcome.STOPPED, ChatMarks.outcome("已结束：已手动停止"))
        assertTrue(ChatMarks.isIncompleteAnswer(ChatStore.Message("answer", "未完成：旧记录", 0)))
        assertTrue(ChatMarks.isIncompleteAnswer(ChatStore.Message("answer", "partial", 0, ChatMarks.INCOMPLETE)))
        // 还在思考、还在等确认、或只是直接回答时，不能显示成「已中断」；没有实际操作时也不该配「0步」（步数由界面在大于 0 时才写）。
        assertEquals("正在思考", ChatHistory.runStatus("", false, false, 0, running = false, paused = false, thinking = true, waiting = false))
        assertEquals("正在思考", ChatHistory.runStatus("", false, false, 0, running = true, paused = false, thinking = false, waiting = false))
        assertEquals("正在进行", ChatHistory.runStatus("", false, false, 2, running = true, paused = false, thinking = false, waiting = false))
        assertEquals("等待确认", ChatHistory.runStatus("", false, false, 0, running = false, paused = false, thinking = false, waiting = true))
        assertEquals("已完成", ChatHistory.runStatus("", true, false, 0, running = false, paused = false, thinking = false, waiting = false))
        assertEquals("已中断", ChatHistory.runStatus("", false, false, 0, running = false, paused = false, thinking = false, waiting = false))
    }

    /** 在主线程创建 ViewModel、关掉完全放开，结束后删除测试会话并恢复。 */
    private fun withViewModel(replies: List<JSONObject>, block: (ChatViewModel, String, MutableList<JSONObject>) -> Unit) {
        val prefs = ctx.getSharedPreferences("explorer_v5", 0)
        val backup = prefs.all.toMap()
        val sent = mutableListOf<JSONObject>()
        val queue = ArrayDeque(replies)
        lateinit var vm: ChatViewModel
        val chat = ChatStore.create(ctx, "测试会话", "").id
        try {
            prefs.edit().putBoolean("fullAccess", false).commit()
            instrumentation.runOnMainSync {
                vm = ChatViewModel(ctx.applicationContext as Application)
                vm.newClient = { AssistantClient(ctx) { _, payload -> synchronized(sent) { sent.add(payload) }; queue.removeFirst() } }
            }
            block(vm, chat, sent)
        } finally {
            ChatStore.delete(ctx, chat)
            prefs.edit().clear().apply { backup.forEach { (k, v) -> when (v) {
                is Boolean -> putBoolean(k, v); is Int -> putInt(k, v); is Long -> putLong(k, v); is Float -> putFloat(k, v)
                is String -> putString(k, v); is Set<*> -> putStringSet(k, v.filterIsInstance<String>().toSet()) } } }.commit()
        }
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun waitIdle(vm: ChatViewModel) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            var busy = true; onMain { busy = vm.assistantBusy }
            if (!busy) return
            Thread.sleep(20)
        }
        fail("助手没有在 5 秒内结束")
    }
    private fun answer(text: String) = JSONObject().put("message", JSONObject().put("content", text))
    private fun resume() = AssistantClient.Resume("[]", "c1", Capabilities.ADD_KNOWLEDGE, "{}", "", 0)
    private fun texts(chat: String) = ChatStore.load(ctx, chat)!!.messages.map { "${it.role}:${it.text}" }

    @Test fun testDeclinedProposalGoesBackToAssistant() = withViewModel(listOf(answer("好的，不存了"))) { vm, chat, sent ->
        val args = JSONObject().put("title", "计划").put("content", "每周一复盘")
        onMain { vm.handleOutcome(AssistantClient.Outcome.Propose(cap(Capabilities.ADD_KNOWLEDGE), args, "我想存一下", resume()), chat, caps, config) }
        var pending: ChatViewModel.NoteProposal? = null
        onMain { pending = vm.pendingNote }
        assertNotNull("标准权限下必须停下来等确认", pending)
        assertTrue(pending!!.fromAssistant)
        assertTrue(sent.isEmpty())
        onMain { vm.answerNote(null, null) }
        waitIdle(vm)
        onMain { assertNull(vm.pendingNote) }
        assertEquals(1, sent.size)
        assertTrue(sent[0].toString().contains("USER_DECLINED"))
        val t = texts(chat)
        assertTrue(t.toString(), t.contains("status:没有存入知识库") && t.last() == "answer:好的，不存了")
    }

    @Test fun testInvalidArgumentsAreReportedAndReturnedAsError() = withViewModel(listOf(answer("那个任务不存在"))) { vm, chat, sent ->
        val args = JSONObject().put("id", "no-such-schedule")
        onMain { vm.handleOutcome(AssistantClient.Outcome.Propose(cap(Capabilities.DELETE_SCHEDULE), args, "", resume()), chat, caps, config) }
        waitIdle(vm)
        onMain { assertNull(vm.pendingDelete) }
        assertTrue(sent.single().toString().contains("ERROR: 没有这个定时任务"))
        assertTrue(texts(chat).contains("status:没有这个定时任务"))
    }

    @Test fun testUserNoteCancelDoesNotResumeAssistant() = withViewModel(emptyList()) { vm, chat, sent ->
        onMain { vm.proposeNote("标题", "内容") }
        onMain { assertFalse(vm.pendingNote!!.fromAssistant); vm.answerNote(null, null) }
        onMain { assertNull(vm.pendingNote); assertFalse(vm.assistantBusy) }
        assertTrue(sent.isEmpty())
        assertTrue(texts(chat).isEmpty())
    }
}
