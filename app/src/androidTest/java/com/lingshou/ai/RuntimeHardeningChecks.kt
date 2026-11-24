package com.lingshou.ai

import android.os.Handler
import android.os.HandlerThread
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import com.lingshou.ai.core.*
import com.lingshou.ai.core.Target
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.UUID

/** 合成观察、可控时间和模型替身；不触发系统截图、真实HTTP或权限授予。 */
@RunWith(AndroidJUnit4::class)
class RuntimeHardeningChecks {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val base = RunConfig("test.app", aiEnabled = true, rulesText = "按本次规则处理", visionGesturesEnabled = true)
    private val titleOnly = Observation("test.app", "page", "content", listOf("CANVAS_TITLE"), emptyList())
    private val withButton = titleOnly.copy(labels = listOf("PRIVATE_UI_LABEL_MARKER", "开始"), targets = listOf(Target("start", "id", "开始")))
    private fun window(o: Observation, time: Long = 100) = VisionFrame(ByteArray(100), 1, 1000, 1200,
        o.pageId, o.contentId, time, FrameKind.WINDOW, o.packageName, 1, FrameBounds(0, 0, 1000, 1200))
    private fun worker(h: Handler, block: () -> Unit) {
        val done = CountDownLatch(1); val error = AtomicReference<Throwable?>()
        h.post { try { block() } catch (e: Throwable) { error.set(e) } finally { done.countDown() } }
        assertTrue(done.await(5, TimeUnit.SECONDS)); error.get()?.let { throw it }
    }
    private val lastContext = AtomicReference("")
    private fun runPipeline(c: RunConfig, o: Observation, delay: Long = 0, stuck: Boolean = false, inspect: (VisionPipeline, Handler, AtomicLong, FrameKind?, Int) -> Unit) {
        val thread = HandlerThread("hardening-check").apply { start() }; val h = Handler(thread.looper)
        val now = AtomicLong(100); val kind = AtomicReference<FrameKind?>(); var captures = 0
        val done = CountDownLatch(1); val result = AtomicReference<String>()
        val capture = object : VisionCapture {
            override fun captureVision(config: RunConfig, observed: Observation, executor: Executor, callback: (VisionFrame?) -> Unit) {
                captures++; executor.execute { callback(window(observed, now.get())) }
            }
        }
        val client = object : ModelClient {
            override fun classify(config: RunConfig, frame: VisionFrame, observation: Observation, modelContext: String, guard: RequestGuard): VisionHint {
                kind.set(frame.kind); lastContext.set(modelContext); now.addAndGet(delay)
                return VisionHint("NORMAL", "", null, 1.0, RuleDecision(0, ActionKind.WAIT, confidence = 1.0))
            }
        }
        val state = SessionState(c, "hardening", 0, 0, 1)
        val pipe = VisionPipeline(instrumentation.targetContext, h, state, {}, { 1L }, { code ->
            if (code == "AI_RESULT_ACCEPTED" || code.endsWith("EXPIRED") || code.endsWith("FAILED")) { result.set(code); done.countDown() }
        }, client, { now.get() })
        try {
            worker(h) { pipe.requestIfNeeded(capture, o, now.get(), stuck = stuck) }
            assertTrue(done.await(4, TimeUnit.SECONDS))
            assertEquals("AI_RESULT_ACCEPTED", result.get())
            inspect(pipe, h, now, kind.get(), captures)
        } finally { worker(h) { pipe.close() }; thread.quitSafely(); thread.join(2000) }
    }
    @Test fun testStuckFallsBackToWindowScreenshotInAutoOnly() {
        // 有可点的文字按钮时 AUTO 只发文字；卡住后改附截图，并告诉模型这是视觉兜底。
        runPipeline(base, withButton) { _, _, _, kind, _ -> assertEquals(FrameKind.UI_TREE, kind); assertFalse(lastContext.get().contains("visionFallback")) }
        runPipeline(base, withButton, stuck = true) { pipe, _, _, kind, captures ->
            assertEquals(FrameKind.WINDOW, kind); assertEquals(1, captures); assertTrue(lastContext.get().contains("visionFallback"))
        }
        // 仅文本：用户选择从不截图，卡住也不截图。
        runPipeline(base.copy(perceptionMode = PerceptionMode.TEXT_ONLY), withButton, stuck = true) { _, _, _, kind, captures ->
            assertEquals(FrameKind.UI_TREE, kind); assertEquals(0, captures)
        }
    }
    @Test fun testAutoTitleOnlyCanvasUsesWindowInsteadOfBlindText() {
        runPipeline(base, titleOnly) { _, _, _, kind, captures -> assertEquals(FrameKind.WINDOW, kind); assertEquals(1, captures) }
    }
    @Test fun testExplicitTextNeverCapturesEvenWithoutTargets() {
        runPipeline(base.copy(perceptionMode = PerceptionMode.TEXT_ONLY), titleOnly) { _, _, _, kind, captures ->
            assertEquals(FrameKind.UI_TREE, kind); assertEquals(0, captures)
        }
    }
    @Test fun testHybridCapturesEvenWhenReadableControlsExist() {
        runPipeline(base.copy(perceptionMode = PerceptionMode.HYBRID), withButton) { _, _, _, kind, captures ->
            assertEquals(FrameKind.WINDOW, kind); assertEquals(1, captures)
        }
    }
    @Test fun testWindowOnlyDoesNotTransmitUiTreeAndHybridIncludesBoth() {
        val image = window(withButton)
        fun data(mode: PerceptionMode): Pair<String, JSONObject> {
            val payload = VisionProtocol.payload(base.copy(perceptionMode = mode), image, withButton, "NONE")
            val content = payload.getJSONArray("messages").getJSONObject(1).getJSONArray("content")
            assertEquals(2, content.length())
            return payload.toString() to JSONObject(content.getJSONObject(0).getString("text"))
        }
        val only = data(PerceptionMode.WINDOW_ONLY)
        assertFalse(only.first.contains("PRIVATE_UI_LABEL_MARKER"))
        assertEquals(0, only.second.optJSONArray("targets")?.length() ?: 0)
        val hybrid = data(PerceptionMode.HYBRID)
        assertTrue(hybrid.first.contains("PRIVATE_UI_LABEL_MARKER"))
        assertEquals(1, hybrid.second.getJSONArray("targets").length())
    }
    @Test fun testNormalSixSecondResponseUsesTtlFromReceipt() {
        runPipeline(base, withButton, 6000) { pipe, h, now, _, _ ->
            worker(h) { assertNotNull(pipe.evaluation(withButton, now.get())) }
            now.addAndGet(base.visionCacheTtlMs)
            worker(h) { assertNotNull(pipe.evaluation(withButton, now.get())) }
            now.incrementAndGet()
            worker(h) { assertNull(pipe.evaluation(withButton, now.get())) }
        }
    }
    @Test fun testImageDecisionNeedsNewWindowProofEvenAfterSlowInference() {
        val c = base.copy(perceptionMode = PerceptionMode.HYBRID)
        val original = window(titleOnly)
        val decision = VisionEvaluation(original, VisionHint("NORMAL", "开始", VisionBox(400, 400, 600, 600), .99), 6100, 1)
        assertTrue(FrameChecks.decisionUsable(decision, 6200, c))
        val fresh = original.copy(capturedElapsedMs = 6200)
        assertTrue(FrameChecks.revalidated(decision, fresh, 6500, c))
        assertFalse(FrameChecks.revalidated(decision, fresh.copy(perceptualHash = -1), 6500, c))
        assertFalse(FrameChecks.revalidated(decision, fresh.copy(windowId = 2), 6500, c))
        assertFalse(FrameChecks.revalidated(decision, fresh.copy(capturedElapsedMs = 6000), 6500, c))
        assertFalse(FrameChecks.revalidated(decision, fresh.copy(contentId = "changed"), 6500, c))
        assertFalse(FrameChecks.revalidated(decision, fresh, 6750, c.copy(captureMaxAgeMs = 500)))
        assertFalse(FrameChecks.revalidated(decision, fresh.copy(capturedElapsedMs = 6200), 11201, c))
    }
    @Test fun testPerceptionAndFreshCaptureBudgetSurviveAppConfig() {
        val prefix = "hardening-${UUID.randomUUID()}-"; val names = mutableSetOf<String>()
        val isolated = object : ContextWrapper(instrumentation.targetContext) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                names.add(prefix + name); return baseContext.getSharedPreferences(prefix + name, mode)
            }
        }
        try {
            assertEquals(PerceptionMode.AUTO, AppConfig.load(isolated).perceptionMode)
            val config = base.copy(perceptionMode = PerceptionMode.HYBRID, captureMaxAgeMs = 2500, visionCacheTtlMs = 10000)
            AppConfig.save(isolated, config)
            val restored = AppConfig.load(isolated)
            assertEquals(config.perceptionMode, restored.perceptionMode)
            assertEquals(2500L, restored.captureMaxAgeMs)
            assertEquals(10000L, restored.visionCacheTtlMs)
        } finally { names.forEach { instrumentation.targetContext.deleteSharedPreferences(it) } }
    }
    @Test fun testEveryImageInputRequiresProofIncludingNodeClickBackAndScroll() {
        val image = VisionEvaluation(window(withButton), VisionHint("NORMAL", "", null, 1.0), 6100)
        val text = image.copy(frame = VisionFrame(byteArrayOf(), 0, 0, 0, "page", "content", 100, FrameKind.UI_TREE, "test.app"))
        for (kind in listOf(ActionKind.CLICK, ActionKind.BACK, ActionKind.SCROLL_FORWARD, ActionKind.SCROLL_BACKWARD)) {
            val action = Action(kind, "rule", "start", "page", "rule")
            assertTrue(RuleRouting.requiresWindowProof(action, image))
            assertFalse(RuleRouting.requiresWindowProof(action, text))
        }
        assertFalse(RuleRouting.requiresWindowProof(Action(ActionKind.WAIT, "wait"), image))
    }
    @Test fun testWindowOnlyRejectsInventedNodeActions() {
        val c = base.copy(perceptionMode = PerceptionMode.WINDOW_ONLY)
        val raw = """{"scene":"NORMAL","label":"开始","confidence":0.99,"box":[400,400,600,600],"action":"CLICK","ruleIndex":1,"targetKey":"","waitMs":0}"""
        assertEquals(ActionKind.CLICK, VisionProtocol.parse(raw, c, window(withButton), withButton).ruleDecision!!.action)
        for (bad in listOf(raw.replace("\"targetKey\":\"\"", "\"targetKey\":\"start\""), raw.replace("CLICK", "SCROLL_FORWARD"))) {
            assertTrue(runCatching { VisionProtocol.parse(bad, c, window(withButton), withButton) }.isFailure)
        }
    }
    @Test fun testUnsupportedWindowDoesNotSilentlyFallBackOrConsumeQuota() {
        val thread = HandlerThread("unsupported-window").apply { start() }; val h = Handler(thread.looper)
        val s = SessionState(base, "unsupported", 0, 0, 1)
        val source = object : VisionCapture {
            override val windowCaptureSupported = false
            override fun captureVision(config: RunConfig, observed: Observation, executor: Executor, callback: (VisionFrame?) -> Unit) { fail("不得调用不支持的截图") }
        }
        val client = object : ModelClient {
            override fun classify(config: RunConfig, frame: VisionFrame, observation: Observation, modelContext: String, guard: RequestGuard): VisionHint = error("不得调用模型")
        }
        val pipe = VisionPipeline(instrumentation.targetContext, h, s, {}, { 1L }, {}, client, { 100L })
        try {
            worker(h) {
                assertFalse(pipe.requestIfNeeded(source, titleOnly, 100))
                assertEquals("AI_WINDOW_CAPTURE_UNSUPPORTED", pipe.statusCode)
                assertEquals(0L, s.aiRequests)
                assertFalse(pipe.shouldWait())
            }
        } finally { worker(h) { pipe.close() }; thread.quitSafely(); thread.join(2000) }
    }
    @Test fun testRepeatedCaptureFailureFallsBackToTextOnThatPage() {
        val thread = HandlerThread("capture-misses").apply { start() }; val h = Handler(thread.looper)
        val s = SessionState(base.copy(perceptionMode = PerceptionMode.HYBRID), "misses", 0, 0, 1)
        var captures = 0
        val codes = mutableListOf<String>()
        val source = object : VisionCapture {
            override val captureFailure = "NO_TARGET_WINDOW"
            override fun captureVision(config: RunConfig, observed: Observation, executor: Executor, callback: (VisionFrame?) -> Unit) { captures++; callback(null) }
        }
        val sent = CountDownLatch(1); val kind = AtomicReference<FrameKind?>(); val context = AtomicReference("")
        val client = object : ModelClient {
            override fun classify(config: RunConfig, frame: VisionFrame, observation: Observation, modelContext: String, guard: RequestGuard): VisionHint {
                kind.set(frame.kind); context.set(modelContext); sent.countDown()
                return VisionHint("NORMAL", "", null, 1.0, RuleDecision(0, ActionKind.WAIT, confidence = 1.0))
            }
        }
        val pipe = VisionPipeline(instrumentation.targetContext, h, s, {}, { 1L }, { synchronized(codes) { codes.add(it) } }, client, { 100L })
        try {
            repeat(VisionPipeline.MAX_CAPTURE_MISSES) { worker(h) { pipe.requestIfNeeded(source, withButton, 100) } }
            assertEquals(VisionPipeline.MAX_CAPTURE_MISSES, captures)
            assertTrue(synchronized(codes) { codes.contains("AI_CAPTURE_UNAVAILABLE:NO_TARGET_WINDOW") })
            worker(h) { pipe.requestIfNeeded(source, withButton, 100) }
            assertTrue(sent.await(3, TimeUnit.SECONDS))
            assertEquals(VisionPipeline.MAX_CAPTURE_MISSES, captures) // 不再截图
            assertEquals(FrameKind.UI_TREE, kind.get()); assertTrue(context.get().contains("screenshotUnavailable"))
            assertTrue(synchronized(codes) { codes.contains("AI_PERCEPTION_TEXT_NO_SCREENSHOT") })
        } finally { worker(h) { pipe.close() }; thread.quitSafely(); thread.join(2000) }
    }
    @Test fun testImageModeRejectsCaptureAdapterReturningOnlyText() {
        val thread = HandlerThread("capture-mode-mismatch").apply { start() }; val h = Handler(thread.looper)
        val s = SessionState(base.copy(perceptionMode = PerceptionMode.HYBRID), "mismatch", 0, 0, 1)
        val failed = CountDownLatch(1)
        val source = object : VisionCapture {
            override fun captureVision(config: RunConfig, observed: Observation, executor: Executor, callback: (VisionFrame?) -> Unit) {
                callback(VisionFrame(byteArrayOf(), 0, 0, 0, observed.pageId, observed.contentId, 100, FrameKind.UI_TREE, observed.packageName))
            }
        }
        val client = object : ModelClient {
            override fun classify(config: RunConfig, frame: VisionFrame, observation: Observation, modelContext: String, guard: RequestGuard): VisionHint = error("不得用缺图输入调用模型")
        }
        val pipe = VisionPipeline(instrumentation.targetContext, h, s, {}, { 1L }, { if (it == "AI_CAPTURE_MODE_MISMATCH") failed.countDown() }, client, { 100L })
        try {
            worker(h) { pipe.requestIfNeeded(source, withButton, 100) }
            assertTrue(failed.await(3, TimeUnit.SECONDS))
            worker(h) { assertEquals(0L, s.aiRequests); assertFalse(pipe.shouldWait()) }
        } finally { worker(h) { pipe.close() }; thread.quitSafely(); thread.join(2000) }
    }
}
