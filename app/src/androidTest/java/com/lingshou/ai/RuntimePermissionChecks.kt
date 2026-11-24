package com.lingshou.ai

import android.app.UiAutomation
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lingshou.ai.core.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 仅 localPermission=true 的专用设备离线验证：拒绝沙盒调试权限，不联网、不采集真实应用内容。 */
@RunWith(AndroidJUnit4::class)
class RuntimePermissionChecks {
    @Test fun testSystemPromptIsScopedOnlyInFullAccessAndModelCanDenyThenReturn() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("localPermission") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        check(!RunService.active)
        val c = RunConfig("com.lingshou.ai.sandbox", aiEnabled = true, agentMode = true, fullAccess = true,
            rulesText = "验证权限弹窗，拒绝不需要的权限", perceptionMode = PerceptionMode.TEXT_ONLY)
        val serviceDeadline = SystemClock.elapsedRealtime() + 12_000
        while (ExplorerService.instance == null && SystemClock.elapsedRealtime() < serviceDeadline) SystemClock.sleep(100)
        val service = ExplorerService.instance ?: error("离线测试无障碍服务未连接")
        instrumentation.targetContext.startActivity(Intent().setComponent(ComponentName(c.targetPackage, c.targetPackage + ".MainActivity"))
            .putExtra("permissionFixture", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        var proof: ExplorerService.PermissionWindow? = null
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (proof == null && SystemClock.elapsedRealtime() < deadline) { proof = service.detectPermissionPrompt(c); SystemClock.sleep(100) }
        val p = proof ?: error("未识别到可信系统权限确认窗口：${service.lastWindowState};foreground=${service.observe(c)?.packageName}")
        assertNull(service.detectPermissionPrompt(c.copy(fullAccess = false)))
        assertNull(service.detectPermissionPrompt(c.copy(targetPackage = instrumentation.targetContext.packageName)))
        val before = service.observe(c)!!
        assertTrue(before.labels.isEmpty()); assertTrue(before.targets.isEmpty())
        val e = ExplorerEngine(SessionState(c, "permission-check", SystemClock.elapsedRealtime(), 0, 0))
        assertTrue(e.enterPermissionPrompt(p.pkg, p.activity, true, SystemClock.elapsedRealtime()))
        var observation = service.observe(e.state.config)
        val ready = SystemClock.elapsedRealtime() + 5000
        while (observation?.targets?.none { it.resourceId.endsWith("permission_deny_button") } != false && SystemClock.elapsedRealtime() < ready) {
            SystemClock.sleep(100); observation = service.observe(e.state.config)
        }
        val o = observation ?: error("权限范围内的控件未读取到")
        val target = VisionProtocol.sent(o).withIndex().first { it.value.resourceId.endsWith("permission_deny_button") }
        val args = JSONObject().put("ref", "e${target.index + 1}").put("label", target.value.label)
        val reply = JSONObject().put("tool_calls", JSONArray().put(JSONObject().put("id", "offline-model-choice")
            .put("function", JSONObject().put("name", "tap").put("arguments", args.toString()))))
        val decision = AgentProtocol.parse(reply, e.state.config, o).hint.ruleDecision!!
        val action = Action(ActionKind.CLICK, "OFFLINE_MODEL_CHOICE", decision.targetKey, o.pageId, "rule")
        assertTrue(service.execute(action, e.state.config) { true })
        val returned = SystemClock.elapsedRealtime() + 5000
        while (service.observe(e.state.config)?.packageName != c.targetPackage && SystemClock.elapsedRealtime() < returned) SystemClock.sleep(100)
        assertNull(service.detectPermissionPrompt(e.state.config))
        assertTrue(e.followApp(c.targetPackage, SystemClock.elapsedRealtime()))
        assertNull(e.state.config.permissionPrompt)
        assertEquals(PackageManager.PERMISSION_DENIED, instrumentation.targetContext.packageManager.checkPermission(android.Manifest.permission.CAMERA, c.targetPackage))
    }
}
