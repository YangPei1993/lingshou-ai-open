package com.lingshou.ai

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID

/**
 * 会话记录：用户的目标、执行过程（思考、动作、结果、状态）与最终回答。
 * 只保存在应用私有目录，不随报告导出、不上传；可逐条删除或全部清空。内容可能含界面文字。
 *
 * 存储格式（[FORMAT] = 2），目录 files/chats/：
 * - `index.json`：格式版本号与每个会话的摘要（标题、应用、时间、条数、结束状态、最后一条的指纹），会话列表只读它；
 * - `<id>.jsonl`：一行一条消息，追加时只在文件末尾写一行，不重写整个会话；超过上限一定量后才整体压缩一次。
 * 索引是缓存：丢失、损坏或版本不符时从消息文件重建；格式 1（每个会话一个完整 `<id>.json`）在重建时自动迁移。
 * 写到一半的行（例如断电）在读取时跳过，下次追加前先补换行，不会连带损坏下一条。
 */
object ChatStore {
    /** [code] 是与文案无关的结构标记，见 [ChatMarks]；旧消息为空。 */
    data class Message(val role: String, val text: String, val time: Long, val code: String = "")
    data class Chat(val id: String, val title: String, val target: String, val created: Long, val messages: List<Message>)
    /** 会话列表用的摘要：不含消息内容。[end] 是结束标记（done / end:原因码），没有为空。 */
    data class Summary(val id: String, val title: String, val target: String, val created: Long, val updated: Long, val count: Int, val end: String) {
        internal var lastKey: String = ""
    }

    const val FORMAT = 2
    const val MAX_MESSAGES = 400
    const val MAX_CHATS = 50
    const val MAX_TEXT = 4000
    /** 消息文件超过上限这么多行时才压缩，避免每次追加都重写。 */
    private const val COMPACT_SLACK = 100
    private const val INDEX = "index.json"
    private const val HEADERS = "headers.json"
    private val lock = Any()
    @Volatile var version = 0; private set

    // 内存缓存（同一进程内所有写入都经过这里，所以缓存与文件一致）。
    private var index: LinkedHashMap<String, Summary>? = null
    private var indexDir: File? = null
    private val loaded = object : LinkedHashMap<String, Chat>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Chat>?) = size > 4
    }

    private fun dir(ctx: Context) = File(ctx.filesDir, "chats").apply { mkdirs() }
    private fun checkId(id: String) = require(id.matches(Regex("[A-Za-z0-9_-]{1,64}")))
    private fun messagesFile(ctx: Context, id: String): File { checkId(id); return File(dir(ctx), "$id.jsonl") }
    private fun legacyFile(ctx: Context, id: String): File { checkId(id); return File(dir(ctx), "$id.json") }

    private fun key(role: String, text: String): String =
        role + ":" + MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).take(8).joinToString("") { "%02x".format(it) }
    // ───────── 编解码 ─────────

    private fun encodeMessage(m: Message): String {
        val o = JSONObject().put("role", m.role).put("text", m.text).put("time", m.time)
        if (m.code.isNotEmpty()) o.put("code", m.code)
        return o.toString()
    }
    private fun decodeMessage(line: String): Message? = runCatching {
        JSONObject(line).let { Message(it.getString("role"), it.optString("text"), it.optLong("time"), it.optString("code")) }
    }.getOrNull()

    private fun encodeIndex(entries: Collection<Summary>): String = JSONObject().put("format", FORMAT).put("chats", JSONArray().also { a ->
        entries.forEach { s -> a.put(JSONObject().put("id", s.id).put("title", s.title).put("target", s.target).put("created", s.created)
            .put("updated", s.updated).put("count", s.count).put("end", s.end).put("last", s.lastKey)) }
    }).toString()

    private fun decodeIndex(text: String): List<Summary>? = runCatching {
        val o = JSONObject(text)
        if (o.optInt("format") != FORMAT) return null
        val a = o.getJSONArray("chats")
        (0 until a.length()).map { i -> a.getJSONObject(i).let {
            Summary(it.getString("id"), it.optString("title"), it.optString("target"), it.optLong("created"), it.optLong("updated"),
                it.optInt("count"), ChatMarks.normalize(it.optString("end"))).apply { lastKey = it.optString("last") }
        } }
    }.getOrNull()

    // ───────── 读取 ─────────

    private fun readMessages(ctx: Context, id: String): List<Message>? {
        val f = messagesFile(ctx, id)
        if (!f.exists()) return null
        return f.useLines(Charsets.UTF_8) { lines -> lines.filter { it.isNotBlank() }.mapNotNull { decodeMessage(it) }.toList() }
    }

    /** 读索引；没有、损坏或版本不符时从消息文件重建（并迁移格式 1）。调用方持有锁。 */
    private fun index(ctx: Context): LinkedHashMap<String, Summary> {
        val d = dir(ctx)
        index?.takeIf { indexDir == d }?.let { return it }
        val fromFile = runCatching { decodeIndex(String(AtomicFile(File(d, INDEX)).readFully(), Charsets.UTF_8)) }.getOrNull()
        // 索引必须和消息文件一一对应（例如创建会话时写完消息文件、还没写索引就断电），对不上就重建。
        val onDisk = d.listFiles().orEmpty().filter { it.name.endsWith(".jsonl") }.map { it.name.removeSuffix(".jsonl") }.toSet()
        val map = LinkedHashMap<String, Summary>()
        if (fromFile != null && !hasLegacy(d) && fromFile.map { it.id }.toSet() == onDisk) fromFile.forEach { map[it.id] = it }
        else { rebuild(ctx, d).forEach { map[it.id] = it }; writeIndex(d, map.values) }
        index = map; indexDir = d
        return map
    }

    private fun isLegacy(f: File) = f.name.endsWith(".json") && f.name != INDEX && f.name != HEADERS
    private fun hasLegacy(d: File) = d.listFiles()?.any { isLegacy(it) } == true

    /** 从磁盘重建索引：先把格式 1 的会话转成 jsonl，再逐个读取消息文件。 */
    private fun rebuild(ctx: Context, d: File): List<Summary> {
        d.listFiles()?.filter { isLegacy(it) }?.forEach { old -> migrate(ctx, old) }
        val headers = runCatching { decodeHeaders(File(d, HEADERS)) }.getOrDefault(emptyMap())
        return d.listFiles().orEmpty().filter { it.name.endsWith(".jsonl") }.mapNotNull { f ->
            val id = f.name.removeSuffix(".jsonl")
            if (!id.matches(Regex("[A-Za-z0-9_-]{1,64}"))) return@mapNotNull null
            val messages = readMessages(ctx, id) ?: return@mapNotNull null
            val h = headers[id]
            summaryOf(id, h?.title ?: messages.firstOrNull { it.role == "user" }?.text?.lines()?.first()?.take(40) ?: "新对话",
                h?.target.orEmpty(), h?.created ?: messages.firstOrNull()?.time ?: f.lastModified(), messages)
        }
    }

    private fun summaryOf(id: String, title: String, target: String, created: Long, messages: List<Message>) =
        Summary(id, title, target, created, messages.lastOrNull()?.time ?: created, messages.size, ChatMarks.endOf(messages))
            .apply { lastKey = messages.lastOrNull()?.let { key(it.role, it.text) }.orEmpty() }

    /** 标题、应用、创建时间单独记一份（headers.json），重建索引时不丢。只在创建/删除会话时写。 */
    private data class Header(val title: String, val target: String, val created: Long)
    private fun decodeHeaders(f: File): Map<String, Header> {
        if (!f.exists()) return emptyMap()
        val o = JSONObject(String(AtomicFile(f).readFully(), Charsets.UTF_8))
        return o.keys().asSequence().associateWith { k -> o.getJSONObject(k).let { Header(it.optString("title"), it.optString("target"), it.optLong("created")) } }
    }
    private fun writeHeaders(d: File, entries: Collection<Summary>) = writeAtomic(File(d, HEADERS),
        JSONObject().also { o -> entries.forEach { s -> o.put(s.id, JSONObject().put("title", s.title).put("target", s.target).put("created", s.created)) } }.toString())

    /** 格式 1 → 2：读出完整会话，写成 jsonl，删除旧文件。旧文件损坏时改名为 .corrupt 原样保留（不丢数据，也不再每次触发重建）。 */
    private fun migrate(ctx: Context, old: File) {
        fun keepAside() { old.renameTo(File(old.parentFile, old.name + ".corrupt")) }
        val o = runCatching { JSONObject(String(AtomicFile(old).readFully(), Charsets.UTF_8)) }.getOrNull() ?: return keepAside()
        val id = o.optString("id").takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,64}")) } ?: return keepAside()
        val arr = o.optJSONArray("messages") ?: JSONArray()
        val messages = (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { Message(it.optString("role"), it.optString("text"), it.optLong("time"), it.optString("code")) } }
        writeMessages(ctx, id, messages)
        val d = dir(ctx)
        val headers = runCatching { decodeHeaders(File(d, HEADERS)) }.getOrDefault(emptyMap()).toMutableMap()
        headers[id] = Header(o.optString("title"), o.optString("target"), o.optLong("created"))
        writeAtomic(File(d, HEADERS), JSONObject().also { j -> headers.forEach { (k, h) ->
            j.put(k, JSONObject().put("title", h.title).put("target", h.target).put("created", h.created)) } }.toString())
        old.delete()
    }

    // ───────── 写入 ─────────

    private fun writeAtomic(f: File, text: String) {
        val af = AtomicFile(f)
        val out = af.startWrite()
        try { out.write(text.toByteArray(Charsets.UTF_8)); af.finishWrite(out) } catch (e: Exception) { af.failWrite(out); throw e }
    }

    private fun writeIndex(d: File, entries: Collection<Summary>) = writeAtomic(File(d, INDEX), encodeIndex(entries))

    private fun writeMessages(ctx: Context, id: String, messages: List<Message>) =
        writeAtomic(messagesFile(ctx, id), messages.joinToString("") { encodeMessage(it) + "\n" })

    /** 追加一行；文件末尾不是换行（上次写到一半）时先补一个换行。 */
    private fun appendLine(f: File, line: String) {
        val needsNewline = f.length() > 0 && RandomAccessFile(f, "r").use { it.seek(f.length() - 1); it.read() != '\n'.code }
        FileOutputStream(f, true).use { out ->
            out.write(((if (needsNewline) "\n" else "") + line + "\n").toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
    }

    // ───────── 公开接口 ─────────

    private fun validId(id: String) = id.matches(Regex("[A-Za-z0-9_-]{1,64}"))

    /** 读取会话；id 为空、非法（例如含路径）或会话不存在时返回 null，不访问任何文件路径。 */
    fun load(ctx: Context, id: String): Chat? = synchronized(lock) {
        if (!validId(id)) return@synchronized null
        val s = index(ctx)[id] ?: return@synchronized null
        loaded[id]?.let { return@synchronized it }
        val messages = runCatching { readMessages(ctx, id) }.getOrNull() ?: return@synchronized null
        Chat(id, s.title, s.target, s.created, messages.takeLast(MAX_MESSAGES)).also { loaded[id] = it }
    }

    fun create(ctx: Context, title: String, target: String): Chat = synchronized(lock) {
        val map = index(ctx)
        val now = System.currentTimeMillis()
        val c = Chat(UUID.randomUUID().toString().replace("-", "").take(24), title.trim().take(40).ifEmpty { "新对话" }, target, now, emptyList())
        writeMessages(ctx, c.id, emptyList())
        map[c.id] = Summary(c.id, c.title, c.target, now, now, 0, "")
        // 超过上限时删除最近最少使用的会话，不静默截断单个会话的开头。
        map.values.sortedByDescending { it.updated }.drop(MAX_CHATS).forEach { old -> map.remove(old.id); loaded.remove(old.id); messagesFile(ctx, old.id).delete() }
        val d = dir(ctx)
        writeHeaders(d, map.values); writeIndex(d, map.values)
        version++
        c
    }

    fun append(ctx: Context, id: String, role: String, text: String, code: String = "") = synchronized(lock) {
        if (text.isBlank() || !validId(id)) return@synchronized
        val map = index(ctx)
        val s = map[id] ?: return@synchronized
        val body = text.take(MAX_TEXT)
        val k = key(role, body)
        if (s.count > 0 && s.lastKey == k) return@synchronized // 连续重复不记
        val m = Message(role, body, System.currentTimeMillis(), code)
        val f = messagesFile(ctx, id)
        appendLine(f, encodeMessage(m))
        var count = s.count + 1
        if (count > MAX_MESSAGES + COMPACT_SLACK) {
            val kept = (readMessages(ctx, id) ?: emptyList()).takeLast(MAX_MESSAGES)
            writeMessages(ctx, id, kept); count = kept.size
        }
        val end = if (ChatMarks.isTerminal(m)) ChatMarks.resolved(m) else s.end
        map[id] = s.copy(updated = m.time, count = count, end = end).apply { lastKey = k }
        loaded[id]?.let { c -> loaded[id] = c.copy(messages = (c.messages + m).takeLast(MAX_MESSAGES)) }
        writeIndex(dir(ctx), map.values)
        version++
    }

    /** 会话摘要，按最后活动时间从新到旧；不读取消息内容。 */
    fun list(ctx: Context): List<Summary> = synchronized(lock) { index(ctx).values.sortedByDescending { it.updated } }

    fun delete(ctx: Context, id: String) = synchronized(lock) {
        if (!validId(id)) return@synchronized
        val map = index(ctx)
        map.remove(id); loaded.remove(id)
        messagesFile(ctx, id).delete(); legacyFile(ctx, id).delete()
        val d = dir(ctx)
        writeHeaders(d, map.values); writeIndex(d, map.values)
        version++
    }

    fun clear(ctx: Context) = synchronized(lock) {
        dir(ctx).listFiles()?.forEach { it.delete() }
        index = null; indexDir = null; loaded.clear()
        version++
    }

    /** 只给测试用：丢掉内存缓存，模拟应用重启后从磁盘读取。 */
    internal fun dropCache() = synchronized(lock) { index = null; indexDir = null; loaded.clear() }
}
