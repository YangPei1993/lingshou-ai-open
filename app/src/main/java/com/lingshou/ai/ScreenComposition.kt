package com.lingshou.ai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect

/** 整屏图仅在内存组合：保留目标应用、键盘与本应用控制条，其余窗口遮蔽。 */
internal object ScreenComposition {
    enum class Kind { APP, KEYBOARD, CONTROL, PRIVATE }
    data class Surface(val id: Int, val layer: Int, val kind: Kind, val regions: List<FrameBounds>)

    fun compose(source: Bitmap, display: FrameBounds, surfaces: List<Surface>): Bitmap {
        require(display.valid())
        val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out); canvas.drawColor(Color.BLACK)
        val black = Paint().apply { color = Color.BLACK }
        fun rect(b: FrameBounds): Rect = Rect(
            ((b.left - display.left) * source.width.toLong() / display.width).toInt().coerceIn(0, source.width),
            ((b.top - display.top) * source.height.toLong() / display.height).toInt().coerceIn(0, source.height),
            ((b.right - display.left) * source.width.toLong() / display.width).toInt().coerceIn(0, source.width),
            ((b.bottom - display.top) * source.height.toLong() / display.height).toInt().coerceIn(0, source.height))
        for (surface in surfaces.filter { it.kind != Kind.PRIVATE }.sortedBy { it.layer })
            for (b in surface.regions) rect(b).takeUnless { it.isEmpty }?.let { canvas.drawBitmap(source, it, it, null) }
        // 不允许的窗口最后遮蔽；即使窗口层级或区域不可靠，也不会放出其他应用内容。
        for (surface in surfaces.filter { it.kind == Kind.PRIVATE })
            for (b in surface.regions) canvas.drawRect(rect(b), black)
        return out
    }
}
