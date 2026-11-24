package com.lingshou.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import com.lingshou.ai.core.VisionBox

@RunWith(AndroidJUnit4::class)
class WindowFrameChecks {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    @Test fun testScreenshotTimestampPreservesActualCaptureAge() {
        assertEquals(9500L, FrameChecks.captureElapsed(1500, 2000, 10000, 1000))
        assertNull(FrameChecks.captureElapsed(1000, 7000, 15000, 5000))
        assertNull(FrameChecks.captureElapsed(7001, 7000, 15000, 5000))
    }
    @Test fun testSplitScreenCoordinatesStayInsideTargetWindow() {
        val frame = VisionFrame(ByteArray(100), 1, 500, 800, "page", "content", 100,
            FrameKind.WINDOW, "test.app", 2, FrameBounds(500, 100, 1000, 900))
        val point = FrameChecks.point(frame, VisionBox(400, 400, 600, 600))!!
        assertEquals(750f, point.first, 0.001f)
        assertEquals(500f, point.second, 0.001f)
        assertNull(FrameChecks.point(frame.copy(width = 1000), VisionBox(400, 400, 600, 600)))
        assertNull(FrameChecks.point(frame.copy(kind = FrameKind.UI_TREE), VisionBox(400, 400, 600, 600)))
    }
    @Test fun testWindowIdentityCannotBeReusedAfterSwitchOrMove() {
        val frame = VisionFrame(ByteArray(100), 1, 500, 800, "page", "content", 100,
            FrameKind.WINDOW, "test.app", 2, FrameBounds(500, 100, 1000, 900))
        assertTrue(FrameChecks.sameWindow(frame, frame.copy(capturedElapsedMs = 200)))
        assertFalse(FrameChecks.sameWindow(frame, frame.copy(packageName = "foreign.app")))
        assertFalse(FrameChecks.sameWindow(frame, frame.copy(windowId = 3)))
        assertFalse(FrameChecks.sameWindow(frame, frame.copy(bounds = FrameBounds(0, 100, 500, 900))))
    }
}
