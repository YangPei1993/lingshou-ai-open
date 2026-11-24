package com.lingshou.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import com.lingshou.ai.core.Capabilities
import com.lingshou.ai.core.Mcp
import com.lingshou.ai.core.RunConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** MCP：回复解析、令牌槽位、服务器存储与“确认后接着规划”；不联网，模型和服务器都用替身。 */
@RunWith(AndroidJUnit4::class)
class McpChecks {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = instrumentation.targetContext

    @Test fun testRepliesParseFromJsonAndSse() {
        val json = McpClient.readReply("application/json", """{"jsonrpc":"2.0","id":3,"result":{"tools":[]}}""".reader().buffered(), 3)
        assertTrue(json.has("result"))
        val sse = "event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\n\n" +
            "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":7,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"晴\"}]}}\n\n"
        val m = McpClient.readReply("text/event-stream; charset=utf-8", sse.reader().buffered(), 7)
        assertEquals("晴", m.getJSONObject("result").getJSONArray("content").getJSONObject(0).getString("text"))
        try { McpClient.readReply("text/event-stream", "data: {\"id\":1}\n\n".reader().buffered(), 2); fail("没有对应 id 的回复") } catch (_: IllegalStateException) {}
    }

    @Test fun testTokensUseTheirOwnSlotBoundToTheServer() {
        val slot = "mcp:testslot1"
        try {
            SecretStore.setSecret(ctx, slot, "tok-123", "https://mcp.example.com/mcp")
            assertEquals("tok-123", SecretStore.getSecret(ctx, slot, "https://mcp.example.com/other"))
            assertNull(SecretStore.getSecret(ctx, slot, "https://evil.example.com/mcp")) // 换了服务器拿不到
            try { SecretStore.setSecret(ctx, "api", "x", "https://a.example"); fail("不能覆盖模型 Key 槽位") } catch (_: IllegalArgumentException) {}
        } finally { SecretStore.clearSecret(ctx, slot) }
        assertNull(SecretStore.getSecret(ctx, slot, "https://mcp.example.com/mcp"))
    }

    @Test fun testServersPersistWithoutTokens() {
        val f = File(ctx.filesDir, "mcp_servers.json"); val saved = if (f.exists()) f.readBytes() else null
        try {
            f.delete()
            val s = Mcp.Server("t1", "测试", "https://mcp.example.com/mcp", tools = listOf(Mcp.Tool("echo", "回显", "{\"type\":\"object\"}")),
                policies = mapOf("echo" to Mcp.Policy.ALWAYS), consentAt = 5)
            McpStore.put(ctx, s)
            assertEquals(s, McpStore.list(ctx).single())
            assertFalse(f.readText().contains("tok"))
            McpStore.delete(ctx, "t1"); assertTrue(McpStore.list(ctx).isEmpty())
        } finally { if (saved != null) f.writeBytes(saved) else f.delete() }
    }

    @Test fun testExternalCallsStopForConfirmationThenResume() {
        val server = Mcp.Server("t2", "天气", "https://mcp.example.com/mcp", tools = listOf(Mcp.Tool("get_weather", "查天气", "{\"type\":\"object\",\"properties\":{\"city\":{\"type\":\"string\"}}}")), consentAt = 1)
        val caps = Capabilities.enabled(emptySet()) + Mcp.capabilities(listOf(server))
        val name = Mcp.capabilityName(server, "get_weather")
        fun call(n: String, a: String) = JSONObject().put("message", JSONObject().put("content", "")
            .put("tool_calls", JSONArray().put(JSONObject().put("id", "c1").put("type", "function").put("function", JSONObject().put("name", n).put("arguments", a)))))
        val replies = ArrayDeque(listOf(call(name, """{"city":"杭州"}"""), JSONObject().put("message", JSONObject().put("content", "杭州今天晴"))))
        val sent = mutableListOf<JSONObject>()
        val client = AssistantClient(ctx) { _, p -> sent.add(p); replies.removeFirst() }
        val config = RunConfig("com.example.test", aiEnabled = true)
        val first = client.turn(config, caps, emptyList(), "杭州天气", "2026-11-05") { _, _ -> fail("需要确认的外部工具不能自动执行"); "" }
        first as AssistantClient.Outcome.Propose
        assertEquals(Capabilities.Risk.EXTERNAL, first.capability.risk); assertNotNull(first.resume)
        // 工具的参数 schema 原样给了模型。
        assertTrue(sent[0].toString().contains("\"city\""))
        val done = client.resume(config, caps, first.resume!!, "晴，22 度") { _, _ -> "" }
        assertEquals("杭州今天晴", (done as AssistantClient.Outcome.Answer).text)
        assertTrue(sent[1].toString().contains("晴，22 度"))
        // 用户设为总是允许时自动执行。
        val always = Mcp.capabilities(listOf(server.copy(policies = mapOf("get_weather" to Mcp.Policy.ALWAYS))))
        val replies2 = ArrayDeque(listOf(call(name, "{}"), JSONObject().put("message", JSONObject().put("content", "好"))))
        var ran = false
        val out = AssistantClient(ctx) { _, _ -> replies2.removeFirst() }.turn(config, always, emptyList(), "x", "2026-11-05") { _, _ -> ran = true; "晴" }
        assertTrue(ran && out is AssistantClient.Outcome.Answer)
    }
}
