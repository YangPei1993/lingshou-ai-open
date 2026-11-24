package com.lingshou.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import com.lingshou.ai.core.ScreenText
import com.lingshou.ai.core.VisionBox
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * 本机文字识别（ML Kit 中文模型，随应用打包）：在手机上读出目标窗口截图里的文字和位置。
 * 图像不离开手机、不写磁盘；结果只放在本次截图帧里（内存）。不能在主线程调用。
 */
object ScreenOcr {
    private val recognizer by lazy { TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()) }
    const val MAX_TEXTS = 120

    /** 识别失败或超时返回空列表，不影响截图本身。 */
    fun read(bitmap: Bitmap, timeoutMs: Long = 2_000): List<ScreenText> = runCatching {
        val w = bitmap.width; val h = bitmap.height
        if (w <= 0 || h <= 0) return emptyList()
        val result = Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)), timeoutMs, TimeUnit.MILLISECONDS)
        fun nx(v: Int) = (v.toLong() * 1000 / w).toInt().coerceIn(0, 1000)
        fun ny(v: Int) = (v.toLong() * 1000 / h).toInt().coerceIn(0, 1000)
        result.textBlocks.flatMap { it.lines }.mapNotNull { line ->
            val r = line.boundingBox ?: return@mapNotNull null
            val text = line.text.trim().take(80)
            if (text.isEmpty()) null else ScreenText(text, VisionBox(nx(r.left), ny(r.top), nx(r.right), ny(r.bottom)))
        }.take(MAX_TEXTS)
    }.getOrDefault(emptyList())

    /** 放大二次定位用的原分辨率副本（只在内存）。 */
    fun detail(bitmap: Bitmap): ByteArray? = runCatching {
        ByteArrayOutputStream(400_000).use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it)); it.toByteArray() }
    }.getOrNull()

    /** 从原分辨率副本裁出窗口坐标（0..1000）里的一块，必要时缩小到长边 1024，编码为 JPEG。 */
    fun crop(detail: ByteArray, region: VisionBox): ByteArray? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(detail, 0, detail.size, it) }
        val w = bounds.outWidth; val h = bounds.outHeight
        val rect = Rect(region.left * w / 1000, region.top * h / 1000, region.right * w / 1000, region.bottom * h / 1000)
        if (rect.width() <= 0 || rect.height() <= 0) return null
        val decoder = if (android.os.Build.VERSION.SDK_INT >= 31) BitmapRegionDecoder.newInstance(detail, 0, detail.size)
            else @Suppress("DEPRECATION") BitmapRegionDecoder.newInstance(detail, 0, detail.size, false)
        val part = try { decoder.decodeRegion(rect, null) } finally { decoder.recycle() }
        val f = (1024.0 / maxOf(part.width, part.height)).coerceAtMost(1.0)
        val out = if (f < 1.0) Bitmap.createScaledBitmap(part, (part.width * f).toInt().coerceAtLeast(1), (part.height * f).toInt().coerceAtLeast(1), true) else part
        try { ByteArrayOutputStream(200_000).use { check(out.compress(Bitmap.CompressFormat.JPEG, 85, it)); it.toByteArray() } }
        finally { if (out !== part) out.recycle(); part.recycle() }
    }.getOrNull()
}
