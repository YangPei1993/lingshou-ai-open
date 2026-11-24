package com.lingshou.ai

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Path
import android.accessibilityservice.GestureDescription
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import java.io.ByteArrayOutputStream
import android.graphics.Rect
import android.graphics.Region
import android.graphics.RegionIterator
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.lingshou.ai.core.*
import com.lingshou.ai.core.Target
import java.util.concurrent.Executor

/** Only the Android adapter. Scheduling lives in RunService, never in accessibility events. */
class ExplorerService : AccessibilityService(), VisionCapture {
    override val windowCaptureSupported: Boolean get() = Build.VERSION.SDK_INT >= 34 || virtual() >= 0
    /** 后台虚拟屏启用时返回其 displayId：读取、截图、点击、返回都只针对这块显示器。 */
    private fun virtual(): Int = if (Build.VERSION.SDK_INT >= 30) VirtualScreen.displayId else -1
    /** 虚拟屏上的窗口（调用方负责回收）；未启用时为 null。 */
    private fun virtualWindows(): List<AccessibilityWindowInfo>? {
        val id = virtual()
        return if (id < 0 || Build.VERSION.SDK_INT < 30) null else windowsOnAllDisplays.get(id).orEmpty()
    }
    /** 与 rootInActiveWindow 同义：前台用活动窗口；虚拟屏取其上有焦点/活动的最上层窗口。 */
    @Suppress("DEPRECATION")
    private fun activeRoot(): AccessibilityNodeInfo? {
        val list = virtualWindows() ?: return rootInActiveWindow
        return try {
            val c = list.filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            (c.firstOrNull { it.isFocused } ?: c.firstOrNull { it.isActive } ?: c.firstOrNull())?.root
        } finally { list.forEach { it.recycle() } }
    }
    companion object {
        @Volatile var instance: ExplorerService? = null; private set
        // 每轮读取的控件树上限：聊天、社交类应用常超过旧的 400 节点；仍有界，避免卡住会话线程。
        const val MAX_NODES = 1500
        const val MAX_DEPTH = 40
    }
    var overlay: OverlayBar? = null; private set
    override fun onServiceConnected() {
        super.onServiceConnected(); instance = this
        overlay = OverlayBar(this) { observe(it) }.also { runCatching { it.start() } }
        // 从本应用跳去开启时，开好后自动回到会话页。
        if (Readiness.consumeReturn(this)) android.os.Handler(mainLooper).postDelayed({
            runCatching { startActivity(Intent(this, ChatActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)) }
        }, 700)
        // 定时任务：开机/更新后无障碍服务重新连上时补排闹钟；解锁手机时处理正在等待的任务。
        runCatching { ScheduleRunner.fire(applicationContext) }
        runCatching { registerReceiver(unlock, android.content.IntentFilter(Intent.ACTION_USER_PRESENT)) }
    }
    private val unlock = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: Intent?) {
            // 解锁后稍等，让桌面或上一个应用先显示出来。
            android.os.Handler(mainLooper).postDelayed({ runCatching { ScheduleRunner.fire(applicationContext) } }, 1500)
        }
    }
    data class PermissionWindow(val pkg: String, val activity: String, val windowId: Int)
    @Volatile private var permissionWindow: PermissionWindow? = null
    @Volatile internal var lastWindowState: PermissionWindow? = null; private set
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 只缓存系统提供的包名、活动名和窗口 ID，不在事件回调里读取界面文字或执行动作。
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString().orEmpty()
        val activity = event.className?.toString().orEmpty()
        lastWindowState = PermissionWindow(pkg, activity, event.windowId)
        val previous = permissionWindow
        permissionWindow = when {
            PermissionPrompts.recognized(pkg, activity) -> PermissionWindow(pkg, activity, event.windowId)
            previous?.pkg == pkg && !(previous.windowId == event.windowId && activity.startsWith("android.")) -> null
            else -> previous // 控制条等其他窗口的事件不能抹掉权限页证明；使用时仍核对活动窗口 ID。
        }
    }
    private fun systemController(pkg: String): Boolean = runCatching {
        val flags = packageManager.getApplicationInfo(pkg, 0).flags
        flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
    }.getOrDefault(false)
    /** 尚未授权前只核对窗口元数据；文字读取必须等引擎建立临时精确范围之后。 */
    fun detectPermissionPrompt(config: RunConfig): PermissionWindow? {
        if (!config.fullAccess || !config.agentMode) return null
        if (config.withoutPermissionPrompt().targetPackage == packageName) return null
        val proof = permissionWindow ?: return null
        if (!systemController(proof.pkg)) return null
        val root = activeRoot() ?: return null
        return try { proof.takeIf { root.packageName?.toString() == it.pkg && root.windowId == it.windowId } }
        finally { root.recycle() }
    }
    private fun permissionScopeValid(config: RunConfig): Boolean =
        !PermissionPrompts.controller(config.targetPackage) || config.permissionPrompt?.let { scope ->
            detectPermissionPrompt(config)?.let { it.pkg == config.targetPackage && it.activity == scope.activity } == true
        } == true
    fun normalPermissionResultApp(pkg: String): Boolean = runCatching {
        pkg != packageName && pkg != "com.android.settings" && !AppMatcher.blocked(pkg) && !systemController(pkg) &&
            packageManager.getLaunchIntentForPackage(pkg) != null
    }.getOrDefault(false)
    /** 仅包元数据：未规划应用的界面文字与截图仍不可读。 */
    fun applicationPlanningCandidate(pkg: String): ApplicationCandidate? = if (!normalPermissionResultApp(pkg)) null else runCatching {
        ApplicationCandidate(pkg, packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString().take(160))
    }.getOrNull()
    override fun onInterrupt() { RunService.instance?.pauseForUser() }
    override fun onDestroy() { instance = null; overlay?.stop(); overlay = null; runCatching { unregisterReceiver(unlock) }; super.onDestroy() }

    /** ownLabel 是节点自身文字；target.label 在自身无文字时取子节点文字，用于让模型识别如聊天行这类容器。 */
    private data class NodeRef(val node: AccessibilityNodeInfo, val target: Target, val ownLabel: String)
    private class Frame(val observation: Observation, val refs: List<NodeRef>, val owned: List<AccessibilityNodeInfo>) : AutoCloseable {
        @Suppress("DEPRECATION") override fun close() { owned.asReversed().forEach { it.recycle() } }
    }
    /** 键盘开合是界面变化，但不读取输入法的任何文字。 */
    @Suppress("DEPRECATION")
    private fun keyboardSignature(): String {
        val list = virtualWindows() ?: windows
        return try { list.filter { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }.joinToString(";") {
            val rect = Rect().also { r -> it.getBoundsInScreen(r) }
            "${it.id}:${rect.left},${rect.top},${rect.right},${rect.bottom}"
        } } catch (_: Exception) { "UNKNOWN" }
        finally { list.forEach { it.recycle() } }
    }
    private fun capture(targetPackage: String, config: RunConfig? = null): Frame? {
        val root = activeRoot() ?: return null
        val owned = mutableListOf<AccessibilityNodeInfo>()
        val refs = mutableListOf<NodeRef>()
        val labels = mutableListOf<String>()
        val structure = mutableListOf<String>()
        val layout = linkedSetOf<String>()
        val content = mutableListOf<String>()
        val pkg = root.packageName?.toString().orEmpty()
        var hasSensitiveInput = false
        var complete = true
        if (pkg == targetPackage && PermissionPrompts.controller(pkg) && (config == null || !permissionScopeValid(config))) {
            root.recycle(); return null
        }
        if (pkg != targetPackage) {
            owned.add(root) // Do not harvest UI text from unrelated applications.
            return Frame(Observation(pkg, digest(pkg), digest(pkg), emptyList(), emptyList()), emptyList(), owned)
        }
        // 返回子树中最多 3 段可见文字，供自身无文字的可点击容器作标签。敏感输入的文字不会被收集。
        val rootRect = Rect().also { root.getBoundsInScreen(it) }
        fun norm(r: Rect): VisionBox? {
            if (rootRect.width() <= 0 || rootRect.height() <= 0) return null
            fun nx(x: Int) = ((x - rootRect.left) * 1000L / rootRect.width()).toInt().coerceIn(0, 1000)
            fun ny(y: Int) = ((y - rootRect.top) * 1000L / rootRect.height()).toInt().coerceIn(0, 1000)
            return VisionBox(nx(r.left), ny(r.top), nx(r.right), ny(r.bottom))
        }
        fun walk(node: AccessibilityNodeInfo, path: String, depth: Int): List<String> {
            owned.add(node)
            if (depth > MAX_DEPTH || owned.size > MAX_NODES) { complete = false; return emptyList() }
            val sensitive = node.isPassword || node.isEditable
            if (node.isVisibleToUser && sensitive) hasSensitiveInput = true
            val label = if (sensitive) "" else (node.text?.toString()?.takeIf { it.isNotBlank() }
                ?: node.contentDescription?.toString().orEmpty()).trim().take(160)
            val id = node.viewIdResourceName.orEmpty()
            val rect = Rect().also { node.getBoundsInScreen(it) }
            if (node.isVisibleToUser) {
                if (label.isNotBlank()) labels.add(label)
                structure.add("${node.className}:$id:${stableLabel(label)}:${node.isClickable}:${node.isScrollable}")
                layout.add("${node.className}:$id")
                content.add("$id:$label:${node.isEnabled}:${node.isChecked}:${node.isSelected}")
            }
            val texts = mutableListOf<String>()
            if (node.isVisibleToUser && label.isNotBlank()) texts.add(label)
            for (i in 0 until node.childCount) {
                if (owned.size >= MAX_NODES) { complete = false; break }
                val child = node.getChild(i)
                if (child == null) complete = false else walk(child, "$path/$i", depth + 1).forEach { if (texts.size < 3) texts.add(it) }
            }
            if (node.isVisibleToUser && (node.isClickable || node.isScrollable || node.isEditable) && !rect.isEmpty) {
                val shown = if (label.isNotBlank() || sensitive) label else texts.joinToString(" · ").take(160)
                val key = digest("$path:$id:${stableLabel(shown)}:${node.className}")
                // 输入框只取提示文字（hint），从不读取框内已有内容；密码框不标为可输入。
                val editable = node.isEditable && !node.isPassword
                val hint = if (editable) node.hintText?.toString().orEmpty().trim().take(80) else ""
                refs.add(NodeRef(node, Target(key, id, shown, node.isClickable, node.isScrollable, node.isEnabled, sensitive,
                    norm(rect), node.isSelected, node.isChecked, editable, hint), label))
            }
            return texts
        }
        try {
            walk(root, "r", 0)
            // 临时权限范围也不能用于给助手自身增加权限；名称只取本机可信包信息。
            if (config?.permissionPrompt != null) {
                val ownName = normalized(packageManager.getApplicationLabel(applicationInfo).toString())
                if (labels.any { normalized(it).contains(packageName) || ownName.length >= 2 && normalized(it).contains(ownName) }) {
                    owned.asReversed().forEach { it.recycle() }; return null
                }
            }
            return Frame(Observation(pkg, digest(structure.joinToString("|")), digest(content.joinToString("|") + ";keyboard=" + keyboardSignature()), labels, refs.map { it.target }, hasSensitiveInput, complete,
                digest(layout.sorted().joinToString("|")), PixelBounds(rootRect.left, rootRect.top, rootRect.right, rootRect.bottom)), refs, owned)
        } catch (e: Exception) {
            @Suppress("DEPRECATION") owned.asReversed().forEach { it.recycle() }
            throw e
        }
    }
    fun observe(targetPackage: String): Observation? = capture(targetPackage)?.use { it.observation }
    fun observe(config: RunConfig): Observation? = capture(config.targetPackage, config)?.use { it.observation }
    fun launchTarget(targetPackage: String): Boolean {
        if (AppMatcher.blocked(targetPackage)) return false
        if (virtual() >= 0) return targetPackage != packageName && VirtualScreen.launch(this, targetPackage)
        val launch = packageManager.getLaunchIntentForPackage(targetPackage) ?: return false
        return try { startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (_: Exception) { false }
    }
    fun execute(action: Action, config: RunConfig, mayAct: () -> Boolean): Boolean {
        if (!mayAct()) return false
        if (config.permissionPrompt != null && action.kind in setOf(ActionKind.TYPE, ActionKind.OPEN_APP, ActionKind.RELAUNCH)) return false
        if (action.kind == ActionKind.OPEN_APP) {
            // 只打开用户为本次任务选择的其他应用；前台必须仍是当前应用，避免在别处误触发。
            if (action.purpose != "rule" || action.text !in config.extraPackages || action.text == packageName) return false
            if (observe(config)?.packageName != config.targetPackage) return false
            return mayAct() && launchTarget(action.text)
        }
        if (action.kind == ActionKind.RELAUNCH) {
            if (observe(config)?.packageName == packageName) return false
            return mayAct() && launchTarget(config.targetPackage)
        }
        return capture(config.targetPackage, config)?.use { frame ->
            if (!GamePolicy.permits(action, frame.observation, config, atDispatch = true) || !mayAct()) return@use false
            if (action.kind == ActionKind.BACK) return@use if (virtual() >= 0) VirtualScreen.back() else performGlobalAction(GLOBAL_ACTION_BACK)
            val ref = frame.refs.firstOrNull { it.target.key == action.targetKey } ?: return@use false
            if (!ref.node.refresh() || !ref.node.isEnabled || !ref.node.isVisibleToUser || !mayAct()) return@use false
            if (action.kind == ActionKind.TYPE) {
                // 输入：只对非密码输入框；按当前节点重新核对权限与输入框类型，不读取框内已有内容。
                val now = ref.target.copy(editable = ref.node.isEditable && !ref.node.isPassword,
                    hint = ref.node.hintText?.toString().orEmpty().trim().take(80))
                if (ref.node.isPassword || !ref.node.isEditable || ref.node.packageName?.toString() != config.targetPackage ||
                    ref.node.viewIdResourceName.orEmpty() != ref.target.resourceId ||
                    TypingPolicy.check(config, now, action.text).let { it == TypingPolicy.Verdict.DENY || it == TypingPolicy.Verdict.ASK && !action.confirmed } ||
                    !mayAct()) return@use false
                val args = android.os.Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, action.text) }
                if (!ref.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return@use false
                // 只在搜索框按提交键；其他输入框（如聊天）不回车，避免发送。
                if (action.submit && TypingPolicy.submitAllowed(config, now) && Build.VERSION.SDK_INT >= 30 && mayAct())
                    ref.node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                return@use true
            }
            val refreshedLabel = (ref.node.text?.toString()?.takeIf { it.isNotBlank() }
                ?: ref.node.contentDescription?.toString().orEmpty()).trim().take(160)
            if (ref.node.isPassword || ref.node.isEditable || ref.node.packageName?.toString() != config.targetPackage ||
                ref.node.viewIdResourceName.orEmpty() != ref.target.resourceId || refreshedLabel != ref.ownLabel) return@use false
            val latest = observe(config) ?: return@use false
            if (!GamePolicy.permits(action, latest, config, atDispatch = true) || !mayAct()) return@use false
            val code = when (action.kind) {
                ActionKind.CLICK -> AccessibilityNodeInfo.ACTION_CLICK
                ActionKind.SCROLL_FORWARD -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                ActionKind.SCROLL_BACKWARD -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                else -> return@use false
            }
            ref.node.performAction(code) // Accepted != observed success; next sample verifies UI change.
        } ?: false
    }
    private data class WindowIdentity(val id: Int, val bounds: FrameBounds, val layer: Int)

    @Suppress("DEPRECATION")
    private fun targetWindow(config: RunConfig): WindowIdentity? {
        if (!permissionScopeValid(config)) return null
        virtualWindows()?.let { list ->
            val root = activeRoot()
            try {
                if (root == null || root.packageName?.toString() != config.targetPackage) return null
                val window = list.firstOrNull { it.id == root.windowId } ?: return null
                val rect = Rect().also { window.getBoundsInScreen(it) }
                val bounds = FrameBounds(rect.left, rect.top, rect.right, rect.bottom)
                return if (bounds.valid()) WindowIdentity(window.id, bounds, window.layer) else null
            } finally { root?.recycle(); list.forEach { it.recycle() } }
        }
        if (Build.VERSION.SDK_INT < 34) return null
        val root = rootInActiveWindow ?: return null
        val list = windows
        try {
            if (root.packageName?.toString() != config.targetPackage) return null
            val window = list.firstOrNull { it.id == root.windowId } ?: return null
            if (!window.isActive || window.displayId != Display.DEFAULT_DISPLAY) return null
            val rect = Rect().also { window.getBoundsInScreen(it) }
            val bounds = FrameBounds(rect.left, rect.top, rect.right, rect.bottom)
            return if (bounds.valid()) WindowIdentity(window.id, bounds, window.layer) else null
        } finally { root.recycle(); list.forEach { it.recycle() } }
    }

    @Suppress("DEPRECATION")
    private fun pointBlockReason(config: RunConfig, frame: VisionFrame, x: Float, y: Float): String? {
        val current = targetWindow(config) ?: return "TARGET_WINDOW_UNAVAILABLE"
        if (current.id != frame.windowId || current.bounds != frame.targetBounds || !current.bounds.contains(x, y)) return "TARGET_WINDOW_CHANGED"
        val list = virtualWindows() ?: windows
        return try {
            val blocked = list.firstOrNull { other ->
                other.id != current.id && other.layer >= current.layer &&
                    (if (Build.VERSION.SDK_INT >= 30) Region().also { other.getRegionInScreen(it) }.contains(x.toInt(), y.toInt())
                     else Rect().also { other.getBoundsInScreen(it) }.contains(x.toInt(), y.toInt()))
            }
            when (blocked?.type) {
                null -> null
                AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "POINT_BLOCKED_BY_KEYBOARD"
                else -> "POINT_BLOCKED_BY_OVERLAY"
            }
        } catch (_: Exception) { "WINDOW_REGIONS_UNAVAILABLE" }
        finally { list.forEach { it.recycle() } }
    }

    /** 只读取窗口类型、包名和区域，不读取键盘或其他应用的控件文字。 */
    @Suppress("DEPRECATION")
    private fun surfaces(config: RunConfig): List<ScreenComposition.Surface>? {
        val list = virtualWindows() ?: windows
        return try {
            list.mapNotNull { w ->
                if (Build.VERSION.SDK_INT >= 30 && w.displayId != (virtual().takeIf { it >= 0 } ?: Display.DEFAULT_DISPLAY)) return@mapNotNull null
                val kind = if (w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) ScreenComposition.Kind.KEYBOARD else {
                    val root = w.root
                    val pkg = try { root?.packageName?.toString() } finally { root?.recycle() }
                    when {
                        w.type == AccessibilityWindowInfo.TYPE_APPLICATION && pkg in config.allowedPackages -> ScreenComposition.Kind.APP
                        w.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && pkg == packageName -> ScreenComposition.Kind.CONTROL
                        else -> ScreenComposition.Kind.PRIVATE
                    }
                }
                val region = Region()
                if (Build.VERSION.SDK_INT >= 30 && kind != ScreenComposition.Kind.PRIVATE) w.getRegionInScreen(region)
                else region.set(Rect().also { w.getBoundsInScreen(it) })
                if (region.isEmpty) region.set(Rect().also { w.getBoundsInScreen(it) })
                val iterator = RegionIterator(region); val rect = Rect(); val regions = mutableListOf<FrameBounds>()
                while (iterator.next(rect)) {
                    if (regions.size >= 64) { regions.clear(); region.getBounds(rect); regions.add(FrameBounds(rect.left, rect.top, rect.right, rect.bottom)); break }
                    regions.add(FrameBounds(rect.left, rect.top, rect.right, rect.bottom))
                }
                if (regions.isEmpty()) null else ScreenComposition.Surface(w.id, w.layer, kind, regions)
            }.sortedBy { it.id }
        } catch (_: Exception) { null }
        finally { list.forEach { it.recycle() } }
    }

    /** 当前显示器整屏采集；虚拟屏启用时绝不读取物理屏。所有像素只在内存处理。 */
    @Volatile override var captureFailure: String = ""; private set
    override fun captureVision(config: RunConfig, observed: Observation, executor: Executor, callback: (VisionFrame?) -> Unit) {
        val delivered = java.util.concurrent.atomic.AtomicBoolean(false)
        fun deliver(frame: VisionFrame?) { if (delivered.compareAndSet(false, true)) runCatching { callback(frame) } }
        fun miss(code: String) { captureFailure = code; deliver(null) }
        fun safe(o: Observation?) = o != null && GamePolicy.observationUsable(o, config) && o.packageName == config.targetPackage &&
            o.pageId == observed.pageId && o.contentId == observed.contentId && GamePolicy.pageSafe(o, config)
        if (!windowCaptureSupported) { miss("UNSUPPORTED"); return }
        if (!safe(observed) || !safe(observe(config))) { miss("PAGE_CHANGED"); return }
        val window = targetWindow(config) ?: run { miss("NO_TARGET_WINDOW"); return }
        val before = surfaces(config)?.takeIf { all -> all.any { it.id == window.id && it.kind == ScreenComposition.Kind.APP } }
            ?: run { miss("WINDOW_REGIONS_UNAVAILABLE"); return }
        fun unchanged() = safe(observe(config)) && targetWindow(config) == window && surfaces(config) == before
        val keyboards = before.filter { it.kind == ScreenComposition.Kind.KEYBOARD }.flatMap { it.regions }
        fun frame(jpeg: ByteArray, hash: Long, bounds: FrameBounds, captured: Long, ocr: List<ScreenText>, detail: ByteArray?) =
            VisionFrame(jpeg, hash, bounds.width, bounds.height, observed.pageId, observed.contentId, captured,
                FrameKind.WINDOW, config.targetPackage, window.id, bounds, ocr, detail,
                fullDisplay = true, targetBounds = window.bounds, keyboardRegions = keyboards)
        fun appText(texts: List<ScreenText>, bounds: FrameBounds): List<ScreenText> = texts.filter { t ->
            val x = bounds.left + bounds.width * t.box.centerX / 1000f
            val y = bounds.top + bounds.height * t.box.centerY / 1000f
            window.bounds.contains(x, y) && before.none { surface -> surface.kind != ScreenComposition.Kind.APP && surface.regions.any { it.contains(x, y) } }
        }
        if (virtual() >= 0) {
            val rect = Rect(VirtualScreen.size)
            val bounds = FrameBounds(rect.left, rect.top, rect.right, rect.bottom)
            if (!bounds.valid()) { miss("VIRTUAL_NO_FRAME"); return }
            VirtualScreen.capture(rect, config, executor, transform = { bitmap ->
                val composed = ScreenComposition.compose(bitmap, bounds, before)
                try { android.graphics.Canvas(bitmap).drawBitmap(composed, 0f, 0f, null) } finally { composed.recycle() }
            }) { shot ->
                if (shot == null) { miss("VIRTUAL_NO_FRAME"); return@capture }
                if (!unchanged()) { miss("PAGE_CHANGED"); return@capture }
                val f = frame(shot.jpeg, shot.hash, bounds, shot.capturedElapsedMs, appText(shot.ocr, bounds), shot.detail)
                if (FrameChecks.fresh(f, SystemClock.elapsedRealtime(), config)) deliver(f) else miss("STALE")
            }
            return
        }
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, executor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    val buffer = result.hardwareBuffer
                    var hardware: Bitmap? = null; var raw: Bitmap? = null; var composed: Bitmap? = null; var scaled: Bitmap? = null
                    try {
                        if (!unchanged()) { miss("PAGE_CHANGED"); return }
                        val captured = FrameChecks.captureElapsed(result.timestamp, SystemClock.uptimeMillis(), SystemClock.elapsedRealtime(), config.captureMaxAgeMs)
                            ?: run { miss("STALE"); return }
                        hardware = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                        raw = hardware?.copy(Bitmap.Config.ARGB_8888, false) ?: run { miss("DISPLAY_ERROR"); return }
                        val bounds = FrameBounds(0, 0, raw!!.width, raw!!.height)
                        if (window.bounds.right > bounds.right || window.bounds.bottom > bounds.bottom) { miss("SIZE_MISMATCH"); return }
                        composed = ScreenComposition.compose(raw!!, bounds, before)
                        val source = composed!!
                        val factor = (config.visionMaxImageEdge.toDouble() / maxOf(source.width, source.height)).coerceAtMost(1.0)
                        scaled = Bitmap.createScaledBitmap(source, (source.width * factor).toInt().coerceAtLeast(1), (source.height * factor).toInt().coerceAtLeast(1), true)
                        val (bytes, hash) = FrameEncoder.encode(scaled!!, config.visionJpegQuality)
                        val texts = appText(ScreenOcr.read(source), bounds)
                        val detail = if (config.visionGesturesEnabled) ScreenOcr.detail(source) else null
                        if (!unchanged()) { miss("PAGE_CHANGED"); return }
                        val f = frame(bytes, hash, bounds, captured, texts, detail)
                        if (FrameChecks.fresh(f, SystemClock.elapsedRealtime(), config)) deliver(f) else miss("STALE")
                    } catch (_: Exception) { miss("DISPLAY_ERROR") }
                    finally {
                        if (scaled !== composed) scaled?.recycle()
                        composed?.recycle(); raw?.recycle(); hardware?.recycle(); buffer.close()
                    }
                }
                override fun onFailure(errorCode: Int) { miss("DISPLAY_$errorCode") }
            })
        } catch (_: Exception) { miss("DISPLAY_ERROR") }
    }

    /** 最近一次视觉派发的固定原因码；仅供反馈，不参与任何授权。 */
    @Volatile var visionDispatchFailure: String = ""; private set
    /** 重新核对截图、目标窗口及覆盖层；完整屏幕不会授权点击键盘或其他应用。 */
    fun executeVision(action: Action, config: RunConfig, decision: VisionEvaluation, mayAct: () -> Boolean,
        executor: Executor, callback: (Boolean) -> Unit) {
        val delivered = java.util.concurrent.atomic.AtomicBoolean(false)
        visionDispatchFailure = ""
        fun finish(ok: Boolean, reason: String = "") {
            if (delivered.compareAndSet(false, true)) { visionDispatchFailure = if (ok) "" else reason; callback(ok) }
        }
        val coordinate = action.kind == ActionKind.CLICK && action.targetKey.startsWith("vision:")
        fun freshDecision() = decision.frame.kind == FrameKind.WINDOW && FrameChecks.decisionUsable(decision, SystemClock.elapsedRealtime(), config)
        if (!mayAct() || !action.isInput) { finish(false, "ACTION_PERMISSION_REVOKED"); return }
        if (!freshDecision()) { finish(false, "DECISION_EXPIRED"); return }
        if (coordinate && VisionPolicy.allowedTarget(config, decision.hint)?.key != action.targetKey) { finish(false, "VISION_TARGET_REJECTED"); return }
        val root = observe(config)
        if (root == null || !GamePolicy.observationUsable(root, config) || root.packageName != config.targetPackage ||
            root.pageId != decision.frame.pageId || root.contentId != decision.frame.contentId || !GamePolicy.pageSafe(root, config)) {
            finish(false, "PAGE_CHANGED"); return
        }
        captureVision(config, root, executor) { fresh ->
            if (fresh == null) { finish(false, "CAPTURE_FAILED:" + captureFailure.take(40)); return@captureVision }
            if (!mayAct()) { finish(false, "ACTION_PERMISSION_REVOKED"); return@captureVision }
            if (!FrameChecks.revalidated(decision, fresh, SystemClock.elapsedRealtime(), config)) { finish(false, "FRAME_CHANGED_OR_EXPIRED"); return@captureVision }
            val verifiedPermit = {
                mayAct() && FrameChecks.revalidated(decision, fresh, SystemClock.elapsedRealtime(), config) &&
                    targetWindow(config)?.let { it.id == fresh.windowId && it.bounds == fresh.targetBounds } == true
            }
            val latest = observe(config)
            if (latest == null || !GamePolicy.observationUsable(latest, config) || latest.packageName != config.targetPackage || !GamePolicy.pageSafe(latest, config) ||
                latest.pageId != fresh.pageId || latest.contentId != fresh.contentId || !verifiedPermit()) {
                finish(false, "PAGE_CHANGED"); return@captureVision
            }
            if (!coordinate) { finish(execute(action, config, verifiedPermit), "NODE_DISPATCH_REJECTED"); return@captureVision }
            val bounds = decision.hint.box ?: run { finish(false, "POINT_UNAVAILABLE"); return@captureVision }
            val point = FrameChecks.point(fresh, bounds) ?: run { finish(false, "POINT_OUTSIDE_TARGET"); return@captureVision }
            if (FrameChecks.pointHasBlockedLabel(fresh, bounds, latest, config)) { finish(false, "POINT_LABEL_BLOCKED"); return@captureVision }
            pointBlockReason(config, fresh, point.first, point.second)?.let { finish(false, it); return@captureVision }
            if (!verifiedPermit()) { finish(false, "FRAME_CHANGED_OR_EXPIRED"); return@captureVision }
            val path = Path().apply { moveTo(point.first, point.second) }
            val gesture = GestureDescription.Builder()
                .apply { if (virtual() >= 0 && Build.VERSION.SDK_INT >= 30) setDisplayId(virtual()) }
                .addStroke(GestureDescription.StrokeDescription(path, 0, config.gestureDurationMs)).build()
            val listener = object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) { finish(true) }
                override fun onCancelled(gestureDescription: GestureDescription?) { finish(false, "GESTURE_CANCELLED") }
            }
            try { if (!dispatchGesture(gesture, listener, Handler(Looper.getMainLooper()))) finish(false, "GESTURE_REJECTED") }
            catch (_: Exception) { finish(false, "GESTURE_REJECTED") }
        }
    }
}
