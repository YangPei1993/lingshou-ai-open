package com.lingshou.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lingshou.ai.core.ModelProtocol
import com.lingshou.ai.core.ThinkingLevel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 协议转换的离线检查：不联网，不使用真实密钥。 */
@RunWith(AndroidJUnit4::class)
class ModelWireChecks {
    private val anthropic = "https://api.anthropic.com/v1/messages"
    private val openai = "https://api.openai.com/v1/chat/completions"

    @Test fun testOfficialDeepSeekToolRequestsDisableDefaultThinkingWithoutChangingOtherProviders() {
        val endpoint = "https://api.deepseek.com/chat/completions"
        val payload = JSONObject().put("model", "deepseek-flash").put("messages", JSONArray())
            .put("tools", JSONArray().put(JSONObject().put("type", "function")))
        fun encoded(url: String, p: JSONObject = payload) = JSONObject(String(ModelWire.encode(url, p), Charsets.UTF_8))
        assertEquals("disabled", encoded(endpoint).getJSONObject("thinking").getString("type"))
        assertFalse("编码不能改写调用者的请求", payload.has("thinking"))
        for (url in listOf(openai, "https://api.deepseek.com.other.example/chat/completions"))
            assertFalse(encoded(url).has("thinking"))
        assertFalse(encoded(endpoint, JSONObject(payload.toString()).put("model", "deepseek-reasoner")).has("thinking"))
        assertEquals("disabled", encoded(endpoint, JSONObject(payload.toString()).put("tools", JSONArray())).getJSONObject("thinking").getString("type"))
        assertEquals("disabled", encoded(endpoint, JSONObject(payload.toString()).put("thinking",
            JSONObject().put("type", "enabled"))).getJSONObject("thinking").getString("type"))
    }

    @Test fun testThinkingLevelsMapToDistinctProviderEffortsAndKeepCompleteHistory() {
        val endpoint = "https://api.deepseek.com/chat/completions"
        val reasoning = "合成推理上下文".repeat(300)
        val payload = JSONObject().put("model", "deepseek-flash").put("max_tokens", 2400)
            .put("messages", JSONArray().put(JSONObject().put("role", "assistant").put("reasoning_content", reasoning)))
        for ((level, effort) in listOf(ThinkingLevel.OFF to null, ThinkingLevel.LOW to "low", ThinkingLevel.MEDIUM to "high", ThinkingLevel.HIGH to "max")) {
            val body = JSONObject(String(ModelWire.encode(endpoint, payload, level), Charsets.UTF_8))
            assertEquals(if (effort == null) "disabled" else "enabled", body.getJSONObject("thinking").getString("type"))
            if (effort == null) assertFalse(body.has("reasoning_effort")) else {
                assertEquals(effort, body.getString("reasoning_effort")); assertEquals(8192, body.getInt("max_tokens"))
            }
            assertEquals(reasoning, body.getJSONArray("messages").getJSONObject(0).getString("reasoning_content"))
        }
        assertFalse(payload.has("thinking"))
        try { ModelWire.encode(openai, payload, ThinkingLevel.HIGH); fail("未适配的协议不能假装支持") }
        catch (e: IllegalArgumentException) { assertEquals("AI_PROTOCOL_INVALID:THINKING_UNSUPPORTED", e.message) }
    }

    @Test fun testBaseUrlStillBecomesChatCompletionsAndMessagesUrlIsKept() {
        assertEquals("https://api.deepseek.com/chat/completions", ModelEndpointInput.normalize("https://api.deepseek.com"))
        assertEquals(anthropic, ModelEndpointInput.normalize("https://api.anthropic.com/v1/messages/"))
        assertEquals(ModelProtocol.ANTHROPIC_MESSAGES, ModelProtocol.of(ModelEndpointInput.normalize(anthropic)))
    }

    @Test fun testAnthropicRequestMovesSystemAndImageAndDoesNotForwardRemoteImages() {
        val image = "data:image/jpeg;base64,QUJD"
        val payload = JSONObject().put("model", "claude-sonnet-4-5").put("temperature", 0).put("max_tokens", 200)
            .put("messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content", "规则是数据"))
                .put(JSONObject().put("role", "user").put("content", JSONArray()
                    .put(JSONObject().put("type", "text").put("text", "看这张图"))
                    .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", image))))))
            .put("tools", JSONArray().put(JSONObject().put("type", "function").put("function",
                JSONObject().put("name", "tap").put("description", "点一下").put("parameters", JSONObject().put("type", "object")))))
        val out = JSONObject(String(ModelWire.encode(anthropic, payload), Charsets.UTF_8))
        assertEquals("规则是数据", out.getString("system"))
        assertFalse(out.has("tool_choice"))
        val user = out.getJSONArray("messages").getJSONObject(0)
        assertEquals("user", user.getString("role"))
        val blocks = user.getJSONArray("content")
        assertEquals("text", blocks.getJSONObject(0).getString("type"))
        val source = blocks.getJSONObject(1).getJSONObject("source")
        assertEquals("base64", source.getString("type"))
        assertEquals("image/jpeg", source.getString("media_type"))
        assertEquals("QUJD", source.getString("data"))
        assertEquals("tap", out.getJSONArray("tools").getJSONObject(0).getString("name"))
        val names = ModelWire.headers(anthropic, "test-key").map { it.first }
        assertTrue(names.contains("x-api-key"))
        assertTrue(names.contains("anthropic-version"))
        assertFalse(names.contains("Authorization"))
        val remote = JSONObject(payload.toString())
        remote.getJSONArray("messages").getJSONObject(1).getJSONArray("content").getJSONObject(1)
            .getJSONObject("image_url").put("url", "https://evil.example/secret.jpg")
        try { ModelWire.encode(anthropic, remote); fail("外部图片地址不能转发") } catch (e: IllegalArgumentException) {
            assertEquals("AI_PROTOCOL_INVALID:IMAGE", e.message)
        }
    }

    @Test fun testAnthropicToolRoundTripBecomesOpenAiToolCall() {
        val payload = JSONObject().put("model", "m").put("max_tokens", 50)
            .put("messages", JSONArray()
                .put(JSONObject().put("role", "user").put("content", "继续"))
                .put(JSONObject().put("role", "assistant").put("content", "先点一下")
                    .put("tool_calls", JSONArray().put(JSONObject().put("id", "c1").put("type", "function")
                        .put("function", JSONObject().put("name", "tap").put("arguments", "{\"ref\":\"e1\"}")))))
                .put(JSONObject().put("role", "tool").put("tool_call_id", "c1").put("content", "已点击")))
        val out = JSONObject(String(ModelWire.encode(anthropic, payload), Charsets.UTF_8))
        val assistant = out.getJSONArray("messages").getJSONObject(1).getJSONArray("content")
        assertEquals("tool_use", assistant.getJSONObject(1).getString("type"))
        assertEquals("e1", assistant.getJSONObject(1).getJSONObject("input").getString("ref"))
        val result = out.getJSONArray("messages").getJSONObject(2).getJSONArray("content").getJSONObject(0)
        assertEquals("tool_result", result.getString("type"))
        assertEquals("c1", result.getString("tool_use_id"))
        val raw = """{"stop_reason":"tool_use","content":[{"type":"thinking","thinking":"skip"},{"type":"text","text":"好"},{"type":"tool_use","id":"c2","name":"wait","input":{"seconds":1}}]}"""
        val reply = ModelWire.reply(anthropic, raw)
        assertEquals("stop", reply.getString("finish_reason"))
        assertEquals("好", reply.getJSONObject("message").getString("content"))
        val call = reply.getJSONObject("message").getJSONArray("tool_calls").getJSONObject(0)
        assertEquals("wait", call.getJSONObject("function").getString("name"))
        assertEquals("1", JSONObject(call.getJSONObject("function").getString("arguments")).get("seconds").toString())
        assertFalse(reply.toString().contains("thinking"))
        val length = ModelWire.reply(anthropic, """{"stop_reason":"max_tokens","content":[{"type":"text","text":""}]}""")
        assertEquals("length", length.getString("finish_reason"))
    }

    @Test fun testOpenAiReplyStillReadsFirstChoice() {
        val body = ModelWire.encode(openai, JSONObject().put("model", "m").put("messages", JSONArray()))
        assertTrue(String(body, Charsets.UTF_8).contains("\"model\":\"m\""))
        assertTrue(ModelWire.headers(openai, "k").any { it.first == "Authorization" && it.second == "Bearer k" })
        val reply = ModelWire.reply(openai, """{"choices":[{"message":{"content":"OK"},"finish_reason":"stop"}]}""")
        assertEquals("OK", reply.getJSONObject("message").getString("content"))
        try { ModelWire.reply(openai, """{"choices":[]}"""); fail() } catch (e: IllegalArgumentException) {
            assertEquals("AI_PROTOCOL_INVALID:NO_CHOICES", e.message)
        }
    }
}
