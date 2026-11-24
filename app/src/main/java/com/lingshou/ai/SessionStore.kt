package com.lingshou.ai

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import com.lingshou.ai.core.*
import org.json.JSONObject
import java.io.File
import java.io.OutputStream

/** Call writes from the single session worker only. Export only while the worker is stopped. */
class SessionStore(context: Context) {
    private val root = File(context.filesDir, "runs").apply { mkdirs() }
    private val latestFile = AtomicFile(File(root, "latest.txt"))
    fun dir(id: String): File {
        require(id.matches(Regex("[A-Za-z0-9_-]{1,100}")))
        return File(root, id).apply { mkdirs() }
    }
    private fun atomic(file: AtomicFile, text: String) {
        val stream = file.startWrite()
        try { stream.write(text.toByteArray(Charsets.UTF_8)); file.finishWrite(stream) }
        catch (e: Exception) { file.failWrite(stream); throw e }
    }
    fun save(s: SessionState) {
        atomic(AtomicFile(File(dir(s.runId), "checkpoint.properties")), CheckpointCodec.encode(s))
        atomic(latestFile, s.runId)
    }
    fun loadLatest(): SessionState? {
        if (!latestFile.baseFile.exists()) return null
        val id = String(latestFile.readFully(), Charsets.UTF_8).trim()
        val bytes = AtomicFile(File(dir(id), "checkpoint.properties")).readFully()
        return CheckpointCodec.decode(String(bytes, Charsets.UTF_8))
    }
    fun event(s: SessionState, type: String, reason: String, action: Action? = null, accepted: Boolean? = null) {
        val o = JSONObject().put("wallTimeMs", System.currentTimeMillis()).put("elapsedMs", SystemClock.elapsedRealtime())
            .put("event", type).put("reason", reason.take(200)).put("mode", s.mode)
        if (action != null) o.put("action", action.kind.name).put("page", action.pageId).put("targetKey", action.targetKey).put("purpose", action.purpose)
        if (accepted != null) o.put("dispatchAccepted", accepted)
        File(dir(s.runId), "events.jsonl").appendText(o.toString() + "\n")
    }
    /** 排查记录：仅在用户开启时写入；含界面文字，只在本机，不进入导出（ReportArchive 白名单不含它）。 */
    fun trace(s: SessionState, o: JSONObject) {
        File(dir(s.runId), "agent-trace.jsonl").appendText(o.toString() + "\n")
    }
    fun sizeBytes(s: SessionState) = dir(s.runId).walkTopDown().filter { it.isFile }.sumOf { it.length() }
    fun freeBytes() = root.usableSpace
    fun report(s: SessionState, now: Long) {
        val elapsed = (minOf(now, s.deadlineMs) - s.startElapsedMs).coerceIn(0, s.config.durationMs)
        val summary = JSONObject().put("schema", 5).put("runId", s.runId).put("targetPackage", s.config.targetPackage)
            .put("startedWallTimeMs", s.startWallMs).put("startedElapsedMs", s.startElapsedMs).put("reportElapsedMs", now)
            .put("requestedMinutes", s.config.durationMinutes).put("elapsedBudgetMs", elapsed).put("remainingMs", s.remainingMs(now))
            .put("status", if (s.finished) s.endReason else s.mode).put("finished", s.finished)
            .put("durationReached", s.finished && s.endReason == "DURATION_REACHED")
            .put("allFunctionalTestsPassed", JSONObject.NULL)
            .put("functionalOracle", "NOT_CONFIGURED; UI change alone is not a business assertion")
            .put("executionMode", if (s.config.rulesText.isBlank()) "EXPLORATION" else "RULES")
            .put("ruleCount", s.config.rulesText.lines().count { it.isNotBlank() })
            .put("rulesDigest", if (s.config.rulesText.isBlank()) "" else digest(s.config.rulesText))
            .put("perceptionMode", s.config.perceptionMode.name).put("relaxedMode", s.config.relaxed)
            .put("responseTtlMs", s.config.visionCacheTtlMs).put("captureMaxAgeMs", s.config.captureMaxAgeMs)
            .put("lastDecision", s.lastReason)
            .put("attempts", s.attempts).put("dispatchAccepted", s.accepted).put("observedTransitions", s.verifiedTransitions)
            .put("aiEnabled", s.config.aiEnabled).put("aiModel", s.config.aiModel)
            .put("aiRequests", s.aiRequests).put("aiFailures", s.aiFailures)
            .put("aiCacheHits", s.aiCacheHits).put("visionGestureAttempts", s.visionGestureAttempts)
            .put("visionObservedPixelChanges", s.visionObservedChanges)
            .put("unchangedActions", s.unchangedActions).put("dispatchFailures", s.failedDispatches)
            .put("recoveries", s.recoveries).put("retainedDistinctPageFingerprints", s.pages.size)
            .put("memoryEvictions", s.memoryEvictions).put("quarantinedEdges", s.blockedEdges.size)
            .put("timeBucketsMs", JSONObject(s.buckets as Map<*, *>))
            .put("note", "Elapsed time includes pauses and blocks. This report does not establish functional coverage or continuous useful activity.")
        atomic(AtomicFile(File(dir(s.runId), "summary.json")), summary.toString(2))
        atomic(AtomicFile(File(dir(s.runId), "graph.json")), JSONObject(s.transitions as Map<*, *>).toString(2))
        fun esc(v: Any?) = v.toString().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
        val rows = summary.keys().asSequence().filter { it != "timeBucketsMs" }.joinToString("") { "<tr><th>${esc(it)}</th><td>${esc(summary.get(it))}</td></tr>" }
        val times = s.buckets.entries.joinToString("") { "<tr><th>${esc(it.key)}</th><td>${"%.1f".format(it.value / 1000.0)} 秒</td></tr>" }
        val html = """<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>UI Explorer 测试报告</title>
<style>body{max-width:1000px;margin:40px auto;padding:0 20px;font-family:system-ui,sans-serif;line-height:1.6;background:#f7f8fa;color:#17212b}header,section{background:white;padding:24px;margin-bottom:20px;border-radius:12px}h1{margin:0}table{width:100%;border-collapse:collapse}th,td{padding:9px;text-align:left;border-bottom:1px solid #e2e7ed;overflow-wrap:anywhere}th{width:45%}.notice{border-left:4px solid #d48a16;padding:12px;background:#fff7e6}</style>
<header><h1>Android UI Explorer · 持续测试报告</h1><p>${esc(s.config.targetPackage)} · ${esc(s.runId)}</p><p class="notice">运行到截止时间 ≠ 功能测试通过。EXPLORING 是可观察探索阶段，不是业务成功时间；阻塞、暂停、恢复、进程缺口单独统计。页面指纹不是功能覆盖率。</p></header>
<section><h2>会话结果</h2><table>$rows</table></section><section><h2>时间分布</h2><table>$times</table></section><section><h2>可检查证据</h2><a href="events.jsonl">动作与心跳 JSONL</a> · <a href="summary.json">摘要 JSON</a> · <a href="graph.json">页面转换图 JSON</a><p>日志默认不保存 UI 文本。截图仅保留在内存中，不保存或导出。仅在启用 AI 并确认上传许可后，临时向配置的 HTTPS 模型接口发送完整屏幕的缩放 JPEG（包含键盘，未授权应用区域遮蔽）；不将模型图片/响应/密钥写入报告。附截图时会在本机做文字识别（ML Kit，离线），识别结果只在内存中，不写入报告。</p></section></html>"""
        atomic(AtomicFile(File(dir(s.runId), "report.html")), html)
    }
    /** 历史测试运行（最近在前）；读取各自的检查点，读不了的跳过。 */
    fun runs(limit: Int = 20): List<SessionState> = (root.listFiles() ?: emptyArray())
        .filter { it.isDirectory && it.name.matches(Regex("[A-Za-z0-9_-]{1,100}")) && File(it, "checkpoint.properties").isFile }
        .sortedByDescending { File(it, "checkpoint.properties").lastModified() }.take(limit)
        .mapNotNull { runCatching { CheckpointCodec.decode(String(AtomicFile(File(it, "checkpoint.properties")).readFully(), Charsets.UTF_8)) }.getOrNull() }

    /** 导出指定运行的报告；与最新报告同样只打包白名单文件。 */
    fun export(runId: String, output: OutputStream) = ReportArchive.write(dir(runId), output)

    fun exportLatest(output: OutputStream) {
        val s = loadLatest() ?: error("No report available")
        val folder = dir(s.runId)
        ReportArchive.write(folder, output)
    }
}
