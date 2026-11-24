package com.lingshou.ai

import android.content.Context
import android.util.AtomicFile
import com.lingshou.ai.core.Mcp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * 远程 MCP 服务器客户端（Streamable HTTP，JSON-RPC 2.0）：初始化、列出工具、调用工具。
 * 只连 https，不跟随重定向，回复按 JSON 或 SSE（text/event-stream）读取并限制大小。只在后台线程调用。
 */
class McpClient(private val url: String, private val token: String?) {
    private var session: String? = null
    private var protocol = PROTOCOL
    private var nextId = 1
    companion object {
        const val PROTOCOL = "2025-06-18"
        const val MAX_REPLY_CHARS = 200_000
        const val MAX_RESULT_CHARS = 4_000

        /** 读 JSON 或 SSE（text/event-stream）回复，返回 id 相同的 JSON-RPC 消息。 */
        fun readReply(contentType: String, r: java.io.BufferedReader, id: Int): JSONObject {
            if (!contentType.lowercase().contains("text/event-stream")) return JSONObject(com.lingshou.ai.core.readBoundedResponse(r, MAX_REPLY_CHARS))
            var total = 0; val data = StringBuilder(); var found: JSONObject? = null
            while (found == null) {
                val line = r.readLine() ?: break
                total += line.length; check(total <= MAX_REPLY_CHARS) { "MCP_REPLY_TOO_LARGE" }
                if (line.startsWith("data:")) data.append(line.removePrefix("data:").trimStart()).append('\n')
                else if (line.isEmpty() && data.isNotEmpty()) {
                    runCatching { JSONObject(data.toString()) }.getOrNull()?.takeIf { it.optInt("id", -1) == id }?.let { found = it }
                    data.clear()
                }
            }
            if (found == null && data.isNotEmpty()) found = runCatching { JSONObject(data.toString()) }.getOrNull()?.takeIf { it.optInt("id", -1) == id }
            return found ?: error("MCP_NO_REPLY")
        }
    }

    /** 初始化会话，返回服务器名。 */
    fun connect(): String {
        val r = rpc("initialize", JSONObject().put("protocolVersion", PROTOCOL).put("capabilities", JSONObject())
            .put("clientInfo", JSONObject().put("name", "lingshou-ai-android").put("version", "5.3")))
        r.optString("protocolVersion").takeIf { it.isNotBlank() }?.let { protocol = it }
        notifyServer("notifications/initialized")
        return r.optJSONObject("serverInfo")?.optString("name").orEmpty()
    }

    fun tools(): List<Mcp.Tool> {
        val out = mutableListOf<Mcp.Tool>()
        var cursor: String? = null
        repeat(5) {
            val r = rpc("tools/list", JSONObject().also { p -> cursor?.let { p.put("cursor", it) } })
            val arr = r.optJSONArray("tools") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val t = arr.optJSONObject(i) ?: continue
                val name = t.optString("name").trim().take(64)
                if (name.isNotEmpty() && out.size < Mcp.MAX_TOOLS) out.add(Mcp.Tool(name, t.optString("description").take(Mcp.MAX_DESCRIPTION),
                    (t.optJSONObject("inputSchema") ?: JSONObject().put("type", "object")).toString().take(8_000)))
            }
            cursor = r.optString("nextCursor").takeIf { it.isNotBlank() } ?: return out
        }
        return out
    }

    /** 调用工具，返回文字结果（只取 text 内容，图片等忽略），标明出错。 */
    fun call(name: String, args: JSONObject): String {
        val r = rpc("tools/call", JSONObject().put("name", name).put("arguments", args))
        val content = r.optJSONArray("content") ?: JSONArray()
        val text = (0 until content.length()).mapNotNull { i -> content.optJSONObject(i)?.takeIf { it.optString("type") == "text" }?.optString("text") }
            .joinToString("\n").ifBlank { r.optJSONObject("structuredContent")?.toString().orEmpty() }.ifBlank { "（没有文字结果）" }
        return (if (r.optBoolean("isError")) "ERROR: " else "") + text.take(MAX_RESULT_CHARS)
    }

    private fun open(): HttpsURLConnection = (URL(url).openConnection() as HttpsURLConnection).apply {
        instanceFollowRedirects = false; requestMethod = "POST"; doOutput = true
        connectTimeout = 15_000; readTimeout = 30_000
        setRequestProperty("Content-Type", "application/json")
        setRequestProperty("Accept", "application/json, text/event-stream")
        if (nextId > 1) setRequestProperty("MCP-Protocol-Version", protocol)
        session?.let { setRequestProperty("Mcp-Session-Id", it) }
        token?.takeIf { it.isNotBlank() }?.let { setRequestProperty("Authorization", "Bearer $it") }
    }

    private fun notifyServer(method: String) {
        val conn = open()
        try {
            conn.outputStream.use { it.write(JSONObject().put("jsonrpc", "2.0").put("method", method).toString().toByteArray(Charsets.UTF_8)) }
            conn.responseCode // 202 或 200 都可以；不读正文
        } finally { conn.disconnect() }
    }

    private fun rpc(method: String, params: JSONObject): JSONObject {
        val id = nextId++
        val conn = open()
        try {
            conn.outputStream.use { it.write(JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params).toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code == 401 || code == 403) error("MCP_AUTH_REJECTED")
            if (code !in 200..299) error("MCP_HTTP_$code")
            conn.getHeaderField("Mcp-Session-Id")?.takeIf { it.isNotBlank() && it.length <= 256 }?.let { session = it }
            val msg = conn.inputStream.bufferedReader(Charsets.UTF_8).use { r -> readReply(conn.contentType.orEmpty(), r, id) }
            msg.optJSONObject("error")?.let { error("MCP_ERROR: " + it.optString("message").take(200)) }
            return msg.optJSONObject("result") ?: error("MCP_NO_RESULT")
        } finally { conn.disconnect() }
    }
}

/** MCP 服务器列表（不含令牌；令牌在 SecretStore 的 mcp:<id> 槽位）。 */
object McpStore {
    private val lock = Any()
    @Volatile var version = 0; private set
    private fun file(ctx: Context) = AtomicFile(File(ctx.filesDir, "mcp_servers.json"))
    fun slot(id: String) = "mcp:$id"

    fun list(ctx: Context): List<Mcp.Server> = synchronized(lock) {
        runCatching {
            val arr = JSONArray(String(file(ctx).readFully(), Charsets.UTF_8))
            (0 until arr.length()).mapNotNull { i -> runCatching { arr.getJSONObject(i).let { o ->
                val tools = o.optJSONArray("tools") ?: JSONArray()
                val pol = o.optJSONObject("policies") ?: JSONObject()
                Mcp.Server(o.getString("id"), o.getString("name"), o.getString("url"), o.optBoolean("enabled", true),
                    (0 until tools.length()).map { j -> tools.getJSONObject(j).let { t -> Mcp.Tool(t.getString("name"), t.optString("description"), t.optString("schema")) } },
                    pol.keys().asSequence().mapNotNull { k -> runCatching { k to Mcp.Policy.valueOf(pol.getString(k)) }.getOrNull() }.toMap(),
                    o.getLong("consentAt"))
            } }.getOrNull() }
        }.getOrDefault(emptyList())
    }
    fun put(ctx: Context, s: Mcp.Server) = synchronized(lock) {
        val rest = list(ctx).filter { it.id != s.id }
        check(rest.size < Mcp.MAX_SERVERS) { "最多 ${Mcp.MAX_SERVERS} 个服务器" }
        write(ctx, rest + s)
    }
    fun delete(ctx: Context, id: String) = synchronized(lock) { write(ctx, list(ctx).filter { it.id != id }); runCatching { SecretStore.clearSecret(ctx, slot(id)) } }
    fun client(ctx: Context, s: Mcp.Server) = McpClient(s.url, runCatching { SecretStore.getSecret(ctx, slot(s.id), s.url) }.getOrNull())

    private fun write(ctx: Context, list: List<Mcp.Server>) {
        val arr = JSONArray()
        list.forEach { s -> arr.put(JSONObject().put("id", s.id).put("name", s.name).put("url", s.url).put("enabled", s.enabled).put("consentAt", s.consentAt)
            .put("tools", JSONArray().also { a -> s.tools.forEach { t -> a.put(JSONObject().put("name", t.name).put("description", t.description).put("schema", t.schema)) } })
            .put("policies", JSONObject().also { p -> s.policies.forEach { (k, v) -> p.put(k, v.name) } })) }
        val f = file(ctx); val out = f.startWrite()
        try { out.write(arr.toString().toByteArray(Charsets.UTF_8)); f.finishWrite(out) } catch (e: Exception) { f.failWrite(out); throw e }
        version++
    }
}
