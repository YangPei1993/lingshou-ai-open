package com.lingshou.ai

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * 首次使用与就绪检查：无障碍、通知、模型与 Key、连接测试。只读本机状态；连接测试结果只记录“哪个地址+模型测试通过”，
 * 不含 Key 或回复内容。
 */
object Readiness {
    enum class Step(val title: String, val action: String, val required: Boolean) {
        ACCESSIBILITY("开启无障碍服务", "去开启", true),
        NOTIFICATION("允许通知（运行中显示停止按钮）", "去允许", true),
        MODEL("启用模型并保存 API Key", "去配置", true),
        PROBE("测试模型连接（推荐）", "去测试", false)
    }
    private const val PREFS = "explorer_readiness"

    private const val RETURN_WINDOW_MS = 5 * 60_000L

    /**
     * 打开无障碍设置并高亮本应用（系统不允许普通应用直接打开某个服务的开关页，也不允许应用自己开启无障碍）。
     * 记下时间，服务在几分钟内连上时自动回到本应用，不用手动返回。
     */
    fun openAccessibility(ctx: android.app.Activity) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("returnAfter", System.currentTimeMillis()).apply()
        val key = android.content.ComponentName(ctx, ExplorerService::class.java).flattenToString()
        runCatching { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .putExtra(":settings:fragment_args_key", key)
            .putExtra(":settings:show_fragment_args", android.os.Bundle().apply { putString(":settings:fragment_args_key", key) })) }
    }
    /** 用户刚从本应用去开启无障碍：只消费一次。 */
    fun consumeReturn(ctx: Context): Boolean {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val t = p.getLong("returnAfter", 0); if (t == 0L) return false
        p.edit().remove("returnAfter").apply()
        return System.currentTimeMillis() - t in 0..RETURN_WINDOW_MS
    }

    fun recordProbe(ctx: Context, endpoint: String, model: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("probe", "$endpoint|$model").apply()
    }

    fun done(ctx: Context, step: Step): Boolean = when (step) {
        Step.ACCESSIBILITY -> ExplorerService.instance != null
        Step.NOTIFICATION -> Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        Step.MODEL -> runCatching { AppConfig.load(ctx) }.getOrNull()?.let { it.aiEnabled && SecretStore.hasKey(ctx, it.aiEndpoint) } == true
        Step.PROBE -> runCatching { AppConfig.load(ctx) }.getOrNull()?.let {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("probe", "") == "${it.aiEndpoint}|${it.aiModel}" } == true
    }

    fun missing(ctx: Context): List<Step> = Step.values().filter { !done(ctx, it) }
    fun ready(ctx: Context): Boolean = missing(ctx).none { it.required }
    fun signature(ctx: Context): String = Step.values().joinToString("") { if (done(ctx, it)) "1" else "0" }
}
