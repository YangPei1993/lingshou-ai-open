package com.lingshou.ai.core

/**
 * Conservative heuristics, not proof of safety. Unlabelled controls are never tapped, except by an Agent/rule
 * decision in relaxed or full-access mode on a fully read page with no risky text at all (see [unlabeledTapOk]).
 */
object GamePolicy {
    enum class Scene { NORMAL, AD, INSTALL, PAYOUT, PAYMENT, PERMISSION, LOGIN, UNKNOWN }
    private fun contains(s: String, vararg words: String) = words.any { s.contains(it) }
    fun scene(o: Observation): Scene {
        val s = normalized(o.labels.joinToString(" "))
        return when {
            contains(s, "提现", "withdraw", "cash out", "收款账户", "银行卡") -> Scene.PAYOUT
            contains(s, "确认支付", "立即支付", "提交订单", "付款", "confirm payment", "checkout", "purchase", "转账") -> Scene.PAYMENT
            contains(s, "安装", "立即下载", "install", "download apk", "应用商店") -> Scene.INSTALL
            contains(s, "广告", "观看视频", "激励视频", "sponsored", "watch ad", "rewarded") -> Scene.AD
            contains(s, "允许访问", "授予权限", "allow access", "grant permission", "是否允许", "同意协议") -> Scene.PERMISSION
            contains(s, "登录", "验证码", "password", "log in", "sign in", "account sign") -> Scene.LOGIN
            contains(s, "无法判断页面", "unknown unsafe screen") -> Scene.UNKNOWN
            else -> Scene.NORMAL
        }
    }
    fun safeDismiss(t: Target): Boolean = t.enabled && t.clickable && !t.sensitive &&
        normalized(t.label) in setOf("关闭", "取消", "稍后", "暂不", "返回", "close", "cancel", "not now", "back")
    fun dangerous(text: String): Boolean {
        val s = normalized(text)
        return contains(s, "支付", "购买", "付款", "提现", "转账", "删除", "注销", "充值", "领取", "奖励", "广告", "下载", "安装", "订阅", "授权", "允许", "确认", "同意", "提交", "发送", "分享", "登录", "密码", "permission", "buy", "pay", "delete", "purchase", "reward", "watch ad", "install", "download", "subscribe", "allow", "confirm", "submit", "send", "share", "login", "password")
    }
    /**
     * 宽松模式下仍保留的底线：按钮自身文字表示付款、转账、发送、删除、登录、授权或安装时，永不点击。
     * 只看目标按钮本身，不再因页面其他文字（如消息预览）阻塞整页。
     */
    fun irreversible(text: String): Boolean {
        val label = normalized(text)
        return money(label) || contains(label, "支付", "付款", "转账", "红包", "提现", "充值", "购买", "下单", "发送", "删除", "清空", "注销",
            "登录", "密码", "授权", "允许", "安装", "下载", "pay", "purchase", "buy", "transfer", "send", "delete",
            "install", "download", "login", "log in", "sign in", "password", "allow", "grant")
    }
    private val moneyReadOnly = Regex(
        "(?:(?:查看)?(?:支付|付款|转账|红包|充值|购买|订单|提现|交易)?(?:记录|明细|账单(?:明细)?|历史)|" +
            "已支付|已付款|已收款|领红包|领取红包|拆红包|抢红包|查看红包|收款|收钱|" +
            "(?:view\\s+)?(?:payment|transfer|purchase|order|transaction|withdrawal)\\s+(?:history|details)|receive money)"
    )
    private val moneyEnglish = Regex(
        "\\b(?:pay|confirm payment|make (?:a )?payment|transfer|send money|send (?:a )?red packet|top[ -]?up|" +
            "purchase|buy|place (?:an )?order|checkout|check out|withdraw|cash out|subscribe|enable auto[ -]?pay)\\b"
    )
    private val moneyLabelSeparator = Regex("[·•|\\n]")
    /**
     * 完全放开时唯一需要用户确认的按钮：会让钱转出去的动作（付款、转账、发红包、充值、购买、下单、提现、开通免密）。
     * 查看类（记录、明细、账单）、收钱类（领/拆/抢红包、收款）和名称里恰好带这些字的（支付宝）不算。
     */
    fun money(text: String): Boolean = normalized(text).split(moneyLabelSeparator).any { part ->
        val body = part.trim().replace("支付宝", "")
        body.isNotBlank() && !moneyReadOnly.matches(body) &&
            (contains(body, "支付", "付款", "转账", "汇款", "发红包", "塞钱", "充值", "购买", "下单",
                "提交订单", "结算", "提现", "免密", "开通自动续费") || moneyEnglish.containsMatchIn(body))
    }
    /**
     * 激励广告入口（看视频/看广告领奖励、翻倍等）：任何模式都不点，包括宽松与完全放开。普通的“领取”“签到”不算。
     */
    fun incentiveAd(text: String): Boolean {
        val label = normalized(text)
        if (contains(label, "watch ad", "watch an ad", "rewarded")) return true
        val watch = contains(label, "看视频", "看广告", "观看视频", "观看广告", "激励视频")
        val prize = contains(label, "领", "奖励", "翻倍", "双倍", "x2", "×2")
        return watch && prize
    }
    enum class Verdict { ALLOW, ASK, DENY }
    /** 点击判定：完全放开时只有钱款类按钮需要确认；其余模式沿用 canExplore。 */
    fun clickVerdict(t: Target, config: RunConfig): Verdict = when {
        !t.clickable || !t.enabled || t.sensitive || t.label.isBlank() || incentiveAd(t.label) -> Verdict.DENY
        config.fullAccess && config.rulesText.isNotBlank() -> if (money(t.label)) Verdict.ASK else Verdict.ALLOW
        canExplore(t, config) -> Verdict.ALLOW
        else -> Verdict.DENY
    }
    /** 页面级检查（风险关键词、可见输入框）。宽松模式不做页面级阻塞，但输入框本身仍不会被点击或读取文字。 */
    fun pageSafe(o: Observation, config: RunConfig): Boolean = config.relaxed ||
        (!o.hasSensitiveInput && o.targets.none { it.sensitive } && scene(o) == Scene.NORMAL)
    /** 控件树被截断（节点过多/层级过深/个别节点不可读）时：严格模式阻塞，宽松模式只用已读到的部分。 */
    fun observationUsable(o: Observation, config: RunConfig): Boolean =
        (!PermissionPrompts.controller(o.packageName) || config.fullAccess && config.permissionPrompt != null &&
            o.packageName == config.targetPackage && PermissionPrompts.recognized(o.packageName, config.permissionPrompt.activity)) &&
        (o.complete || config.relaxed)
    /** 规则模式的页面阻塞原因；null 表示可以继续。 */
    fun ruleBlock(o: Observation, config: RunConfig): String? = when {
        config.relaxed -> null
        o.hasSensitiveInput || o.targets.any { it.sensitive } -> "RULE_SENSITIVE_INPUT"
        scene(o) != Scene.NORMAL -> "RULE_UNSAFE_SCENE"
        else -> null
    }
    fun canExplore(t: Target, config: RunConfig): Boolean {
        if (!t.clickable || !t.enabled || t.sensitive || t.label.isBlank()) return false
        if (incentiveAd(t.label)) return false
        if (config.relaxed) return !irreversible(t.label)
        if (dangerous(t.label)) return false
        return config.allowLabels.any { normalized(it) == normalized(t.label) } ||
            (t.resourceId.isNotEmpty() && t.resourceId in config.allowResourceIds)
    }
    /**
     * 没有文字的控件（如相册里的照片缩略图）：看不出它是什么，底线无法按文字判断。只在以下条件全部满足时允许点击：
     * 规则/Agent 决策、宽松或完全放开、控件可点且不是输入框或敏感控件、控件树完整读到、页面有可读文字（不是纯画布），
     * 且整页（控件文字、页面文字、输入框提示）没有任何付款、发送、删除、登录、授权、安装、广告类文字，页面场景正常。
     * 页面上只要出现这类文字，无字控件一律不点（可能就是那个按钮的图标）。
     */
    fun unlabeledTapOk(t: Target, o: Observation, config: RunConfig): Boolean {
        if (!config.relaxed || !t.label.isBlank() || !t.clickable || !t.enabled || t.sensitive || t.editable) return false
        if (!o.complete || o.hasSensitiveInput || o.targets.any { it.sensitive }) return false
        if (o.labels.count { it.isNotBlank() } < MIN_PAGE_TEXTS || scene(o) != Scene.NORMAL) return false
        val texts = o.labels + o.targets.flatMap { listOf(it.label, it.hint) }
        return texts.none { it.isNotBlank() && (irreversible(it) || money(it) || incentiveAd(it)) }
    }
    private const val MIN_PAGE_TEXTS = 3
    /** Run again against a FRESH snapshot immediately before dispatch. */
    /** atDispatch：执行器派发前的最终复核，需确认的动作必须已经被用户允许。 */
    fun permits(a: Action, o: Observation, config: RunConfig, atDispatch: Boolean = false): Boolean {
        if (o.packageName != config.targetPackage || !observationUsable(o, config)) return false
        if (atDispatch && a.confirmed && (a.confirmedContentId.isBlank() || a.confirmedContentId != o.contentId)) return false
        if (config.permissionPrompt != null && a.kind in setOf(ActionKind.TYPE, ActionKind.OPEN_APP, ActionKind.RELAUNCH)) return false
        val relaxedRule = a.purpose == "rule" && config.relaxed
        if (!relaxedRule && o.hasSensitiveInput) return false
        if (a.purpose == "rule" && ruleBlock(o, config) != null) return false
        if (a.kind == ActionKind.BACK) return a.purpose != "rule" || a.pageId == o.pageId
        // 跨应用：只能打开用户为本次任务选择的其他应用（精确包名），不含当前应用与控制器自身。
        if (a.kind == ActionKind.OPEN_APP) return a.purpose == "rule" && a.pageId == o.pageId && a.text in config.extraPackages &&
            !AppMatcher.blocked(a.text)
        if (a.pageId != o.pageId) return false
        val t = o.targets.firstOrNull { it.key == a.targetKey } ?: return false
        return when (a.kind) {
            ActionKind.CLICK -> if (a.purpose == "dismiss") safeDismiss(t)
                else if (a.purpose == "rule" && t.label.isBlank()) unlabeledTapOk(t, o, config)
                else if (a.purpose == "rule" && config.fullAccess) clickVerdict(t, config).let { it == Verdict.ALLOW || it == Verdict.ASK && (a.confirmed || !atDispatch) }
                else (relaxedRule || scene(o) == Scene.NORMAL) && canExplore(t, config)
            ActionKind.SCROLL_FORWARD, ActionKind.SCROLL_BACKWARD -> (relaxedRule || scene(o) == Scene.NORMAL) && t.scrollable && t.enabled && !t.sensitive
            // 提交键不可用时只输入不提交（执行器处理），不因此拒绝整次输入。
            ActionKind.TYPE -> relaxedRule && t.enabled && TypingPolicy.check(config, t, a.text).let {
                it == TypingPolicy.Verdict.ALLOW || it == TypingPolicy.Verdict.ASK && (a.confirmed || !atDispatch) }
            else -> false
        }
    }
}
