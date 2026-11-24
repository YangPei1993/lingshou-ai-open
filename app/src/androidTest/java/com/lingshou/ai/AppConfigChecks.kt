package com.lingshou.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import com.lingshou.ai.core.RunConfig

/** 对话发起的任务经 AppConfig 交给运行服务：跨应用与完全放开不能在保存/读取中丢失。测试后恢复设备上原有配置。 */
@RunWith(AndroidJUnit4::class)
class AppConfigChecks {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    @Test fun testChatRunFlagsSurviveSaveAndLoad() {
        val ctx = instrumentation.targetContext
        val prefs = ctx.getSharedPreferences("explorer_v5", 0)
        val backup = prefs.all.toMap()
        try {
            val c = RunConfig("com.tencent.mm", aiEnabled = true, rulesText = "给小王回复：明天见", agentMode = true, relaxedMode = true,
                extraPackages = listOf("com.miui.notes"), askForApps = true, fullAccess = true)
            AppConfig.save(ctx, c)
            val loaded = AppConfig.load(ctx)
            assertTrue(loaded.fullAccess); assertTrue(loaded.askForApps)
            assertEquals(listOf("com.miui.notes"), loaded.extraPackages)
            // 测试页的单应用运行会清除这些标记，且不会遗留到下一次读取。
            AppConfig.save(ctx, loaded.copy(extraPackages = emptyList(), askForApps = false, fullAccess = false))
            val cleared = AppConfig.load(ctx)
            assertFalse(cleared.fullAccess); assertFalse(cleared.askForApps)
            // 没有 Agent 目标时即使偏好里残留也不生效。
            prefs.edit().putBoolean("fullAccess", true).putBoolean("askForApps", true).putBoolean("agentMode", false).putString("rulesText", "").commit()
            assertFalse(AppConfig.load(ctx).fullAccess)
        } finally {
            val e = prefs.edit().clear()
            for ((k, v) in backup) when (v) {
                is Boolean -> e.putBoolean(k, v); is Int -> e.putInt(k, v); is Long -> e.putLong(k, v); is Float -> e.putFloat(k, v)
                is String -> e.putString(k, v); is Set<*> -> e.putStringSet(k, v.filterIsInstance<String>().toSet())
            }
            e.commit()
        }
    }

    /** 请求上限默认随时长自动计算；关闭后保留用户填写的数字。测试后恢复原配置。 */
    @Test fun testRequestQuotaFollowsDurationUnlessTurnedOff() {
        val ctx = instrumentation.targetContext
        val prefs = ctx.getSharedPreferences("explorer_v5", 0)
        val backup = prefs.all.toMap()
        try {
            prefs.edit().clear().commit()
            assertTrue("默认开启", AppConfig.quotaAuto(ctx))
            assertEquals(481, AppConfig.load(ctx).aiMaxRequests)
            // 只改时长（例如测试工具），上限跟着变。
            AppConfig.save(ctx, AppConfig.load(ctx).copy(durationMinutes = 30, aiMaxRequests = 7))
            assertEquals(121, AppConfig.load(ctx).aiMaxRequests)
            AppConfig.save(ctx, AppConfig.load(ctx).copy(durationMinutes = 240, aiMinIntervalMs = 30_000))
            assertEquals(481, AppConfig.load(ctx).aiMaxRequests)
            // 关闭后用用户自己的上限，改时长也不动。
            AppConfig.setQuotaAuto(ctx, false)
            AppConfig.save(ctx, AppConfig.load(ctx).copy(aiMaxRequests = 50))
            AppConfig.save(ctx, AppConfig.load(ctx).copy(durationMinutes = 600))
            assertEquals(50, AppConfig.load(ctx).aiMaxRequests)
        } finally {
            val e = prefs.edit().clear()
            for ((k, v) in backup) when (v) {
                is Boolean -> e.putBoolean(k, v); is Int -> e.putInt(k, v); is Long -> e.putLong(k, v); is Float -> e.putFloat(k, v)
                is String -> e.putString(k, v); is Set<*> -> e.putStringSet(k, v.filterIsInstance<String>().toSet())
            }
            e.commit()
        }
    }
}
