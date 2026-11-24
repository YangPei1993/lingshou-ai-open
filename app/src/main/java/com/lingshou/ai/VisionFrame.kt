package com.lingshou.ai

import com.lingshou.ai.core.*
import java.util.concurrent.Executor

enum class FrameKind { UI_TREE, WINDOW }
data class FrameBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    fun valid() = left >= 0 && top >= 0 && right in 1..20_000 && bottom in 1..20_000 && width > 0 && height > 0
    fun contains(x: Float, y: Float) = x >= left && x < right && y >= top && y < bottom
}

interface VisionCapture {
    val windowCaptureSupported: Boolean get() = true
    /** 最近一次截图失败的原因码（只含码值）；空表示未知。 */
    val captureFailure: String get() = ""
    fun captureVision(config: RunConfig, observed: Observation, executor: Executor, callback: (VisionFrame?) -> Unit)
}

/** JPEG stays only in RAM; neither model request nor response is written to disk. */
data class VisionFrame(
    val jpeg: ByteArray, val perceptualHash: Long, val width: Int, val height: Int,
    val pageId: String, val contentId: String, val capturedElapsedMs: Long,
    val kind: FrameKind = FrameKind.WINDOW, val packageName: String = "", val windowId: Int = -1,
    val bounds: FrameBounds = FrameBounds(0, 0, width, height),
    /** 本机文字识别结果（窗口坐标 0..1000），只在内存中。 */
    val ocr: List<ScreenText> = emptyList(),
    /** 原分辨率 JPEG（仅开启坐标点击时保留），用于放大二次定位裁图；只在内存中。 */
    val detail: ByteArray? = null,
    /** 整块当前显示器截图；targetBounds 仍独立约束可操作的目标窗口。 */
    val fullDisplay: Boolean = false,
    val targetBounds: FrameBounds = bounds,
    val keyboardRegions: List<FrameBounds> = emptyList(),
    /** 仅应用规划轮：没有当前应用 UI 或截图，不能据此执行界面动作。 */
    val applicationCandidate: ApplicationCandidate? = null
)
data class VisionEvaluation(val frame: VisionFrame, val hint: VisionHint, val receivedElapsedMs: Long, val epoch: Long = 0)
fun visualHashDistance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

object FrameChecks {
    /** 系统截图时间使用 uptime；保留实际年龄后换算成会话 elapsedRealtime。 */
    fun captureElapsed(timestampUptime: Long, uptimeNow: Long, elapsedNow: Long, maxAge: Long): Long? {
        if (timestampUptime < 0 || timestampUptime > uptimeNow) return null
        val age = uptimeNow - timestampUptime
        return (elapsedNow - age).takeIf { age <= maxAge && it >= 0 }
    }
    fun fresh(frame: VisionFrame, now: Long, config: RunConfig): Boolean {
        return shape(frame, config) && now >= frame.capturedElapsedMs &&
            now - frame.capturedElapsedMs <= config.captureMaxAgeMs
    }
    private fun shape(frame: VisionFrame, config: RunConfig): Boolean {
        if (frame.packageName != config.targetPackage || frame.capturedElapsedMs < 0) return false
        return when (frame.kind) {
            FrameKind.UI_TREE -> frame.jpeg.isEmpty() && frame.width == 0 && frame.height == 0
            FrameKind.WINDOW -> windowShape(frame) && frame.jpeg.size in 100..1_000_000
        }
    }
    /** 推理可耗时较长；响应有效期从接收计时，原始观察仍受总推理预算约束。 */
    fun decisionUsable(decision: VisionEvaluation, now: Long, config: RunConfig): Boolean =
        shape(decision.frame, config) && DecisionTiming.usable(config, decision.frame.capturedElapsedMs, decision.receivedElapsedMs, now)

    /** 所有图像来源输入都必须用响应之后新采集的目标窗口证明重新验证。 */
    fun revalidated(decision: VisionEvaluation, latest: VisionFrame, now: Long, config: RunConfig): Boolean =
        decisionUsable(decision, now, config) && fresh(latest, now, config) &&
            latest.capturedElapsedMs >= decision.receivedElapsedMs && sameWindow(decision.frame, latest) &&
            latest.pageId == decision.frame.pageId && latest.contentId == decision.frame.contentId &&
            visualHashDistance(latest.perceptualHash, decision.frame.perceptualHash) <= config.visionPixelDiffBits
    private fun windowShape(frame: VisionFrame) = frame.kind == FrameKind.WINDOW && frame.windowId >= 0 &&
        frame.bounds.valid() && frame.width == frame.bounds.width && frame.height == frame.bounds.height &&
        frame.targetBounds.valid() && frame.targetBounds.left >= frame.bounds.left && frame.targetBounds.top >= frame.bounds.top &&
        frame.targetBounds.right <= frame.bounds.right && frame.targetBounds.bottom <= frame.bounds.bottom
    fun sameWindow(a: VisionFrame, b: VisionFrame): Boolean = windowShape(a) && windowShape(b) &&
        a.packageName == b.packageName && a.windowId == b.windowId && a.bounds == b.bounds && a.targetBounds == b.targetBounds && a.fullDisplay == b.fullDisplay &&
        a.width == b.width && a.height == b.height
    fun point(frame: VisionFrame, box: VisionBox): Pair<Float, Float>? {
        if (!windowShape(frame) || !box.isSafe()) return null
        val x = frame.bounds.left + frame.bounds.width * (box.centerX / 1000f)
        val y = frame.bounds.top + frame.bounds.height * (box.centerY / 1000f)
        return (x to y).takeIf { frame.bounds.contains(x, y) && frame.targetBounds.contains(x, y) }
    }
    fun pointHasBlockedLabel(frame: VisionFrame, box: VisionBox, observed: Observation, config: RunConfig): Boolean {
        val centerX = box.centerX
        val centerY = box.centerY
        val localText = TapGrounding.textAt(centerX, centerY, frame.ocr)?.text
        if (localText != null && !GamePolicy.canExplore(Target("ocr", "", localText), config)) return true
        return observed.targets.any { target ->
            target.enabled && (target.clickable || target.sensitive) &&
                (target.sensitive || GamePolicy.irreversible(target.label) || GamePolicy.incentiveAd(target.label)) &&
                target.box?.let { imageBox(it, observed.pixelBounds, frame) }?.let {
                    centerX in it.left until it.right && centerY in it.top until it.bottom
                } == true
        }
    }
    /** 控件树坐标换到截图坐标；分屏、弹窗和全屏截图共用同一变换。 */
    fun imageBox(box: VisionBox, source: PixelBounds?, frame: VisionFrame): VisionBox {
        if (!frame.fullDisplay) return box
        val b = source ?: PixelBounds(frame.targetBounds.left, frame.targetBounds.top, frame.targetBounds.right, frame.targetBounds.bottom)
        fun nx(x: Int) = ((b.left - frame.bounds.left) * 1000L + (b.right - b.left) * x.toLong()).div(frame.bounds.width).toInt().coerceIn(0, 1000)
        fun ny(y: Int) = ((b.top - frame.bounds.top) * 1000L + (b.bottom - b.top) * y.toLong()).div(frame.bounds.height).toInt().coerceIn(0, 1000)
        return VisionBox(nx(box.left), ny(box.top), nx(box.right), ny(box.bottom))
    }
}
