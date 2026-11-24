package com.lingshou.ai.core

enum class PerceptionMode { AUTO, TEXT_ONLY, WINDOW_ONLY, HYBRID }
data class PerceptionPlan(val needImage: Boolean, val includeTree: Boolean)
object PerceptionPolicy {
    /**
     * @param fallback 卡住兜底：上一步没有进展（无变化、被拒、模型回复被拒）时，AUTO 也附目标窗口截图，
     * 让模型对照画面找按钮。仅文本模式从不截图；兜底只改变“发不发图”，不放宽任何点击门禁。
     */
    fun plan(config: RunConfig, observation: Observation, fallback: Boolean = false): PerceptionPlan? {
        if (observation.packageName != config.targetPackage || !GamePolicy.observationUsable(observation, config) ||
            !GamePolicy.pageSafe(observation, config)) return null
        return when (config.perceptionMode) {
            PerceptionMode.TEXT_ONLY -> PerceptionPlan(false, true)
            PerceptionMode.WINDOW_ONLY -> PerceptionPlan(true, false)
            PerceptionMode.HYBRID -> PerceptionPlan(true, true)
            PerceptionMode.AUTO -> PerceptionPlan(fallback || visualOnly(observation) || !observation.targets.any {
                GamePolicy.canExplore(it, config) || (it.scrollable && it.enabled && !it.sensitive)
            }, true)
        }
    }

    /**
     * 本次请求的帧类型是否与感知方式一致：图像帧只在需要或卡住兜底时允许；
     * 文字帧在发送控件树的模式下都允许（截图失败时退回只发文字，发出的内容比带图更少），仅窗口模式不允许。
     */
    fun frameAllowed(config: RunConfig, observation: Observation, image: Boolean): Boolean =
        if (image) plan(config, observation, fallback = true)?.needImage == true else plan(config, observation)?.includeTree == true

    /** 卡住兜底能否改附截图：只有 AUTO 会因此改变；其他模式本来就固定。 */
    fun fallbackAddsImage(config: RunConfig, observation: Observation): Boolean =
        plan(config, observation)?.needImage == false && plan(config, observation, fallback = true)?.needImage == true

    /**
     * 只有图像能看懂的内容：无文字的可点图标按钮，或占窗口大块面积却没有任何文字的可点区域（游戏画布、WebView、Unity/Cocos 表面）。
     * 只决定是否附截图；这些控件依旧因无标签而不能被直接点击。
     */
    fun visualOnly(o: Observation): Boolean = o.targets.any { t ->
        t.clickable && t.enabled && !t.sensitive && t.label.isBlank()
    } || o.targets.any { t ->
        val b = t.box ?: return@any false
        t.label.isBlank() && !t.sensitive && (b.right - b.left).toLong() * (b.bottom - b.top) >= 400_000L
    }
}
object DecisionTiming {
    fun usable(config: RunConfig, captured: Long, received: Long, now: Long): Boolean =
        captured >= 0 && captured <= received && received <= now &&
            received - captured <= config.aiTimeoutMs.toLong() + config.captureMaxAgeMs &&
            now - received <= config.visionCacheTtlMs
}
enum class TickDisposition { FINALIZE, REVOKED, CONTINUE }
object TickPolicy {
    fun afterDecision(state: SessionState, action: Action, currentEpoch: Boolean): TickDisposition = when {
        state.finished || action.kind == ActionKind.STOP -> TickDisposition.FINALIZE
        !currentEpoch -> TickDisposition.REVOKED
        else -> TickDisposition.CONTINUE
    }
    fun onFinally(state: SessionState, finalized: Boolean, cancelled: Boolean): TickDisposition = when {
        finalized -> TickDisposition.REVOKED
        state.finished -> TickDisposition.FINALIZE
        cancelled -> TickDisposition.REVOKED
        else -> TickDisposition.CONTINUE
    }
}
