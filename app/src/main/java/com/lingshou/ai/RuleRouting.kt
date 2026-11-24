package com.lingshou.ai

import com.lingshou.ai.core.*
import com.lingshou.ai.core.Target

/** 将模型候选接到实际观察；只有窗口图像能提供经过策略审核的视觉 Target。 */
object RuleRouting {
    fun requiresWindowProof(action: Action, inference: VisionEvaluation?): Boolean = action.isInput &&
        (action.targetKey.startsWith("vision:") || inference?.frame?.kind == FrameKind.WINDOW)
    /** @param visualRejection 模型要求坐标点击却被视觉门禁拒绝时的原因码；用于告诉模型和用户。 */
    data class Routed(val observation: Observation, val ruleEvaluation: RuleEvaluation?, val suggested: Target?, val marker: String?,
        val visualRejection: String? = null)
    fun prepare(observed: Observation, config: RunConfig, inference: VisionEvaluation?, knownRisk: String? = null): Routed {
        val ruleMode = config.rulesText.isNotBlank()
        // 画布上的文字（本机识别）同样参与页面风险检查：严格模式下画布里出现付款、广告、登录等字样时整页阻塞；宽松模式不做页面级阻塞。
        val ocrRisk = if (config.relaxed) null else inference?.frame?.takeIf { it.kind == FrameKind.WINDOW && it.ocr.isNotEmpty() }?.let { f ->
            when (GamePolicy.scene(Observation(observed.packageName, "", "", f.ocr.map { it.text }, emptyList()))) {
                GamePolicy.Scene.NORMAL -> null
                GamePolicy.Scene.PAYOUT -> "提现"; GamePolicy.Scene.PAYMENT -> "确认支付"; GamePolicy.Scene.INSTALL -> "安装"
                GamePolicy.Scene.AD -> "广告"; GamePolicy.Scene.PERMISSION -> "授予权限"; GamePolicy.Scene.LOGIN -> "登录"
                GamePolicy.Scene.UNKNOWN -> "无法判断页面"
            }
        }
        val marker = knownRisk ?: ocrRisk ?: inference?.let { VisionPolicy.dangerousScene(it.hint, config) }
        val suggested = inference?.takeIf {
            it.frame.kind == FrameKind.WINDOW && (!ruleMode ||
                it.hint.ruleDecision?.let { d -> d.action == ActionKind.CLICK && d.targetKey.isBlank() } == true)
        }?.let { VisionPolicy.allowedTarget(config, it.hint) }
        val observation = when {
            marker != null -> observed.copy(labels = observed.labels + marker, targets = emptyList())
            suggested != null -> observed.copy(targets = observed.targets + suggested)
            else -> observed
        }
        val evaluation = if (ruleMode) inference?.hint?.ruleDecision?.let { d ->
            RuleEvaluation(if (suggested != null) d.copy(targetKey = suggested.key) else d,
                inference.frame.pageId, inference.frame.contentId, inference.frame.capturedElapsedMs, inference.receivedElapsedMs)
        } else null
        val wantsPoint = ruleMode && inference?.frame?.kind == FrameKind.WINDOW &&
            inference.hint.ruleDecision?.let { it.action == ActionKind.CLICK && it.targetKey.isBlank() } == true
        val rejected = if (wantsPoint && suggested == null && marker == null) VisionPolicy.rejection(config, inference!!.hint) ?: "REJECTED" else null
        return Routed(observation, evaluation, suggested, marker, rejected)
    }
}
