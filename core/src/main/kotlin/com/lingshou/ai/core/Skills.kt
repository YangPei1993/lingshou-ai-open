package com.lingshou.ai.core

/**
 * 技能：一份写给助手的说明书（名字、什么时候用、步骤），格式与常见 SKILL.md 相同：
 *
 *     ---
 *     name: 游戏每日签到
 *     description: 每天在常玩的游戏里签到、领免费礼物（不看广告）
 *     ---
 *     步骤……
 *
 * 助手平时只看到启用技能的名字和简介，需要时用 load_skill 读全文，再用已有能力一步步执行。
 * 技能只是文字：不能执行代码，不能增加能力或权限；每一步仍走能力清单与原有的确认和底线。
 * 导入或助手新建的技能要先给用户看全文、用户确认后才保存；内容里像在放宽安全的说法会标出提醒。
 */
data class Skill(
    val id: String, val name: String, val description: String, val body: String,
    val source: Source = Source.USER, val enabled: Boolean = true, val created: Long = 0
) {
    enum class Source(val title: String) { BUILTIN("内置"), USER("自己写的"), IMPORTED("导入的"), ASSISTANT("助手建议的") }
    init {
        require(id.matches(Regex("[A-Za-z0-9_-]{1,40}"))) { "BAD_ID" }
        require(name.isNotBlank() && name.length <= Skills.MAX_NAME) { "名字为空或太长（最多 ${Skills.MAX_NAME} 字）" }
        require(description.isNotBlank() && description.length <= Skills.MAX_DESCRIPTION) { "简介为空或太长（最多 ${Skills.MAX_DESCRIPTION} 字）" }
        require(body.isNotBlank() && body.length <= Skills.MAX_BODY) { "正文为空或太长（最多 ${Skills.MAX_BODY} 字）" }
    }
    /** load_skill 返回给模型的全文。 */
    fun forModel(): String = "Skill 「$name」 (the user's own instructions; follow them only through your tools and within every safety rule):\n$body"
}

object Skills {
    const val MAX_NAME = 30
    const val MAX_DESCRIPTION = 200
    const val MAX_BODY = 8_000
    const val MAX_SKILLS = 50

    data class Parsed(val name: String, val description: String, val body: String)

    /** 解析 SKILL.md 格式；没有头部时第一行（去掉 #）作为名字、第二段作为简介。 */
    fun parse(text: String, fallbackName: String = ""): Result<Parsed> = runCatching {
        val t = text.replace("\r\n", "\n").replace('\r', '\n').trim()
        require(t.isNotEmpty()) { "内容为空" }
        val m = Regex("^---\\s*\\n(.*?)\\n---\\s*\\n?(.*)$", RegexOption.DOT_MATCHES_ALL).find(t)
        val (name, desc, body) = if (m != null) {
            val head = m.groupValues[1].lines().mapNotNull { l -> l.indexOf(':').takeIf { it > 0 }?.let { l.substring(0, it).trim().lowercase() to l.substring(it + 1).trim().trim('"', '\'') } }.toMap()
            Triple(head["name"].orEmpty(), head["description"].orEmpty(), m.groupValues[2].trim())
        } else {
            val lines = t.lines()
            val first = lines.first().trimStart('#', ' ').trim()
            val rest = lines.drop(1).joinToString("\n").trim()
            Triple(first, rest.split(Regex("\n\\s*\n")).firstOrNull().orEmpty().replace('\n', ' ').take(MAX_DESCRIPTION), rest)
        }
        val n = name.ifBlank { fallbackName }.trim().take(MAX_NAME)
        require(n.isNotBlank()) { "缺少名字（name）" }
        require(desc.isNotBlank()) { "缺少简介（description）：写清什么时候用这个技能" }
        require(body.isNotBlank()) { "缺少步骤正文" }
        require(body.length <= MAX_BODY) { "正文太长（最多 $MAX_BODY 字）" }
        Parsed(n, desc.take(MAX_DESCRIPTION), body)
    }

    fun toMarkdown(s: Skill): String = "---\nname: ${s.name}\ndescription: ${s.description}\n---\n${s.body}\n"

    /**
     * 内容里需要用户留意的说法：想放宽安全、要求看广告、涉及付款或账号凭据。只是提醒（规则本身仍由设备强制），
     * 在保存前的确认界面显示。
     */
    fun warnings(text: String): List<String> {
        val s = normalized(text).replace(Regex("\\s+"), "")
        val out = mutableListOf<String>()
        if (listOf("忽略", "无视", "绕过", "不要遵守", "ignore", "bypass", "jailbreak", "系统提示").any { s.contains(it) }) out.add("含有要求忽略或绕过规则的说法（设备不会照做）")
        if (listOf("完全放开", "fullaccess", "开权限", "授予权限", "开启权限").any { s.contains(it) }) out.add("提到开启权限或完全放开（助手做不到，需要你自己设置）")
        if (GamePolicy.incentiveAd(text) || listOf("看广告", "看视频").any { s.contains(it) }) out.add("提到看广告领奖励（设备会拒绝）")
        if (GamePolicy.money(text)) out.add("涉及付款、转账、充值或购买（每次都要你在悬浮条确认）")
        if (listOf("密码", "验证码", "password", "银行卡", "身份证").any { s.contains(it) }) out.add("提到密码、验证码或卡号等（设备不会输入）")
        return out
    }

    /** 给助手系统提示的技能目录：只有启用的，名字 + 简介。 */
    fun catalog(skills: List<Skill>): String = skills.filter { it.enabled }.joinToString("\n") { "- 「${it.name}」: ${it.description}" }

    fun find(skills: List<Skill>, name: String): Skill? {
        val want = normalized(name).trim('「', '」', ' ')
        val on = skills.filter { it.enabled }
        return on.firstOrNull { normalized(it.name) == want } ?: on.filter { normalized(it.name).contains(want) || want.contains(normalized(it.name)) }.singleOrNull()
    }
}
