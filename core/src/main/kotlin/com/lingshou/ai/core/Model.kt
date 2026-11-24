package com.lingshou.ai.core

import java.security.MessageDigest
import java.util.Locale

/** Platform-free policy and timing model. All durations use the device monotonic clock. */
data class RunConfig(
    val targetPackage: String,
    val durationMinutes: Int = 120,
    val tickMs: Long = 2_000,
    val settleMs: Long = 3_000,
    val stallMs: Long = 45_000,
    val maxSteps: Long = 0, // 0 means duration-limited, NOT a 35-step run.
    val maxRecoveryAttempts: Int = 3,
    val maxPages: Int = 512,
    val maxActionKeys: Int = 2048,
    val allowLabels: Set<String> = DEFAULT_LABELS,
    val allowResourceIds: Set<String> = emptySet(),
    // Configured in-app, immutable for the duration of a session. API credentials are NEVER in this model.
    val aiEnabled: Boolean = false,
    val aiEndpoint: String = "https://api.openai.com/v1/chat/completions",
    val aiModel: String = "gpt-4.1-mini",
    val aiMinIntervalMs: Long = 15_000,
    val aiTimeoutMs: Int = 12_000,
    /** 默认 = 120 分钟 ÷ 15 秒 + 1，见 RequestQuota。 */
    val aiMaxRequests: Int = 481,
    val visionConfidenceMin: Double = 0.90,
    val visionGesturesEnabled: Boolean = false,
    // 小角标、红点、细高亮在过小或过度压缩的图里会消失；默认保留足够清晰度。
    val visionMaxImageEdge: Int = 1280,
    val visionJpegQuality: Int = 75,
    val visionCacheTtlMs: Long = 5_000,
    val maxStorageMiB: Int = 50,
    val checkpointMs: Long = 10_000,
    val heartbeatMs: Long = 30_000,
    val maxCachedFrames: Int = 2,
    val visionPixelDiffBits: Int = 8,
    val gestureDurationMs: Long = 90,
    val rulesText: String = "",
    val ruleWaitTimeoutMs: Long = 60_000,
    val perceptionMode: PerceptionMode = PerceptionMode.AUTO,
    val captureMaxAgeMs: Long = 5_000,
    // 用户显式开启的宽松模式：仅规则模式生效，见 GamePolicy.relaxed。
    val relaxedMode: Boolean = false,
    /** Agent 模式：规则文字视为一个目标，用对话 + 工具调用逐步执行（见 AgentTurns / AgentProtocol）。 */
    val agentMode: Boolean = false,
    /** 用户显式开启的排查记录：把每步的模型思考、动作与界面文字写入本机文件，不导出；默认关闭。 */
    val agentTrace: Boolean = false,
    /** 文字输入权限，默认关闭；放开需用户在设置里确认，见 TypingPolicy。 */
    val typingPermission: TypingPermission = TypingPermission.OFF,
    /**
     * 跨应用任务：用户为本次任务额外选择的应用（精确包名，最多 4 个）。只在规则/Agent 模式生效；
     * 当前操作的应用始终是 targetPackage，切换只能在 allowedPackages 之内，见 ExplorerEngine.followApp。
     */
    val extraPackages: List<String> = emptyList(),
    /** Agent 可按名字请求打开其他已安装应用；名单外的应用须用户在设备上逐个确认后才加入，见 ExplorerEngine.authorizeApp。 */
    val askForApps: Boolean = false,
    /**
     * 完全放开（用户二次确认后开启，仅 Agent 模式）：跳过页面阻塞、标签白名单、输入权限与新应用确认。
     * 仍保留的底线：付款/转账/红包/充值/购买类按钮须用户在悬浮条点一次允许；密码、验证码、卡号、证件号永不输入。
     */
    val fullAccess: Boolean = false,
    /** 用户选择的模型思考强度，默认关闭；仅为请求选项，不影响安全策略。 */
    val aiThinking: ThinkingLevel = ThinkingLevel.OFF,
    /** 由本机系统窗口证明建立的临时权限页范围；不写入设置或检查点。 */
    val permissionPrompt: PermissionPrompts.Scope? = null,
    /** 单轮执行语义，与权限及定时触发方式无关。 */
    val executionMode: TaskExecution.Mode = TaskExecution.Mode.UNTIL_DONE,
    val stopCondition: String = ""
) {
    init {
        require(captureMaxAgeMs in 500..10_000)
        require(rulesText.length <= 4000 && rulesText.lines().size <= 40)
        require(ruleWaitTimeoutMs in 1000..600_000)
        require(rulesText.isBlank() || aiEnabled) { "Rules require AI enabled" }
        require(!agentMode || (rulesText.isNotBlank() && rulesText.lines().first().isNotBlank())) { "Agent mode requires a goal on the first line" }
        require(targetPackage.matches(Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+"))) { "Invalid package name" }
        require(extraPackages.size <= MAX_EXTRA_APPS && extraPackages.distinct().size == extraPackages.size && targetPackage !in extraPackages &&
            extraPackages.all { it.matches(Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")) }) { "Invalid extra apps" }
        require(extraPackages.isEmpty() || rulesText.isNotBlank()) { "Extra apps require a goal" }
        require(!askForApps || agentMode) { "Asking for apps requires Agent mode" }
        require(!fullAccess || agentMode) { "Full access requires Agent mode" }
        require(permissionPrompt == null || fullAccess && agentMode &&
            PermissionPrompts.recognized(targetPackage, permissionPrompt.activity) &&
            permissionPrompt.ownerPackage !in extraPackages && !PermissionPrompts.controller(permissionPrompt.ownerPackage) &&
            permissionPrompt.ownerPackage.matches(Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+"))) { "Invalid permission prompt scope" }
        require(stopCondition.length <= TaskExecution.MAX_STOP_CONDITION && !stopCondition.contains('\n'))
        require(durationMinutes in 1..1440) { "Duration must be 1..1440 minutes" }
        require(tickMs in 500..30_000 && settleMs in 500..30_000)
        require(stallMs in 10_000..300_000 && maxSteps >= 0)
        require(maxRecoveryAttempts in 1..5 && maxPages in 16..4096 && maxActionKeys in 32..16384)
        require(allowLabels.size <= 500 && allowResourceIds.size <= 500)
        require(aiMinIntervalMs in 5_000..600_000 && aiTimeoutMs in 2_000..60_000 && aiMaxRequests in 0..10_000)
        require(visionConfidenceMin in 0.50..1.0 && visionMaxImageEdge in 256..1536)
        require(visionJpegQuality in 30..90 && visionCacheTtlMs in 1_000..30_000)
        require(maxStorageMiB in 10..1024)
        require(checkpointMs in 2_000..300_000 && heartbeatMs in 5_000..300_000)
        require(maxCachedFrames in 1..3 && visionPixelDiffBits in 0..24 && gestureDurationMs in 40..400)
        require(aiModel.length in 1..120 && aiModel.matches(Regex("[a-zA-Z0-9_.:/\\-]+"))) { "Invalid model identifier" }
        require(ModelProtocol.of(aiEndpoint) != null) { "An HTTPS endpoint for a known model protocol is required; no secrets in the URL" }
        require(!visionGesturesEnabled || aiEnabled) { "Vision gestures require AI enabled" }
    }
    val durationMs: Long get() = durationMinutes * 60_000L
    /** 本次要做的事：对话里附带的“之前的对话”从 CONTEXT_MARK 开始，不算目标本身。 */
    val primaryGoal: String get() = rulesText.substringBefore(CONTEXT_MARK)
    /** 宽松模式只在规则模式下生效；自动探索始终使用严格白名单。 */
    val relaxed: Boolean get() = (relaxedMode || fullAccess) && rulesText.isNotBlank()
    /** 生效的输入权限：完全放开等同直接输入（底线不变）。 */
    val effectiveTyping: TypingPermission get() = if (fullAccess) TypingPermission.ALLOW else typingPermission
    /** 可按名字打开其他应用：完全放开时也开启（且不再逐个确认）。 */
    val appsOnRequest: Boolean get() = askForApps || fullAccess
    /** 本次任务允许操作的全部应用（当前应用在前）。 */
    val allowedPackages: List<String> get() = listOf(targetPackage) + listOfNotNull(permissionPrompt?.ownerPackage) + extraPackages
    fun withoutPermissionPrompt(): RunConfig = permissionPrompt?.let { copy(targetPackage = it.ownerPackage, permissionPrompt = null) } ?: this
    /** 把当前应用切换为 allowedPackages 中的另一个；不在其中时返回 null。 */
    fun switchedTo(pkg: String): RunConfig? {
        if (permissionPrompt != null) {
            val base = withoutPermissionPrompt()
            return if (pkg == base.targetPackage) base else base.switchedTo(pkg)
        }
        return if (pkg == targetPackage || pkg !in extraPackages) null
            else copy(targetPackage = pkg, extraPackages = allowedPackages.filter { it != pkg })
    }
    companion object {
        const val MAX_EXTRA_APPS = 6
        /** 会话页把之前的对话附在目标后面时使用的分隔（空行 + 全角括号开头的说明）。 */
        const val CONTEXT_MARK = "\n\n（"
        val DEFAULT_LABELS = setOf("开始", "开始游戏", "继续游戏", "下一关", "下一步", "返回", "首页", "查看详情", "返回游戏", "关卡", "任务", "重试", "游戏", "start", "play", "next", "back", "home", "details", "retry")
    }
}

data class Target(
    val key: String, val resourceId: String, val label: String,
    val clickable: Boolean = true, val scrollable: Boolean = false,
    val enabled: Boolean = true, val sensitive: Boolean = false,
    /** 在目标窗口内的位置（0–1000 归一化）与选中/勾选状态，帮助模型理解布局；不含新的内容。 */
    val box: VisionBox? = null, val selected: Boolean = false, val checked: Boolean = false,
    /** 非密码的可编辑输入框；hint 是输入框的提示文字（不读取框内已有内容）。 */
    val editable: Boolean = false, val hint: String = ""
)
/** 当前控件树的屏幕像素坐标范围；只用于坐标换算，不参与授权。 */
data class PixelBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)
data class Observation(
    val packageName: String, val pageId: String, val contentId: String,
    val labels: List<String>, val targets: List<Target>,
    val hasSensitiveInput: Boolean = false,
    val complete: Boolean = true,
    /** 只由控件类型与资源 ID 组成的布局签名，不含文字：同一类页面滚动或内容变化后仍相同。 */
    val layoutId: String = "",
    val pixelBounds: PixelBounds? = null
)
enum class ActionKind { CLICK, SCROLL_FORWARD, SCROLL_BACKWARD, BACK, RELAUNCH, WAIT, STOP, TYPE,
    /** 仅规则/Agent 模式：打开本次任务允许的另一个应用，包名在 Action.text。 */
    OPEN_APP }
data class Action(
    val kind: ActionKind, val reason: String, val targetKey: String = "",
    val pageId: String = "", val purpose: String = "explore",
    /** 仅 TYPE：要输入的文字，以及是否按键盘的搜索/提交键（只对搜索框生效）；OPEN_APP：要打开的包名。 */
    val text: String = "", val submit: Boolean = false,
    /** 需确认的动作（逐次确认输入、完全放开下的付款类点击）已由用户在设备上允许；只由运行服务在确认后设置。 */
    val confirmed: Boolean = false, val confirmedContentId: String = ""
) {
    val isInput get() = kind !in setOf(ActionKind.WAIT, ActionKind.STOP)
}
data class PendingAction(val action: Action, val beforeContent: String, val sentAt: Long)

class SessionState(
    config: RunConfig, val runId: String, val startElapsedMs: Long,
    val startWallMs: Long, val bootCount: Int
) {
    /** 跨应用任务中当前应用会变化；其余配置在会话内不变（只能经 ExplorerEngine.followApp 修改）。 */
    var config: RunConfig = config
        internal set
    val deadlineMs: Long get() = startElapsedMs + config.durationMs
    var lastAccountMs = startElapsedMs
    var lastProgressMs = startElapsedMs
    var lastRelaunchMs = -1L
    var mode = "STARTING"
    var paused = false
    var finished = false
    var endReason = ""
    var attempts = 0L
    var accepted = 0L
    var verifiedTransitions = 0L
    var unchangedActions = 0L
    var failedDispatches = 0L
    var recoveries = 0L
    var recoveryStreak = 0
    var memoryEvictions = 0L
    var aiRequests = 0L
    var aiFailures = 0L
    var aiCacheHits = 0L
    var visionGestureAttempts = 0L
    var visionObservedChanges = 0L
    var lastPage = ""
    var lastOriginKey = ""
    var lastReason = ""
    var lastContent = ""
    val buckets = linkedMapOf<String, Long>()
    val pages = linkedMapOf<String, Long>()
    val actions = linkedMapOf<String, Long>()
    val blockedEdges = linkedMapOf<String, Long>()
    val transitions = linkedMapOf<String, Long>()
    fun remainingMs(now: Long) = (deadlineMs - now).coerceIn(0, config.durationMs)
    fun putBounded(map: LinkedHashMap<String, Long>, key: String, value: Long, max: Int) {
        if (!map.containsKey(key) && map.size >= max) {
            map.remove(map.keys.first()); memoryEvictions++
        }
        map[key] = value
    }
    fun mark(map: LinkedHashMap<String, Long>, key: String, max: Int) =
        putBounded(map, key, (map[key] ?: 0L) + 1L, max)
}

fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).take(12).joinToString("") { "%02x".format(it) }
fun normalized(value: String): String = value.trim().lowercase(Locale.ROOT)
fun stableLabel(value: String): String = normalized(value).replace(Regex("\\d+"), "#").take(120)

data class RuleDecision(val ruleIndex: Int, val action: ActionKind, val targetKey: String = "", val label: String = "", val confidence: Double = 0.0, val waitMs: Long = 0, val waitFor: WaitCondition? = null,
    /** 仅 STOP 携带：规则要求获取/查看/汇总信息时模型给出的回答。只在内存中展示，不写入日志或报告。 */
    val answer: String = "",
    /** 多步任务：模型带回的剩余计划与已收集笔记，见 TaskMemory。 */
    val plan: String = "", val notes: String = "",
    /** 仅 TYPE：要输入的文字与是否提交。 */
    val text: String = "", val submit: Boolean = false,
    /** 模型首步复述的目标与完成标准，之后每步带回，约束动作只服务该目标。 */
    val goal: String = "",
    /** 仅 STOP：模型总结的可复用经验（见 ExperienceMemory），只作为以后任务的提示。 */
    val lessons: List<String> = emptyList(),
    /** 仅 STOP：任务日志（见 TaskJournal）——这次做了/产出了什么、下次接着做什么、更新后的长期计划。只作为同一任务以后运行的提示。 */
    val journalDone: String = "", val journalNext: String = "", val journalPlan: String = "",
    /** 显式 plan_apps 请求；包名已经由本机解析，用途仅为不可信规划数据。 */
    val applications: List<PlannedApplication> = emptyList())
data class RuleEvaluation(val decision: RuleDecision, val pageId: String, val contentId: String, val capturedElapsedMs: Long, val receivedElapsedMs: Long)
