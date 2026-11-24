package com.lingshou.ai.core

/**
 * 本地有界条件等待：模型只提出条件，执行器每轮用新观察判定，满足即提前结束等待、超时即放弃。
 * 判定只结束等待，不产生任何输入；风险场景、白名单和时效检查仍在规则引擎中先于判定执行。
 */
enum class WaitConditionKind { APPEAR, DISAPPEAR, ENABLED, PAGE_CHANGE, CONTENT_CHANGE, STABLE }
data class WaitCondition(val kind: WaitConditionKind, val label: String = "") {
    val needsLabel: Boolean get() = kind in setOf(WaitConditionKind.APPEAR, WaitConditionKind.DISAPPEAR, WaitConditionKind.ENABLED)
    /** 标签条件必须给出精确文字；其他条件不得附带文字。 */
    val valid: Boolean get() = label.length <= 80 && if (needsLabel) normalized(label).isNotEmpty() else label.isEmpty()
}

object WaitConditions {
    private fun visible(o: Observation, label: String): Boolean {
        val want = normalized(label)
        return o.labels.any { normalized(it) == want } || o.targets.any { normalized(it.label) == want }
    }

    /**
     * @param startPage/startContent 等待开始时的观察；@param stableSinceMs 当前 contentId 连续出现的起点。
     * STABLE 要求等待开始后内容至少连续 [settleMs] 不变，避免动画中途误判为稳定。
     */
    fun satisfied(c: WaitCondition, o: Observation, startPage: String, startContent: String,
        startedMs: Long, stableSinceMs: Long, now: Long, settleMs: Long): Boolean = when (c.kind) {
        WaitConditionKind.APPEAR -> visible(o, c.label)
        WaitConditionKind.DISAPPEAR -> !visible(o, c.label)
        WaitConditionKind.ENABLED -> o.targets.any { normalized(it.label) == normalized(c.label) && it.enabled && it.clickable && !it.sensitive }
        WaitConditionKind.PAGE_CHANGE -> o.pageId != startPage
        WaitConditionKind.CONTENT_CHANGE -> o.contentId != startContent
        WaitConditionKind.STABLE -> now - maxOf(stableSinceMs, startedMs) >= settleMs
    }
}
