package com.lingshou.ai

import com.lingshou.ai.core.ModelCatalog
import com.lingshou.ai.core.ModelProtocol
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

/**
 * 模型目录只发送 GET 和鉴权头，不发送目标、聊天或截图，不保存 Key、响应正文或异常原文。
 * 鉴权沿用推理协议；不跟随重定向，分页始终固定在原目录地址，防止凭据跨源。
 */
internal class ModelCatalogClient(private val transport: Transport = Transport(::get)) {
    // 不是 data class，避免默认 toString 把鉴权头带进诊断信息。
    class Request(val url: String, val headers: List<Pair<String, String>>, val timeoutMs: Int) { val method = "GET" }
    fun interface Transport { fun get(request: Request): String }
    data class Result(val models: List<ModelCatalog.Option>, val code: String = "") {
        val ok: Boolean get() = code.isEmpty()
    }
    private class Failure(val code: String) : RuntimeException(code)
    private data class Page(val models: List<ModelCatalog.Option>, val next: String?)

    fun load(endpoint: String, key: String): Result = try {
        val base = ModelCatalog.listEndpoint(endpoint)
        require(key.length in 8..4096 && '\n' !in key && '\r' !in key) { "MODEL_LIST_KEY_REQUIRED" }
        val headers = ModelWire.headers(endpoint, key) + ("Accept" to "application/json")
        val anthropic = ModelProtocol.of(endpoint) == ModelProtocol.ANTHROPIC_MESSAGES
        val models = linkedMapOf<String, ModelCatalog.Option>()
        val cursors = mutableSetOf<String>()
        var cursor: String? = null
        val started = android.os.SystemClock.elapsedRealtime()
        var pages = 0
        do {
            if (++pages > MAX_PAGES) throw Failure("MODEL_LIST_TOO_LARGE")
            val remaining = TOTAL_TIMEOUT_MS - (android.os.SystemClock.elapsedRealtime() - started)
            if (remaining <= 0) throw Failure("MODEL_LIST_TIMEOUT")
            val query = if (anthropic) "?limit=100" else ""
            val url = base + query + (cursor?.let { (if (query.isEmpty()) "?" else "&") + "after_id=" + URLEncoder.encode(it, "UTF-8") } ?: "")
            val page = parse(transport.get(Request(url, headers, minOf(10_000L, remaining).toInt())), key)
            page.models.forEach { models.putIfAbsent(it.id, it) }
            if (models.size > ModelCatalog.MAX_MODELS) throw Failure("MODEL_LIST_TOO_LARGE")
            cursor = page.next
            if (cursor != null && !cursors.add(cursor)) throw Failure("MODEL_LIST_INVALID")
        } while (cursor != null)
        if (models.isEmpty()) throw Failure("MODEL_LIST_EMPTY")
        Result(models.values.sortedBy { it.id.lowercase() })
    } catch (e: Exception) {
        Result(emptyList(), when (e) {
            is Failure -> e.code
            is java.net.SocketTimeoutException -> "MODEL_LIST_TIMEOUT"
            is IllegalArgumentException -> if (e.message == "MODEL_LIST_KEY_REQUIRED") "MODEL_LIST_KEY_REQUIRED" else "MODEL_LIST_INVALID_ENDPOINT"
            else -> "MODEL_LIST_UNAVAILABLE"
        })
    }

    private fun parse(body: String, credential: String): Page {
        if (body.length > MAX_REPLY_CHARS) throw Failure("MODEL_LIST_TOO_LARGE")
        val root = runCatching { JSONObject(body) }.getOrElse { throw Failure("MODEL_LIST_INVALID") }
        val data = root.optJSONArray("data") ?: throw Failure("MODEL_LIST_INVALID")
        if (data.length() > ModelCatalog.MAX_MODELS) throw Failure("MODEL_LIST_TOO_LARGE")
        val result = (0 until data.length()).mapNotNull { i ->
            val item = data.optJSONObject(i) ?: return@mapNotNull null
            val id = item.opt("id") as? String ?: return@mapNotNull null
            // 不让第三方把收到的 Key 反射成可显示、可保存的模型名，或下一页 URL 参数。
            if (id.contains(credential)) return@mapNotNull null
            val architecture = item.optJSONObject("architecture")
            fun strings(a: JSONArray?) = (0 until (a?.length() ?: 0)).mapNotNull { a?.opt(it) as? String }
            val output = strings(item.optJSONArray("output_modalities") ?: architecture?.optJSONArray("output_modalities"))
            if (!ModelCatalog.chatCandidate(id, output)) return@mapNotNull null
            val input = strings(item.optJSONArray("input_modalities") ?: architecture?.optJSONArray("input_modalities"))
            val rawName = (item.opt("display_name") as? String) ?: (item.opt("name") as? String) ?: id
            val name = if (rawName.contains(credential)) id else rawName.filter { !it.isISOControl() }.take(100).ifBlank { id }
            ModelCatalog.Option(id, name, if (input.isEmpty()) null else "image" in input)
        }
        val next = if (root.optBoolean("has_more", false)) {
            (root.opt("last_id") as? String)?.takeIf { ModelCatalog.validId(it) && !it.contains(credential) }
                ?: throw Failure("MODEL_LIST_INVALID")
        } else null
        return Page(result, next)
    }

    companion object {
        private const val MAX_REPLY_CHARS = 4_000_000
        private const val MAX_PAGES = 20
        private const val TOTAL_TIMEOUT_MS = 30_000L

        internal fun get(request: Request, connect: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection }): String {
            val conn = connect(URL(request.url))
            try {
                conn.instanceFollowRedirects = false
                conn.requestMethod = request.method
                conn.connectTimeout = request.timeoutMs; conn.readTimeout = request.timeoutMs
                request.headers.forEach { (name, value) -> conn.setRequestProperty(name, value) }
                when (conn.responseCode) {
                    in 200..299 -> return conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        val result = StringBuilder()
                        val buffer = CharArray(4096)
                        while (true) {
                            val n = reader.read(buffer, 0, minOf(buffer.size, MAX_REPLY_CHARS - result.length + 1))
                            if (n == -1) break
                            if (result.length + n > MAX_REPLY_CHARS) throw Failure("MODEL_LIST_TOO_LARGE")
                            result.append(buffer, 0, n)
                        }
                        result.toString()
                    }
                    401 -> throw Failure("MODEL_LIST_UNAUTHORIZED")
                    403 -> throw Failure("MODEL_LIST_FORBIDDEN")
                    404, 405 -> throw Failure("MODEL_LIST_NOT_SUPPORTED")
                    429 -> throw Failure("MODEL_LIST_RATE_LIMITED")
                    in 300..399 -> throw Failure("MODEL_LIST_REDIRECT")
                    else -> throw Failure("MODEL_LIST_UNAVAILABLE")
                }
            } finally { conn.disconnect() }
        }

        fun message(code: String): String = when (code) {
            "MODEL_LIST_UNAUTHORIZED" -> "API Key 无效，请检查后重试"
            "MODEL_LIST_FORBIDDEN" -> "当前 Key 无权读取模型列表"
            "MODEL_LIST_NOT_SUPPORTED" -> "该服务未提供模型列表，暂用常用模型"
            "MODEL_LIST_EMPTY" -> "服务未返回可选的对话模型"
            "MODEL_LIST_TIMEOUT" -> "获取模型列表超时，请重试"
            "MODEL_LIST_RATE_LIMITED" -> "请求过于频繁，请稍后刷新"
            "MODEL_LIST_KEY_REQUIRED" -> "填写 API Key 后可更新模型列表"
            "MODEL_LIST_INVALID_ENDPOINT" -> "请先填写有效的 HTTPS 服务地址"
            "MODEL_LIST_REDIRECT" -> "服务返回了跳转，未向其他地址发送 Key"
            "MODEL_LIST_INVALID", "MODEL_LIST_TOO_LARGE" -> "模型列表格式异常，暂保留原有选项"
            else -> "暂时无法获取模型列表，保留原有选项，可稍后刷新"
        }
    }
}
