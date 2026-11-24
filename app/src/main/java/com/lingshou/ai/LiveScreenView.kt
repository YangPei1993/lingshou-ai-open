package com.lingshou.ai

import android.graphics.BitmapFactory
import android.graphics.Paint
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.lingshou.ai.core.VisionBox

/**
 * 运行卡片里的“实时画面”：显示 Agent 最近看到的目标应用画面，并标出刚点击的位置。
 * 图像感知时是发给模型的同一张截图（只在内存里解码）；文字感知时按控件位置画示意线框。
 */
@Composable
fun LiveScreenView(snapshot: LiveScreen.Snapshot?, modifier: Modifier = Modifier, virtualPreview: android.graphics.Bitmap? = null) {
    val scheme = MaterialTheme.colorScheme
    val now = SystemClock.elapsedRealtime()
    if (virtualPreview != null) { VirtualView(virtualPreview, snapshot?.mark, modifier); return }
    if (snapshot == null || snapshot.observedAtMs == 0L) {
        Text("实时画面：等待目标应用出现…", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = modifier)
        return
    }
    val image: ImageBitmap? = remember(snapshot.jpegAtMs, snapshot.runToken) {
        snapshot.jpeg?.let { bytes -> runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull() }
    }
    val showImage = snapshot.showImage && image != null
    val ratio = if (showImage) image!!.width.toFloat() / image.height.coerceAtLeast(1) else 9f / 19.5f
    val markColor = scheme.error
    val boxColor = scheme.primary
    val labelColor = scheme.onSurfaceVariant.toArgb()
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth(0.62f).aspectRatio(ratio).clip(RoundedCornerShape(14.dp))
            .background(scheme.surfaceContainerHighest).border(1.dp, scheme.outlineVariant, RoundedCornerShape(14.dp))) {
            if (showImage) Image(image!!, contentDescription = "目标应用当前画面", contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
            Canvas(Modifier.fillMaxSize()) {
                fun rect(b: VisionBox) = Offset(size.width * b.left / 1000f, size.height * b.top / 1000f) to
                    Size(size.width * (b.right - b.left) / 1000f, size.height * (b.bottom - b.top) / 1000f)
                if (!showImage) {
                    val paint = Paint().apply { color = labelColor; textSize = 9.dp.toPx(); isAntiAlias = true }
                    snapshot.boxes.forEach { b ->
                        val (o, s) = rect(b.box)
                        drawRect(boxColor.copy(alpha = if (b.clickable) .55f else .2f), o, s, style = Stroke(1.dp.toPx()))
                        if (b.label.isNotBlank() && s.height >= 8.dp.toPx()) drawIntoCanvas { c ->
                            val text = b.label.take(((s.width / paint.textSize) * 1.6f).toInt().coerceAtLeast(1))
                            c.nativeCanvas.drawText(text, o.x + 2.dp.toPx(), o.y + minOf(s.height - 2.dp.toPx(), paint.textSize + 1.dp.toPx()), paint)
                        }
                    }
                }
                snapshot.mark?.let { m ->
                    val (o, s) = rect(m.box)
                    drawRect(markColor, o, s, style = Stroke(2.dp.toPx()))
                    val center = Offset(o.x + s.width / 2, o.y + s.height / 2)
                    drawCircle(markColor.copy(alpha = .35f), 14.dp.toPx(), center)
                    drawCircle(markColor, 14.dp.toPx(), center, style = Stroke(2.dp.toPx()))
                }
            }
        }
        val age = ((now - if (showImage) snapshot.jpegAtMs else snapshot.observedAtMs) / 1000).coerceAtLeast(0)
        val source = if (showImage) "截图" else if (snapshot.jpeg != null) "示意（截图已过期，页面已变化）" else "示意（文字感知，按控件位置绘制）"
        val mark = snapshot.mark?.let { " · 刚点击" + it.label.takeIf { l -> l.isNotBlank() }?.let { l -> "「$l」" }.orEmpty() }.orEmpty()
        Text("$source · ${age} 秒前$mark", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp))
    }
}

/** 后台虚拟屏：整块虚拟显示器的实时预览（约每 0.3 秒一帧，仅内存），叠加最近一次点击位置。 */
@Composable
private fun VirtualView(preview: android.graphics.Bitmap, mark: LiveScreen.Mark?, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val image = remember(preview) { preview.asImageBitmap() }
    val markColor = scheme.error
    val showMark = mark?.takeIf { SystemClock.elapsedRealtime() - it.atMs < 4_000 }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth(0.62f).aspectRatio(image.width.toFloat() / image.height.coerceAtLeast(1)).clip(RoundedCornerShape(14.dp))
            .background(scheme.surfaceContainerHighest).border(1.dp, scheme.outlineVariant, RoundedCornerShape(14.dp))) {
            Image(image, contentDescription = "虚拟屏实时画面", contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
            if (showMark != null) Canvas(Modifier.fillMaxSize()) {
                val b = showMark.box
                val center = Offset(size.width * (b.left + b.right) / 2000f, size.height * (b.top + b.bottom) / 2000f)
                drawCircle(markColor.copy(alpha = .35f), 14.dp.toPx(), center)
                drawCircle(markColor, 14.dp.toPx(), center, style = Stroke(2.dp.toPx()))
            }
        }
        Text("虚拟屏 · 实时" + (showMark?.label?.takeIf { it.isNotBlank() }?.let { " · 刚点击「$it」" } ?: ""),
            style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
    }
}
