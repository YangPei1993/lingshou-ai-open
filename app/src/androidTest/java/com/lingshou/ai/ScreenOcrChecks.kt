package com.lingshou.ai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import com.lingshou.ai.core.*

/** 本机文字识别与放大裁图：用程序画出的图，不截取真实屏幕、不联网。 */
@RunWith(AndroidJUnit4::class)
class ScreenOcrChecks {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private fun picture(): Bitmap = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b); c.drawColor(Color.WHITE)
        val p = Paint().apply { color = Color.BLACK; textSize = 72f; isAntiAlias = true }
        c.drawText("签到礼物", 60f, 600f, p)
        c.drawText("开始游戏", 600f, 1500f, p)
    }

    @Test fun testOcrReadsTextWithWindowBoxes() {
        val b = picture()
        try {
            val texts = ScreenOcr.read(b, 10_000)
            val gift = texts.firstOrNull { it.text.replace(" ", "").contains("签到") }
            assertNotNull("应识别出“签到礼物”：$texts", gift)
            // 文字画在 x≈60..350、y≈530..600（像素），换算为 0..1000 窗口坐标。
            assertTrue(gift!!.box.toString(), gift.box.left in 20..120 && gift.box.centerY in 260..330)
            val snapped = TapGrounding.snap("开始游戏", 700, 800, texts)
            assertNotNull(snapped); assertTrue(snapped!!.box.centerY in 740..800)
        } finally { b.recycle() }
    }

    @Test fun testZoomCropComesFromFullResolutionCopy() {
        val b = picture()
        try {
            val detail = ScreenOcr.detail(b)!!
            val crop = ScreenOcr.crop(detail, TapGrounding.cropRegion(200, 300))!!
            val o = android.graphics.BitmapFactory.decodeByteArray(crop, 0, crop.size)
            assertEquals(1080 * TapGrounding.CROP_W / 1000, o.width); assertEquals(1920 * TapGrounding.CROP_H / 1000, o.height)
            o.recycle()
        } finally { b.recycle() }
    }

    @Test fun testScreenTextGoesWithScreenshotOnly() {
        val config = RunConfig("com.example.test", aiEnabled = true, rulesText = "领取礼物", agentMode = true, perceptionMode = PerceptionMode.HYBRID)
        val o = Observation(config.targetPackage, "p", "c", listOf("x"), listOf(Target("k", "", "开始")))
        val window = VisionFrame(ByteArray(200), 1, 1000, 1000, "p", "c", 100, FrameKind.WINDOW, config.targetPackage, 1,
            FrameBounds(0, 0, 1000, 1000), listOf(ScreenText("签到礼物", VisionBox(20, 300, 90, 330))))
        assertTrue(AgentProtocol.payload(config, window, o, "", AgentTurns()).toString().contains("screenText"))
        assertEquals(0, VisionProtocol.screenTextJson(window.copy(kind = FrameKind.UI_TREE)).length())
    }
}
