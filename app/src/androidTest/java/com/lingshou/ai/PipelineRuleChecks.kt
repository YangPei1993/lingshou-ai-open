package com.lingshou.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import android.os.Handler
import android.os.HandlerThread
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong
import com.lingshou.ai.core.*

/** 仅使用合成界面与离线协议，不读取密钥或采集截图。 */
@RunWith(AndroidJUnit4::class)
class PipelineRuleChecks {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val config = RunConfig("com.example.test", aiEnabled = true, rulesText = "点击开始")
    private val observation = Observation(config.targetPackage, "p", "c", listOf("开始"), listOf(Target("k", "id", "开始")))
    private val frame = VisionFrame(byteArrayOf(), 0, 0, 0, "p", "c", 100, FrameKind.UI_TREE, config.targetPackage)
    @Test fun testPayloadRulesAndUiOnly() {
        val first = VisionProtocol.payload(config, frame, observation, "WAIT").toString()
        val second = VisionProtocol.payload(config.copy(rulesText = "等待结束"), frame, observation, "WAIT").toString()
        assertTrue(first.contains("点击开始")); assertFalse(first.contains("image_url")); assertFalse(first == second)
    }
    @Test fun testStrictActions() {
        val valid = """{"scene":"NORMAL","label":"开始","confidence":0.99,"box":[0,0,0,0],"action":"CLICK","ruleIndex":1,"targetKey":"k","waitMs":0}"""
        assertEquals(ActionKind.CLICK, VisionProtocol.parse(valid, config, frame, observation).ruleDecision!!.action)
        for (bad in listOf(valid.replace("CLICK", "RELAUNCH"), valid.replace("CLICK", "invented"), valid.replace("0.99", "1.2"), valid.replace("\"k\"", "\"missing\""))) {
            try { VisionProtocol.parse(bad, config, frame, observation); fail("必须拒绝非法协议") } catch (_: IllegalArgumentException) { }
        }
    }
    @Test fun testGuardEpochDeadlineAndCancel() {
        var epoch: Long? = 1; var time = 100L
        val guard = RequestGuard(1, 200, { epoch }, { time })
        assertTrue(guard.isAllowed()); epoch = 2; assertFalse(guard.isAllowed())
        epoch = 1; time = 200; assertFalse(guard.isAllowed())
        time = 100; guard.cancel(); assertFalse(guard.isAllowed())
    }
    private fun onWorker(handler: Handler, block: () -> Unit) {
        val done = CountDownLatch(1)
        var failure: Throwable? = null
        handler.post { try { block() } catch (e: Throwable) { failure = e } finally { done.countDown() } }
        assertTrue(done.await(5, TimeUnit.SECONDS)); failure?.let { throw it }
    }
    @Test fun testOldTurnCannotBindToResumedAuthorization() {
        val thread = HandlerThread("old-turn-tests").apply { start() }; val handler = Handler(thread.looper)
        val state = SessionState(config, "old-turn", 0, 0, 0)
        var captures = 0; var calls = 0
        val capture = object : VisionCapture {
            override fun captureVision(config: RunConfig, observed: Observation, executor: Executor, callback: (VisionFrame?) -> Unit) { captures++ }
        }
        val client = object : ModelClient {
            override fun classify(config: RunConfig, frame: VisionFrame, observation: Observation, modelContext: String, guard: RequestGuard): VisionHint { calls++; error("unexpected") }
        }
        val pipe = VisionPipeline(instrumentation.targetContext, handler, state, {}, { 3L }, {}, client, { 100L })
        try {
            onWorker(handler) {
                for (observed in listOf(observation, observation.copy(labels = emptyList(), targets = emptyList()))) {
                    assertFalse(pipe.requestIfNeeded(capture, observed, 100, expectedEpoch = 1L))
                }
                assertFalse(pipe.shouldWait()); assertEquals(0, captures); assertEquals(0, calls)
                assertEquals(0L, state.aiRequests); assertEquals(0L, state.aiFailures)
            }
        } finally { onWorker(handler) { pipe.close() }; thread.quitSafely() }
    }
    @Test fun testUnplannedAppPlanningConsumesQuotaWithoutReadingOrCapturingItsUi() {
        val thread = HandlerThread("app-planning-tests").apply { start() }; val handler = Handler(thread.looper)
        val c = config.copy(agentMode = true, fullAccess = true, perceptionMode = PerceptionMode.HYBRID)
        val candidate = ApplicationCandidate("next.game", "滑雪大冒险")
        val o = candidate.planningObservation(c.targetPackage)
        val state = SessionState(c, "app-planning", 0, 0, 0)
        val accepted = CountDownLatch(1)
        val capture = object : VisionCapture {
            override fun captureVision(config: RunConfig, observed: Observation, executor: Executor, callback: (VisionFrame?) -> Unit) { fail("未规划应用不能采集界面") }
        }
        val client = object : ModelClient {
            override fun classify(config: RunConfig, frame: VisionFrame, observation: Observation, modelContext: String, guard: RequestGuard): VisionHint {
                assertEquals(candidate, frame.applicationCandidate); assertEquals(FrameKind.UI_TREE, frame.kind)
                assertTrue(frame.jpeg.isEmpty()); assertTrue(observation.targets.isEmpty()); assertTrue(observation.labels.isEmpty())
                return VisionHint("NORMAL", "", null, 1.0, RuleDecision(1, ActionKind.WAIT, confidence = 1.0,
                    applications = listOf(PlannedApplication(candidate.packageName, "执行游戏任务"))))
            }
        }
        val pipe = VisionPipeline(instrumentation.targetContext, handler, state, {}, { 1L }, { if (it == "AI_RESULT_ACCEPTED") accepted.countDown() }, client, { 100L })
        try {
            onWorker(handler) { pipe.requestIfNeeded(capture, o, 100, applicationCandidate = candidate) }
            assertTrue(accepted.await(3, TimeUnit.SECONDS))
            onWorker(handler) { assertEquals(1L, state.aiRequests); assertNotNull(pipe.evaluation(o, 100)); assertFalse(candidate.packageName in state.config.allowedPackages) }
        } finally { onWorker(handler) { pipe.close() }; thread.quitSafely() }
    }
    @Test fun testPipelineUiQuotaPersistenceAndTtl() {
        val thread = HandlerThread("rule-tests").apply { start() }; val handler = Handler(thread.looper)
        val clock = AtomicLong(100); val epoch = AtomicLong(1)
        val state = SessionState(config, "test", 0, 0, 0)
        val called = CountDownLatch(1); val accepted = CountDownLatch(1); var captures = 0
        val capture = object : VisionCapture {
            override fun captureVision(config: RunConfig, observed: Observation, executor: Executor, callback: (VisionFrame?) -> Unit) { captures++ }
        }
        val client = object : ModelClient {
            override fun classify(config: RunConfig, frame: VisionFrame, observation: Observation, modelContext: String, guard: RequestGuard): VisionHint {
                assertEquals(FrameKind.UI_TREE, frame.kind); called.countDown()
                return VisionHint("NORMAL", "", null, 1.0, RuleDecision(1, ActionKind.WAIT, confidence = 1.0))
            }
        }
        val pipe = VisionPipeline(instrumentation.targetContext, handler, state, {}, { epoch.get() },
            { if (it == "AI_RESULT_ACCEPTED") accepted.countDown() }, client, { clock.get() })
        try {
            onWorker(handler) { pipe.requestIfNeeded(capture, observation, clock.get()) }
            assertTrue(called.await(3, TimeUnit.SECONDS))
            assertTrue(accepted.await(3, TimeUnit.SECONDS))
            onWorker(handler) { assertEquals(0, captures); assertEquals(1L, state.aiRequests); assertNotNull(pipe.evaluation(observation, clock.get())) }
            clock.set(10000)
            onWorker(handler) { assertNull(pipe.evaluation(observation, clock.get())); pipe.close() }
            val failedState = SessionState(config, "persist", 0, 0, 0)
            var calls = 0
            val never = object : ModelClient {
                override fun classify(config: RunConfig, frame: VisionFrame, observation: Observation, modelContext: String, guard: RequestGuard): VisionHint { calls++; error("unexpected") }
            }
            val failed = VisionPipeline(instrumentation.targetContext, handler, failedState, { error("offline") }, { 1L }, {}, never, { clock.get() })
            onWorker(handler) { failed.requestIfNeeded(capture, observation, clock.get()); assertEquals(0, calls); assertEquals(1L, failedState.aiRequests); assertFalse(failed.shouldWait()); failed.close() }
            val exhausted = SessionState(config, "quota", 0, 0, 0).apply { aiRequests = config.aiMaxRequests.toLong() }
            val quota = VisionPipeline(instrumentation.targetContext, handler, exhausted, {}, { 1L }, {}, never, { clock.get() })
            onWorker(handler) { assertFalse(quota.requestIfNeeded(capture, observation.copy(labels = emptyList(), targets = emptyList()), clock.get())); assertEquals(0, captures); quota.close() }
        } finally { onWorker(handler) { pipe.close() }; thread.quitSafely() }
    }
    @Test fun testLateCaptureAndMissingCallbackRelease() {
        val thread = HandlerThread("late-rule-tests").apply { start() }; val handler = Handler(thread.looper)
        val clock = AtomicLong(100); val epoch = AtomicLong(1)
        val state = SessionState(config.copy(aiTimeoutMs = 2000), "late", 0, 0, 0)
        var savedCallback: ((VisionFrame?) -> Unit)? = null; var calls = 0
        val capture = object : VisionCapture {
            override fun captureVision(config: RunConfig, observed: Observation, executor: Executor, callback: (VisionFrame?) -> Unit) { savedCallback = callback }
        }
        val client = object : ModelClient {
            override fun classify(config: RunConfig, frame: VisionFrame, observation: Observation, modelContext: String, guard: RequestGuard): VisionHint { calls++; error("unexpected") }
        }
        val pipe = VisionPipeline(instrumentation.targetContext, handler, state, {}, { epoch.get() }, {}, client, { clock.get() })
        val empty = observation.copy(labels = emptyList(), targets = emptyList())
        try {
            onWorker(handler) { assertTrue(pipe.requestIfNeeded(capture, empty, clock.get())) }
            epoch.set(2)
            onWorker(handler) { savedCallback!!(frame); assertFalse(pipe.shouldWait()); assertEquals(0L, state.aiRequests); assertEquals(0L, state.aiFailures) }
            onWorker(handler) { assertTrue(pipe.requestIfNeeded(capture, empty, clock.get())) }
            clock.set(2200)
            val expired = CountDownLatch(1); handler.postDelayed({ expired.countDown() }, 2100)
            assertTrue(expired.await(4, TimeUnit.SECONDS))
            onWorker(handler) { assertFalse(pipe.shouldWait()); assertEquals(1L, state.aiFailures); assertEquals(0, calls); assertEquals(0L, state.aiRequests) }
        } finally { onWorker(handler) { pipe.close() }; thread.quitSafely() }
    }
    @Test fun testPausedLateResponseCannotBecomeEvaluation() {
        val thread = HandlerThread("late-response-tests").apply { start() }; val handler = Handler(thread.looper)
        val clock = AtomicLong(100); val epoch = AtomicLong(1); val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val state = SessionState(config, "late-response", 0, 0, 0)
        val client = object : ModelClient {
            override fun classify(config: RunConfig, frame: VisionFrame, observation: Observation, modelContext: String, guard: RequestGuard): VisionHint {
                entered.countDown(); release.await(3, TimeUnit.SECONDS)
                return VisionHint("NORMAL", "", null, 1.0, RuleDecision(1, ActionKind.WAIT))
            }
        }
        val capture = object : VisionCapture {
            override fun captureVision(config: RunConfig, observed: Observation, executor: Executor, callback: (VisionFrame?) -> Unit) { fail("UI不得截图") }
        }
        val pipe = VisionPipeline(instrumentation.targetContext, handler, state, {}, { epoch.get() }, {}, client, { clock.get() })
        try {
            onWorker(handler) { pipe.requestIfNeeded(capture, observation, clock.get()) }
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            onWorker(handler) { state.paused = true; epoch.incrementAndGet(); pipe.invalidate(); state.paused = false }
            release.countDown()
            val drained = CountDownLatch(1); handler.postDelayed({ drained.countDown() }, 100)
            assertTrue(drained.await(3, TimeUnit.SECONDS))
            onWorker(handler) { assertNull(pipe.evaluation(observation, clock.get())); assertEquals(0L, state.aiFailures); assertEquals(1L, state.aiRequests) }
        } finally { release.countDown(); onWorker(handler) { pipe.close() }; thread.quitSafely() }
    }
    @Test fun testDangerousSceneRemainsBlockedAfterTtlUntilInvalidated() {
        val thread = HandlerThread("risk-scene-tests").apply { start() }; val handler = Handler(thread.looper)
        val clock = AtomicLong(100); val accepted = CountDownLatch(1); var calls = 0
        val state = SessionState(config, "risk", 0, 0, 0)
        val client = object : ModelClient {
            override fun classify(config: RunConfig, frame: VisionFrame, observation: Observation, modelContext: String, guard: RequestGuard): VisionHint {
                calls++; return VisionHint("AD", "", null, 1.0, RuleDecision(0, ActionKind.WAIT))
            }
        }
        val capture = object : VisionCapture {
            override fun captureVision(config: RunConfig, observed: Observation, executor: Executor, callback: (VisionFrame?) -> Unit) { fail("UI不得截图") }
        }
        val pipe = VisionPipeline(instrumentation.targetContext, handler, state, {}, { 1L }, { if (it == "AI_RESULT_ACCEPTED") accepted.countDown() }, client, { clock.get() })
        try {
            onWorker(handler) { pipe.requestIfNeeded(capture, observation, clock.get()) }
            assertTrue(accepted.await(3, TimeUnit.SECONDS)); clock.set(20000)
            onWorker(handler) {
                assertEquals("广告", pipe.blockedScene(observation)); assertFalse(pipe.requestIfNeeded(capture, observation, clock.get()))
                assertEquals(1, calls); assertNull(pipe.evaluation(observation, clock.get()))
                pipe.invalidate(); assertNull(pipe.blockedScene(observation))
                pipe.requestIfNeeded(capture, observation, clock.get())
            }
        } finally { onWorker(handler) { pipe.close() }; thread.quitSafely() }
    }
    @Test fun testIgnoringInterruptDoesNotGrowNetworkThreads() {
        val thread = HandlerThread("bounded-network-tests").apply { start() }; val handler = Handler(thread.looper)
        val clock = AtomicLong(100); val entered = CountDownLatch(1); val release = CountDownLatch(1); val calls = AtomicLong(0)
        val state = SessionState(config, "bounded", 0, 0, 0)
        val client = object : ModelClient {
            override fun classify(config: RunConfig, frame: VisionFrame, observation: Observation, modelContext: String, guard: RequestGuard): VisionHint {
                calls.incrementAndGet(); entered.countDown()
                while (release.count > 0) { try { release.await(30, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {} }
                return VisionHint("NORMAL", "", null, 1.0)
            }
        }
        val capture = object : VisionCapture {
            override fun captureVision(config: RunConfig, observed: Observation, executor: Executor, callback: (VisionFrame?) -> Unit) { fail("UI不得截图") }
        }
        val pipe = VisionPipeline(instrumentation.targetContext, handler, state, {}, { 1L }, {}, client, { clock.get() })
        try {
            onWorker(handler) { pipe.requestIfNeeded(capture, observation, clock.get()) }; assertTrue(entered.await(3, TimeUnit.SECONDS))
            onWorker(handler) {
                pipe.invalidate(); clock.set(20000)
                repeat(10) { assertTrue(pipe.requestIfNeeded(capture, observation, clock.get())) }
                assertEquals(1L, calls.get()); assertEquals(1L, state.aiRequests)
            }
        } finally { release.countDown(); onWorker(handler) { pipe.close() }; thread.quitSafely() }
    }
    @Test fun testDuplicateCaptureCallbackConsumesQuotaOnlyOnce() {
        val thread = HandlerThread("duplicate-capture").apply { start() }; val handler = Handler(thread.looper)
        val state = SessionState(config, "duplicate", 0, 0, 0)
        val accepted = CountDownLatch(1); val calls = AtomicLong(0)
        val empty = observation.copy(labels = emptyList(), targets = emptyList())
        val synthetic = VisionFrame(ByteArray(100), 1, 100, 100, "p", "c", 100,
            FrameKind.WINDOW, config.targetPackage, 1, FrameBounds(0, 0, 100, 100))
        val capture = object : VisionCapture {
            override fun captureVision(config: RunConfig, observed: Observation, executor: Executor, callback: (VisionFrame?) -> Unit) {
                callback(synthetic); callback(synthetic)
            }
        }
        val client = object : ModelClient {
            override fun classify(config: RunConfig, frame: VisionFrame, observation: Observation, modelContext: String, guard: RequestGuard): VisionHint {
                calls.incrementAndGet(); return VisionHint("NORMAL", "", null, 1.0, RuleDecision(0, ActionKind.WAIT, confidence = 1.0))
            }
        }
        val pipe = VisionPipeline(instrumentation.targetContext, handler, state, {}, { 1L },
            { if (it == "AI_RESULT_ACCEPTED") accepted.countDown() }, client, { 100L })
        try {
            onWorker(handler) { pipe.requestIfNeeded(capture, empty, 100) }
            assertTrue(accepted.await(3, TimeUnit.SECONDS))
            onWorker(handler) { assertEquals(1L, calls.get()); assertEquals(1L, state.aiRequests) }
        } finally { onWorker(handler) { pipe.close() }; thread.quitSafely() }
    }
    @Test fun testRetryableErrorsBackOffAndAuthRejectionLocksModel() {
        val thread = HandlerThread("model-error-tests").apply { start() }; val handler = Handler(thread.looper)
        val clock = AtomicLong(100); val calls = AtomicLong(0)
        val state = SessionState(config, "model-errors", 0, 0, 0)
        val client = object : ModelClient {
            override fun classify(config: RunConfig, frame: VisionFrame, observation: Observation, modelContext: String, guard: RequestGuard): VisionHint =
                throw ModelHttpException(if (calls.incrementAndGet() == 1L) 503 else 401, null)
        }
        val capture = object : VisionCapture {
            override fun captureVision(config: RunConfig, observed: Observation, executor: Executor, callback: (VisionFrame?) -> Unit) { fail("UI不得截图") }
        }
        val pipe = VisionPipeline(instrumentation.targetContext, handler, state, {}, { 1L }, {}, client, { clock.get() })
        fun drain() { val d = CountDownLatch(1); handler.postDelayed({ d.countDown() }, 200); assertTrue(d.await(3, TimeUnit.SECONDS)) }
        try {
            onWorker(handler) { pipe.requestIfNeeded(capture, observation, clock.get()) }
            drain()
            onWorker(handler) {
                assertEquals("AI_HTTP_SERVER_ERROR", pipe.statusCode); assertEquals(1L, state.aiFailures)
                clock.set(100 + config.aiMinIntervalMs - 1)
                assertTrue(pipe.requestIfNeeded(capture, observation, clock.get()))
            }
            drain()
            onWorker(handler) { assertEquals(1L, calls.get()); clock.set(100 + config.aiMinIntervalMs); pipe.requestIfNeeded(capture, observation, clock.get()) }
            drain()
            onWorker(handler) {
                assertEquals(2L, calls.get()); assertEquals("AI_HTTP_AUTH_REJECTED", pipe.lockedCode)
                clock.set(1_000_000) // 远超退避但仍在会话期限内
                assertFalse(pipe.requestIfNeeded(capture, observation, clock.get()))
                assertEquals(2L, state.aiRequests); assertEquals(2L, state.aiFailures)
            }
            drain()
            assertEquals(2L, calls.get())
        } finally { onWorker(handler) { pipe.close() }; thread.quitSafely() }
    }
    @Test fun testWaitForConditionProtocol() {
        val base = """{"scene":"NORMAL","label":"","confidence":0.99,"box":[0,0,0,0],"action":"WAIT","ruleIndex":1,"targetKey":"","waitMs":8000"""
        val parsed = VisionProtocol.parse("$base,\"waitFor\":{\"kind\":\"APPEAR\",\"label\":\"下一关\"}}", config, frame, observation).ruleDecision!!
        assertEquals(WaitCondition(WaitConditionKind.APPEAR, "下一关"), parsed.waitFor)
        assertEquals(WaitCondition(WaitConditionKind.STABLE), VisionProtocol.parse("$base,\"waitFor\":{\"kind\":\"STABLE\"}}", config, frame, observation).ruleDecision!!.waitFor)
        assertNull(VisionProtocol.parse("$base}", config, frame, observation).ruleDecision!!.waitFor)
        val bad = listOf(
            "$base,\"waitFor\":{\"kind\":\"CLICK_WHEN\",\"label\":\"x\"}}",
            "$base,\"waitFor\":{\"kind\":\"APPEAR\"}}",
            "$base,\"waitFor\":{\"kind\":\"PAGE_CHANGE\",\"label\":\"x\"}}",
            "$base,\"waitFor\":\"APPEAR\"}",
            "${base.replace("8000", "0")},\"waitFor\":{\"kind\":\"STABLE\"}}")
        for (raw in bad) {
            try { VisionProtocol.parse(raw, config, frame, observation); fail("必须拒绝非法等待条件: $raw") } catch (_: IllegalArgumentException) { }
        }
    }
    @Test fun testTolerantFormattingButStrictSemantics() {
        fun parse(raw: String) = VisionProtocol.parse(raw, config, frame, observation)
        val fenced = "好的，结果如下：\n```json\n{\"scene\":\"normal\",\"label\":\"开始\",\"confidence\":\"0.95\",\"action\":\"click\",\"ruleIndex\":\"1\",\"targetKey\":\"k\",\"waitMs\":0}\n```"
        val d = parse(fenced).ruleDecision!!
        assertEquals(ActionKind.CLICK, d.action); assertEquals("k", d.targetKey); assertEquals(0.95, d.confidence, 1e-9)
        val wait = parse("""{"scene":"NORMAL","confidence":95,"action":"WAIT","box":null,"targetKey":null}""").ruleDecision!!
        assertEquals(ActionKind.WAIT, wait.action); assertEquals(0, wait.ruleIndex); assertEquals(0.95, wait.confidence, 1e-9)
        for ((raw, code) in listOf(
            "没有 JSON" to "NOT_JSON",
            """{"scene":"NORMAL","confidence":0.9,"action":"CLICK","ruleIndex":1,"targetKey":"missing"}""" to "UNKNOWN_target",
            """{"scene":"NORMAL","confidence":0.9,"action":"TYPE","ruleIndex":1}""" to "BAD_action",
            """{"scene":"NORMAL","confidence":0.9,"action":"CLICK","ruleIndex":7,"targetKey":"k"}""" to "BAD_ruleIndex",
            """{"scene":"NORMAL","action":"WAIT"}""" to "MISSING_confidence")) {
            try { parse(raw); fail(raw) } catch (e: IllegalArgumentException) { assertEquals("AI_PROTOCOL_INVALID:$code", e.message) }
        }
    }
    @Test fun testStopCarriesAnswerOnlyForStop() {
        val stop = VisionProtocol.parse("""{"scene":"NORMAL","confidence":0.9,"action":"STOP","ruleIndex":1,"answer":"张三：明天见"}""", config, frame, observation).ruleDecision!!
        assertEquals(ActionKind.STOP, stop.action); assertEquals("张三：明天见", stop.answer)
        val wait = VisionProtocol.parse("""{"scene":"NORMAL","confidence":0.9,"action":"WAIT","answer":"不应保留"}""", config, frame, observation).ruleDecision!!
        assertEquals("", wait.answer)
    }
    @Test fun testPlanAndNotesAreParsedAndBounded() {
        val d = VisionProtocol.parse("""{"scene":"NORMAL","confidence":0.9,"action":"BACK","ruleIndex":1,"plan":"回到列表，打开下一个","notes":"${"字".repeat(3000)}"}""", config, frame, observation).ruleDecision!!
        assertEquals("回到列表，打开下一个", d.plan); assertEquals(TaskMemory.MAX_NOTES, d.notes.length)
        val g = VisionProtocol.parse("""{"scene":"NORMAL","confidence":0.9,"action":"WAIT","goal":"${"目".repeat(500)}"}""", config, frame, observation).ruleDecision!!
        assertEquals(TaskMemory.MAX_GOAL, g.goal.length)
    }
    @Test fun testShortRefsIntentCheckAndCoordinateGrounding() {
        val two = observation.copy(targets = listOf(Target("k", "id", "开始", box = VisionBox(100, 200, 900, 260)), Target("k2", "", "设置", selected = true)))
        val payload = VisionProtocol.payload(config, frame, two, "").toString()
        assertTrue(payload.contains("e1") && payload.contains("e2"))
        assertFalse(payload.contains("\"key\""))
        fun parse(raw: String) = VisionProtocol.parse(raw, config, frame, two).ruleDecision!!
        assertEquals("k2", parse("""{"scene":"NORMAL","confidence":0.9,"action":"CLICK","ruleIndex":1,"targetKey":"e2","label":"设置"}""").targetKey)
        // 编号与文字不符时以文字为准：文字唯一对应 e1，改点 e1。
        assertEquals("k", parse("""{"scene":"NORMAL","confidence":0.9,"action":"CLICK","ruleIndex":1,"targetKey":"e2","label":"开始"}""").targetKey)
        // 文字谁都不匹配（模型在描述）：相信编号。
        assertEquals("k2", parse("""{"scene":"NORMAL","confidence":0.9,"action":"CLICK","ruleIndex":1,"targetKey":"e2","label":"右边那个按钮"}""").targetKey)
        // 文字完全相同的控件优先于只是包含它的控件。
        val three = two.copy(targets = two.targets + Target("k3", "", "开始游戏"))
        assertEquals("k", VisionProtocol.parse("""{"scene":"NORMAL","confidence":0.9,"action":"CLICK","ruleIndex":1,"targetKey":"e2","label":"开始"}""", config, frame, three).ruleDecision!!.targetKey)
        // 没有完全相同的、却包含于多个其他控件：拒绝。
        val four = two.copy(targets = listOf(two.targets[1], Target("k3", "", "开始游戏"), Target("k4", "", "开始挑战")))
        try { VisionProtocol.parse("""{"scene":"NORMAL","confidence":0.9,"action":"CLICK","ruleIndex":1,"targetKey":"e1","label":"开始"}""", config, frame, four); fail("歧义必须拒绝") }
        catch (e: IllegalArgumentException) { assertEquals("AI_PROTOCOL_INVALID:TARGET_MISMATCH", e.message) }
        try { parse("""{"scene":"NORMAL","confidence":0.9,"action":"CLICK","ruleIndex":1,"targetKey":"e9","label":"开始"}"""); fail() }
        catch (e: IllegalArgumentException) { assertEquals("AI_PROTOCOL_INVALID:UNKNOWN_target", e.message) }
        val windowFrame = frame.copy(kind = FrameKind.WINDOW)
        val hybrid = config.copy(perceptionMode = PerceptionMode.HYBRID)
        val grounded = VisionProtocol.parse("""{"scene":"NORMAL","confidence":0.9,"action":"CLICK","ruleIndex":1,"targetKey":"","label":"开始","box":[500,500,600,560]}""", hybrid, windowFrame, two).ruleDecision!!
        assertEquals("k", grounded.targetKey)
    }
    @Test fun testProtocolCorrectionKeepsStartIntervalWithoutWaitingAgainAfterResponse() {
        val thread = HandlerThread("protocol-interval").apply { start() }; val handler = Handler(thread.looper)
        val clock = AtomicLong(100); val calls = AtomicLong(0)
        val failed = CountDownLatch(1); val accepted = CountDownLatch(1)
        val state = SessionState(config, "protocol-interval", 0, 0, 0)
        val client = object : ModelClient {
            override fun classify(config: RunConfig, frame: VisionFrame, observation: Observation, modelContext: String, guard: RequestGuard): VisionHint {
                if (calls.incrementAndGet() == 1L) {
                    clock.set(10_100)
                    throw IllegalArgumentException("AI_PROTOCOL_INVALID:NOT_SCROLLABLE")
                }
                return VisionHint("NORMAL", "", null, 1.0, RuleDecision(0, ActionKind.WAIT, confidence = 1.0))
            }
        }
        val capture = object : VisionCapture {
            override fun captureVision(config: RunConfig, observed: Observation, executor: Executor, callback: (VisionFrame?) -> Unit) { fail("UI不得截图") }
        }
        val pipe = VisionPipeline(instrumentation.targetContext, handler, state, {}, { 1L }, {
            if (it == "AI_PROTOCOL_INVALID:NOT_SCROLLABLE") failed.countDown()
            if (it == "AI_RESULT_ACCEPTED") accepted.countDown()
        }, client, { clock.get() })
        try {
            onWorker(handler) { pipe.requestIfNeeded(capture, observation, clock.get()) }
            assertTrue(failed.await(3, TimeUnit.SECONDS))
            onWorker(handler) {
                assertEquals("NOT_SCROLLABLE", pipe.lastRejection)
                clock.set(15_099); pipe.requestIfNeeded(capture, observation, clock.get())
                assertEquals("仍须遵守从发起计时的15秒间隔", 1L, calls.get())
                clock.set(15_100); pipe.requestIfNeeded(capture, observation, clock.get())
            }
            assertTrue("不得在10秒响应后再等15秒", accepted.await(3, TimeUnit.SECONDS))
            onWorker(handler) { assertEquals(2L, state.aiRequests); assertEquals(1L, state.aiFailures); assertEquals("", pipe.lastRejection) }
        } finally { onWorker(handler) { pipe.close() }; thread.quitSafely() }
    }
    @Test fun testFastTrackShortensIntervalOnlyWhenAsked() {
        val thread = android.os.HandlerThread("fast-track").apply { start() }; val handler = Handler(thread.looper)
        val clock = AtomicLong(100); val calls = AtomicLong(0)
        val state = SessionState(config, "fast", 0, 0, 0)
        val client = object : ModelClient {
            override fun classify(config: RunConfig, frame: VisionFrame, observation: Observation, modelContext: String, guard: RequestGuard): VisionHint {
                calls.incrementAndGet(); return VisionHint("NORMAL", "", null, 1.0, RuleDecision(0, ActionKind.WAIT, confidence = 1.0))
            }
        }
        val capture = object : VisionCapture {
            override fun captureVision(config: RunConfig, observed: Observation, executor: Executor, callback: (VisionFrame?) -> Unit) { fail("UI不得截图") }
        }
        val pipe = VisionPipeline(instrumentation.targetContext, handler, state, {}, { 1L }, {}, client, { clock.get() })
        fun drain() { val d = CountDownLatch(1); handler.postDelayed({ d.countDown() }, 200); assertTrue(d.await(3, TimeUnit.SECONDS)) }
        try {
            onWorker(handler) { pipe.requestIfNeeded(capture, observation, clock.get()) }; drain()
            onWorker(handler) { pipe.invalidate(); clock.set(100 + VisionPipeline.FAST_INTERVAL_MS); pipe.requestIfNeeded(capture, observation, clock.get()) }; drain()
            assertEquals("未提速时须等满最短间隔", 1L, calls.get())
            onWorker(handler) { pipe.requestIfNeeded(capture, observation, clock.get(), fastTrack = true) }; drain()
            assertEquals("画面变化后提速", 2L, calls.get())
            onWorker(handler) { pipe.invalidate(); clock.set(clock.get() + 1_000); pipe.requestIfNeeded(capture, observation, clock.get(), fastTrack = true) }; drain()
            assertEquals("提速也有 3 秒下限", 2L, calls.get())
        } finally { onWorker(handler) { pipe.close() }; thread.quitSafely() }
    }
}
