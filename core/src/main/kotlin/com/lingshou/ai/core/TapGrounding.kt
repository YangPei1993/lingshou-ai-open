package com.lingshou.ai.core

/** 本机文字识别（OCR）得到的一段文字及其在目标窗口内的位置（0..1000）。只在内存中。 */
data class ScreenText(val text: String, val box: VisionBox)

/**
 * 坐标点击的定位校正（平台无关）：
 * - 文字吸附：模型说要点的文字若能在本机识别出的文字里找到，就改点那段文字的中心，不用模型估的坐标；
 * - 点处文字：最终点击位置上实际写着的文字（若有）作为按钮标签参与白名单与底线检查，模型说错标签也拦得住；
 * - 放大二次定位：没有文字可吸附时，裁出模型第一次给的点附近的一块原图让模型再找一次，换算回窗口坐标。
 * 这些只让“点哪里”更准，不放宽任何门禁。
 */
object TapGrounding {
    const val TAP_HALF = 10
    /** 放大区域在窗口里的宽、高（0..1000）。 */
    const val CROP_W = 340
    const val CROP_H = 200

    private fun loose(value: String): String = normalized(value).replace(Regex("[\\s\\p{P}\\p{S}]+"), "")
    private fun dist2(a: VisionBox, x: Int, y: Int): Long { val dx = (a.centerX - x).toLong(); val dy = (a.centerY - y).toLong(); return dx * dx + dy * dy }

    /** 找出与标签对应的文字：先完全相同，再互相包含（双方至少两个字）；有参考点时取最近的，没有时必须唯一。 */
    fun snap(label: String, x: Int?, y: Int?, texts: List<ScreenText>): ScreenText? {
        val want = loose(label)
        if (want.isEmpty()) return null
        val exact = texts.filter { loose(it.text) == want }
        val pool = exact.ifEmpty {
            texts.filter { t -> val have = loose(t.text); minOf(have.length, want.length) >= 2 && (have.contains(want) || want.contains(have)) }
        }
        if (pool.isEmpty()) return null
        if (x == null || y == null) return pool.singleOrNull()
        return pool.minByOrNull { dist2(it.box, x, y) }
    }

    /** 点所在的文字（框略放宽 1%，便于命中细字）。 */
    fun textAt(x: Int, y: Int, texts: List<ScreenText>): ScreenText? = texts.filter { t ->
        x in (t.box.left - 10)..(t.box.right + 10) && y in (t.box.top - 10)..(t.box.bottom + 10)
    }.minByOrNull { (it.box.right - it.box.left).toLong() * (it.box.bottom - it.box.top) }

    fun tapBox(x: Int, y: Int): VisionBox = VisionBox(x - TAP_HALF, y - TAP_HALF, x + TAP_HALF, y + TAP_HALF)

    /** 以 (x, y) 为中心、贴在窗口内的放大区域。 */
    fun cropRegion(x: Int, y: Int): VisionBox {
        val l = (x - CROP_W / 2).coerceIn(0, 1000 - CROP_W)
        val t = (y - CROP_H / 2).coerceIn(0, 1000 - CROP_H)
        return VisionBox(l, t, l + CROP_W, t + CROP_H)
    }

    /** 放大图里的点（0..1000）换算回窗口坐标。 */
    fun fromCrop(region: VisionBox, cx: Int, cy: Int): Pair<Int, Int> {
        require(cx in 0..1000 && cy in 0..1000)
        return (region.left + (region.right - region.left) * cx / 1000) to (region.top + (region.bottom - region.top) * cy / 1000)
    }

    /** 给模型的文字列表（含位置），按从上到下、从左到右排序。 */
    fun forModel(texts: List<ScreenText>, max: Int = 60): List<ScreenText> =
        texts.filter { it.text.isNotBlank() }.sortedWith(compareBy({ it.box.top / 20 }, { it.box.left })).take(max)
}
