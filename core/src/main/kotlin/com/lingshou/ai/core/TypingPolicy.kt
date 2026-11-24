package com.lingshou.ai.core

/** 文字输入权限：用户在设置里选择，越往下越宽，放开需要确认。 */
enum class TypingPermission(val title: String) {
    OFF("关闭"),
    SEARCH_ONLY("仅搜索"),
    ASK_EACH("逐次确认"),
    ALLOW("直接输入")
}

/**
 * 输入门禁。任何权限下都不变的底线：只在宽松模式；不碰密码、验证码、支付、卡号、证件类输入框；
 * 不输入长数字串（卡号、证件号、手机号）；提交键只对搜索框生效（避免在聊天框里回车发送）。
 */
object TypingPolicy {
    enum class Verdict { ALLOW, ASK, DENY }
    const val MAX_TEXT = 4000
    const val MAX_SEARCH_TEXT = 200
    // 提示文字按子串匹配（中文词）；资源 ID 按单词匹配，避免 “input” 之类误中 “pin”。
    private val forbiddenHint = listOf("密码", "验证码", "校验码", "动态码", "支付", "付款", "银行卡", "卡号", "身份证", "证件", "安全码",
        "password", "verification code", "one-time", "card number", "cvv")
    private val forbiddenIdWords = setOf("password", "passwd", "pwd", "otp", "code", "pin", "cvv", "card", "idcard", "verify", "captcha", "payment", "pay")
    private val searchHint = listOf("搜", "查找", "search", "find")
    private val searchIdWords = setOf("search", "query", "keyword", "keywords", "find", "searchbar", "searchbox")

    private fun idWords(id: String): Set<String> = id.substringAfter(":id/").replace(Regex("([a-z])([A-Z])"), "$1 $2")
        .lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()
    fun isSearchField(t: Target): Boolean {
        val hint = normalized(t.hint + " " + t.label)
        return searchHint.any { hint.contains(it) } || idWords(t.resourceId).any { it in searchIdWords }
    }
    /** 拒绝原因码；null 表示输入框本身可用。 */
    fun fieldProblem(t: Target): String? = when {
        !t.editable -> "NOT_EDITABLE"
        forbiddenHint.any { normalized(t.hint).contains(it) } || idWords(t.resourceId).any { it in forbiddenIdWords } -> "SENSITIVE_FIELD"
        else -> null
    }
    fun fieldAllowed(t: Target): Boolean = fieldProblem(t) == null
    fun textAllowed(text: String): Boolean = text.isNotBlank() && text.length <= MAX_TEXT && !Regex("\\d{6,}").containsMatchIn(text)
    /** 完全放开：允许手机号等短数字，仍拒绝像卡号/证件号的长数字串。 */
    private fun textAllowedFull(text: String): Boolean = text.isNotBlank() && text.length <= MAX_TEXT && !Regex("\\d{13,}").containsMatchIn(text)
    fun submitAllowed(t: Target): Boolean = isSearchField(t)
    /** 完全放开时任何非敏感输入框都可以按回车/提交（例如发送消息）。 */
    fun submitAllowed(config: RunConfig, t: Target): Boolean = if (config.fullAccess) fieldAllowed(t) else isSearchField(t)

    /** 具体拒绝原因，反馈给模型；null 表示允许（或需要逐次确认）。 */
    fun denial(config: RunConfig, t: Target, text: String): String? = if (config.fullAccess) when {
        fieldProblem(t) != null -> fieldProblem(t)
        text.length > (if (isSearchField(t)) MAX_SEARCH_TEXT else MAX_TEXT) -> "TEXT_TOO_LONG"
        !textAllowedFull(text) -> "TEXT_NOT_ALLOWED"
        else -> null
    } else when {
        !config.relaxed -> "NEEDS_RELAXED_MODE"
        config.typingPermission == TypingPermission.OFF -> "TYPING_OFF"
        fieldProblem(t) != null -> fieldProblem(t)
        text.length > (if (isSearchField(t)) MAX_SEARCH_TEXT else MAX_TEXT) -> "TEXT_TOO_LONG"
        !textAllowed(text) -> "TEXT_NOT_ALLOWED"
        config.typingPermission == TypingPermission.SEARCH_ONLY && !isSearchField(t) -> "SEARCH_ONLY_NOT_SEARCH_FIELD"
        config.typingPermission == TypingPermission.SEARCH_ONLY && !normalized(config.primaryGoal).contains(normalized(text)) -> "SEARCH_ONLY_TEXT_NOT_IN_GOAL"
        else -> null
    }

    fun check(config: RunConfig, t: Target, text: String): Verdict = when {
        denial(config, t, text) != null -> Verdict.DENY
        !config.fullAccess && config.typingPermission == TypingPermission.ASK_EACH -> Verdict.ASK
        else -> Verdict.ALLOW
    }
}
