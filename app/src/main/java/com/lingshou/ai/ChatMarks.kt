package com.lingshou.ai

/**
 * 会话消息的结构标记，和界面上的中文文案分开。
 * 新写入的消息带 [ChatStore.Message.code]；没有标记的旧消息仍按当时的中文句子识别，升级后不用迁移也能显示对。
 *
 * 标记：`start` 一次运行开始；`done` 模型正常完成；`end:<原因码>` 其他结束（`end:USER_STOP` 是用户停止）；
 * `incomplete` 回答是部分结果。
 */
object ChatMarks {
    const val START = "start"
    const val DONE = "done"
    const val INCOMPLETE = "incomplete"

    fun end(reason: String) = "end:$reason"

    /** 正常停止与任务完成分开：部分结果不能再追加“已完成”状态。 */
    fun endStatus(reason: String, complete: Boolean): Pair<String, String> = when {
        reason != "RULE_REQUESTED_STOP" -> ("已结束：" + StatusLabels.reason(reason)) to end(reason)
        complete -> "已完成" to DONE
        else -> "未完成，已停止" to end("TASK_INCOMPLETE")
    }

    enum class Outcome { NONE, DONE, STOPPED, INCOMPLETE }

    /** 消息上的标记；没有时按旧文案推断。 */
    fun resolved(m: ChatStore.Message): String {
        if (m.code.isNotEmpty()) return m.code
        return when (m.role) {
            "status" -> when {
                m.text.startsWith("开始执行") -> START
                m.text == "已完成" -> DONE
                m.text.startsWith("已结束") -> if (m.text.contains("手动停止")) end("USER_STOP") else "end"
                else -> ""
            }
            "answer" -> if (m.text.startsWith("未完成")) INCOMPLETE else ""
            else -> ""
        }
    }

    fun isStart(m: ChatStore.Message) = resolved(m) == START
    fun isTerminal(m: ChatStore.Message): Boolean {
        val c = resolved(m)
        return c == DONE || c.startsWith("end")
    }
    fun isBoundary(m: ChatStore.Message) = isStart(m) || isTerminal(m)
    fun isIncompleteAnswer(m: ChatStore.Message) = m.role == "answer" && resolved(m) == INCOMPLETE

    /** 开始消息里「 · 」后面的应用名，只用于显示。 */
    fun apps(m: ChatStore.Message) = if (isStart(m)) m.text.substringAfter(" · ", "") else ""

    /** 索引里存过的旧中文结束语，读出来时换成标记。 */
    fun normalize(end: String) = when {
        end == "已完成" -> DONE
        end.startsWith("已结束") -> if (end.contains("手动停止")) end("USER_STOP") else "end"
        else -> end
    }

    fun outcome(end: String): Outcome = when (val c = normalize(end)) {
        DONE -> Outcome.DONE
        end("USER_STOP") -> Outcome.STOPPED
        else -> if (c.startsWith("end")) Outcome.INCOMPLETE else Outcome.NONE
    }

    fun endOf(messages: List<ChatStore.Message>): String =
        messages.lastOrNull { isTerminal(it) }?.let { resolved(it) }.orEmpty()
}
