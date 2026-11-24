package com.lingshou.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import com.lingshou.ai.core.PerceptionMode
import com.lingshou.ai.core.ThinkingLevel

/**
 * 设置页「模型」的保存入口（ModelSettings.save，设置页按钮直接调用它）：
 * 地址规范化后再保存，Key 绑定规范化地址；非法地址在写入任何配置或 Key 之前就被拒绝。
 * 只使用无效测试密钥，不联网、不截图、不授予权限。
 */
@RunWith(AndroidJUnit4::class)
class SettingsSaveChecks {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = instrumentation.targetContext

    @Before fun setUp() {
        ctx.deleteSharedPreferences("explorer_v5")
        SecretStore.clearKey(ctx)
    }

    @After fun tearDown() {
        ctx.deleteSharedPreferences("explorer_v5")
        SecretStore.clearKey(ctx)
    }

    private fun saveEndpoint(input: String, expected: String?) {
        val result = runCatching { ModelSettings.save(ctx, true, input, " deepseek-chat ", PerceptionMode.AUTO, " test-only-settings-key-0000 ") }
        if (expected != null) {
            assertEquals(expected, result.getOrThrow())
            val saved = AppConfig.load(ctx)
            assertTrue(saved.aiEnabled)
            assertEquals("deepseek-chat", saved.aiModel)
            assertEquals(expected, saved.aiEndpoint)
            assertEquals("test-only-settings-key-0000", SecretStore.getKey(ctx, expected))
        } else {
            val message = result.exceptionOrNull()?.message.orEmpty()
            assertTrue(message, message.contains("服务地址") && message.contains("HTTPS"))
            assertFalse(SecretStore.hasKey(ctx, "https://api.deepseek.com/chat/completions"))
            assertTrue(ctx.getSharedPreferences("explorer_v5", 0).all.isEmpty())
        }
        assertFalse(RunService.active)
        assertNull(RunService.instance)
    }

    @Test fun testSaveDeepSeekBaseUrl() = saveEndpoint("https://api.deepseek.com", "https://api.deepseek.com/chat/completions")
    @Test fun testThinkingStrengthSavesAndReadsBackWithoutChangingCredentialsOrPermissions() {
        val url = "https://api.deepseek.com/chat/completions"
        for (level in ThinkingLevel.entries) {
            ModelSettings.save(ctx, false, url, "deepseek-flash", PerceptionMode.AUTO, "", level)
            val c = AppConfig.load(ctx)
            assertEquals(level, c.aiThinking)
            assertFalse(c.fullAccess); assertFalse(c.visionGesturesEnabled); assertFalse(SecretStore.hasKey(ctx, url))
        }
        ctx.getSharedPreferences("explorer_v5", 0).edit().putString("aiThinking", "broken").commit()
        assertEquals(ThinkingLevel.OFF, AppConfig.load(ctx).aiThinking)
    }
    @Test fun testSaveVersionedBaseUrlWithTrailingSlash() = saveEndpoint(" https://api.deepseek.com/v1/ ", "https://api.deepseek.com/v1/chat/completions")
    @Test fun testSaveFullEndpointWithTrailingSlash() = saveEndpoint("https://api.deepseek.com/chat/completions/", "https://api.deepseek.com/chat/completions")
    @Test fun testRejectHttpBeforeWritingKey() = saveEndpoint("http://api.deepseek.com", null)
    @Test fun testRejectCredentialsInUrlBeforeWritingKey() = saveEndpoint("https://private-key@api.deepseek.com", null)
    @Test fun testRejectQueryBeforeWritingKey() = saveEndpoint("https://api.deepseek.com?key=private-key", null)

    @Test fun testEnabledWithoutKeyIsRefused() {
        val error = runCatching { ModelSettings.save(ctx, true, "https://api.deepseek.com", "deepseek-chat", PerceptionMode.AUTO, "") }.exceptionOrNull()
        assertNotNull(error)
        assertTrue(ctx.getSharedPreferences("explorer_v5", 0).all.isEmpty())
    }

    @Test fun testBlankKeyKeepsSavedKey() {
        val url = ModelSettings.save(ctx, true, "https://api.deepseek.com", "deepseek-chat", PerceptionMode.AUTO, "test-only-settings-key-0000")
        ModelSettings.save(ctx, true, "https://api.deepseek.com", "deepseek-reasoner", PerceptionMode.TEXT_ONLY, "")
        assertEquals("test-only-settings-key-0000", SecretStore.getKey(ctx, url))
        assertEquals("deepseek-reasoner", AppConfig.load(ctx).aiModel)
    }

    @Test fun testInvalidNewKeyDoesNotPartiallyReplaceTheSavedProvider() {
        val url = ModelSettings.save(ctx, true, "https://api.deepseek.com", "deepseek-chat", PerceptionMode.AUTO, "test-only-settings-key-0000")
        val before = AppConfig.load(ctx)
        assertTrue(runCatching { ModelSettings.save(ctx, true, "https://api.openai.com/v1", "gpt-4.1-mini", PerceptionMode.AUTO, "short") }.isFailure)
        assertEquals(before, AppConfig.load(ctx))
        assertEquals("test-only-settings-key-0000", SecretStore.getKey(ctx, url))
    }
}
