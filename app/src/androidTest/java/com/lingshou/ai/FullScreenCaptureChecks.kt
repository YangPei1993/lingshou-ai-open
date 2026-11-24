package com.lingshou.ai

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lingshou.ai.core.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 合成整屏图的隐私、坐标与协议回归；不读取手机截图，不联网，不写图像文件。 */
@RunWith(AndroidJUnit4::class)
class FullScreenCaptureChecks {
    @Test fun testKeyboardIsVisibleAndUnrelatedAppAndOverlayAreMasked() {
        val source = Bitmap.createBitmap(120, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        for (y in 160 until 200) for (x in 0 until 120) source.setPixel(x, y, Color.RED)
        val surfaces = listOf(
            ScreenComposition.Surface(1, 1, ScreenComposition.Kind.APP, listOf(FrameBounds(0, 0, 80, 200))),
            ScreenComposition.Surface(2, 2, ScreenComposition.Kind.KEYBOARD, listOf(FrameBounds(0, 160, 120, 200))),
            ScreenComposition.Surface(3, 1, ScreenComposition.Kind.PRIVATE, listOf(FrameBounds(80, 0, 120, 160))),
            ScreenComposition.Surface(4, 3, ScreenComposition.Kind.PRIVATE, listOf(FrameBounds(20, 40, 40, 60))))
        val out = ScreenComposition.compose(source, FrameBounds(0, 0, 120, 200), surfaces)
        try {
            assertEquals(120, out.width); assertEquals(200, out.height)
            assertEquals(Color.BLUE, out.getPixel(50, 50))
            assertEquals(Color.RED, out.getPixel(110, 180))
            assertEquals(Color.BLACK, out.getPixel(110, 50))
            assertEquals(Color.BLACK, out.getPixel(30, 50))
            assertEquals("原始帧不能被修改", Color.BLUE, source.getPixel(30, 50))
        } finally { out.recycle(); source.recycle() }
    }

    @Test fun testCompositionUsesDisplayGeometryAfterVirtualScreenScalingAndFailsClosedWithoutAllowedRegions() {
        val source = Bitmap.createBitmap(60, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val out = ScreenComposition.compose(source, FrameBounds(0, 0, 120, 200), listOf(
            ScreenComposition.Surface(1, 1, ScreenComposition.Kind.APP, listOf(FrameBounds(0, 0, 80, 200)))))
        val empty = ScreenComposition.compose(source, FrameBounds(0, 0, 120, 200), emptyList())
        try {
            assertEquals(Color.GREEN, out.getPixel(39, 10)); assertEquals(Color.BLACK, out.getPixel(40, 10))
            assertEquals(Color.BLACK, empty.getPixel(20, 20))
        } finally { out.recycle(); empty.recycle(); source.recycle() }
    }

    private fun frame() = VisionFrame(ByteArray(100), 1, 1000, 2000, "p", "c", 100, FrameKind.WINDOW,
        "test.app", 7, FrameBounds(0, 0, 1000, 2000), fullDisplay = true,
        targetBounds = FrameBounds(500, 200, 1000, 1800), keyboardRegions = listOf(FrameBounds(0, 1400, 1000, 2000)))

    @Test fun testCoordinateTapsCannotEscapeTargetWindowInFullDisplayImage() {
        val f = frame()
        val point = FrameChecks.point(f, VisionBox(740, 490, 760, 510))!!
        assertEquals(750f, point.first, .01f); assertEquals(1000f, point.second, .01f)
        assertNull(FrameChecks.point(f, VisionBox(240, 490, 260, 510)))
        assertFalse(FrameChecks.sameWindow(f, f.copy(targetBounds = FrameBounds(400, 200, 900, 1800))))
        assertFalse(FrameChecks.sameWindow(f, f.copy(fullDisplay = false)))
    }

    @Test fun testFreshLocalLabelsBlockRiskyCoordinateTapsDespiteSafeModelLabel() {
        val fresh = frame()
        val config = RunConfig("test.app", aiEnabled = true, agentMode = true, fullAccess = true,
            rulesText = "检查页面", visionGesturesEnabled = true)
        val point = VisionBox(740, 490, 760, 510)
        val observation = Observation(config.targetPackage, "p", "c", emptyList(), emptyList(),
            pixelBounds = PixelBounds(500, 200, 1000, 1800))
        assertNotNull(VisionPolicy.allowedTarget(config, VisionHint("NORMAL", "详情", point, 1.0)))
        assertFalse(FrameChecks.pointHasBlockedLabel(fresh, point, observation, config))
        for (label in listOf("确认支付", "看视频领双倍")) {
            assertTrue(FrameChecks.pointHasBlockedLabel(fresh.copy(ocr = listOf(ScreenText(label, point))), point, observation, config))
        }
        val pay = Target("pay", "", "Pay", box = VisionBox(400, 400, 600, 600))
        assertTrue(FrameChecks.pointHasBlockedLabel(fresh, point, observation.copy(targets = listOf(pay)), config))
        assertFalse(FrameChecks.pointHasBlockedLabel(fresh, VisionBox(580, 490, 600, 510), observation.copy(targets = listOf(pay)), config))
    }

    @Test fun testModelSeesKeyboardAndElementBoxesInTheSameFullImageCoordinateSpace() {
        val f = frame()
        val c = RunConfig("test.app", aiEnabled = true, agentMode = true, rulesText = "检查页面", perceptionMode = PerceptionMode.HYBRID)
        val o = Observation(c.targetPackage, "p", "c", listOf("返回"), listOf(
            Target("back", "", "返回", box = VisionBox(0, 0, 200, 100))),
            pixelBounds = PixelBounds(500, 200, 1000, 1800))
        val payload = AgentProtocol.payload(c, f, o, "lastError=POINT_BLOCKED_BY_KEYBOARD;lastActionDispatched=false", AgentTurns())
        val messages = payload.getJSONArray("messages")
        val content = messages.getJSONObject(messages.length() - 1).getJSONArray("content")
        val data = JSONObject(content.getJSONObject(0).getString("text").removePrefix("Current screen: "))
        val display = data.getJSONObject("display")
        assertEquals("FULL_DISPLAY", display.getString("screenshotScope")); assertTrue(display.getBoolean("keyboardVisible"))
        assertEquals("[500,100,1000,900]", display.getJSONArray("targetWindowBox").toString())
        assertEquals("[0,700,1000,1000]", display.getJSONArray("keyboardRegions").getJSONArray(0).toString())
        assertEquals("[500,100,600,180]", data.getJSONArray("elements").getJSONObject(0).getJSONArray("box").toString())
        assertTrue(data.getString("feedback").contains("POINT_BLOCKED_BY_KEYBOARD"))
        assertEquals("image_url", content.getJSONObject(1).getString("type"))
    }
}
