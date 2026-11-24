package com.lingshou.ai

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import com.lingshou.ai.core.Skill
import com.lingshou.ai.core.Skills
import org.json.JSONObject
import java.io.File

/**
 * 技能的本机存储：内置技能写在代码里（只能停用，不能删除），用户的技能每个一个 JSON 文件，放在应用私有目录。
 * 不导出、不上传；助手只在需要时把某个技能的全文发给模型。
 */
object SkillStore {
    private val lock = Any()
    @Volatile var version = 0; private set
    private fun dir(ctx: Context) = File(ctx.filesDir, "skills").apply { mkdirs() }
    private fun file(ctx: Context, id: String): AtomicFile {
        require(id.matches(Regex("[A-Za-z0-9_-]{1,40}")))
        return AtomicFile(File(dir(ctx), "$id.json"))
    }
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("explorer_v5", Context.MODE_PRIVATE)

    val builtins: List<Skill> = listOf(
        Skill("builtin-game-signin", "游戏每日签到", "每天在常玩的游戏里签到、领取免费礼物和每日奖励（不看广告）", """
1. 问清要签到哪些游戏；没说就查知识库里有没有“常玩游戏”清单。
2. 每个游戏单独用 run_screen_task 执行一次，目标写成：“打开<游戏名>，关掉弹窗和公告，找到签到、每日礼物、福利或活动入口，领取所有免费的奖励；需要看广告或视频才能领的跳过；领完回到主界面并说明领到了什么”。
3. 汇总每个游戏的结果：领到了什么、哪些因为要看广告被跳过、哪些没找到入口。
4. 如果用户想每天自动做，用 create_schedule 为每个游戏建一个定时任务（默认早上 8 点）。
""".trim(), Skill.Source.BUILTIN),
        Skill("builtin-research-note", "查资料并记下来", "在某个应用里查一类信息（比如攻略、评测、价格对比），整理成要点存进知识库", """
1. 弄清要查什么、在哪个应用查（没说就选最合适的，比如小红书、浏览器）、要几条。
2. 先用 search_knowledge 看知识库里是不是已经有了；有就直接回答。
3. 用 run_screen_task 去查，目标写清：“在<应用>搜索<关键词>，打开前 N 条，记录每条的标题和要点，最后汇总”。
4. 把结果整理成要点，用 add_knowledge 存进知识库（标题写清主题和日期）。
5. 回答用户：要点、来源、是否已存入知识库。
""".trim(), Skill.Source.BUILTIN),
        Skill("builtin-routine", "安排固定的日常任务", "用户想让某件事每天或每周固定时间自动做时，帮他确认细节并建好定时任务", """
1. 确认在哪个应用、具体做什么，以及怎么重复：周期（每天或每周几的几点）、间隔（每隔多久，最短 15 分钟）、还是到点（某个日期时间只跑一次）。缺什么就问，不要猜时间。
2. 先用 list_schedules 看看有没有重复的；有就告诉用户并问要不要替换。
3. 用 create_schedule 创建，目标要写清应用名和完成标准。
4. 告诉用户：手机需要亮屏解锁时才会开始，锁屏会等最多 2 小时；可以在「设置 → 定时任务」里随时停用。
""".trim(), Skill.Source.BUILTIN),
    )

    private fun builtinEnabled(ctx: Context, id: String) = id !in prefs(ctx).getStringSet("disabledBuiltinSkills", emptySet()).orEmpty()

    fun list(ctx: Context): List<Skill> = synchronized(lock) {
        builtins.map { it.copy(enabled = builtinEnabled(ctx, it.id)) } +
            (dir(ctx).listFiles() ?: emptyArray()).filter { it.name.endsWith(".json") }.mapNotNull { f ->
                runCatching { JSONObject(String(AtomicFile(f).readFully(), Charsets.UTF_8)).let { o ->
                    Skill(o.getString("id"), o.getString("name"), o.getString("description"), o.getString("body"),
                        runCatching { Skill.Source.valueOf(o.optString("source")) }.getOrDefault(Skill.Source.USER).takeIf { it != Skill.Source.BUILTIN } ?: Skill.Source.USER,
                        o.optBoolean("enabled", true), o.optLong("created")) } }.getOrNull()
            }.sortedBy { it.created }
    }

    /** 保存用户确认过的技能；同名的视为更新。 */
    fun save(ctx: Context, name: String, description: String, body: String, source: Skill.Source): Skill = synchronized(lock) {
        require(source != Skill.Source.BUILTIN)
        val existing = list(ctx)
        check(builtins.none { it.name == name.trim() }) { "和内置技能重名，请换个名字" }
        val same = existing.firstOrNull { it.source != Skill.Source.BUILTIN && it.name == name.trim() }
        check(same != null || existing.count { it.source != Skill.Source.BUILTIN } < Skills.MAX_SKILLS) { "最多 ${Skills.MAX_SKILLS} 个技能" }
        val s = Skill(same?.id ?: java.util.UUID.randomUUID().toString().replace("-", "").take(20), name.trim(), description.trim(), body.trim(),
            source, true, same?.created ?: System.currentTimeMillis())
        write(ctx, s); s
    }

    fun edit(ctx: Context, original: Skill, name: String, description: String, body: String): Skill = synchronized(lock) {
        val all = list(ctx)
        val current = all.firstOrNull { it.id == original.id } ?: error("技能已删除")
        check(current.source != Skill.Source.BUILTIN) { "请复制内置技能后编辑" }
        check(current == original) { "技能已更新，请重新打开" }
        val title = name.trim()
        check(all.none { it.id != current.id && it.name == title }) { "技能名字已存在，请换个名字" }
        current.copy(name = title, description = description.trim(), body = body.trim()).also { write(ctx, it) }
    }

    fun setEnabled(ctx: Context, s: Skill, on: Boolean) = synchronized(lock) {
        if (s.source == Skill.Source.BUILTIN) {
            val set = prefs(ctx).getStringSet("disabledBuiltinSkills", emptySet()).orEmpty().toMutableSet().apply { if (on) remove(s.id) else add(s.id) }
            check(prefs(ctx).edit().putStringSet("disabledBuiltinSkills", set).commit()) { "保存失败" }
            version++
        } else {
            val current = list(ctx).firstOrNull { it.id == s.id } ?: error("技能已删除")
            write(ctx, current.copy(enabled = on))
        }
    }

    fun delete(ctx: Context, s: Skill) = synchronized(lock) { if (s.source != Skill.Source.BUILTIN) { file(ctx, s.id).delete(); version++ } }

    /** 读取用户选的 .md 文件并解析（不保存，先给用户看）。 */
    fun readFile(ctx: Context, uri: Uri): Pair<String, String> {
        val name = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null }?.substringBeforeLast('.') ?: ""
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("无法读取文件")
        check(bytes.size <= Skills.MAX_BODY * 4 + 2_000) { "文件太大" }
        return name to String(bytes, Charsets.UTF_8)
    }

    private fun write(ctx: Context, s: Skill) {
        val f = file(ctx, s.id)
        val out = f.startWrite()
        try {
            out.write(JSONObject().put("id", s.id).put("name", s.name).put("description", s.description).put("body", s.body)
                .put("source", s.source.name).put("enabled", s.enabled).put("created", s.created).toString().toByteArray(Charsets.UTF_8))
            f.finishWrite(out)
        } catch (e: Exception) { f.failWrite(out); throw e }
        version++
    }
}
