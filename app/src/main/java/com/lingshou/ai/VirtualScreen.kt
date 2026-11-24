package com.lingshou.ai

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Rect
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import com.lingshou.ai.core.RunConfig
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * 后台虚拟屏（默认关闭，用户在设置里开启）：通过 Shizuku 的 shell 身份创建一块可信虚拟显示器，
 * 目标应用在上面运行，手机屏幕留给用户；会话页实时显示这块屏幕。
 * 画面只在内存里：ImageReader 的最新一帧用于会话页预览和发给模型的截图，不写磁盘。
 * 所有策略（允许名单、底线、页面安全、截图时效、执行前复核）照常生效，只是读取和操作的显示器不同。
 */
object VirtualScreen {
    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    private const val REQUEST_CODE = 7301
    private const val MAX_EDGE = 1600
    private const val PREVIEW_WIDTH = 480
    private const val FRAME_INTERVAL_MS = 250L

    enum class Status(val title: String) {
        UNSUPPORTED("需要 Android 11 或更高版本"), NOT_INSTALLED("未安装 Shizuku"), NOT_RUNNING("Shizuku 未启动"),
        NO_PERMISSION("未授权本应用使用 Shizuku"), READY("可用")
    }

    @Volatile var displayId: Int = -1; private set
    val active: Boolean get() = displayId >= 0
    /** 会话页预览（缩小后的整块虚拟屏，仅内存）。 */
    @Volatile var preview: Bitmap? = null; private set
    @Volatile var previewAtMs: Long = 0; private set
    @Volatile var lastError: String = ""; private set
    @Volatile var size: Rect = Rect(); private set

    private var service: IVirtualDisplayService? = null
    private var connection: ServiceConnection? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    // 以下只在帧线程访问。
    private var padded: Bitmap? = null
    private var contentW = 0
    private var contentH = 0
    private var processedAt = 0L
    private var pending = false

    fun installed(context: Context): Boolean = try {
        context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0); true
    } catch (_: PackageManager.NameNotFoundException) { false }

    fun status(context: Context): Status = when {
        Build.VERSION.SDK_INT < 30 -> Status.UNSUPPORTED
        !runCatching { Shizuku.pingBinder() }.getOrDefault(false) -> if (installed(context)) Status.NOT_RUNNING else Status.NOT_INSTALLED
        Shizuku.isPreV11() -> Status.NOT_RUNNING
        Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> Status.NO_PERMISSION
        else -> Status.READY
    }

    /** 请求 Shizuku 授权（由 Shizuku 弹出系统对话框，用户自己选择）。 */
    fun requestPermission(onResult: (Boolean) -> Unit) {
        val listener = object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                if (requestCode != REQUEST_CODE) return
                Shizuku.removeRequestPermissionResultListener(this)
                onResult(grantResult == PackageManager.PERMISSION_GRANTED)
            }
        }
        Shizuku.addRequestPermissionResultListener(listener)
        runCatching { Shizuku.requestPermission(REQUEST_CODE) }.onFailure { Shizuku.removeRequestPermissionResultListener(listener); onResult(false) }
    }

    /** 在非主线程调用：绑定 shell 服务并创建显示器。成功返回 true；失败原因在 lastError。 */
    fun start(context: Context, timeoutMs: Long = 10_000): Boolean {
        check(Looper.myLooper() != Looper.getMainLooper()) { "不能在主线程启动虚拟屏" }
        stop()
        val st = status(context)
        // status() 在 Android 11 以下已返回 UNSUPPORTED；这里再显式判断一次，后面的窗口尺寸接口需要 API 30。
        if (st != Status.READY || Build.VERSION.SDK_INT < 30) { lastError = st.title; return false }
        val app = context.applicationContext
        val bound = CountDownLatch(1)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder != null && binder.pingBinder()) service = IVirtualDisplayService.Stub.asInterface(binder)
                bound.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName?) { service = null; displayId = -1 }
        }
        val args = Shizuku.UserServiceArgs(ComponentName(app.packageName, VirtualDisplayUserService::class.java.name))
            .daemon(false).processNameSuffix("vscreen").debuggable(BuildConfig.DEBUG).version(BuildConfig.VERSION_CODE)
        Handler(Looper.getMainLooper()).post {
            runCatching { Shizuku.bindUserService(args, conn); connection = conn }
                .onFailure { lastError = "无法启动 Shizuku 服务：${it.javaClass.simpleName}"; bound.countDown() }
        }
        if (!bound.await(timeoutMs, TimeUnit.MILLISECONDS) || service == null) {
            if (lastError.isEmpty()) lastError = "Shizuku 服务没有响应"
            stop(); return false
        }
        val (w, h, dpi) = displaySize(app)
        val t = HandlerThread("virtual-screen-frames").also { it.start() }
        val hd = Handler(t.looper)
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ schedule() }, hd)
        thread = t; handler = hd; reader = r; size = Rect(0, 0, w, h)
        val id = try { service!!.create(r.surface, w, h, dpi) } catch (e: Exception) { lastError = "创建失败：${e.javaClass.simpleName}"; -1 }
        if (id < 0) {
            if (lastError.isEmpty()) lastError = runCatching { service?.lastError() }.getOrNull().orEmpty().ifEmpty { "创建虚拟显示器失败" }
            stop(); return false
        }
        displayId = id; lastError = ""
        return true
    }

    fun stop() {
        displayId = -1
        runCatching { service?.release() }
        connection?.let { c ->
            val args = Shizuku.UserServiceArgs(ComponentName(BuildConfig.APPLICATION_ID, VirtualDisplayUserService::class.java.name))
                .daemon(false).processNameSuffix("vscreen").debuggable(BuildConfig.DEBUG).version(BuildConfig.VERSION_CODE)
            Handler(Looper.getMainLooper()).post { runCatching { Shizuku.unbindUserService(args, c, true) } }
        }
        connection = null; service = null
        val hd = handler
        val r = reader; val t = thread
        reader = null; handler = null; thread = null
        if (hd != null) hd.post { runCatching { r?.close() }; padded?.recycle(); padded = null; contentW = 0; contentH = 0; t?.quitSafely() }
        else runCatching { r?.close() }
        preview = null; previewAtMs = 0; size = Rect()
    }

    /** 与手机屏幕同样的 dp 布局，像素减半到最长边约 1600，节省内存和编码时间。 */
    @androidx.annotation.RequiresApi(30)
    private fun displaySize(context: Context): Triple<Int, Int, Int> {
        val wm = context.getSystemService(WindowManager::class.java)
        val b = wm.maximumWindowMetrics.bounds
        val density = context.resources.configuration.densityDpi
        val w0 = minOf(b.width(), b.height()); val h0 = maxOf(b.width(), b.height())
        val f = minOf(1.0, MAX_EDGE.toDouble() / h0)
        fun even(v: Double) = (v.toInt() / 2) * 2
        return Triple(even(w0 * f), even(h0 * f), (density * f).toInt().coerceAtLeast(120))
    }

    /** 在虚拟屏上启动应用（启动器入口）。安装器、权限控制器由 shell 服务拒绝。 */
    fun launch(context: Context, pkg: String): Boolean {
        val s = service ?: return false
        if (!active) return false
        val component = context.packageManager.getLaunchIntentForPackage(pkg)?.component ?: return false
        return try { (s.launch(component.packageName + "/" + component.className) == 0)
            .also { if (!it) lastError = runCatching { s.lastError() }.getOrDefault("") } } catch (_: Exception) { false }
    }

    fun back(): Boolean = try { active && service?.back() == true } catch (_: Exception) { false }

    // ───────── 帧 ─────────
    private fun schedule() {
        val hd = handler ?: return
        if (pending) return
        pending = true
        val wait = (processedAt + FRAME_INTERVAL_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0)
        hd.postDelayed({ pending = false; process() }, wait)
    }

    /** 取最新一帧覆盖到复用的位图；虚拟显示器只在内容变化时出帧，所以没有新帧即表示画面未变。 */
    private fun process(): Boolean {
        val r = reader ?: return false
        val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return false
        try {
            val plane = image.planes[0]
            val rowPixels = plane.rowStride / plane.pixelStride
            val bmp = padded?.takeIf { it.width == rowPixels && it.height == image.height }
                ?: Bitmap.createBitmap(rowPixels, image.height, Bitmap.Config.ARGB_8888).also { padded?.recycle(); padded = it }
            plane.buffer.rewind()
            bmp.copyPixelsFromBuffer(plane.buffer)
            contentW = image.width; contentH = image.height
        } finally { image.close() }
        processedAt = SystemClock.elapsedRealtime()
        val src = padded ?: return false
        val ph = (PREVIEW_WIDTH.toLong() * contentH / contentW.coerceAtLeast(1)).toInt().coerceAtLeast(1)
        val p = Bitmap.createBitmap(PREVIEW_WIDTH, ph, Bitmap.Config.ARGB_8888)
        Canvas(p).drawBitmap(src, Rect(0, 0, contentW, contentH), Rect(0, 0, PREVIEW_WIDTH, ph), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        preview = p; previewAtMs = processedAt
        return true
    }

    data class Shot(val jpeg: ByteArray, val hash: Long, val capturedElapsedMs: Long,
        val ocr: List<com.lingshou.ai.core.ScreenText> = emptyList(), val detail: ByteArray? = null)

    /** 截取虚拟屏上 bounds 区域（虚拟屏坐标），缩放到 config.visionMaxImageEdge 并编码 JPEG。 */
    fun capture(bounds: Rect, config: RunConfig, executor: Executor, transform: ((Bitmap) -> Unit)? = null, callback: (Shot?) -> Unit) {
        val hd = handler ?: run { executor.execute { callback(null) }; return }
        hd.post {
            val shot = try {
                process() // 先取走尚未处理的最新帧
                val src = padded
                if (src == null || contentW <= 0 || bounds.left < 0 || bounds.top < 0 || bounds.right > contentW || bounds.bottom > contentH || bounds.isEmpty) null
                else {
                    val now = SystemClock.elapsedRealtime()
                    val factor = (config.visionMaxImageEdge.toDouble() / maxOf(bounds.width(), bounds.height())).coerceAtMost(1.0)
                    val sw = (bounds.width() * factor).toInt().coerceAtLeast(1); val sh = (bounds.height() * factor).toInt().coerceAtLeast(1)
                    val scaled = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
                    try {
                        Canvas(scaled).drawBitmap(src, bounds, Rect(0, 0, sw, sh), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
                        transform?.invoke(scaled)
                        val (bytes, hash) = FrameEncoder.encode(scaled, config.visionJpegQuality)
                        Shot(bytes, hash, now, ScreenOcr.read(scaled), if (config.visionGesturesEnabled) ScreenOcr.detail(scaled) else null)
                    } finally { scaled.recycle() }
                }
            } catch (_: Exception) { null }
            executor.execute { callback(shot) }
        }
    }
}

/** 截图编码与感知哈希（前台截图和虚拟屏共用）。 */
object FrameEncoder {
    fun encode(bitmap: Bitmap, quality: Int): Pair<ByteArray, Long> {
        val sample = IntArray(64) { i ->
            val x = ((i % 8 + .5) * bitmap.width / 8).toInt().coerceIn(0, bitmap.width - 1)
            val y = ((i / 8 + .5) * bitmap.height / 8).toInt().coerceIn(0, bitmap.height - 1)
            val color = bitmap.getPixel(x, y)
            ((color shr 16) and 255) * 3 + ((color shr 8) and 255) * 6 + (color and 255)
        }
        val mean = sample.average()
        var hash = 0L
        for (i in 0..63) if (sample[i] >= mean) hash = hash or (1L shl i)
        val bytes = ByteArrayOutputStream(100_000).use {
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it))
            it.toByteArray()
        }
        return bytes to hash
    }
}
