package com.lingshou.ai.core

/**
 * 便捷配置的纯逻辑：服务商预设、参数档位、规则中的按钮文字提示与运行时间线。
 * 这些只帮助填写表单或展示状态，不放宽任何执行门禁；所有结果仍要经过 RunConfig 校验和用户确认。
 */
data class ModelPreset(val id: String, val name: String, val endpoint: String, val model: String, val supportsImages: Boolean, val note: String)

object ModelPresets {
    /** 默认模型供首次选择；设置页通过模型目录下拉选择，并用服务端列表更新。 */
    val all = listOf(
        ModelPreset("deepseek", "DeepSeek", "https://api.deepseek.com/chat/completions", "deepseek-chat", false, "DeepSeek 官方接口"),
        ModelPreset("qwen", "通义千问", "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions", "qwen-vl-plus", true, "阿里云百炼兼容模式"),
        ModelPreset("kimi", "Kimi", "https://api.moonshot.cn/v1/chat/completions", "moonshot-v1-8k-vision-preview", true, "月之暗面开放平台"),
        ModelPreset("zhipu", "智谱", "https://open.bigmodel.cn/api/paas/v4/chat/completions", "glm-4v-flash", true, "智谱开放平台"),
        ModelPreset("siliconflow", "硅基流动", "https://api.siliconflow.cn/v1/chat/completions", "Qwen/Qwen2.5-VL-72B-Instruct", true, "多家开源模型"),
        ModelPreset("openrouter", "OpenRouter", "https://openrouter.ai/api/v1/chat/completions", "openai/gpt-4.1-mini", true, "聚合多家模型"),
        ModelPreset("openai", "OpenAI", "https://api.openai.com/v1/chat/completions", "gpt-4.1-mini", true, "官方接口"),
        ModelPreset("anthropic", "Anthropic", "https://api.anthropic.com/v1/messages", "claude-sonnet-4-5", true, "Claude 官方接口")
    )
    fun match(endpoint: String): ModelPreset? = all.firstOrNull { it.endpoint.equals(endpoint.trim().trimEnd('/'), true) }
}

/**
 * 模型请求上限随时长自动计算：时长内按最短间隔最多可能发出的请求数（含开头一次），不超过 RunConfig 允许的 10000。
 * 这是常态下的估算；画面变化后会提前调用（约 3 秒），很活跃的任务仍可能提前用完。
 */
object RequestQuota {
    const val MAX = 10_000
    fun forDuration(minutes: Int, minIntervalMs: Long): Int =
        if (minutes <= 0 || minIntervalMs <= 0) 0 else minOf(MAX.toLong(), minutes * 60_000L / minIntervalMs + 1).toInt()
    fun of(c: RunConfig): RunConfig = c.copy(aiMaxRequests = forDuration(c.durationMinutes, c.aiMinIntervalMs))
}

enum class ParameterProfile(val title: String, val help: String) {
    STANDARD("标准", "默认参数，适合大多数测试"),
    SAVER("省额度", "降低调用频率和图片尺寸，适合长时间运行"),
    RESPONSIVE("快速响应", "更频繁地观察和询问模型，费用更高"),
    STRICT("保守", "更高置信度、更少重试，适合首次接入的 App");

    /** 只改动档位相关字段，目标、规则、白名单、模型与开关保持不变。 */
    fun apply(c: RunConfig): RunConfig {
        val d = RunConfig(c.targetPackage)
        val base = c.copy(tickMs = d.tickMs, settleMs = d.settleMs, maxRecoveryAttempts = d.maxRecoveryAttempts,
            aiMinIntervalMs = d.aiMinIntervalMs, aiTimeoutMs = d.aiTimeoutMs, aiMaxRequests = d.aiMaxRequests,
            visionConfidenceMin = d.visionConfidenceMin, visionMaxImageEdge = d.visionMaxImageEdge,
            visionJpegQuality = d.visionJpegQuality, visionCacheTtlMs = d.visionCacheTtlMs,
            visionPixelDiffBits = d.visionPixelDiffBits, ruleWaitTimeoutMs = d.ruleWaitTimeoutMs)
        val profile = when (this) {
            STANDARD -> base
            SAVER -> base.copy(tickMs = 3_000, aiMinIntervalMs = 30_000, visionMaxImageEdge = 768, visionJpegQuality = 50)
            RESPONSIVE -> base.copy(tickMs = 1_000, settleMs = 2_000, aiMinIntervalMs = 6_000, aiTimeoutMs = 15_000, visionCacheTtlMs = 8_000)
            STRICT -> base.copy(maxRecoveryAttempts = 2, visionConfidenceMin = 0.95, visionPixelDiffBits = 4, ruleWaitTimeoutMs = 30_000)
        }
        // 每个档位的请求上限都按当前时长和该档位的间隔计算，保证额度覆盖全程。
        return RequestQuota.of(profile)
    }

    companion object {
        fun detect(c: RunConfig): ParameterProfile? = values().firstOrNull { it.apply(c) == c }
        /** 时长内按最短间隔可能发出的最多请求数，再受额度限制。 */
        fun estimatedRequests(minutes: Int, minIntervalMs: Long, quota: Int): Int {
            if (minutes <= 0 || minIntervalMs <= 0 || quota <= 0) return 0
            return minOf(quota.toLong(), minutes * 60_000L / minIntervalMs + 1).toInt()
        }
    }
}

data class LabelHint(val label: String, val risky: Boolean)
object RuleHints {
    private val quoted = Regex("“([^”]{1,40})”|\"([^\"]{1,40})\"|「([^」]{1,40})」|‘([^’]{1,40})’|『([^』]{1,40})』")
    /** 规则里加了引号的按钮文字；风险词单独标出，界面不会把它们加入白名单。 */
    fun quotedLabels(rules: String): List<LabelHint> = quoted.findAll(rules)
        .mapNotNull { m -> m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.trim()?.takeIf { it.isNotEmpty() } }
        .distinctBy { normalized(it) }
        .map { LabelHint(it, GamePolicy.dangerous(it)) }
        .take(40).toList()
    fun missingFrom(allow: Collection<String>, hints: List<LabelHint>): List<LabelHint> {
        val have = allow.map { normalized(it) }.toSet()
        return hints.filter { normalized(it.label) !in have }
    }
}

/** 运行时间线：只保存时间、类别、码值和规则序号，不保存规则原文、界面文字、目标键或截图。 */
data class TimelineEntry(val elapsedMs: Long, val kind: String, val code: String, val action: String = "", val rule: Int = 0, val accepted: Boolean? = null)
class Timeline(private val capacity: Int = 80) {
    private val items = ArrayDeque<TimelineEntry>()
    @Synchronized fun add(e: TimelineEntry) {
        val last = items.lastOrNull()
        // 连续重复的等待原因合并为一条，避免每 2 秒刷屏。
        if (last != null && last.kind == e.kind && last.code == e.code && last.action == e.action && last.rule == e.rule && e.accepted == null) return
        if (items.size >= capacity) items.removeFirst()
        items.addLast(e)
    }
    @Synchronized fun snapshot(): List<TimelineEntry> = items.toList()
    @Synchronized fun clear() = items.clear()
    companion object {
        fun ruleOf(reason: String): Int = reason.removePrefix("RULE_DECISION_").toIntOrNull() ?: 0
    }
}
