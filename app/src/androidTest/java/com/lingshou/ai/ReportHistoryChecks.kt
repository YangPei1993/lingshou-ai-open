package com.lingshou.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import com.lingshou.ai.core.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

/** 历史报告：按运行列出并逐个导出，只含白名单报告文件。 */
@RunWith(AndroidJUnit4::class)
class ReportHistoryChecks {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = instrumentation.targetContext
    private val ids = listOf("hist-test-a", "hist-test-b")
    private var savedLatest: ByteArray? = null
    private val latestFile get() = File(ctx.filesDir, "runs/latest.txt")
    // 测试会改写“最新会话”指针；结束后恢复，避免影响应用里的状态卡与恢复功能。
    @Before fun setUp() { savedLatest = latestFile.takeIf { it.isFile }?.readBytes() }
    @After fun tearDown() {
        ids.forEach { File(ctx.filesDir, "runs/$it").deleteRecursively() }
        savedLatest?.let { latestFile.writeBytes(it) } ?: latestFile.delete()
    }
    @Test fun testRunsAreListedAndEachCanBeExported() {
        val store = SessionStore(ctx)
        ids.forEachIndexed { i, id ->
            val s = SessionState(RunConfig("com.example.test", 1), id, 0, 1_700_000_000_000L + i, 1)
            s.attempts = 3L + i
            store.save(s); store.report(s, 1000)
            File(ctx.filesDir, "runs/$id/screen.jpg").writeBytes(byteArrayOf(1, 2, 3)) // 不得进入导出
            Thread.sleep(20)
        }
        val runs = store.runs()
        assertEquals("hist-test-b", runs.first { it.runId in ids }.runId)
        assertTrue(runs.map { it.runId }.containsAll(ids))
        val out = ByteArrayOutputStream(); store.export("hist-test-a", out)
        val names = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { z -> while (true) { val e = z.nextEntry ?: break; names.add(e.name) } }
        assertTrue(names.contains("summary.json") && names.contains("report.html"))
        assertFalse(names.any { it.endsWith(".jpg") || it == "checkpoint.properties" || it == "agent-trace.jsonl" })
    }
}
