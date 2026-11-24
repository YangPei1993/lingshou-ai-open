package com.lingshou.ai

/** 会话消息的分组与上下文提取（纯函数）：界面按“每条用户目标一次运行”显示，发送时带上最近几轮帮助理解指代。 */
object ChatHistory {
    /** 每条用户目标开启一次运行，之后的消息归入该运行。 */
    data class RunBlock(val user: ChatStore.Message?, val items: List<ChatStore.Message>)

    fun group(messages: List<ChatStore.Message>): List<RunBlock> {
        val blocks = mutableListOf<RunBlock>()
        var user: ChatStore.Message? = null; var items = mutableListOf<ChatStore.Message>()
        for (m in messages) {
            if (m.role == "user") { if (user != null || items.isNotEmpty()) blocks.add(RunBlock(user, items)); user = m; items = mutableListOf() }
            else items.add(m)
        }
        if (user != null || items.isNotEmpty()) blocks.add(RunBlock(user, items))
        return blocks
    }

    fun isBoundary(m: ChatStore.Message) = ChatMarks.isBoundary(m)

    /**
     * 思考过程卡片上的状态。模型还在想、还在等确认，或只是直接给出了回答时，都不能显示成「已中断」。
     * 还没有实际操作时调用方不要再写「0步」。
     */
    fun runStatus(terminal: String, hasAnswer: Boolean, incomplete: Boolean, actions: Int,
                  running: Boolean, paused: Boolean, thinking: Boolean, waiting: Boolean): String {
        val outcome = ChatMarks.outcome(terminal)
        return when {
            running && paused -> "已暂停"
            thinking || (running && actions == 0) -> "正在思考"
            running -> "正在进行"
            waiting -> "等待确认"
            outcome == ChatMarks.Outcome.DONE || (hasAnswer && !incomplete && outcome == ChatMarks.Outcome.NONE) -> "已完成"
            outcome == ChatMarks.Outcome.STOPPED -> "已停止"
            outcome == ChatMarks.Outcome.INCOMPLETE || incomplete -> "未完成"
            else -> "已中断"
        }
    }

    /**
     * 本会话之前几轮的目标和结果（只取最近 3 轮、每轮截断），让模型理解“再发一次”“那第二个呢”之类的指代。
     * 这些内容本来就在这个会话里；随本次目标发给同一个模型服务，并在外发同意里说明。
     */
    fun forTask(chat: ChatStore.Chat?, dropLast: Boolean): String {
        val blocks = group(chat?.messages.orEmpty()).filter { it.user != null }.let { if (dropLast) it.dropLast(1) else it }.takeLast(3)
        return blocks.joinToString("\n") { b ->
            val g = b.user!!.text.replace('\n', ' ').take(300)
            val a = b.items.lastOrNull { it.role == "answer" }?.text?.replace('\n', ' ')?.take(500)
            "· 你说：$g" + (if (a != null) "；结果：$a" else "；（没有得到结果）")
        }.take(2400)
    }

    /** 本会话之前几轮（用户的话与助手/任务的回答），给助手理解上下文。 */
    fun forAssistant(chat: ChatStore.Chat?): List<Pair<String, String>> =
        group(chat?.messages.orEmpty()).filter { it.user != null }.takeLast(4).flatMap { b ->
            listOf("user" to b.user!!.text) + (b.items.lastOrNull { it.role == "answer" }?.let { listOf("assistant" to it.text) } ?: emptyList())
        }
}
