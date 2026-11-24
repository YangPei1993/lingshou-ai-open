package com.lingshou.ai

import android.content.Intent
import android.os.SystemClock
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 专用模拟器上的实际设置界面检查；不配置真实 Key，不访问供应商，不截屏。 */
@RunWith(AndroidJUnit4::class)
class ModelPickerUiChecks {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = instrumentation.targetContext
    @Before fun before() { ctx.deleteSharedPreferences("explorer_v5"); SecretStore.clearKey(ctx) }
    @After fun after() { ctx.deleteSharedPreferences("explorer_v5"); SecretStore.clearKey(ctx) }

    private fun find(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        fun walk(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (predicate(node)) return node
            for (i in 0 until node.childCount) node.getChild(i)?.let { child ->
                val found = walk(child)
                if (found != null) return found
            }
            return null
        }
        return instrumentation.uiAutomation.rootInActiveWindow?.let { walk(it) }
    }
    private fun awaitNode(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        val deadline = SystemClock.elapsedRealtime() + 6000
        while (SystemClock.elapsedRealtime() < deadline) {
            instrumentation.waitForIdleSync()
            find(predicate)?.let { return it }
            SystemClock.sleep(80)
        }
        error("未找到预期的模型配置控件")
    }
    private fun label(node: AccessibilityNodeInfo) = node.text?.toString().orEmpty() + " " + node.contentDescription?.toString().orEmpty()
    private fun assertReadOnly(node: AccessibilityNodeInfo) {
        var current: AccessibilityNodeInfo? = node
        while (current != null) {
            assertFalse(current.actionList.any { a -> a.id == AccessibilityNodeInfo.ACTION_SET_TEXT })
            current = current.parent
        }
    }
    private fun click(node: AccessibilityNodeInfo) {
        var current: AccessibilityNodeInfo? = node
        while (current != null) {
            if (current.isClickable) {
                assertTrue(current.performAction(AccessibilityNodeInfo.ACTION_CLICK)); return
            }
            current = current.parent
        }
        error("下拉选项没有点击动作")
    }

    @Test fun testProviderAndModelAreSelectedFromReadOnlyDropdowns() {
        val intent = Intent(ctx, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_PAGE, "model")
        ActivityScenario.launch<SettingsActivity>(intent).use {
            // 短测试值在目录请求前即被拒绝，不会访问供应商；随后切换供应商必须清掉它。
            val keyField = awaitNode { n -> n.isPassword && n.actionList.any { a -> a.id == AccessibilityNodeInfo.ACTION_SET_TEXT } }
            assertTrue(keyField.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "short")
            }))
            // Compose 只读字段在不同系统上可能表现为 TextView 或组合节点，按值定位并检查整条祖先链。
            val provider = awaitNode { n -> label(n).contains("OpenAI") }
            assertReadOnly(provider); click(provider)
            val deepseek = awaitNode { n -> label(n).trim() == "DeepSeek" }
            click(deepseek)
            val model = awaitNode { n -> label(n).contains("deepseek-chat") }
            assertReadOnly(model); click(model)
            val reasoner = awaitNode { n -> label(n).contains("deepseek-reasoner") }
            click(reasoner)
            val selected = awaitNode { n -> label(n).contains("deepseek-reasoner") }
            assertReadOnly(selected)
            assertNull(find { n -> label(n).contains("服务地址（HTTPS）") })
            click(awaitNode { n -> label(n).trim() == "保存" })
            val deadline = SystemClock.elapsedRealtime() + 3000
            while (AppConfig.load(ctx).aiModel != "deepseek-reasoner" && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(80)
            assertEquals("deepseek-reasoner", AppConfig.load(ctx).aiModel)
            assertEquals("https://api.deepseek.com/chat/completions", AppConfig.load(ctx).aiEndpoint)
            assertFalse(SecretStore.hasKey(ctx, AppConfig.load(ctx).aiEndpoint))
        }
    }
    @Test fun testThinkingDropdownHasFourLevelsAndSavesSelectedStrength() {
        AppConfig.save(ctx, com.lingshou.ai.core.RunConfig(AppConfig.DEMO,
            aiEndpoint = "https://api.deepseek.com/chat/completions", aiModel = "deepseek-flash"))
        val intent = Intent(ctx, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_PAGE, "model")
        ActivityScenario.launch<SettingsActivity>(intent).use {
            val thinking = awaitNode { n -> label(n).contains("思考强度") }
            assertReadOnly(thinking); click(thinking)
            for (option in listOf("低", "中", "高")) awaitNode { n -> label(n).trim() == option }
            click(awaitNode { n -> label(n).trim() == "高" })
            click(awaitNode { n -> label(n).trim() == "保存" })
            val deadline = SystemClock.elapsedRealtime() + 3000
            while (AppConfig.load(ctx).aiThinking != com.lingshou.ai.core.ThinkingLevel.HIGH && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(80)
            assertEquals(com.lingshou.ai.core.ThinkingLevel.HIGH, AppConfig.load(ctx).aiThinking)
            assertFalse(SecretStore.hasKey(ctx, AppConfig.load(ctx).aiEndpoint))
        }
    }
}
