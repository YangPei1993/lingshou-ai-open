package com.lingshou.ai

import android.app.UiAutomation
import android.content.ComponentName
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lingshou.ai.core.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 仅显式 localCapture=true 的专用设备离线验证；图像只在内存中，不联网、不写磁盘或报告。 */
@RunWith(AndroidJUnit4::class)
class RealScreenCaptureChecks {
    @Test fun testRealDisplayCaptureContainsSandboxAndVisibleKeyboard() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("localCapture") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        check(!RunService.active) { "任务正在运行，不执行离线采集验证" }
        val c = RunConfig("com.lingshou.ai.sandbox", aiEnabled = true, rulesText = "检查离线页面", agentMode = true,
            relaxedMode = true, perceptionMode = PerceptionMode.HYBRID)
        instrumentation.targetContext.startActivity(Intent().setComponent(ComponentName(c.targetPackage, c.targetPackage + ".MainActivity"))
            .putExtra("keyboardFixture", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        val deadline = SystemClock.elapsedRealtime() + 15_000
        val networkless = Executors.newSingleThreadExecutor()
        var captured: VisionFrame? = null
        var lastCode = "SERVICE_UNAVAILABLE"
        try {
            while (SystemClock.elapsedRealtime() < deadline && captured == null) {
                val service = ExplorerService.instance
                val observed = service?.observe(c.targetPackage)
                if (service != null && observed?.packageName == c.targetPackage) {
                    val done = CountDownLatch(1)
                    service.captureVision(c, observed, networkless) { f ->
                        if (f != null && f.keyboardRegions.isNotEmpty()) captured = f
                        lastCode = service.captureFailure; done.countDown()
                    }
                    assertTrue(done.await(8, TimeUnit.SECONDS))
                }
                if (captured == null) SystemClock.sleep(600)
            }
            val frame = captured ?: error("离线整屏采集未成功：$lastCode")
            assertTrue(frame.fullDisplay); assertEquals(0, frame.bounds.left); assertEquals(0, frame.bounds.top)
            assertTrue(frame.height > frame.width)
            assertTrue(frame.keyboardRegions.isNotEmpty())
            val image = BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpeg.size)
            assertNotNull(image)
            try {
                val keyboard = frame.keyboardRegions.first()
                val x = ((keyboard.left + keyboard.right) / 2f / frame.width * image.width).toInt().coerceIn(0, image.width - 1)
                val y = ((keyboard.top + keyboard.bottom) / 2f / frame.height * image.height).toInt().coerceIn(0, image.height - 1)
                val color = image.getPixel(x, y)
                assertTrue("键盘区域不能仍是输入法后方的应用底色", Color.green(color) > 30 || Color.red(color) < 200 || Color.blue(color) < 200)
                assertTrue("键盘区域不能被整块涂黑", Color.red(color) + Color.green(color) + Color.blue(color) > 30)
            } finally { image.recycle() }
        } finally { networkless.shutdownNow() }
    }
}
