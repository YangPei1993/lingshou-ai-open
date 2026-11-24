package com.lingshou.ai

import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.view.Surface
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Shizuku 用户服务：在 shell 身份的独立进程里运行，只做三件事——创建/释放可信虚拟显示器、
 * 在这块显示器上启动应用、按返回键。不执行任意命令；只接受本应用绑定（由 Shizuku 授权保证）。
 * 安装器与权限控制器永不启动；任务允许名单由应用侧的策略在调用前检查。
 */
class VirtualDisplayUserService(private val context: Context?) : IVirtualDisplayService.Stub() {
    constructor() : this(null)

    companion object {
        private const val SHELL = "com.android.shell"
        // DisplayManager 的隐藏标志（与 AOSP 一致）。
        private const val FLAG_PUBLIC = 1
        private const val FLAG_OWN_CONTENT_ONLY = 1 shl 3
        private const val FLAG_SUPPORTS_TOUCH = 1 shl 6
        private const val FLAG_ROTATES_WITH_CONTENT = 1 shl 7
        private const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        private const val FLAG_TRUSTED = 1 shl 10
        private const val FLAG_OWN_DISPLAY_GROUP = 1 shl 11
        private const val FLAG_ALWAYS_UNLOCKED = 1 shl 12
        private const val FLAG_TOUCH_FEEDBACK_DISABLED = 1 shl 13
        private const val FLAG_OWN_FOCUS = 1 shl 14

        /** 包名前缀匹配即拒绝：安装器、权限控制器、系统设置。 */
        val BLOCKED = listOf("com.android.packageinstaller", "com.google.android.packageinstaller", "com.miui.packageinstaller",
            "com.android.permissioncontroller", "com.google.android.permissioncontroller", "com.lbe.security.miui",
            "com.android.settings", "com.miui.securitycenter")
        private val COMPONENT = Regex("^[A-Za-z][\\w.]{1,200}/[\\w.$]{1,300}$")
        fun componentAllowed(component: String): Boolean {
            if (!COMPONENT.matches(component)) return false
            val pkg = component.substringBefore('/')
            return BLOCKED.none { pkg == it || pkg.startsWith("$it.") }
        }
    }

    @Volatile private var display: VirtualDisplay? = null
    @Volatile private var error = ""

    override fun destroy() { release(); exitProcess(0) }
    override fun lastError(): String = error

    /** shell 进程里用 com.android.shell 的身份创建显示器，系统才会核对通过并允许可信标志。 */
    private fun shellContext(): Context {
        val base = context ?: run {
            val at = Class.forName("android.app.ActivityThread")
            val thread = at.getMethod("currentActivityThread").invoke(null) ?: at.getMethod("systemMain").invoke(null)
            at.getMethod("getSystemContext").invoke(thread) as Context
        }
        return object : ContextWrapper(base) {
            override fun getPackageName(): String = SHELL
            override fun getOpPackageName(): String = SHELL
        }
    }

    private fun flagSets(): List<Int> {
        val base = FLAG_PUBLIC or FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH or FLAG_ROTATES_WITH_CONTENT or
            FLAG_DESTROY_CONTENT_ON_REMOVAL or FLAG_TRUSTED
        var full = base
        if (Build.VERSION.SDK_INT >= 31) full = full or FLAG_OWN_DISPLAY_GROUP
        if (Build.VERSION.SDK_INT >= 33) full = full or FLAG_ALWAYS_UNLOCKED or FLAG_TOUCH_FEEDBACK_DISABLED
        if (Build.VERSION.SDK_INT >= 34) full = full or FLAG_OWN_FOCUS
        // 某些系统不允许其中个别标志：逐步退回到仍可信的组合。
        return listOf(full, full and FLAG_ALWAYS_UNLOCKED.inv(), base).distinct()
    }

    @Synchronized override fun create(surface: Surface, width: Int, height: Int, dpi: Int): Int {
        release()
        if (width !in 200..4000 || height !in 200..4000 || dpi !in 72..800) { error = "BAD_SIZE"; return -1 }
        return try {
            val ctor = DisplayManager::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }
            val dm = ctor.newInstance(shellContext())
            var last: Throwable? = null
            for (flags in flagSets()) {
                try {
                    val vd = dm.createVirtualDisplay("灵手AI 虚拟屏", width, height, dpi, surface, flags)
                    if (vd != null) { display = vd; error = ""; return vd.display.displayId }
                } catch (t: Throwable) { last = t }
            }
            error = "CREATE_FAILED:" + (last?.let { it.javaClass.simpleName + ":" + it.message.orEmpty().take(160) } ?: "null"); -1
        } catch (t: Throwable) { error = "CREATE_FAILED:" + t.javaClass.simpleName + ":" + t.message.orEmpty().take(160); -1 }
    }

    @Synchronized override fun release() { runCatching { display?.release() }; display = null }

    private fun run(vararg cmd: String): Pair<Int, String> {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        if (!p.waitFor(8, TimeUnit.SECONDS)) { p.destroyForcibly(); return -1 to "TIMEOUT" }
        return p.exitValue() to p.inputStream.bufferedReader().readText().take(400)
    }

    override fun launch(component: String): Int {
        val id = display?.display?.displayId ?: run { error = "NO_DISPLAY"; return -1 }
        if (!componentAllowed(component)) { error = "COMPONENT_BLOCKED"; return -2 }
        return try {
            // FLAG_ACTIVITY_NEW_TASK；只在本服务创建的显示器上启动。
            val (code, out) = run("am", "start", "--display", id.toString(), "-f", "0x10000000", "-n", component)
            if (code != 0 || out.contains("Error", ignoreCase = false) || out.contains("Exception")) { error = "LAUNCH_FAILED:" + out.trim().take(200); -3 }
            else { error = ""; 0 }
        } catch (t: Throwable) { error = "LAUNCH_FAILED:" + t.javaClass.simpleName; -3 }
    }

    override fun back(): Boolean {
        val id = display?.display?.displayId ?: return false
        return try { run("input", "-d", id.toString(), "keyevent", "4").first == 0 } catch (_: Throwable) { false }
    }
}
