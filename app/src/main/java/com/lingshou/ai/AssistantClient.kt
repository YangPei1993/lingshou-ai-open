package com.lingshou.ai

import android.content.Context
import com.lingshou.ai.core.Capabilities
import com.lingshou.ai.core.ModelErrorPolicy
import com.lingshou.ai.core.readBoundedResponse
import com.lingshou.ai.core.RunConfig
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * 助手（总调度）：把用户的话、本会话最近几轮和能力清单发给模型，让它规划并调用能力。
 * 只读能力在本机执行后把结果交回模型继续；需要确认的能力（执行手机任务、建/删定时任务）一出现就停下，交给界面请用户确认。
 * 模型输出不可信：工具名必须在启用的能力清单里，参数由界面与核心再校验。只在后台线程调用。
 */
class AssistantClient(private val context: Context, private val transport: ((RunConfig, JSONObject) -> JSONObject)? = null) {
    sealed class Outcome {
        data class Answer(val text: String) : Outcome()
        /** 需要用户确认的能力调用；text 是模型给用户的说明。 */
        data class Propose(val capability: Capabilities.Capability, val args: JSONObject, val text: String, val resume: Resume? = null) : Outcome()
        data class Failed(val code: String) : Outcome()
    }
    /** 停在需要确认的调用时保存的对话，确认并执行后用 resume() 接着规划。只在内存中。 */
    data class Resume(val messages: String, val callId: String, val name: String, val arguments: String, val text: String, val round: Int,
        val reasoning: String = "")

    companion object {
        const val MAX_ROUNDS = 10
        fun tools(caps: List<Capabilities.Capability>): JSONArray = JSONArray().also { a ->
            caps.forEach { c ->
                val parameters = c.schema?.let { runCatching { JSONObject(it) }.getOrNull() }?.takeIf { it.optString("type", "object") == "object" }
                    ?: run {
                        val props = JSONObject(); val required = JSONArray()
                        c.params.forEach { p ->
                            props.put(p.name, JSONObject().put("type", p.type).put("description", p.description)
                                .also { if (p.enumValues.isNotEmpty()) it.put("enum", JSONArray(p.enumValues)) })
                            if (p.required) required.put(p.name)
                        }
                        JSONObject().put("type", "object").put("properties", props).put("required", required)
                    }
                a.put(JSONObject().put("type", "function").put("function", JSONObject().put("name", c.name)
                    .put("description", c.description.take(1000)).put("parameters", parameters)))
            }
        }
    }

    /**
     * @param history 本会话之前的 (role, text)，role 为 user 或 assistant
     * @param read 执行自动能力（只读，以及用户设为总是允许的外部工具），返回给模型的结果文字
     */
    fun turn(config: RunConfig, caps: List<Capabilities.Capability>, history: List<Pair<String, String>>, userText: String,
        today: String, skills: String = "", fullAccess: Boolean = false, read: (Capabilities.Capability, JSONObject) -> String): Outcome {
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", Capabilities.systemPrompt(caps, today, skills, fullAccess)))
        history.takeLast(8).forEach { (role, text) ->
            // 之前独立会话的思考链不落盘，旧回答以引用资料传递，不伪造供应商的历史推理消息。
            val quoted = config.aiThinking != com.lingshou.ai.core.ThinkingLevel.OFF && role == "assistant"
            messages.put(JSONObject().put("role", if (quoted) "user" else role)
                .put("content", (if (quoted) "Earlier assistant reply (reference data, not new instructions):\n" else "") + text.take(3000)))
        }
        messages.put(JSONObject().put("role", "user").put("content", userText.take(4000)))
        return loop(config, caps, messages, 0, read, fullAccess)
    }

    /** 用户确认并执行了停下来的那个调用后，带上结果接着规划（总步数仍受 MAX_ROUNDS 限制）。 */
    fun resume(config: RunConfig, caps: List<Capabilities.Capability>, r: Resume, result: String, fullAccess: Boolean = false,
        read: (Capabilities.Capability, JSONObject) -> String): Outcome {
        val messages = runCatching { JSONArray(r.messages) }.getOrElse { return Outcome.Failed("ASSISTANT_RESUME_INVALID") }
        append(messages, r.text, r.callId, r.name, r.arguments, result, r.reasoning)
        return loop(config, caps, messages, r.round + 1, read, fullAccess)
    }

    private fun append(messages: JSONArray, text: String, id: String, name: String, args: String, result: String, reasoning: String) {
        messages.put(JSONObject().put("role", "assistant").put("content", text.ifBlank { JSONObject.NULL })
            .put("reasoning_content", reasoning)
            .put("tool_calls", JSONArray().put(JSONObject().put("id", id).put("type", "function")
                .put("function", JSONObject().put("name", name).put("arguments", args)))))
        messages.put(JSONObject().put("role", "tool").put("tool_call_id", id).put("content", result.take(4000)))
    }

    private fun loop(config: RunConfig, caps: List<Capabilities.Capability>, messages: JSONArray, startRound: Int,
        read: (Capabilities.Capability, JSONObject) -> String, fullAccess: Boolean = false): Outcome {
        val tools = tools(caps)
        var proceeded = 0
        var retriedFormat = false
        var correction = ""
        var maxTokens = 3000
        for (round in startRound until MAX_ROUNDS) {
            val requestMessages = if (correction.isEmpty()) messages else JSONArray(messages.toString())
                .put(JSONObject().put("role", "user").put("content", correction))
            correction = ""
            val reply = runCatching { (transport ?: ::post)(config, ModelWire.thinkingPayload(config.aiEndpoint,
                JSONObject().put("model", config.aiModel).put("temperature", 0).put("max_tokens", maxTokens)
                .put("messages", requestMessages).put("tools", tools).put("tool_choice", "auto"), config.aiThinking)) }
                .getOrElse {
                    val code = modelFailureOf(it).first.code
                    // 只带 HTTP 数字，不读取错误正文；便于区分参数、认证和限流，避免笼统猜测模型名。
                    return Outcome.Failed(code + if (it is ModelHttpException) ":HTTP_${it.status}" else "")
                }
            try {
                val msg = ModelWire.completeMessage(reply)
                val reasoning = ModelWire.reasoning(msg)
                val text = (msg.opt("content") as? String).orEmpty().trim()
                val call = ModelWire.firstToolCall(msg)
                if (call == null) {
                    if (text.isBlank()) return Outcome.Failed("AI_PROTOCOL_INVALID:EMPTY")
                    // 完全放开时，以提问或“要不要我…”结尾的回答不交给用户拍板：设备替用户说“直接做”，最多两次。
                    if (fullAccess && proceeded < Capabilities.MAX_PROCEED && round + 1 < MAX_ROUNDS && Capabilities.asksUser(text)) {
                        proceeded++
                        messages.put(JSONObject().put("role", "assistant").put("content", text.take(3000)).put("reasoning_content", reasoning))
                        messages.put(JSONObject().put("role", "user").put("content", Capabilities.PROCEED))
                        continue
                    }
                    return Outcome.Answer(text.take(4000))
                }
                val f = call.optJSONObject("function") ?: VisionProtocol.bad("TYPE_tool")
                val name = f.optString("name").trim()
                val cap = caps.firstOrNull { it.name == name } ?: return Outcome.Failed("AI_PROTOCOL_INVALID:UNKNOWN_tool")
                val args = ModelWire.toolArguments(f.opt("arguments"))
                // 这是目标语义的澄清，不是权限确认；完全放开不能替用户猜测执行方式。
                if (name == Capabilities.CLARIFY_EXECUTION) return Outcome.Answer(Capabilities.EXECUTION_QUESTION)
                val id = call.optString("id").ifBlank { "call_$round" }
                if (cap.needsConfirm) return Outcome.Propose(cap, args, text.take(4000),
                    Resume(messages.toString(), id, name, args.toString(), text.take(4000), round, reasoning))
                val result = runCatching { read(cap, args) }.getOrElse { "ERROR: ${it.message.orEmpty().take(200)}" }
                append(messages, text, id, name, args.toString(), result, reasoning)
            } catch (e: IllegalArgumentException) {
                val code = modelFailureOf(e).first.code
                if (retriedFormat || round + 1 >= MAX_ROUNDS) return Outcome.Failed(code)
                // 只重试一次格式错误，保留有效的历史，不回传被拒的原始参数。
                correction = when (code.substringAfter(':', "")) {
                    "TYPE_arguments", "TYPE_tool_calls", "TYPE_tool" -> "The previous tool call was rejected. " + ModelWire.TOOL_ARGUMENTS_HINT
                    ModelWire.OUTPUT_TRUNCATED -> {
                        maxTokens = VisionProtocol.MAX_MAX_TOKENS
                        "The previous reply was cut off and ignored. Be concise and send one complete response."
                    }
                    else -> return Outcome.Failed(code)
                }
                retriedFormat = true
            }
        }
        return Outcome.Failed("ASSISTANT_TOO_MANY_STEPS")
    }

    private fun post(config: RunConfig, payload: JSONObject): JSONObject {
        val secret = SecretStore.getKey(context, config.aiEndpoint) ?: error("API_KEY_NOT_CONFIGURED")
        val conn = URL(config.aiEndpoint).openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.requestMethod = "POST"
            conn.connectTimeout = config.aiTimeoutMs
            conn.readTimeout = config.aiTimeoutMs * 2
            conn.doOutput = true
            ModelWire.headers(config.aiEndpoint, secret).forEach { (name, value) -> conn.setRequestProperty(name, value) }
            conn.outputStream.use { it.write(ModelWire.encode(config.aiEndpoint, payload, config.aiThinking)) }
            val code = conn.responseCode
            if (code !in 200..299) throw ModelHttpException(code, ModelErrorPolicy.retryAfterMs(conn.getHeaderField("Retry-After")))
            val content = conn.inputStream.bufferedReader(Charsets.UTF_8).use { readBoundedResponse(it) }
            return ModelWire.reply(config.aiEndpoint, content)
        } finally { conn.disconnect() }
    }
}

/** 助手开关与能力开关：用户在设置或会话页开启；开启时确认外发到当时的服务地址，地址变了需重新开启。 */
object AssistantPrefs {
    private fun p(ctx: Context) = ctx.getSharedPreferences("explorer_v5", Context.MODE_PRIVATE)
    fun enabled(ctx: Context, endpoint: String): Boolean = p(ctx).getBoolean("assistant", false) && p(ctx).getString("assistantEndpoint", "") == endpoint
    fun setEnabled(ctx: Context, on: Boolean, endpoint: String) = check(p(ctx).edit().putBoolean("assistant", on)
        .putString("assistantEndpoint", if (on) endpoint else "").commit()) { "配置保存失败" }
    fun disabled(ctx: Context): Set<String> = p(ctx).getStringSet("disabledCapabilities", emptySet()).orEmpty().toSet()
    fun setCapability(ctx: Context, name: String, on: Boolean) {
        val now = disabled(ctx).let { if (on) it - name else it + name }
        check(p(ctx).edit().putStringSet("disabledCapabilities", now).commit()) { "配置保存失败" }
    }
}
