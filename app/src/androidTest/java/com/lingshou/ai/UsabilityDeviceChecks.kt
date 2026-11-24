package com.lingshou.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import com.lingshou.ai.core.*

/** 模板与连接测试的离线检查；不联网、不读取密钥、不开启无障碍服务。 */
@RunWith(AndroidJUnit4::class)
class UsabilityDeviceChecks {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    @Test fun testTemplatesRoundTripSkipBuiltInsAndRejectOverflow() {
        val t = RuleTemplates.Template("闯关", "出现“下一关”时点击“下一关”", listOf("下一关"))
        var list = RuleTemplates.upsert(emptyList(), t)
        list = RuleTemplates.upsert(list, t.copy(rules = "等待"))
        assertEquals(1, list.size); assertEquals("等待", list.single().rules)
        val decoded = RuleTemplates.decode(RuleTemplates.encode(list + RuleTemplates.builtIns))
        assertEquals(list, decoded)
        assertTrue(RuleTemplates.decode("not json").isEmpty())
        val full = (1..RuleTemplates.MAX).map { RuleTemplates.Template("t$it", "r", emptyList()) }
        try { RuleTemplates.upsert(full, RuleTemplates.Template("new", "r", emptyList())); fail("超过上限必须拒绝") } catch (_: IllegalArgumentException) { }
        assertEquals(RuleTemplates.MAX, RuleTemplates.upsert(full, full.first().copy(rules = "x")).size)
        try { RuleTemplates.upsert(emptyList(), RuleTemplates.Template("", "r", emptyList())); fail() } catch (_: IllegalArgumentException) { }
    }
    @Test fun testBuiltInTemplatesUseSafeLabelsAndValidRules() {
        for (t in RuleTemplates.builtIns) {
            RunConfig("test.app", aiEnabled = true, rulesText = t.rules, allowLabels = t.labels.toSet())
            assertTrue(t.labels.none { GamePolicy.dangerous(it) })
        }
    }
    @Test fun testProbePayloadIsFixedAndImageIsSynthetic() {
        val text = ModelProbe.payload("m", false).toString()
        assertTrue(text.contains("Connectivity test")); assertFalse(text.contains("image_url"))
        val image = ModelProbe.payload("m", true)
        val content = image.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        assertEquals(2, content.length())
        assertTrue(content.getJSONObject(1).getJSONObject("image_url").getString("url").startsWith("data:image/jpeg;base64,"))
        assertEquals(256, image.getInt("max_tokens"))
        assertTrue(content.getJSONObject(0).getString("text").contains("RED square"))
    }
    @Test fun testProbeRejectsInvalidEndpointBeforeConnecting() {
        try { ModelProbe.run("http://insecure.example/chat/completions", "m", "k", false); fail("必须拒绝非 HTTPS") } catch (_: IllegalArgumentException) { }
    }
    @Test fun testStatusLabelsTranslateLockDetail() {
        assertEquals("模型已停用，规则无法继续 · 模型服务拒绝认证（Key 无效或无权限），本会话已停用模型", StatusLabels.reason("RULE_AI_LOCKED:AI_HTTP_AUTH_REJECTED"))
    }
}
