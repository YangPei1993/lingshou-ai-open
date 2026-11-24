package com.lingshou.ai

import android.content.Context
import android.util.AtomicFile
import com.lingshou.ai.core.ExperienceMemory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 经验记忆的本机存储：应用私有目录里的一个 JSON 文件，不导出、不进报告、不上传（只在任务里作为提示发给已同意的模型服务）。
 * 不含密钥或截图；写入前由 ExperienceMemory.clean 过滤敏感文字。用户可在设置里查看、逐条删除、清空或关闭。
 */
object MemoryStore {
    private val lock = Any()
    @Volatile var version = 0; private set
    private fun file(ctx: Context) = AtomicFile(File(File(ctx.filesDir, "memory").apply { mkdirs() }, "experience.json"))

    fun enabled(ctx: Context): Boolean = ctx.getSharedPreferences("explorer_v5", Context.MODE_PRIVATE).getBoolean("experienceMemory", true)
    fun setEnabled(ctx: Context, on: Boolean) = check(ctx.getSharedPreferences("explorer_v5", Context.MODE_PRIVATE)
        .edit().putBoolean("experienceMemory", on).commit()) { "配置保存失败" }

    fun load(ctx: Context): ExperienceMemory = synchronized(lock) {
        ExperienceMemory().also { m ->
            runCatching {
                val arr = JSONArray(String(file(ctx).readFully(), Charsets.UTF_8))
                m.restore((0 until arr.length()).mapNotNull { i ->
                    runCatching {
                        arr.getJSONObject(i).let { o ->
                            ExperienceMemory.Lesson(o.getString("app"), ExperienceMemory.Kind.valueOf(o.getString("kind")), o.getString("text"),
                                o.optString("goal"), o.optInt("score", 1), o.optInt("uses"), o.optLong("created"), o.optLong("lastUsed"))
                        }
                    }.getOrNull()
                })
            }
        }
    }

    fun save(ctx: Context, m: ExperienceMemory) = synchronized(lock) {
        val arr = JSONArray()
        m.all.forEach { l -> arr.put(JSONObject().put("app", l.app).put("kind", l.kind.name).put("text", l.text).put("goal", l.goal)
            .put("score", l.score).put("uses", l.uses).put("created", l.created).put("lastUsed", l.lastUsed)) }
        val f = file(ctx)
        val out = f.startWrite()
        try { out.write(arr.toString().toByteArray(Charsets.UTF_8)); f.finishWrite(out) } catch (e: Exception) { f.failWrite(out); throw e }
        version++
    }

    fun update(ctx: Context, block: (ExperienceMemory) -> Unit) = synchronized(lock) { load(ctx).also(block).also { save(ctx, it) } }
    fun clear(ctx: Context) = synchronized(lock) { file(ctx).delete(); version++ }
}
