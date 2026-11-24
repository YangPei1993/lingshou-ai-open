package com.lingshou.ai

import com.lingshou.ai.core.Observation
import com.lingshou.ai.core.TypingPolicy
import com.lingshou.ai.core.normalized
import org.json.JSONObject

/**
 * 编辑页的完整性检查。核对记录来自模型，只是本轮动作的前置条件，不是内容正确的证明，
 * 更不能代替设备侧的白名单、权限、底线与截图复核。不读取输入框内容，不持久化核对记录。
 */
internal object ContentReview {
    private val publishLabels = setOf("发布", "立即发布", "确认发布", "发布笔记", "发表", "发表笔记", "post", "publish", "post now")
    fun isPublish(label: String): Boolean = normalized(label) in publishLabels

    fun expectsPublication(goal: String): Boolean {
        val publishing = Regex("发布|发表|发(?:一篇|一条|篇|条|个)?(?:小红书|笔记|帖子|帖|内容|图文|文章)|发到|发出去|publish|\\bpost\\b", RegexOption.IGNORE_CASE).containsMatchIn(goal)
        val draftOnly = Regex("(?:不要|不|别|无需)(?:直接)?(?:发布|发表|发出)|保存草稿|存草稿|只写|只需写|\\bdraft\\b|do not (?:publish|post)",
            RegexOption.IGNORE_CASE).containsMatchIn(goal)
        return publishing && !draftOnly
    }

    // 排除首页“发布”入口：只有同时出现非搜索输入框与发布控件才视为编辑页。
    fun isComposer(observation: Observation): Boolean =
        observation.targets.any { it.editable && TypingPolicy.fieldAllowed(it) && !TypingPolicy.isSearchField(it) } &&
            observation.targets.any { it.enabled && isPublish(it.label) }

    /** 最终发布前逐项给出当前界面证据；有遗漏或无法核实时，不生成点击决策。 */
    fun beforePublish(args: JSONObject, label: String, observation: Observation) {
        if (!isPublish(label) || !isComposer(observation)) return
        val review = args.optJSONArray("content_review") ?: VisionProtocol.bad("CONTENT_REVIEW_REQUIRED")
        if (review.length() !in 1..20) VisionProtocol.bad("CONTENT_REVIEW_REQUIRED")
        for (i in 0 until review.length()) {
            val item = review.optJSONObject(i) ?: VisionProtocol.bad("CONTENT_REVIEW_REQUIRED")
            if ((item.opt("requirement") as? String).isNullOrBlank() ||
                (item.opt("evidence") as? String).isNullOrBlank()) VisionProtocol.bad("CONTENT_REVIEW_REQUIRED")
            if (item.opt("complete") != true) VisionProtocol.bad("CONTENT_INCOMPLETE")
        }
    }

    /** 编辑页不等于发布成功；允许以“未完成”如实报告阻塞，不要求冒险继续发布。 */
    fun beforeFinish(answer: String, goal: String, observation: Observation) {
        if (expectsPublication(goal) && isComposer(observation) && !answer.trimStart().startsWith("未完成"))
            VisionProtocol.bad("DRAFT_NOT_SUBMITTED")
    }
}
