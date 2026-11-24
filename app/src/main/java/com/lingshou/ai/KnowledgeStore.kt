package com.lingshou.ai

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import com.lingshou.ai.core.KnowledgeBase
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * 知识库的本机存储：每篇一个 JSON 文件，放在应用私有目录，不导出、不上传；只在助手检索时把相关段落发给模型。
 * 内存里缓存一份已建好索引的 KnowledgeBase，文件变化后重建。
 */
object KnowledgeStore {
    private val lock = Any()
    @Volatile var version = 0; private set
    private var cached: KnowledgeBase? = null
    private fun dir(ctx: Context) = File(ctx.filesDir, "knowledge").apply { mkdirs() }
    private fun file(ctx: Context, id: String): AtomicFile {
        require(id.matches(Regex("[A-Za-z0-9_-]{1,40}")))
        return AtomicFile(File(dir(ctx), "$id.json"))
    }

    fun base(ctx: Context): KnowledgeBase = synchronized(lock) {
        cached ?: KnowledgeBase().also { kb ->
            kb.restore((dir(ctx).listFiles() ?: emptyArray()).filter { it.name.endsWith(".json") }.mapNotNull { f ->
                runCatching { JSONObject(String(AtomicFile(f).readFully(), Charsets.UTF_8)).let { o ->
                    KnowledgeBase.Doc(o.getString("id"), o.optString("title"), o.optString("source"), o.optLong("created"), o.getString("text")) } }.getOrNull()
            }.sortedBy { it.created })
            cached = kb
        }
    }

    fun add(ctx: Context, title: String, text: String, source: String): KnowledgeBase.Doc = synchronized(lock) {
        val doc = KnowledgeBase.Doc(java.util.UUID.randomUUID().toString().replace("-", "").take(20), title, source, System.currentTimeMillis(), text)
        save(ctx, doc)
    }

    fun edit(ctx: Context, original: KnowledgeBase.Doc, title: String, text: String): KnowledgeBase.Doc = synchronized(lock) {
        val current = base(ctx).all.firstOrNull { it.id == original.id } ?: error("文档已删除")
        check(current == original) { "文档已更新，请重新打开" }
        save(ctx, current.copy(title = title, text = text))
    }

    private fun save(ctx: Context, doc: KnowledgeBase.Doc): KnowledgeBase.Doc {
        val saved = base(ctx).prepare(doc)
        val f = file(ctx, saved.id)
        val out = f.startWrite()
        try {
            out.write(JSONObject().put("id", saved.id).put("title", saved.title).put("source", saved.source).put("created", saved.created)
                .put("text", saved.text).toString().toByteArray(Charsets.UTF_8))
            f.finishWrite(out)
        } catch (e: Exception) { f.failWrite(out); throw e }
        invalidate()
        return saved
    }

    fun delete(ctx: Context, id: String) = synchronized(lock) { file(ctx, id).delete(); invalidate() }
    /** 丢弃内存缓存，下次从文件重建（文件在外部被替换后使用）。 */
    fun invalidate() = synchronized(lock) { cached = null; version++ }
    fun clear(ctx: Context) = synchronized(lock) { dir(ctx).listFiles()?.forEach { it.delete() }; cached = null; version++ }

    /** 导入用户选的文本文件：UTF-8，不是则按 GB18030（常见中文编码）读；超过单篇上限时拒绝。 */
    fun import(ctx: Context, uri: Uri): KnowledgeBase.Doc {
        val name = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: "导入的文件"
        val limit = KnowledgeBase.MAX_DOC_CHARS * 4
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { input ->
            val buf = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(chunk); if (n < 0) break
                buf.write(chunk, 0, n); check(buf.size() <= limit) { "文件太大，单篇最多 ${KnowledgeBase.MAX_DOC_CHARS / 10_000} 万字" }
            }
            buf.toByteArray()
        } ?: error("无法读取文件")
        val text = decode(bytes, Charsets.UTF_8) ?: decode(bytes, Charset.forName("GB18030")) ?: error("不是文本文件")
        check(text.count { it == '�' || (it < ' ' && it !in "\n\r\t") } < text.length / 50 + 1) { "不是文本文件" }
        return add(ctx, name.substringBeforeLast('.').take(KnowledgeBase.MAX_TITLE), text, "file:" + name.take(80))
    }

    private fun decode(bytes: ByteArray, cs: Charset): String? = try {
        cs.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) { null }
}
