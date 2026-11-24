package com.lingshou.ai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.util.Base64
import com.lingshou.ai.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URL
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

/**
 * 用户点击后才执行的一次连接测试：只发送固定测试句，可选附带程序生成的测试图（红蓝方块，位置随机）；
 * 不含规则、界面文字或真实截图，不计入任何会话额度，也不保存响应内容。在后台线程调用。
 */
object ModelProbe {
    data class Result(val ok: Boolean, val code: String, val latencyMs: Long, val attempts: Int = 1)
    internal const val MAX_OUTPUT_TOKENS = 256

    /** 程序生成的测试图：左半红色、右半蓝色。用来判断模型是否真的看懂图片，而不只是接受图片。 */
    private fun syntheticJpeg(redLeft: Boolean): ByteArray {
        val bitmap = Bitmap.createBitmap(128, 64, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        canvas.drawRect(4f, 4f, 60f, 60f, android.graphics.Paint().apply { color = if (redLeft) Color.RED else Color.BLUE })
        canvas.drawRect(68f, 4f, 124f, 60f, android.graphics.Paint().apply { color = if (redLeft) Color.BLUE else Color.RED })
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it); bitmap.recycle() }.toByteArray()
    }

    fun payload(model: String, withImage: Boolean, redLeft: Boolean = true): JSONObject {
        val text = if (withImage) "The image shows two squares. Which side is the RED square on? Reply with exactly one word: LEFT or RIGHT."
            else "Connectivity test. Reply with the single word OK."
        val content: Any = if (!withImage) text else JSONArray()
            .put(JSONObject().put("type", "text").put("text", text))
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject()
                .put("url", "data:image/jpeg;base64," + Base64.encodeToString(syntheticJpeg(redLeft), Base64.NO_WRAP)).put("detail", "low")))
        return JSONObject().put("model", model).put("temperature", 0).put("max_tokens", MAX_OUTPUT_TOKENS)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
    }

    /** 连接测试与实际任务使用同一个思考强度；默认关闭。 */
    internal fun requestPayload(endpoint: String, model: String, withImage: Boolean, redLeft: Boolean,
        thinking: ThinkingLevel = ThinkingLevel.OFF): JSONObject = ModelWire.thinkingPayload(endpoint, payload(model, withImage, redLeft), thinking)

    /** 只检查最终回答，不把思考、截断或空回复误判成模型不支持图像。返回固定码，不含模型原文。 */
    internal fun assess(reply: JSONObject, withImage: Boolean, redLeft: Boolean): String {
        when (reply.optString("finish_reason")) {
            "length" -> return "PROBE_OUTPUT_TRUNCATED"
            "content_filter", "aborted", "insufficient_system_resource" -> return "PROBE_INCOMPLETE"
        }
        val message = reply.optJSONObject("message") ?: return "AI_PROTOCOL_INVALID:NO_MESSAGE"
        if ((message.optJSONArray("tool_calls")?.length() ?: 0) > 0) return "PROBE_UNEXPECTED_REPLY"
        val text = (message.opt("content") as? String).orEmpty().trim()
        if (text.isBlank()) return "PROBE_EMPTY_REPLY"
        if (!withImage) return "PROBE_OK"
        val side = text.uppercase(Locale.ROOT).trim(' ', '\n', '\r', '\t', '"', '\'', '`', '*', '.', '!', '。', '！')
        if (side !in setOf("LEFT", "RIGHT")) return "PROBE_VISION_UNVERIFIED"
        val expected = if (redLeft) "LEFT" else "RIGHT"
        return if (side == expected) "PROBE_VISION_OK" else "PROBE_VISION_MISMATCH"
    }

    fun run(endpoint: String, model: String, key: String, withImage: Boolean, timeoutMs: Int = 15_000,
        redLeft: Boolean = java.security.SecureRandom().nextBoolean(),
        transport: ((String, JSONObject) -> JSONObject)? = null,
        mayContinue: () -> Boolean = { true }, onRetry: (Int) -> Unit = {}, thinking: ThinkingLevel = ThinkingLevel.OFF): Result {
        val started = SystemClock.elapsedRealtime()
        fun elapsed() = SystemClock.elapsedRealtime() - started
        // 先用核心配置校验地址与模型名，非法输入不发起连接。
        RunConfig("probe.app", aiEnabled = true, aiEndpoint = endpoint, aiModel = model)
        require(timeoutMs in 1000..60_000)
        val guard = RequestGuard(0, started + minOf(45_000L, timeoutMs * 3L), { if (mayContinue()) 0L else null }, SystemClock::elapsedRealtime)
        var attempts = 0
        return try {
            var verdict = "PROBE_EMPTY_REPLY"
            // 尚未生成最终答案时自动扩容重试，不把中间一次截断直接抛给用户。
            for (budget in intArrayOf(MAX_OUTPUT_TOKENS, 1024, 4096)) {
                guard.ensureAllowed()
                attempts++
                if (attempts > 1) onRetry(attempts)
                val body = ModelWire.thinkingPayload(endpoint, payload(model, withImage, redLeft).put("max_tokens", budget), thinking)
                val reply = if (transport != null) transport(endpoint, body) else {
                    val conn = URL(endpoint).openConnection() as HttpsURLConnection
                    guard.attach(conn)
                    try {
                        val timeout = minOf(timeoutMs.toLong(), (guard.deadlineMs - SystemClock.elapsedRealtime()).coerceAtLeast(2) / 2).toInt()
                        conn.instanceFollowRedirects = false
                        conn.requestMethod = "POST"; conn.connectTimeout = timeout; conn.readTimeout = timeout; conn.doOutput = true
                        ModelWire.headers(endpoint, key).forEach { (name, value) -> conn.setRequestProperty(name, value) }
                        guard.ensureAllowed()
                        conn.outputStream.use { it.write(ModelWire.encode(endpoint, body, thinking)) }
                        val code = conn.responseCode
                        if (code !in 200..299) throw ModelHttpException(code, ModelErrorPolicy.retryAfterMs(conn.getHeaderField("Retry-After")))
                        val content = conn.inputStream.bufferedReader(Charsets.UTF_8).use { readBoundedResponse(it) }
                        ModelWire.reply(endpoint, content)
                    } finally { conn.disconnect() }
                }
                guard.ensureAllowed()
                verdict = assess(reply, withImage, redLeft)
                if (verdict !in setOf("PROBE_OUTPUT_TRUNCATED", "PROBE_EMPTY_REPLY")) break
            }
            Result(verdict in setOf("PROBE_OK", "PROBE_VISION_OK"), verdict, elapsed(), attempts)
        } catch (e: Exception) {
            Result(false, if (!mayContinue()) "PROBE_CANCELLED" else if (!guard.isAllowed()) "AI_REQUEST_TIMEOUT" else modelFailureOf(e).first.code,
                elapsed(), attempts)
        }
    }
}
