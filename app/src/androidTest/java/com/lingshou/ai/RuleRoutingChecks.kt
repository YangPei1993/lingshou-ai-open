package com.lingshou.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import com.lingshou.ai.core.*
import com.lingshou.ai.core.Target

@RunWith(AndroidJUnit4::class)
class RuleRoutingChecks {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val o = Observation("test.app", "page", "content", listOf("首页", "任务"),
        listOf(Target("a-home", "", "首页"), Target("z-task", "", "任务")))
    private fun frame() = VisionFrame(byteArrayOf(), 0, 0, 0, o.pageId, o.contentId, 100, FrameKind.UI_TREE, o.packageName)

    @Test fun testDifferentRulesRouteTheirDecisionsInsteadOfLeastVisitedControl() {
        for ((rule, key) in listOf("看到页面就点击任务" to "z-task", "看到页面就点击首页" to "a-home")) {
            val c = RunConfig(o.packageName, aiEnabled = true, rulesText = rule)
            val raw = """{"scene":"NORMAL","label":"${o.targets.first { it.key == key }.label}","confidence":0.99,"box":[0,0,0,0],"action":"CLICK","ruleIndex":1,"targetKey":"$key","waitMs":0}"""
            val hint = VisionProtocol.parse(raw, c, frame(), o)
            val routed = RuleRouting.prepare(o, c, VisionEvaluation(frame(), hint, 120))
            val engine = ExplorerEngine(SessionState(c, "routing", 0, 0, 1))
            val action = engine.next(routed.observation, 130, ruleEvaluation = routed.ruleEvaluation)
            assertEquals(ActionKind.CLICK, action.kind)
            assertEquals(key, action.targetKey)
        }
    }
    @Test fun testTextResponseCannotCreateCoordinateTarget() {
        val c = RunConfig(o.packageName, aiEnabled = true, visionGesturesEnabled = true, rulesText = "点击任务")
        val hint = VisionHint("NORMAL", "任务", VisionBox(400, 400, 600, 600), .99,
            RuleDecision(1, ActionKind.CLICK, label = "任务", confidence = .99))
        val routed = RuleRouting.prepare(o, c, VisionEvaluation(frame(), hint, 120))
        assertNull(routed.suggested)
        assertEquals(ActionKind.WAIT, ExplorerEngine(SessionState(c, "ui-only", 0, 0, 1))
            .next(routed.observation, 130, ruleEvaluation = routed.ruleEvaluation).kind)
    }
    @Test fun testRiskClassificationDoesNotFallBackToAnotherAllowedControl() {
        val c = RunConfig(o.packageName, aiEnabled = true, rulesText = "点击任务")
        val hint = VisionHint("AD", "任务", null, .99, RuleDecision(1, ActionKind.CLICK, "z-task", "任务", .99))
        val routed = RuleRouting.prepare(o, c, VisionEvaluation(frame(), hint, 120))
        val action = ExplorerEngine(SessionState(c, "risk", 0, 0, 1))
            .next(routed.observation, 130, ruleEvaluation = routed.ruleEvaluation)
        assertEquals(ActionKind.WAIT, action.kind)
        assertEquals("RULE_UNSAFE_SCENE", action.reason)
    }
}
