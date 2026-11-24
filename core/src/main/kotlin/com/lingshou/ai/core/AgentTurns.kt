package com.lingshou.ai.core

/**
 * Agent 模式的对话记忆（参考 Mika AgentLoop：每步把模型回复与工具结果追加进历史，下一步整段带回）。
 * 一轮 = 模型的思考文字 + 一次工具调用 + 该调用的执行结果。只保留最近 [maxTurns] 轮，更早的由
 * 引擎步骤历史概括。全部只在内存中、只发给本次已同意的模型服务；会话结束即丢弃。
 */
class AgentTurns(private val maxTurns: Int = 10) {
    data class Turn(val callId: String, val thought: String, val tool: String, val arguments: String, var result: String = "",
        val reasoning: String = "")

    private val turns = ArrayDeque<Turn>()
    private var counter = 0

    /** 已完成（有结果）的轮次，按时间顺序。 */
    fun history(): List<Turn> = turns.filter { it.result.isNotEmpty() }

    /** 待补结果的最近一次调用。 */
    val pending: Turn? get() = turns.lastOrNull()?.takeIf { it.result.isEmpty() }

    /** 记录模型这一步的工具调用；上一轮若还没结果（例如同一屏被再次询问）则以“未执行”收尾，保证调用与结果成对。 */
    fun record(callId: String?, thought: String, tool: String, arguments: String, reasoning: String = "") {
        require(reasoning.length <= 128_000)
        pending?.result = "not executed"
        // 超限时跳过整轮历史，避免截断参数 JSON；当前动作的结果仍由引擎反馈。
        if (arguments.length > MAX_ARGS) return
        val turn = Turn(callId?.takeIf { it.isNotBlank() }?.take(64) ?: "call_${++counter}",
            thought.take(MAX_THOUGHT), tool.take(32), arguments, reasoning = reasoning)
        turns.addLast(turn)
        while (turns.size > maxTurns) turns.removeFirst()
    }

    /** 下一次请求前，用执行反馈补全上一轮的结果。 */
    fun complete(result: String) { pending?.result = result.ifBlank { "done" }.take(MAX_RESULT) }

    fun size(): Int = turns.size
    fun clear() { turns.clear(); counter = 0 }

    // 正文中换行、引号等在 JSON 中最多占 6 个字符；保留完整输入参数，避免模型丢失草稿。
    companion object { const val MAX_THOUGHT = 600; const val MAX_ARGS = TypingPolicy.MAX_TEXT * 6 + 2048; const val MAX_RESULT = 1500 }
}
