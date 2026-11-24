package com.lingshou.ai.core

/** Vendor-agnostic, platform-free final safety gate for model-suggested visual controls. */
data class VisionBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    /**
     * 坐标框必须离窗口边缘留出窄边（左右 1.5%、上下 2.5%）并且大小合理。游戏常把签到、福利等入口贴边放，
     * 旧的 4–8% 边距会把它们全部拒掉；状态栏、导航栏、悬浮窗等系统窗口由派发前的覆盖层检查拦截。
     */
    fun isSafe(): Boolean = left in 15..975 && right in 25..985 && top in 25..965 && bottom in 35..975 &&
        left < right && top < bottom && right - left in 12..550 && bottom - top in 12..400
}
data class VisionHint(val scene: String, val label: String, val box: VisionBox?, val confidence: Double, val ruleDecision: RuleDecision? = null,
    /** 为校正坐标额外发出的模型请求数（放大二次定位），由流水线计入请求额度。 */
    val extraRequests: Int = 0)
object VisionPolicy {
    private val normalScenes = setOf("NORMAL", "GAME", "MENU")
    /** Model output is untrusted. Unknown screens, unsafe words, and unapproved labels never produce a tap. */
    fun allowedTarget(config: RunConfig, hint: VisionHint): Target? {
        if (!config.aiEnabled || !config.visionGesturesEnabled) return null
        if ((!config.relaxed && hint.scene.uppercase() !in normalScenes) || hint.confidence < config.visionConfidenceMin) return null
        if (hint.box?.isSafe() != true || hint.label.isBlank() || hint.label.length > 80) return null
        // 页面由失败账本绑定；同标签不同矩形保守共享额度。坐标安全仍由 hint 和执行器校验。
        val candidate = Target("vision:" + digest(normalized(hint.label)), "", hint.label)
        return if (GamePolicy.canExplore(candidate, config)) candidate else null
    }
    /** allowedTarget 为 null 时的原因码（只含码值），告诉模型为什么坐标点击被拒，避免盲目重试。 */
    fun rejection(config: RunConfig, hint: VisionHint): String? = when {
        !config.aiEnabled || !config.visionGesturesEnabled -> "COORDINATE_TAPS_OFF"
        !config.relaxed && hint.scene.uppercase() !in normalScenes -> "UNSAFE_SCENE"
        hint.confidence < config.visionConfidenceMin -> "LOW_CONFIDENCE"
        hint.box == null || hint.box.right <= hint.box.left -> "NO_BOX"
        hint.box.isSafe() != true -> "TOO_CLOSE_TO_EDGE_OR_BAD_SIZE"
        hint.label.isBlank() || hint.label.length > 80 -> "NO_LABEL"
        allowedTarget(config, hint) == null -> if (config.relaxed) "LABEL_BLOCKED_BY_FLOOR" else "LABEL_NOT_IN_ALLOWLIST"
        else -> null
    }
    /** 宽松模式不做页面级阻塞；目标按钮仍由 allowedTarget/canExplore 的底线检查。 */
    fun dangerousScene(hint: VisionHint, config: RunConfig): String? = if (config.relaxed) null else dangerousScene(hint)
    fun dangerousScene(hint: VisionHint): String? = when (hint.scene.uppercase()) {
        "AD", "REWARDED_AD", "ADVERTISEMENT" -> "广告"
        "INSTALL", "DOWNLOAD" -> "安装"
        "PAYMENT", "CHECKOUT" -> "确认支付"
        "PAYOUT" -> "提现"
        "LOGIN", "ACCOUNT" -> "登录"
        "PERMISSION" -> "授予权限"
        "UNKNOWN" -> "无法判断页面"
        else -> null
    }
}
