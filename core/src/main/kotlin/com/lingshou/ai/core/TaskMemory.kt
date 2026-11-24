package com.lingshou.ai.core

/**
 * 多步任务的会话内记忆：模型每步带回剩余计划和已收集的笔记，下一步原样带给模型，
 * 让它在只看得到一屏的情况下也能连续推进并在结束时汇总。
 * 首次提出 STOP 不立即结束，而是要求模型对照当前屏幕和笔记复核一次，复核后再次 STOP 才放行。
 * 笔记可能含用户的消息内容：只存在内存中，不写入检查点、日志或报告。
 */
class TaskMemory {
    var notes = ""; private set
    var plan = ""; private set
    var goal = ""; private set
    var verifying = false; private set
    private var proposedAnswer = ""
    private var lastSeenCapture = -1L

    private var lastVerdict = true
    // 打开条目最多的布局视为“起始列表”；复核必须回到那里进行。只记布局签名，不含内容。
    private val clickLayouts = linkedMapOf<String, Int>()
    private var needHub = false
    private var holds = 0
    val hubLayout: String? get() = clickLayouts.maxByOrNull { it.value }?.key

    /**
     * 返回 true 表示该决策可以交给规则引擎；false 表示 STOP 被拦下。同一响应只判定一次。
     * 第一次 STOP 一律复核；不在起始列表页时要求先回去检查；最多拦 [MAX_HOLDS] 次以免死循环。
     * 发布结果或草稿在当前页核对时传 returnToHub=false，仍保留首次 STOP 的复核。
     */
    fun admit(e: RuleEvaluation, layoutId: String = "", returnToHub: Boolean = true): Boolean {
        if (e.capturedElapsedMs == lastSeenCapture) return lastVerdict
        lastSeenCapture = e.capturedElapsedMs
        val d = e.decision
        if (d.notes.isNotBlank()) notes = d.notes.take(MAX_NOTES)
        if (d.plan.isNotBlank()) plan = d.plan.take(MAX_PLAN)
        if (goal.isEmpty() && d.goal.isNotBlank()) goal = d.goal.take(MAX_GOAL)
        lastVerdict = when {
            d.action == ActionKind.CLICK || d.action == ActionKind.TYPE -> {
                if (d.action == ActionKind.CLICK && layoutId.isNotEmpty()) {
                    if (!clickLayouts.containsKey(layoutId) && clickLayouts.size >= 64) clickLayouts.remove(clickLayouts.keys.first())
                    clickLayouts[layoutId] = (clickLayouts[layoutId] ?: 0) + 1
                }
                verifying = false; needHub = false; holds = 0; true   // 打开条目或修改正文后，完成判断必须重新复核
            }
            d.action != ActionKind.STOP -> true                         // 返回/滚动属于复核过程，保持复核状态
            holds >= MAX_HOLDS -> true
            returnToHub && hubLayout != null && layoutId.isNotEmpty() && layoutId != hubLayout -> {
                verifying = true; needHub = true; holds++; proposedAnswer = d.answer.take(1000); false
            }
            !verifying -> { verifying = true; needHub = false; holds++; proposedAnswer = d.answer.take(1000); false }
            else -> true
        }
        return lastVerdict
    }

    /** 最终回答：优先用模型的回答，缺失时用笔记。 */
    fun finalAnswer(d: RuleDecision): String = d.answer.ifBlank { notes }

    /** 附加到每次请求的上下文；不含规则原文以外的界面文字，笔记由模型自己给出。 */
    fun context(): String = buildString {
        if (goal.isNotBlank()) append(";goal=").append(goal)
        if (plan.isNotBlank()) append(";plan=").append(plan)
        if (notes.isNotBlank()) append(";notes=").append(notes)
        if (verifying) {
            append(";verify=You proposed finishing with this answer: ").append(proposedAnswer.take(600)).append(". ")
            if (needHub) append("You are not on the list screen you started from. First go BACK to that list and check whether any item that the goal covers is still unhandled. ")
            append("Check against goal and notes: is every part of the goal done? Scroll only as far as the goal needs (stop once items no longer qualify or after a few screens with nothing new); do not scroll through everything. ")
            append("The final answer must cover every item you handled (not only the last one) and say how many you looked at and which you skipped and why. ")
            append("If yes, return STOP again with the complete final answer. If not, continue with the next action.")
        }
    }

    fun reset() { notes = ""; plan = ""; goal = ""; verifying = false; proposedAnswer = ""; lastSeenCapture = -1; lastVerdict = true
        clickLayouts.clear(); needHub = false; holds = 0 }

    companion object { const val MAX_NOTES = 1500; const val MAX_PLAN = 400; const val MAX_HOLDS = 3; const val MAX_GOAL = 300 }
}
