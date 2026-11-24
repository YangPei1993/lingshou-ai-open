package com.lingshou.ai

import com.lingshou.ai.core.ModelProtocol
import com.lingshou.ai.core.ThinkingLevel
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/**
 * 模型协议适配。调用方始终构造 OpenAI chat/completions 形状的请求，并读取同样形状的 choices[0]
 * （message.content、message.tool_calls、finish_reason）。真正发出去的 JSON 和响应解析按地址选择协议。
 * 不放宽地址校验：只有 [ModelProtocol] 登记过的 HTTPS 路径能走到这里。
 */
internal object ModelWire {
    private const val ANTHROPIC_VERSION = "2023-06-01"
    private val argumentFence = Regex("""```(?:json)?[ \t]*\r?\n(.*)\r?\n```""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    const val OUTPUT_TRUNCATED = "OUTPUT_TRUNCATED"
    const val TOOL_ARGUMENTS_HINT = "Send one complete tool call with arguments as one JSON object. Follow its schema and escape quotes, backslashes and newlines in string values. Do not wrap the arguments in Markdown."

    fun completeMessage(reply: JSONObject): JSONObject {
        // 截断时即使有可解析的文本或工具调用，也不能执行部分输出。
        if (reply.optString("finish_reason") == "length") VisionProtocol.bad(OUTPUT_TRUNCATED)
        return reply.optJSONObject("message") ?: VisionProtocol.bad("NO_MESSAGE")
    }

    fun firstToolCall(message: JSONObject): JSONObject? {
        if (message.isNull("tool_calls")) return null
        val calls = message.optJSONArray("tool_calls") ?: VisionProtocol.bad("TYPE_tool_calls")
        if (calls.length() == 0) return null
        return calls.optJSONObject(0) ?: VisionProtocol.bad("TYPE_tool_calls")
    }

    /** 只解开完整的外层包装。拒绝残缺 JSON、多个对象或对象前后的说明文字。 */
    fun toolArguments(raw: Any?): JSONObject = when (raw) {
        null -> JSONObject()
        is JSONObject -> raw
        is String -> {
            val trimmed = raw.trim().removePrefix("\uFEFF").trimStart()
            val text = argumentFence.matchEntire(trimmed)?.groupValues?.get(1)?.trim() ?: trimmed
            try {
                val value = readArgumentValue(text.ifEmpty { "{}" })
                val decoded = if (text.startsWith('"') && value is String) readArgumentValue(value) else value
                decoded as? JSONObject ?: VisionProtocol.bad("TYPE_arguments")
            } catch (_: JSONException) {
                VisionProtocol.bad("TYPE_arguments")
            }
        }
        else -> VisionProtocol.bad("TYPE_arguments")
    }

    private fun readArgumentValue(text: String): Any? {
        val tokens = JSONTokener(text)
        val value = tokens.nextValue()
        while (tokens.more()) {
            if (tokens.next() !in " \t\r\n") VisionProtocol.bad("TYPE_arguments")
        }
        return value
    }

    fun headers(endpoint: String, key: String): List<Pair<String, String>> {
        val protocol = requireNotNull(ModelProtocol.of(endpoint)) { "AI_PROTOCOL_INVALID:ENDPOINT" }
        val auth = when (protocol) {
            ModelProtocol.OPENAI_CHAT -> "Authorization" to "Bearer $key"
            ModelProtocol.ANTHROPIC_MESSAGES -> "x-api-key" to key
        }
        val extra = when (protocol) {
            ModelProtocol.ANTHROPIC_MESSAGES -> listOf("anthropic-version" to ANTHROPIC_VERSION)
            else -> emptyList()
        }
        return listOf(auth, "Content-Type" to "application/json; charset=utf-8", "Accept" to "application/json") + extra
    }

    /** 把内部的 OpenAI 形状请求转成该地址要的正文。 */
    fun encode(endpoint: String, openai: JSONObject, thinking: ThinkingLevel = ThinkingLevel.OFF): ByteArray {
        val prepared = thinkingPayload(endpoint, openai, thinking)
        val body = when (requireNotNull(ModelProtocol.of(endpoint)) { "AI_PROTOCOL_INVALID:ENDPOINT" }) {
            ModelProtocol.OPENAI_CHAT -> prepared
            ModelProtocol.ANTHROPIC_MESSAGES -> toAnthropic(prepared)
        }
        return body.toString().toByteArray(Charsets.UTF_8)
    }

    /**
     * 将用户的四档选择应用到已确认的供应商协议，不修改调用者的 JSON。
     * DeepSeek 的三档实际强度为 low/high/max，分别对应界面的低/中/高。
     */
    internal fun thinkingPayload(endpoint: String, payload: JSONObject, level: ThinkingLevel): JSONObject {
        if (!ThinkingLevel.supported(endpoint, payload.optString("model"))) {
            require(level == ThinkingLevel.OFF) { "AI_PROTOCOL_INVALID:THINKING_UNSUPPORTED" }
            return payload
        }
        return JSONObject(payload.toString()).apply {
            put("thinking", JSONObject().put("type", if (level == ThinkingLevel.OFF) "disabled" else "enabled"))
            remove("reasoning_effort")
            if (level != ThinkingLevel.OFF) {
                put("reasoning_effort", level.effort)
                // 思考和最终答案共用额度；保持原请求超时与总请求配额。
                put("max_tokens", maxOf(optInt("max_tokens", 0), 8192))
            }
        }
    }

    /** 供应商要求完整回传；超限时拒绝整轮，绝不截断后执行。内容仅在当前内存会话保留。 */
    internal fun reasoning(message: JSONObject): String = (message.opt("reasoning_content") as? String).orEmpty().also {
        require(it.length <= 128_000) { "AI_PROTOCOL_INVALID:REASONING_TOO_LARGE" }
    }

    /**
     * 把响应正文转回 choices[0] 的形状：`{ message: { content, tool_calls? }, finish_reason }`。
     * 协议错误只带字段码，不带模型原文。
     */
    fun reply(endpoint: String, raw: String): JSONObject {
        val root = runCatching { JSONObject(raw) }.getOrElse { throw IllegalArgumentException("AI_PROTOCOL_INVALID:NOT_JSON") }
        return when (requireNotNull(ModelProtocol.of(endpoint)) { "AI_PROTOCOL_INVALID:ENDPOINT" }) {
            ModelProtocol.OPENAI_CHAT -> {
                val choices = root.optJSONArray("choices") ?: throw IllegalArgumentException("AI_PROTOCOL_INVALID:NO_CHOICES")
                if (choices.length() == 0) throw IllegalArgumentException("AI_PROTOCOL_INVALID:NO_CHOICES")
                choices.optJSONObject(0) ?: VisionProtocol.bad("NO_MESSAGE")
            }
            ModelProtocol.ANTHROPIC_MESSAGES -> fromAnthropic(root)
        }
    }

    private fun toAnthropic(openai: JSONObject): JSONObject {
        val maxTokens = openai.optInt("max_tokens", -1)
        require(maxTokens > 0) { "AI_PROTOCOL_INVALID:MAX_TOKENS" }
        val system = StringBuilder()
        val messages = JSONArray()
        val source = openai.optJSONArray("messages") ?: throw IllegalArgumentException("AI_PROTOCOL_INVALID:MESSAGES")
        for (i in 0 until source.length()) {
            val msg = source.getJSONObject(i)
            when (msg.optString("role")) {
                "system" -> {
                    val text = msg.optString("content")
                    if (text.isNotEmpty()) {
                        if (system.isNotEmpty()) system.append("\n\n")
                        system.append(text)
                    }
                }
                "user" -> messages.put(JSONObject().put("role", "user").put("content", blocks(msg)))
                "assistant" -> messages.put(assistant(msg))
                "tool" -> messages.put(JSONObject().put("role", "user").put("content", JSONArray().put(
                    JSONObject().put("type", "tool_result").put("tool_use_id", msg.optString("tool_call_id"))
                        .put("content", msg.optString("content").take(4000)))))
                else -> throw IllegalArgumentException("AI_PROTOCOL_INVALID:ROLE")
            }
        }
        require(messages.length() > 0) { "AI_PROTOCOL_INVALID:MESSAGES" }
        val out = JSONObject().put("model", openai.optString("model")).put("max_tokens", maxTokens).put("messages", messages)
        if (openai.has("temperature")) out.put("temperature", openai.getDouble("temperature"))
        if (system.isNotEmpty()) out.put("system", system.toString())
        openai.optJSONArray("tools")?.takeIf { it.length() > 0 }?.let { out.put("tools", tools(it)) }
        return out
    }

    private fun assistant(msg: JSONObject): JSONObject {
        val content = blocks(msg)
        val calls = msg.optJSONArray("tool_calls")
        if (calls != null) {
            for (i in 0 until calls.length()) {
                val call = calls.getJSONObject(i)
                val fn = call.optJSONObject("function") ?: throw IllegalArgumentException("AI_PROTOCOL_INVALID:TOOL")
                val arguments = toolArguments(fn.opt("arguments"))
                content.put(JSONObject().put("type", "tool_use").put("id", call.optString("id").ifBlank { "call_$i" })
                    .put("name", fn.optString("name")).put("input", arguments))
            }
        }
        require(content.length() > 0) { "AI_PROTOCOL_INVALID:EMPTY_ASSISTANT" }
        return JSONObject().put("role", "assistant").put("content", content)
    }

    /** OpenAI 的 content（字符串或 text/image_url 数组）转成 Anthropic 内容块。只接受 data:image 的 base64，不转发外部图片地址。 */
    private fun blocks(msg: JSONObject): JSONArray {
        if (!msg.has("content") || msg.isNull("content")) return JSONArray()
        val out = JSONArray()
        when (val content = msg.get("content")) {
            is String -> if (content.isNotEmpty()) out.put(JSONObject().put("type", "text").put("text", content))
            is JSONArray -> for (i in 0 until content.length()) {
                val part = content.getJSONObject(i)
                when (part.optString("type")) {
                    "text" -> out.put(JSONObject().put("type", "text").put("text", part.optString("text")))
                    "image_url" -> {
                        val url = part.optJSONObject("image_url")?.optString("url").orEmpty()
                        val marker = ";base64,"
                        val at = url.indexOf(marker)
                        require(url.startsWith("data:image/") && at > marker.length) { "AI_PROTOCOL_INVALID:IMAGE" }
                        val media = url.substring("data:".length, at)
                        require(media == "image/jpeg" || media == "image/png" || media == "image/webp" || media == "image/gif") { "AI_PROTOCOL_INVALID:IMAGE" }
                        out.put(JSONObject().put("type", "image").put("source", JSONObject()
                            .put("type", "base64").put("media_type", media).put("data", url.substring(at + marker.length))))
                    }
                    else -> throw IllegalArgumentException("AI_PROTOCOL_INVALID:CONTENT")
                }
            }
            else -> throw IllegalArgumentException("AI_PROTOCOL_INVALID:CONTENT")
        }
        return out
    }

    private fun tools(openai: JSONArray): JSONArray = JSONArray().also { out ->
        for (i in 0 until openai.length()) {
            val fn = openai.getJSONObject(i).optJSONObject("function") ?: throw IllegalArgumentException("AI_PROTOCOL_INVALID:TOOL")
            val schema = fn.optJSONObject("parameters") ?: JSONObject().put("type", "object")
            out.put(JSONObject().put("name", fn.optString("name")).put("description", fn.optString("description")).put("input_schema", schema))
        }
    }

    private fun fromAnthropic(root: JSONObject): JSONObject {
        val blocks = root.optJSONArray("content") ?: throw IllegalArgumentException("AI_PROTOCOL_INVALID:NO_CONTENT")
        val text = StringBuilder()
        val calls = JSONArray()
        for (i in 0 until blocks.length()) {
            val block = blocks.optJSONObject(i) ?: continue
            when (block.optString("type")) {
                "text" -> text.append(block.optString("text"))
                "tool_use" -> calls.put(JSONObject().put("id", block.optString("id")).put("type", "function")
                    .put("function", JSONObject().put("name", block.optString("name"))
                        .put("arguments", (block.opt("input") as? JSONObject)?.toString() ?: block.opt("input"))))
                // thinking 等其它块不进入后续解析，避免把思考过程当成动作。
            }
        }
        val finish = if (root.optString("stop_reason") == "max_tokens") "length" else "stop"
        val message = JSONObject().put("content", text.toString())
        if (calls.length() > 0) message.put("tool_calls", calls)
        return JSONObject().put("finish_reason", finish).put("message", message)
    }
}
