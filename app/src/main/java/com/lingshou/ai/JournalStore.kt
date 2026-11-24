package com.lingshou.ai

import android.content.Context
import android.util.AtomicFile
import com.lingshou.ai.core.TaskJournal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 任务日志的本机存储：应用私有目录里的一个 JSON 文件，不导出、不进报告、不上传（只在同一任务再次运行时作为提示发给已同意的模型服务）。
 * 与经验记忆共用开关（MemoryStore.enabled）；写入前由 TaskJournal.clean 过滤敏感文字。用户可在设置里查看、逐条删除或清空。
 */
object JournalStore {
    private val lock = Any()
    private fun file(ctx: Context) = AtomicFile(File(File(ctx.filesDir, "memory").apply { mkdirs() }, "journal.json"))

    fun load(ctx: Context): TaskJournal = synchronized(lock) {
        TaskJournal().also { j ->
            runCatching {
                val arr = JSONArray(String(file(ctx).readFully(), Charsets.UTF_8))
                j.restore((0 until arr.length()).mapNotNull { i ->
                    runCatching {
                        arr.getJSONObject(i).let { o ->
                            val runs = o.optJSONArray("runs") ?: JSONArray()
                            TaskJournal.Entry(o.getString("key"), o.getString("app"), o.optString("goal"), o.optString("plan"),
                                (0 until runs.length()).mapNotNull { k -> runCatching { runs.getJSONObject(k).let { r ->
                                    TaskJournal.Run(r.getLong("at"), TaskJournal.Result.valueOf(r.getString("result")), r.optString("done"), r.optString("next"))
                                } }.getOrNull() }, o.optLong("updated"))
                        }
                    }.getOrNull()
                })
            }
        }
    }

    fun save(ctx: Context, j: TaskJournal) = synchronized(lock) {
        val arr = JSONArray()
        j.all.forEach { e ->
            val runs = JSONArray()
            e.runs.forEach { r -> runs.put(JSONObject().put("at", r.at).put("result", r.result.name).put("done", r.done).put("next", r.next)) }
            arr.put(JSONObject().put("key", e.key).put("app", e.app).put("goal", e.goal).put("plan", e.plan).put("runs", runs).put("updated", e.updated))
        }
        val f = file(ctx)
        val out = f.startWrite()
        try { out.write(arr.toString().toByteArray(Charsets.UTF_8)); f.finishWrite(out) } catch (e: Exception) { f.failWrite(out); throw e }
    }

    fun update(ctx: Context, block: (TaskJournal) -> Unit) = synchronized(lock) { load(ctx).also(block).also { save(ctx, it) } }
    fun clear(ctx: Context) = synchronized(lock) { file(ctx).delete() }
}
