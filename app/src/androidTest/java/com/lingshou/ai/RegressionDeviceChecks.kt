
package com.lingshou.ai

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Handler
import android.os.HandlerThread
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import com.lingshou.ai.core.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import org.json.JSONObject

/** 设备上验证真实 Android 接线；只用隔离测试目录，不联网、不截屏、不授予权限。 */
@Suppress("DEPRECATION")
@RunWith(AndroidJUnit4::class)
class RegressionDeviceChecks {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private lateinit var isolated: Context
    private lateinit var directory: File
    private val preferences = mutableSetOf<String>()

    @Before fun setUp() {
        val base = instrumentation.targetContext
        val prefix = "regression-${UUID.randomUUID()}-"
        directory = File(base.cacheDir, prefix).apply { mkdirs() }
        isolated = object : ContextWrapper(base) {
            override fun getFilesDir() = directory
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val testName = prefix + name
                preferences.add(testName)
                return base.getSharedPreferences(testName, mode)
            }
        }
    }

    @After fun tearDown() {
        preferences.forEach { instrumentation.targetContext.deleteSharedPreferences(it) }
        directory.deleteRecursively()
    }

    @Test fun testOldPreferenceCannotEnableScreenshotStorage() {
        isolated.getSharedPreferences("explorer_v5", Context.MODE_PRIVATE).edit()
            .putString("target", "test.app").putBoolean("screenshots", true)
            .putInt("maxEvidence", 500).putLong("evidenceCooldownMs", 5000).commit()
        val config = AppConfig.load(isolated)
        AppConfig.save(isolated, config)
        val prefs = isolated.getSharedPreferences("explorer_v5", Context.MODE_PRIVATE)
        assertFalse(prefs.contains("screenshots"))
        assertFalse(prefs.contains("maxEvidence"))
        assertFalse(prefs.contains("evidenceCooldownMs"))
        assertFalse(config.aiEnabled)
        assertFalse(config.visionGesturesEnabled)
    }

    @Test fun testRealSessionExportExcludesLegacyImageAndKeepsV5Summary() {
        val privateRule = "看到首页后点击任务-仅用于导出隐私测试"
        val state = SessionState(RunConfig("test.app", aiEnabled = true, rulesText = privateRule), "export-check", 0, 0, 1)
        val store = SessionStore(isolated)
        store.save(state); store.report(state, 1000)
        File(store.dir(state.runId), "evidence-123.jpg").writeText("synthetic fixture, not a screenshot")
        File(store.dir(state.runId), "unknown.dat").writeText("synthetic fixture")
        val bytes = ByteArrayOutputStream()
        store.exportLatest(bytes)
        val entries = linkedMapOf<String, String>()
        ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        assertEquals(setOf("summary.json", "graph.json", "report.html"), entries.keys)
        assertEquals(5, JSONObject(entries.getValue("summary.json")).getInt("schema"))
        assertEquals("RULES", JSONObject(entries.getValue("summary.json")).getString("executionMode"))
        assertFalse(entries.values.any { it.contains(privateRule) })
    }

    @Test fun testRestoredPipelineRefusesCaptureWhenQuotaAlreadyExhausted() {
        val state = SessionState(RunConfig("test.app", aiEnabled = true, aiMaxRequests = 3), "quota-check", 0, 0, 1)
        state.aiRequests = 3; state.aiFailures = 2; state.aiCacheHits = 7
        val restored = CheckpointCodec.decode(CheckpointCodec.encode(state))
        val thread = HandlerThread("quota-regression").apply { start() }
        val handler = Handler(thread.looper)
        val done = CountDownLatch(1)
        var failure: Throwable? = null
        handler.post {
            val pipeline = VisionPipeline(isolated, handler, restored,
                { fail("quota exhausted: must not persist a new request") }, { 1L }, {}, now = { 1000L })
            try {
                // 未连接服务：如果预算错误放行，触发截图路径就会失败。
                val observation = Observation("test.app", "canvas", "same", emptyList(), emptyList())
                assertFalse(pipeline.requestIfNeeded(ExplorerService(), observation, 1000))
                assertEquals(3L, restored.aiRequests)
                assertEquals(2L, restored.aiFailures)
                assertEquals(7L, restored.aiCacheHits)
            } catch (t: Throwable) { failure = t }
            finally { pipeline.close(); done.countDown() }
        }
        try {
            assertTrue("worker timed out", done.await(5, TimeUnit.SECONDS))
            failure?.let { throw it }
        } finally { thread.quitSafely(); thread.join(2000) }
    }
    @Test fun testNewRunRulesDoNotOverwritePreviousCheckpoint() {
        val first = RunConfig("test.app", aiEnabled = true, rulesText = "看到首页点击任务")
        AppConfig.save(isolated, first)
        val previous = SessionState(AppConfig.load(isolated), "first-rules", 0, 0, 1)
        SessionStore(isolated).save(previous)
        AppConfig.save(isolated, first.copy(rulesText = "看到任务详情返回首页", ruleWaitTimeoutMs = 120000))
        assertEquals("看到任务详情返回首页", AppConfig.load(isolated).rulesText)
        assertEquals(120000L, AppConfig.load(isolated).ruleWaitTimeoutMs)
        assertEquals("看到首页点击任务", SessionStore(isolated).loadLatest()!!.config.rulesText)
    }
}
