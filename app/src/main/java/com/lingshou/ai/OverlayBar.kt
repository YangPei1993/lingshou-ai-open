package com.lingshou.ai

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.lingshou.ai.core.GamePolicy

/** 采集到的可点击控件，只在内存中交给控制台选择，不落盘。 */
data class CapturedControl(val label: String, val resourceId: String, val risky: Boolean)
object ScreenCapture {
    @Volatile var pending: List<CapturedControl>? = null
    @Volatile var riskyScene: Boolean = false
}

/**
 * 运行中只显示一个悬浮图标（外圈颜色表示状态：绿=运行、黄=暂停/等你确认、红=阻塞），点击展开成控制条，几秒无操作自动收起；
 * 需要你确认（输入、打开新应用、付款类点击）或采集界面时自动展开。
 * 运行中悬浮控制条：显示状态，提供暂停/继续、停止与回到控制台；也承载“采集目标界面”。
 * 使用无障碍悬浮层，不需要额外悬浮窗权限；不接收焦点，不读取除目标包外的界面内容。
 * 视觉坐标点击在派发前会拒绝被其他窗口覆盖的点，悬浮条只会让点击更保守。
 */
class OverlayBar(private val service: AccessibilityService, private val observe: (String) -> com.lingshou.ai.core.Observation?) {
    private val ui = Ui(service)
    private val main = Handler(Looper.getMainLooper())
    private val wm = service.getSystemService(WindowManager::class.java)
    private var root: LinearLayout? = null
    /** 执行中常亮用的 1 像素窗口：不接收触摸，任务结束就移除。不改系统锁屏时间。 */
    private var awake: View? = null
    private lateinit var dot: View
    private lateinit var title: TextView
    private lateinit var sub: TextView
    private lateinit var buttons: LinearLayout
    private lateinit var texts: LinearLayout
    private lateinit var bubble: ImageView
    private var collapsed = true
    private var lastTouch = 0L
    private var statusColor = 0
    private val autoCollapseMs = 8_000L
    private var stopArmedUntil = 0L
    private var shownState = ""
    @Volatile var captureTarget: String? = null; private set
    private companion object { const val TEXT_MAX_DP = 120 }
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT).apply { gravity = Gravity.BOTTOM or Gravity.END; x = ui.dp(8); y = ui.dp(72) }
    private val tick = object : Runnable { override fun run() { runCatching { refresh() }; main.postDelayed(this, 1_000) } }

    // 逐次确认的输入请求：字段说明、要输入的文字、结果回调；30 秒不处理视为拒绝。
    private var ask: Triple<String, String, (Boolean) -> Unit>? = null
    private var askDeadline = 0L
    /** 逐个确认新应用：Agent 想打开一个本次任务尚未允许的应用。 */
    fun askApp(name: String, onResult: (Boolean) -> Unit) = ask("允许打开「${name.take(20)}」？", "Agent 需要用它完成目标", onResult)
    fun askTyping(field: String, text: String, onResult: (Boolean) -> Unit) = ask("允许输入？", "「${text.take(30)}」→ ${field.take(20)}", onResult)
    fun askAction(title: String, detail: String, onResult: (Boolean) -> Unit) = ask(title, detail, onResult)
    private fun ask(field: String, text: String, onResult: (Boolean) -> Unit) {
        main.post {
            ask?.third?.invoke(false)
            ask = Triple(field, text, onResult); askDeadline = System.currentTimeMillis() + 30_000; shownState = ""
            runCatching { refresh() }
        }
    }
    private fun answerAsk(ok: Boolean) { val a = ask ?: return; ask = null; shownState = ""; a.third(ok) }

    fun start() { main.post(tick) }
    fun stop() { main.removeCallbacks(tick); hide(); hideAwake() }
    fun beginCapture(targetPackage: String) { captureTarget = targetPackage; shownState = ""; main.post { runCatching { refresh() } } }
    fun cancelCapture() { captureTarget = null; shownState = ""; main.post { runCatching { refresh() } } }

    private fun foregroundIsSelf(): Boolean {
        val node = service.rootInActiveWindow ?: return false
        return try { node.packageName?.toString() == service.packageName } finally { @Suppress("DEPRECATION") node.recycle() }
    }

    private fun refresh() {
        syncAwake()
        val capture = captureTarget
        val visible = (RunService.active || capture != null || ask != null) && !foregroundIsSelf()
        if (ask != null && (System.currentTimeMillis() > askDeadline || !RunService.active)) answerAsk(false)
        if (!visible) { hide(); return }
        if (root == null) build()
        if (ask != null) renderAsk() else if (capture != null) renderCapture() else renderRun()
        // 展开后一段时间无操作自动收起为图标；等待确认或采集时保持展开。
        if (!collapsed && ask == null && capture == null && System.currentTimeMillis() - lastTouch > autoCollapseMs) { collapsed = true; shownState = "" }
        applyMode()
    }

    /** 收起：只显示圆形图标，外圈为状态色；展开：圆点 + 文字 + 按钮。 */
    private fun applyMode() {
        val compact = collapsed && ask == null && captureTarget == null
        bubble.visibility = if (compact) View.VISIBLE else View.GONE
        dot.visibility = if (compact) View.GONE else View.VISIBLE
        texts.visibility = if (compact) View.GONE else View.VISIBLE
        buttons.visibility = if (compact) View.GONE else View.VISIBLE
        root?.let { r ->
            if (compact) { r.background = ui.rounded(ui.card, 99, ui.dp(3), statusColor); r.setPadding(ui.dp(5), ui.dp(5), ui.dp(5), ui.dp(5)) }
            else { r.background = ui.rounded(ui.card, 18, 1, ui.line); r.setPadding(ui.dp(10), ui.dp(8), ui.dp(8), ui.dp(8)) }
        }
    }
    private fun expand() { collapsed = false; lastTouch = System.currentTimeMillis(); shownState = ""; runCatching { refresh() } }
    private fun collapse() { collapsed = true; shownState = ""; runCatching { refresh() } }

    private fun hide() { root?.let { runCatching { wm.removeView(it) } }; root = null; shownState = "" }

    private val awakeParams = WindowManager.LayoutParams(
        1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
        PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START }
    /** 开关打开且任务在跑时挂上；关掉开关、任务结束或服务停止时卸下。不使用会点亮锁屏的唤醒标记。 */
    private fun syncAwake() {
        val on = RunService.active && AppConfig.keepScreenOnRun(service)
        if (!on) { hideAwake(); return }
        if (awake != null) return
        val pixel = View(service)
        if (runCatching { wm.addView(pixel, awakeParams) }.isSuccess) awake = pixel
    }
    private fun hideAwake() { awake?.let { runCatching { wm.removeView(it) } }; awake = null }

    @SuppressLint("ClickableViewAccessibility")
    private fun build() {
        val box = ui.row().apply {
            background = ui.rounded(ui.card, 18, 1, ui.line); elevation = ui.dp(6).toFloat()
            setPadding(ui.dp(10), ui.dp(8), ui.dp(8), ui.dp(8))
        }
        dot = ui.dot(ui.green, 10)
        texts = ui.column().apply { setPadding(ui.dp(8), 0, ui.dp(6), 0) }
        title = ui.label("", 13f, ui.text, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = ui.dp(TEXT_MAX_DP) }
        sub = ui.label("", 11.5f, ui.muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = ui.dp(TEXT_MAX_DP) }
        texts.addView(title); texts.addView(sub)
        buttons = ui.row()
        bubble = ImageView(service).apply {
            setImageDrawable(runCatching { service.packageManager.getApplicationIcon(service.packageName) }.getOrNull())
            contentDescription = "灵手AI 运行状态，点击展开"
        }
        box.addView(bubble, LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)))
        box.addView(dot); box.addView(texts); box.addView(buttons)
        // 点图标展开；展开后点圆点或文字收起；按住图标或文字可拖动位置。
        dot.setOnClickListener { collapse() }
        fun draggable(v: View, onTap: () -> Unit) {
            var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
            v.setOnTouchListener { _, e ->
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = params.x; startY = params.y; true }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = (startX - (e.rawX - downX)).toInt().coerceAtLeast(0)
                        params.y = (startY - (e.rawY - downY)).toInt().coerceAtLeast(0) // 底部对齐，向上拖动 y 增大
                        root?.let { runCatching { wm.updateViewLayout(it, params) } }; true
                    }
                    MotionEvent.ACTION_UP -> { if (Math.abs(e.rawX - downX) < ui.dp(6) && Math.abs(e.rawY - downY) < ui.dp(6)) onTap(); true }
                    else -> false
                }
            }
        }
        draggable(bubble) { expand() }
        draggable(texts) { collapse() }
        wm.addView(box, params)
        root = box
    }

    private fun small(text: String, style: Ui.Style, action: () -> Unit) = ui.button(text, style) { lastTouch = System.currentTimeMillis(); runCatching(action); refresh() }.apply {
        textSize = 12.5f; minHeight = 0; minWidth = 0; setPadding(ui.dp(9), ui.dp(7), ui.dp(9), ui.dp(7))
        maxLines = 1
    }
    private fun setButtons(state: String, vararg views: TextView) {
        if (state == shownState) return
        shownState = state
        buttons.removeAllViews()
        if (collapsed && ask == null && captureTarget == null) return
        views.forEachIndexed { i, v -> buttons.addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(if (i == 0) 2 else 6) }) }
    }

    /** 运行控制回到会话页；界面采集回到设置页（采集结果在那里选择）。 */
    private fun openConsole(settings: Boolean = false) {
        service.startActivity(Intent(service, if (settings) TestToolsActivity::class.java else ChatActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }

    private fun renderRun() {
        val live = RunService.live
        val paused = live?.paused == true
        val stopArmed = System.currentTimeMillis() < stopArmedUntil
        val color = when { live == null -> ui.muted; paused -> ui.amber; live.mode.contains("BLOCKED") -> ui.red; else -> ui.green }
        dot.background = ui.rounded(color, 99); statusColor = color
        val blocked = live != null && !paused && live.mode.contains("BLOCKED")
        // 阻塞时把原因放在标题，避免被截断后只看到“规则已阻塞”。
        title.text = when { live == null -> "正在启动…"; paused -> "已暂停"; blocked -> StatusLabels.reason(live.reason).ifEmpty { StatusLabels.mode(live.mode) }
            else -> StatusLabels.mode(live.mode) }
        title.maxLines = if (blocked) 2 else 1
        sub.text = if (live == null) "" else (if (blocked) "已阻塞 · " else "") + "剩余 ${StatusLabels.duration(live.remainingMs)} · 输入 ${live.attempts}" +
            StatusLabels.reason(live.reason).takeIf { it.isNotEmpty() && !paused && !blocked }?.let { " · $it" }.orEmpty()
        title.visibility = View.VISIBLE
        sub.maxWidth = ui.dp(TEXT_MAX_DP)
        // 阻塞（如等待超时、重试用尽）需要人工继续：重试即暂停后立刻继续，重置本轮规则状态。
        val pause = if (blocked) small("重试", Ui.Style.PRIMARY) { RunService.instance?.let { it.pauseForUser(); it.continueForUser() } }
            else if (paused) small("继续", Ui.Style.PRIMARY) { RunService.instance?.continueForUser() }
            else small("暂停", Ui.Style.SECONDARY) { RunService.instance?.pauseForUser() }
        val stop = small(if (stopArmed) "确认" else "停止", Ui.Style.DANGER) {
            if (System.currentTimeMillis() < stopArmedUntil) {
                stopArmedUntil = 0
                service.startService(Intent(service, RunService::class.java).setAction(RunService.STOP))
            } else { stopArmedUntil = System.currentTimeMillis() + 3_000; main.postDelayed({ shownState = ""; runCatching { refresh() } }, 3_100) }
        }
        val console = small("控制台", Ui.Style.GHOST) { openConsole() }
        setButtons("run:$paused:$blocked:$stopArmed:$collapsed", pause, stop, console)
    }

    private fun renderAsk() {
        val a = ask ?: return
        dot.background = ui.rounded(ui.amber, 99); statusColor = ui.amber
        title.visibility = View.VISIBLE
        title.text = a.first; title.maxLines = 2
        sub.text = a.second
        val allow = small("允许", Ui.Style.PRIMARY) { answerAsk(true) }
        val deny = small("拒绝", Ui.Style.DANGER) { answerAsk(false) }
        setButtons("ask:${a.second.hashCode()}", allow, deny)
    }

    private fun renderCapture() {
        val target = captureTarget ?: return
        dot.background = ui.rounded(ui.primary, 99); statusColor = ui.primary
        title.visibility = View.VISIBLE
        title.text = "采集按钮文字"
        if (sub.tag != "error") sub.text = "切到要处理的页面后点采集"
        val grab = small("采集", Ui.Style.PRIMARY) {
            val o = observe(target)
            if (o == null || o.packageName != target) { sub.text = "当前不是目标应用"; sub.tag = "error"; return@small }
            sub.tag = null
            ScreenCapture.riskyScene = GamePolicy.scene(o) != GamePolicy.Scene.NORMAL
            ScreenCapture.pending = o.targets.filter { it.clickable && it.enabled && !it.sensitive && (it.label.isNotBlank() || it.resourceId.isNotBlank()) }
                .distinctBy { it.label to it.resourceId }.take(80)
                .map { CapturedControl(it.label, it.resourceId, it.label.isNotBlank() && GamePolicy.dangerous(it.label)) }
            captureTarget = null
            openConsole(settings = true)
        }
        val cancel = small("取消", Ui.Style.GHOST) { captureTarget = null; openConsole(settings = true) }
        setButtons("capture:$collapsed", grab, cancel)
    }
}
