package com.lingshou.ai

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import com.lingshou.ai.core.*
import java.util.concurrent.Executor
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.Future

/** 公共入口与完成回调由会话 worker 串行调用。 */
class VisionPipeline(
    context: Context,
    private val worker: Handler,
    private val state: SessionState,
    private val persistUsage: () -> Unit,
    private val authorization: () -> Long?,
    private val report: (String) -> Unit,
    private val client: ModelClient = VisionClient(context),
    private val now: () -> Long = SystemClock::elapsedRealtime
) {
    // 跨应用任务中当前应用会切换，每次读取最新配置。
    private val config get() = state.config
    private val budget = AiRequestBudget(state)
    private val backoff = ModelBackoff(config)
    private val network = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue<Runnable>(1),
        { r -> Thread(r, "ai-vision-http").apply { isDaemon = true } }, ThreadPoolExecutor.AbortPolicy())
    private var future: Future<*>? = null
    private var blockedPage = ""
    private var blockedContent = ""
    private var blockedMarker: String? = null
    private var closed = false
    private var current: VisionEvaluation? = null
    private var active: RequestGuard? = null
    private var timeout: Runnable? = null
    private var lastRequestMs = -1L
    private var consumedPage = ""
    private var consumedHash: Long? = null
    var statusCode: String = "AI_IDLE"; private set

    private fun running(): Boolean = !closed && !state.paused && !state.finished && now() < state.deadlineMs && authorization() != null
    private fun valid(g: RequestGuard): Boolean = active === g && running() && g.isAllowed()
    private fun safe(o: Observation): Boolean = GamePolicy.observationUsable(o, config) && o.packageName == config.targetPackage && GamePolicy.pageSafe(o, config)
    private fun emit(code: String) { statusCode = code; runCatching { report(code) } }
    private fun release(g: RequestGuard) {
        if (active !== g) return
        timeout?.let { worker.removeCallbacks(it) }; timeout = null; active = null; g.cancel()
        future?.cancel(true); future = null; network.purge()
    }
    private fun fail(g: RequestGuard, code: String, failure: ModelFailure? = null, retryAfterMs: Long? = null) {
        if (active !== g) return
        val count = running() && authorization() == g.epoch
        release(g)
        // 只对已发出的模型请求退避或锁定；采集失败不消耗额度，也不推迟下一次观察。
        failure?.let { backoff.onFailure(it, now(), retryAfterMs) }
        if (count) { state.aiFailures++; emit(failure?.code ?: code) }
    }
    val lockedCode: String? get() = backoff.lockedCode
    companion object {
        const val FAST_INTERVAL_MS = 3_000L
        /** 同一页面连续截图失败这么多次后，该页面改为只发控件文字（仅窗口模式除外），避免原地无限重试。 */
        const val MAX_CAPTURE_MISSES = 3
    }
    private var captureMisses = 0
    private var missPage = ""
    /** 最近一次回复被拒的原因码（只含码值），下一次请求告诉模型以便改正；成功后清空。 */
    var lastRejection: String = ""; private set
    fun blockedScene(o: Observation): String? {
        if (o.pageId != blockedPage || o.contentId != blockedContent || o.packageName != config.targetPackage) {
            blockedMarker = null; blockedPage = ""; blockedContent = ""
        }
        return blockedMarker
    }
    fun evaluation(o: Observation, now: Long): VisionEvaluation? {
        val e = current ?: return null
        if (!running() || authorization() != e.epoch || !safe(o) || o.pageId != e.frame.pageId || o.contentId != e.frame.contentId || !FrameChecks.decisionUsable(e, now, config)) { current = null; return null }
        return e
    }
    fun consume(decision: VisionEvaluation) {
        if (config.rulesText.isBlank()) { consumedPage = decision.frame.pageId; consumedHash = decision.frame.perceptualHash }
        current = null
    }
    fun shouldWait(): Boolean {
        active?.let { if (!valid(it)) release(it) }
        return active != null
    }
    /**
     * @param fastTrack 上一步动作已让画面变化且画面稳定时为 true：最短间隔降为 [FAST_INTERVAL_MS]，不必干等；
     * 请求总额度、失败退避与其他门禁不变。
     * @param stuck 上一步没有进展：AUTO 下改附目标窗口截图（视觉兜底），并告诉模型对照截图找按钮；不能截图时照常只发文字。
     */
    fun requestIfNeeded(adapter: VisionCapture, o: Observation, now: Long, modelContext: String = "", expectedEpoch: Long? = null, fastTrack: Boolean = false,
        stuck: Boolean = false, applicationCandidate: ApplicationCandidate? = null): Boolean {
        val epoch = authorization() ?: return false
        if (expectedEpoch != null && epoch != expectedEpoch) return false
        if (!running() || !config.aiEnabled || !safe(o) || blockedScene(o) != null) return false
        val planning = applicationCandidate != null
        if (planning && (!config.fullAccess || !config.agentMode || config.permissionPrompt != null ||
                AppMatcher.blocked(applicationCandidate!!.packageName) || o.targets.isNotEmpty() || o.labels.isNotEmpty())) return false
        // 按页面结构计数（内容可能每轮都在变，例如带动画的浮层）。
        if (o.pageId != missPage) { missPage = o.pageId; captureMisses = 0 }
        val noImage = !planning && captureMisses >= MAX_CAPTURE_MISSES && config.perceptionMode != PerceptionMode.WINDOW_ONLY
        val fallback = !planning && !noImage && stuck && adapter.windowCaptureSupported && PerceptionPolicy.fallbackAddsImage(config, o)
        val wanted = if (planning) PerceptionPlan(false, false) else PerceptionPolicy.plan(config, o, fallback) ?: return false
        val plan = if (noImage && wanted.needImage) PerceptionPlan(false, true) else wanted
        if (plan.needImage && !adapter.windowCaptureSupported) { emit("AI_WINDOW_CAPTURE_UNSUPPORTED"); return false }
        val base = if (plan === wanted) modelContext else modelContext + ";screenshotUnavailable=the screenshot of this screen could not be taken " +
            "(it may be protected or an overlay), so only the element list is sent. Work from the element list; coordinate taps are unavailable here."
        val context = if (!fallback) base else base + ";visionFallback=the last steps made no progress, so a screenshot of the target window is attached. " +
            "Compare it with the element list: the button you need may be an icon or drawn inside a canvas. " +
            (if (config.visionGesturesEnabled) "For a button that is not a listed element, use a coordinate tap (tap_point in Agent mode; image CLICK with empty targetKey and its box in rule mode)."
             else "Coordinate taps are turned off by the user, so choose a listed element, BACK, WAIT, or finish and explain which button could not be reached.")
        if (!planning && !plan.needImage && o.labels.none { it.isNotBlank() } && o.targets.isEmpty()) { emit("AI_TEXT_OBSERVATION_EMPTY"); return false }
        if (evaluation(o, now) != null) { state.aiCacheHits++; return false }
        if (shouldWait()) return true
        backoff.lockedCode?.let { emit(it); return false }
        if (!budget.available()) return false
        // 第三方客户端可能忽略 interrupt；线程未退出期间明确阻塞，绝不增建线程。
        if (active == null && network.activeCount > 0) { emit("AI_NETWORK_BUSY"); return true }
        val interval = if (fastTrack) minOf(config.aiMinIntervalMs, FAST_INTERVAL_MS) else config.aiMinIntervalMs
        if (lastRequestMs >= 0 && now - lastRequestMs < interval) return true
        // 退避期间保留上一次失败码作为状态，便于看到具体原因。
        if (backoff.waiting(now)) return true
        val g = RequestGuard(epoch, minOf(state.deadlineMs, now + config.aiTimeoutMs), authorization, this.now)
        active = g
        val timer = Runnable { if (active === g) fail(g, "AI_REQUEST_TIMEOUT", if (lastRequestMs >= 0 && future != null) ModelErrorPolicy.TIMEOUT else null) }
        timeout = timer
        worker.postDelayed(timer, (g.deadlineMs - this.now()).coerceAtLeast(0))
        var captureDelivered = false
        fun captured(frame: VisionFrame?) {
            if (captureDelivered) return
            captureDelivered = true
            if (!valid(g)) { if (active === g) release(g); return }
            if (frame == null || !FrameChecks.fresh(frame, this.now(), config) || frame.pageId != o.pageId || frame.contentId != o.contentId) {
                if (o.pageId == missPage) captureMisses++
                val why = if (frame == null) adapter.captureFailure.take(40) else "STALE"
                fail(g, if (why.isEmpty()) "AI_CAPTURE_UNAVAILABLE" else "AI_CAPTURE_UNAVAILABLE:$why"); return
            }
            if (frame.kind == FrameKind.WINDOW) captureMisses = 0
            if ((frame.kind == FrameKind.WINDOW) != plan.needImage) { fail(g, "AI_CAPTURE_MODE_MISMATCH"); return }
            if (config.rulesText.isBlank() && consumedPage == frame.pageId && consumedHash?.let { visualHashDistance(it, frame.perceptualHash) <= config.visionPixelDiffBits } == true) { release(g); emit("VISION_FRAME_ALREADY_USED"); return }
            if (!valid(g)) { release(g); return }
            if (!budget.reserve()) { release(g); return }
            LiveScreen.frame(frame) // 会话页实时画面：只在内存中，与发给模型的是同一张
            try { persistUsage() } catch (_: Exception) { fail(g, "AI_USAGE_PERSIST_FAILED"); return }
            if (!valid(g)) { release(g); return }
            lastRequestMs = this.now()
            // 放大二次定位会多发一次请求：只在还有剩余额度时允许，用掉的在结果回来后计入。
            (client as? VisionClient)?.zoomAllowed = budget.available()
            try {
                future = network.submit {
                    val result = runCatching { g.ensureAllowed(); client.classify(config, frame, o, context, g) }
                    worker.post {
                        if (!valid(g)) { if (active === g) release(g); return@post }
                        if (!DecisionTiming.usable(config, frame.capturedElapsedMs, this.now(), this.now())) { fail(g, "AI_DECISION_EXPIRED"); return@post }
                        val hint = result.getOrNull()
                        if (hint == null) {
                            val (failure, retryAfter) = modelFailureOf(result.exceptionOrNull())
                            lastRejection = if (failure.kind == ModelFailureKind.PROTOCOL) failure.code.substringAfter(':', "") else ""
                            fail(g, failure.code, failure, retryAfter); return@post
                        }
                        backoff.onSuccess(); lastRejection = ""
                        if (hint.extraRequests > 0) { state.aiRequests += hint.extraRequests; runCatching { persistUsage() } }
                        VisionPolicy.dangerousScene(hint, config)?.let { marker ->
                            blockedPage = o.pageId; blockedContent = o.contentId; blockedMarker = marker
                        }
                        release(g)
                        current = VisionEvaluation(frame, hint, this.now(), epoch)
                        emit("AI_RESULT_ACCEPTED")
                    }
                }
            } catch (_: Exception) { fail(g, "AI_REQUEST_FAILED") }
        }
        try {
            emit(if (plan !== wanted) "AI_PERCEPTION_TEXT_NO_SCREENSHOT" else if (fallback) "AI_PERCEPTION_FALLBACK" else if (!plan.needImage) "AI_PERCEPTION_TEXT" else if (plan.includeTree) "AI_PERCEPTION_HYBRID" else "AI_PERCEPTION_WINDOW")
            if (!plan.needImage) {
                captured(VisionFrame(byteArrayOf(), 0, 0, 0, o.pageId, o.contentId, this.now(), FrameKind.UI_TREE, o.packageName,
                    applicationCandidate = applicationCandidate))
            } else adapter.captureVision(config, o, Executor { worker.post(it) }) { frame -> worker.post { runCatching { captured(frame) }.onFailure { fail(g, "AI_CAPTURE_FAILED") } } }
        } catch (_: Exception) { fail(g, "AI_CAPTURE_FAILED") }
        return active != null
    }
    fun invalidate() { active?.let { release(it) }; current = null; captureMisses = 0; missPage = ""; consumedHash = null; consumedPage = ""; blockedMarker = null; blockedPage = ""; blockedContent = "" }
    fun close() { closed = true; invalidate(); network.shutdownNow() }
}
