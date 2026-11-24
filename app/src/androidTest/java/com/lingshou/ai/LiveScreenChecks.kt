package com.lingshou.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import com.lingshou.ai.core.Observation
import com.lingshou.ai.core.Target
import com.lingshou.ai.core.VisionBox

@RunWith(AndroidJUnit4::class)
class LiveScreenChecks {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val box = VisionBox(100, 100, 300, 200)
    private fun obs(page: String) = Observation("test.app", page, "c", listOf("搜索"), listOf(
        Target("t1", "id/search", "搜索", box = box),
        Target("t2", "id/pwd", "secret", sensitive = true, box = box),
        Target("t3", "id/input", "已有内容", editable = true, box = box),
        Target("t4", "id/nobox", "无位置")))

    @Test fun testSensitiveAndEditableFieldsHaveNoText() {
        LiveScreen.begin()
        LiveScreen.observe(obs("p1"), 1_000)
        val s = LiveScreen.snapshot!!
        assertEquals(listOf("搜索", "", ""), s.boxes.map { it.label })
        LiveScreen.clear()
    }

    @Test fun testStaleScreenshotIsNotShownAfterPageChange() {
        LiveScreen.begin()
        LiveScreen.observe(obs("p1"), 1_000)
        LiveScreen.frame(VisionFrame(ByteArray(200), 1, 10, 10, "p1", "c", 900, FrameKind.WINDOW, "test.app", 1, FrameBounds(0, 0, 10, 10)))
        assertTrue(LiveScreen.snapshot!!.showImage)
        LiveScreen.observe(obs("p2"), 2_000)
        assertFalse(LiveScreen.snapshot!!.showImage)
        LiveScreen.clear()
    }

    @Test fun testMarkFadesOnNewPageAndRunEndClearsEverything() {
        LiveScreen.begin()
        LiveScreen.observe(obs("p1"), 1_000)
        LiveScreen.mark(box, "搜索", 1_000)
        LiveScreen.observe(obs("p2"), 2_000)
        assertNotNull(LiveScreen.snapshot!!.mark) // 刚点击后翻页，短时间内仍显示点击位置
        LiveScreen.observe(obs("p3"), 5_000)
        assertNull(LiveScreen.snapshot!!.mark)
        LiveScreen.frame(VisionFrame(ByteArray(200), 1, 10, 10, "p3", "c", 4_900, FrameKind.WINDOW, "test.app", 1, FrameBounds(0, 0, 10, 10)))
        LiveScreen.clear()
        assertNull(LiveScreen.snapshot)
        val next = LiveScreen.begin()
        assertNull(LiveScreen.snapshot)
        LiveScreen.observe(obs("p1"), 1)
        assertEquals(next, LiveScreen.snapshot!!.runToken)
        LiveScreen.clear()
    }
}
