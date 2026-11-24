package com.lingshou.ai

import com.lingshou.ai.core.Observation
import com.lingshou.ai.core.VisionBox

/**
 * 会话页的“实时画面”：只在内存里保存当前运行最近一张发给模型的目标窗口截图、
 * 目标窗口的控件框（文字感知时画线框）和最近一次点击的位置。
 * 不写磁盘、不进报告和导出；任务结束、新任务开始时清空。会话页本身禁止系统截图。
 */
object LiveScreen {
    data class Box(val box: VisionBox, val label: String, val clickable: Boolean)
    data class Mark(val box: VisionBox, val label: String, val atMs: Long)
    data class Snapshot(
        val runToken: Long,
        /** 最近一张发给模型的截图（JPEG，仅内存）；文字感知时为 null。 */
        val jpeg: ByteArray?, val jpegPage: String, val jpegAtMs: Long,
        /** 最近一次观察到的目标窗口控件（0–1000 归一化）；敏感输入框没有文字。 */
        val boxes: List<Box>, val page: String, val packageName: String, val observedAtMs: Long,
        val mark: Mark?
    ) {
        /** 截图仍对应当前页面时才显示截图，否则显示线框，避免把旧画面当成现状。 */
        val showImage: Boolean get() = jpeg != null && jpegPage == page
    }

    const val MAX_BOXES = 80
    private val lock = Any()
    @Volatile private var token = 0L
    @Volatile var snapshot: Snapshot? = null; private set

    fun begin(): Long = synchronized(lock) { token++; snapshot = null; token }
    fun clear() = synchronized(lock) { token++; snapshot = null }

    private fun update(f: (Snapshot) -> Snapshot) = synchronized(lock) {
        val s = snapshot ?: Snapshot(token, null, "", 0, emptyList(), "", "", 0, null)
        snapshot = f(s).copy(runToken = token)
    }

    /** 每轮观察到目标应用时调用；只保存控件框和本来就会给模型的可见文字。 */
    fun observe(o: Observation, now: Long) = update { s ->
        val boxes = o.targets.asSequence().mapNotNull { t ->
            t.box?.let { Box(it, if (t.sensitive || t.editable) "" else t.label.take(24), t.clickable) }
        }.take(MAX_BOXES).toList()
        val samePage = s.page == o.pageId && s.packageName == o.packageName
        s.copy(boxes = boxes, page = o.pageId, packageName = o.packageName, observedAtMs = now,
            mark = s.mark?.takeIf { samePage || now - it.atMs < 3_000 })
    }

    /** 新一张目标窗口截图（已通过新鲜度与目标包检查）。 */
    fun frame(frame: VisionFrame) {
        if (frame.kind != FrameKind.WINDOW || frame.jpeg.isEmpty()) return
        update { it.copy(jpeg = frame.jpeg, jpegPage = frame.pageId, jpegAtMs = frame.capturedElapsedMs) }
    }

    /** 已派发的点击/输入位置，用于在画面上标出。 */
    fun mark(box: VisionBox, label: String, now: Long) = update { it.copy(mark = Mark(box, label.take(24), now)) }
}
