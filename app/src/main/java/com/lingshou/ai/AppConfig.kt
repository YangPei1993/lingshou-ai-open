package com.lingshou.ai

import android.content.Context
import com.lingshou.ai.core.RunConfig
import com.lingshou.ai.core.PerceptionMode
import com.lingshou.ai.core.RequestQuota

/** Only non-secret settings live in preferences; run configuration is snapshotted at START. */
object AppConfig {
    const val DEMO = "com.lingshou.ai.sandbox"
    fun load(context: Context): RunConfig = loadStored(context).let { if (quotaAuto(context)) RequestQuota.of(it) else it }

    private fun loadStored(context: Context): RunConfig {
        val newer = context.getSharedPreferences("explorer_v5", Context.MODE_PRIVATE)
        val p = if (newer.contains("target")) newer else context.getSharedPreferences("explorer_v4", Context.MODE_PRIVATE)
        fun long(key: String, default: Long) = p.getLong(key, default)
        fun int(key: String, default: Int) = p.getInt(key, default)
        fun bool(key: String, default: Boolean) = p.getBoolean(key, default)
        fun string(key: String, default: String) = p.getString(key, default) ?: default
        return RunConfig(
            targetPackage = string("target", DEMO),
            durationMinutes = int("minutes", 120), maxSteps = long("maxSteps", 0),
            tickMs = long("tickMs", 2_000), settleMs = long("settleMs", 3_000),
            stallMs = long("stallMs", 45_000), maxRecoveryAttempts = int("recoveries", 3),
            maxPages = int("maxPages", 512), maxActionKeys = int("maxActionKeys", 2048),
            allowLabels = p.getStringSet("labels", RunConfig.DEFAULT_LABELS)?.toSet() ?: RunConfig.DEFAULT_LABELS,
            allowResourceIds = p.getStringSet("ids", emptySet())?.toSet() ?: emptySet(),
            aiEnabled = bool("aiEnabled", false),
            aiEndpoint = string("aiEndpoint", "https://api.openai.com/v1/chat/completions"),
            aiModel = string("aiModel", "gpt-4.1-mini"),
            aiThinking = com.lingshou.ai.core.ThinkingLevel.parse(string("aiThinking", "OFF")),
            aiMinIntervalMs = long("aiMinIntervalMs", 15_000), aiTimeoutMs = int("aiTimeoutMs", 12_000),
            aiMaxRequests = int("aiMaxRequests", RequestQuota.forDuration(120, 15_000)), visionConfidenceMin = int("confidencePercent", 90) / 100.0,
            visionGesturesEnabled = bool("gestures", false),
            visionMaxImageEdge = int("imageEdge", 1280), visionJpegQuality = int("jpegQuality", 75),
            visionCacheTtlMs = long("cacheTtlMs", 5_000),
            maxStorageMiB = int("maxStorageMiB", 50),
            checkpointMs = long("checkpointMs", 10_000), heartbeatMs = long("heartbeatMs", 30_000),
            maxCachedFrames = int("maxCachedFrames", 2),
            visionPixelDiffBits = int("visionPixelDiffBits", 8),
            gestureDurationMs = long("gestureDurationMs", 90),
            rulesText = string("rulesText", ""), ruleWaitTimeoutMs = long("ruleWaitTimeoutMs", 60_000),
            perceptionMode = PerceptionMode.valueOf(string("perceptionMode", "AUTO")),
            captureMaxAgeMs = long("captureMaxAgeMs", 5_000),
            relaxedMode = bool("relaxedMode", false),
            agentMode = bool("agentMode", false),
            agentTrace = bool("agentTrace", false),
            typingPermission = runCatching { com.lingshou.ai.core.TypingPermission.valueOf(string("typingPermission", "OFF")) }
                .getOrDefault(com.lingshou.ai.core.TypingPermission.OFF),
            extraPackages = string("extraApps", "").split(',').filter { it.isNotBlank() }
                .let { list -> if (string("rulesText", "").isBlank()) emptyList() else list },
            // 对话发起的 Agent 任务：按名字打开其他应用、完全放开。只在 Agent 模式且有目标时生效。
            askForApps = bool("askForApps", false) && agentGoal(p),
            fullAccess = bool("fullAccess", false) && agentGoal(p),
            executionMode = com.lingshou.ai.core.TaskExecution.Mode.valueOf(string("executionMode", "UNTIL_DONE")),
            stopCondition = string("stopCondition", "")
        )
    }
    /**
     * 完全放开：唯一的权限开关（会话输入栏开启，要二次确认，并同意外发到当时的模型服务地址）。
     * 开启后会话任务、助手的动作和定时任务都按它运行；服务地址变了自动失效，需要重新开启。
     * 不能放开的底线不受它影响：出钱类按钮要你在悬浮条点、密码验证码卡号证件号不输入、激励广告不点、安装器和权限设置不主动打开；仅处理系统已显示的可信运行时权限弹窗、不解锁手机。
     */
    fun fullAccess(context: Context): Boolean = context.getSharedPreferences("explorer_v5", Context.MODE_PRIVATE).let { p ->
        p.getBoolean("fullAccessMode", false) && p.getString("fullAccessEndpoint", "").orEmpty().let { it.isNotEmpty() && it == load(context).aiEndpoint }
    }
    fun setFullAccess(context: Context, on: Boolean, endpoint: String) = check(context.getSharedPreferences("explorer_v5", Context.MODE_PRIVATE).edit()
        .putBoolean("fullAccessMode", on).putString("fullAccessEndpoint", if (on) endpoint else "").commit()) { "配置保存失败" }
    /**
     * 执行中保持屏幕常亮（默认开启）。只在任务运行期间阻止自动熄屏，结束或关闭开关后按系统原来的锁屏时间。
     * 不写入系统设置，不点亮已关闭的屏幕，也不解锁。
     */
    fun keepScreenOnRun(context: Context): Boolean =
        context.getSharedPreferences("explorer_v5", Context.MODE_PRIVATE).getBoolean("keepScreenOnRun", true)
    fun setKeepScreenOnRun(context: Context, on: Boolean) = check(context.getSharedPreferences("explorer_v5", Context.MODE_PRIVATE)
        .edit().putBoolean("keepScreenOnRun", on).commit()) { "配置保存失败" }
    /** 后台虚拟屏（默认关闭；需要 Shizuku）。只影响在哪块显示器上运行，不改变任何策略。 */
    fun virtualScreen(context: Context): Boolean =
        context.getSharedPreferences("explorer_v5", Context.MODE_PRIVATE).getBoolean("virtualScreen", false)
    fun setVirtualScreen(context: Context, on: Boolean) = check(context.getSharedPreferences("explorer_v5", Context.MODE_PRIVATE)
        .edit().putBoolean("virtualScreen", on).commit()) { "配置保存失败" }
    private fun agentGoal(p: android.content.SharedPreferences) =
        p.getBoolean("agentMode", false) && p.getString("rulesText", "").orEmpty().lines().firstOrNull().orEmpty().isNotBlank()
    /**
     * 模型请求上限是否随时长自动计算（默认开启）：开启时读取和保存配置都按「时长 ÷ 最短间隔」换算，
     * 测试工具改时长、会话页开始任务、定时任务都自动跟着变；关闭后使用用户填写的数字。
     */
    fun quotaAuto(context: Context): Boolean =
        context.getSharedPreferences("explorer_v5", Context.MODE_PRIVATE).getBoolean("aiQuotaAuto", true)
    fun setQuotaAuto(context: Context, on: Boolean) = check(context.getSharedPreferences("explorer_v5", Context.MODE_PRIVATE)
        .edit().putBoolean("aiQuotaAuto", on).commit()) { "配置保存失败" }

    fun save(context: Context, config: RunConfig) {
        val normal = config.withoutPermissionPrompt()
        val c = if (quotaAuto(context)) RequestQuota.of(normal) else normal
        check(context.getSharedPreferences("explorer_v5", Context.MODE_PRIVATE).edit()
            .putString("target", c.targetPackage).putInt("minutes", c.durationMinutes)
            .putString("executionMode", c.executionMode.name).putString("stopCondition", c.stopCondition)
            .putLong("maxSteps", c.maxSteps).putLong("tickMs", c.tickMs)
            .putInt("maxPages", c.maxPages).putInt("maxActionKeys", c.maxActionKeys)
            .putLong("settleMs", c.settleMs).putLong("stallMs", c.stallMs)
            .putInt("recoveries", c.maxRecoveryAttempts)
            .putStringSet("labels", c.allowLabels).putStringSet("ids", c.allowResourceIds)
            .putBoolean("aiEnabled", c.aiEnabled).putString("aiEndpoint", c.aiEndpoint)
            .putString("aiModel", c.aiModel).putLong("aiMinIntervalMs", c.aiMinIntervalMs)
            .putString("aiThinking", c.aiThinking.name)
            .putInt("aiTimeoutMs", c.aiTimeoutMs).putInt("aiMaxRequests", c.aiMaxRequests)
            .putInt("confidencePercent", (c.visionConfidenceMin * 100).toInt())
            .putBoolean("gestures", c.visionGesturesEnabled)
            .putInt("imageEdge", c.visionMaxImageEdge).putInt("jpegQuality", c.visionJpegQuality)
            .putLong("cacheTtlMs", c.visionCacheTtlMs)
            .remove("screenshots").remove("evidenceCooldownMs").remove("maxEvidence")
            .putInt("maxStorageMiB", c.maxStorageMiB).putLong("checkpointMs", c.checkpointMs)
            .putLong("heartbeatMs", c.heartbeatMs)
            .putInt("maxCachedFrames", c.maxCachedFrames)
            .putInt("visionPixelDiffBits", c.visionPixelDiffBits)
            .putLong("gestureDurationMs", c.gestureDurationMs)
            .putString("rulesText", c.rulesText).putString("extraApps", c.extraPackages.joinToString(",")).putBoolean("askForApps", c.askForApps).putBoolean("fullAccess", c.fullAccess).putLong("ruleWaitTimeoutMs", c.ruleWaitTimeoutMs)
            .putString("perceptionMode", c.perceptionMode.name).putLong("captureMaxAgeMs", c.captureMaxAgeMs)
            .putBoolean("relaxedMode", c.relaxedMode).putBoolean("agentMode", c.agentMode).putBoolean("agentTrace", c.agentTrace)
            .putString("typingPermission", c.typingPermission.name).commit()) { "配置保存失败" }
    }
}
