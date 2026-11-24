package com.lingshou.ai

import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean

/** 合成图和替身网络验证完整测试流程，默认不连接任何供应商。 */
@RunWith(AndroidJUnit4::class)
class ModelProbeChecks {
    private val endpoint = "https://api.deepseek.com/chat/completions"
    private fun reply(text: String?, finish: String = "stop", reasoning: String = "") = JSONObject().put("finish_reason", finish)
        .put("message", JSONObject().put("content", text ?: JSONObject.NULL).put("reasoning_content", reasoning))

    @Test fun testFlashProbeUsesEnoughOutputAndDisablesThinkingOnlyForTheOfficialProtocol() {
        val p = ModelProbe.requestPayload(endpoint, "deepseek-flash", true, true)
        assertEquals(256, p.getInt("max_tokens"))
        assertEquals("disabled", p.getJSONObject("thinking").getString("type"))
        val encoded = JSONObject(String(ModelWire.encode(endpoint, p), Charsets.UTF_8))
        assertEquals("disabled", encoded.getJSONObject("thinking").getString("type"))
        for ((url, model) in listOf("https://api.openai.com/v1/chat/completions" to "gpt-4.1-mini",
            "https://api.deepseek.com.other.example/chat/completions" to "deepseek-flash",
            "https://api.deepseek.com/anthropic/v1/messages" to "deepseek-flash", endpoint to "deepseek-reasoner"))
            assertFalse(ModelProbe.requestPayload(url, model, false, true).has("thinking"))
    }

    @Test fun testTruncatedAndReasoningOnlyRepliesAreNotMisclassifiedAsImageFailureOrTextSuccess() {
        assertEquals("PROBE_OUTPUT_TRUNCATED", ModelProbe.assess(reply("LEFT", "length"), true, true))
        assertEquals("PROBE_OUTPUT_TRUNCATED", ModelProbe.assess(reply(null, "length", "some thinking"), true, true))
        assertEquals("PROBE_EMPTY_REPLY", ModelProbe.assess(reply(null, reasoning = "LEFT"), true, true))
        assertEquals("PROBE_EMPTY_REPLY", ModelProbe.assess(reply("  "), false, true))
        assertEquals("PROBE_INCOMPLETE", ModelProbe.assess(reply("LEFT", "content_filter"), true, true))
    }

    @Test fun testOnlyACorrectUnambiguousImageAnswerPasses() {
        assertEquals("PROBE_VISION_OK", ModelProbe.assess(reply(" \"LEFT\". "), true, true))
        assertEquals("PROBE_VISION_OK", ModelProbe.assess(reply("**right**"), true, false))
        assertEquals("PROBE_VISION_MISMATCH", ModelProbe.assess(reply("RIGHT"), true, true))
        assertEquals("PROBE_VISION_UNVERIFIED", ModelProbe.assess(reply("LEFT or RIGHT"), true, true))
        assertEquals("PROBE_VISION_UNVERIFIED", ModelProbe.assess(reply("BRIGHT"), true, false))
    }

    @Test fun testTruncationAndEmptyAnswersRecoverAutomaticallyWithoutChangingTheTestImage() {
        val budgets = mutableListOf<Int>()
        val images = mutableListOf<String>()
        val retries = mutableListOf<Int>()
        val result = ModelProbe.run(endpoint, "deepseek-flash", "test-only-probe-key", true, redLeft = true,
            transport = { _, body ->
                budgets.add(body.getInt("max_tokens"))
                images.add(body.getJSONArray("messages").getJSONObject(0).getJSONArray("content").getJSONObject(1)
                    .getJSONObject("image_url").getString("url"))
                when (budgets.size) { 1 -> reply(null, "length"); 2 -> reply(null, reasoning = "thinking"); else -> reply("LEFT") }
            }, onRetry = { retries.add(it) })
        assertTrue(result.ok); assertEquals("PROBE_VISION_OK", result.code); assertEquals(3, result.attempts)
        assertEquals(listOf(256, 1024, 4096), budgets); assertEquals(listOf(2, 3), retries)
        assertEquals(1, images.distinct().size)
    }

    @Test fun testRetriesAreBoundedAndPartialAnswersNeverBecomeSuccess() {
        var calls = 0
        val result = ModelProbe.run(endpoint, "deepseek-flash", "test-only-probe-key", true, redLeft = true,
            transport = { _, _ -> calls++; reply("LEFT", "length") })
        assertFalse(result.ok); assertEquals("PROBE_OUTPUT_TRUNCATED", result.code)
        assertEquals(3, calls); assertEquals(3, result.attempts)
    }

    @Test fun testChangingConfigurationCancelsFurtherRequestsAndDiscardsTheOldResult() {
        val allowed = AtomicBoolean(true)
        var calls = 0
        val result = ModelProbe.run(endpoint, "deepseek-flash", "test-only-probe-key", true,
            transport = { _, _ -> calls++; allowed.set(false); reply("LEFT") }, mayContinue = allowed::get)
        assertFalse(result.ok); assertEquals("PROBE_CANCELLED", result.code); assertEquals(1, calls)
    }

    @Test fun testAuthenticationAndWrongImageAnswersDoNotTriggerPointlessRetries() {
        var calls = 0
        val auth = ModelProbe.run(endpoint, "deepseek-flash", "test-only-probe-key", true,
            transport = { _, _ -> calls++; throw ModelHttpException(401, null) })
        assertFalse(auth.ok); assertEquals("AI_HTTP_AUTH_REJECTED", auth.code); assertEquals(1, calls)
        calls = 0
        val wrong = ModelProbe.run(endpoint, "deepseek-flash", "test-only-probe-key", true, redLeft = true,
            transport = { _, _ -> calls++; reply("RIGHT") })
        assertFalse(wrong.ok); assertEquals("PROBE_VISION_MISMATCH", wrong.code); assertEquals(1, calls)
    }

    @Test fun testBothSyntheticOrientationsWorkThroughTheCompleteProbeAndWirePath() {
        for (redLeft in listOf(true, false)) {
            val result = ModelProbe.run(endpoint, "deepseek-flash", "test-only-probe-key", true, redLeft = redLeft,
                transport = { url, body ->
                    val image = body.getJSONArray("messages").getJSONObject(0).getJSONArray("content").getJSONObject(1)
                        .getJSONObject("image_url").getString("url").substringAfter("base64,")
                    val bytes = Base64.decode(image, Base64.NO_WRAP)
                    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    val pixel = bitmap.getPixel(20, 20); bitmap.recycle()
                    val choice = reply(if (Color.red(pixel) > Color.blue(pixel)) "LEFT" else "RIGHT")
                    ModelWire.reply(url, JSONObject().put("choices", org.json.JSONArray().put(choice)).toString())
                })
            assertTrue(result.ok); assertEquals(1, result.attempts)
        }
    }
}
