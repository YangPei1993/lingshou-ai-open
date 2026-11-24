package com.lingshou.ai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 用户保存的规则模板（规则 + 按钮白名单），只存非秘密文本，与 AppConfig 同属普通配置。 */
object RuleTemplates {
    data class Template(val name: String, val rules: String, val labels: List<String>, val builtIn: Boolean = false)
    const val MAX = 30
    private const val PREFS = "explorer_templates"

    val builtIns = listOf(
        Template("离线沙盒示例", "同时存在“开始游戏”和“查看详情”按钮时，点击“开始游戏”。\n存在“下一关”按钮时，点击“下一关”。\n存在“返回游戏”按钮时，点击“返回游戏”。",
            listOf("开始游戏", "下一关", "返回游戏"), true),
        Template("闯关推进", "出现“下一关”时点击“下一关”。\n出现“继续”或“继续游戏”时点击它。\n加载中时等待“下一关”出现，最多 20 秒。",
            listOf("下一关", "继续", "继续游戏"), true),
        Template("列表浏览", "页面有可滚动列表时向下滚动。\n出现“查看详情”时点击“查看详情”，看完后返回。\n滚动到底部后停止。",
            listOf("查看详情", "返回"), true)
    )

    fun decode(raw: String?): List<Template> = runCatching {
        val arr = JSONArray(raw ?: "[]")
        (0 until minOf(arr.length(), MAX)).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val name = o.optString("name").trim().take(40); val rules = o.optString("rules").take(4000)
            val labels = o.optJSONArray("labels")?.let { l -> (0 until minOf(l.length(), 500)).map { l.optString(it).trim().take(160) }.filter { it.isNotEmpty() } } ?: emptyList()
            if (name.isEmpty() || rules.isBlank()) null else Template(name, rules, labels)
        }
    }.getOrDefault(emptyList())

    fun encode(list: List<Template>): String = JSONArray().apply {
        list.filter { !it.builtIn }.take(MAX).forEach { t ->
            put(JSONObject().put("name", t.name).put("rules", t.rules).put("labels", JSONArray(t.labels)))
        }
    }.toString()

    fun load(context: Context): List<Template> =
        decode(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("items", null))

    /** 同名覆盖；超过上限时拒绝新增，不静默删除旧模板。 */
    fun upsert(existing: List<Template>, t: Template): List<Template> {
        require(t.name.isNotBlank() && t.name.length <= 40) { "模板名称须为 1–40 个字符" }
        require(t.rules.isNotBlank() && t.rules.length <= 4000 && t.rules.lines().size <= 40) { "规则为空或超过 40 行 / 4000 字符" }
        val others = existing.filter { it.name != t.name }
        require(others.size < MAX) { "最多保存 $MAX 个模板，请先删除不用的模板" }
        return others + t
    }

    fun save(context: Context, list: List<Template>) {
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("items", encode(list)).commit()) { "模板保存失败" }
    }
}
