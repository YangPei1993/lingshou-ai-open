package com.lingshou.ai.core

/**
 * 跨应用规划的本机部分：从目标文字里找出提到的已安装应用，或把模型说的应用名解析为包名。
 * 只在手机上用本机应用列表计算，已安装应用列表不发送给模型。
 */
object AppMatcher {
    data class App(val label: String, val pkg: String)
    private fun norm(s: String) = s.trim().lowercase().replace(Regex("\\s+"), "")

    /** 系统安装器、权限控制等永不由 Agent 打开。 */
    fun blocked(pkg: String): Boolean = pkg.equals("com.android.settings", ignoreCase = true) || PermissionPrompts.controller(pkg) ||
        listOf("packageinstaller", "permissioncontroller", "com.android.vending.billing")
        .any { pkg.lowercase().contains(it) }

    /** 目标里提到的应用（按出现顺序，重叠时取更长的名字）；名字至少 2 个字符。 */
    fun inGoal(goal: String, apps: List<App>): List<String> {
        val text = norm(goal)
        val hits = apps.filter { norm(it.label).length >= 2 && !blocked(it.pkg) }
            .mapNotNull { a -> text.indexOf(norm(a.label)).takeIf { it >= 0 }?.let { Triple(it, it + norm(a.label).length, a.pkg) } }
            .sortedWith(compareBy({ it.first }, { -(it.second - it.first) }))
        val out = mutableListOf<String>(); var covered = -1
        for ((start, end, pkg) in hits) {
            if (start < covered || pkg in out) continue
            out.add(pkg); covered = end
        }
        return out
    }

    /** 模型给的应用名或包名 → 包名：先精确匹配，再唯一的包含匹配；不确定时返回 null。 */
    fun resolve(name: String, apps: List<App>): String? {
        val n = norm(name)
        if (n.isEmpty()) return null
        val usable = apps.filterNot { blocked(it.pkg) }
        usable.firstOrNull { it.pkg.lowercase() == n }?.let { return it.pkg }
        val exactNames = usable.filter { norm(it.label) == n }
        if (exactNames.size > 1) return null
        exactNames.singleOrNull()?.let { return it.pkg }
        val partial = usable.filter { norm(it.label).length >= 2 && (norm(it.label).contains(n) || n.contains(norm(it.label))) }
        return partial.singleOrNull()?.pkg
    }
}
