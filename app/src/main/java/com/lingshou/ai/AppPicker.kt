package com.lingshou.ai

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.*

/** 已安装应用选择器与应用名称/图标查询；设置页与会话页共用。 */
object AppPicker {
    private fun afterChange(onChange: () -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) { onChange() }
    }

    /** Searchable picker showing each launchable app's icon, name and package. */
    fun show(activity: Activity, ui: Ui, onError: (String) -> Unit, onPick: (String) -> Unit) {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION") val all = activity.packageManager.queryIntentActivities(intent, 0)
            .distinctBy { it.activityInfo.packageName }.filter { it.activityInfo.packageName != activity.packageName }
            .map { Triple(it.loadLabel(activity.packageManager)?.toString() ?: it.activityInfo.packageName, it.activityInfo.packageName, it) }
            .sortedWith(compareBy({ it.second != AppConfig.DEMO }, { it.first.lowercase() })).take(300)
        if (all.isEmpty()) { onError("未找到可启动的应用，请手动输入包名"); return }
        val icons = HashMap<String, Drawable>()
        var shown = all
        val d = Dialog(activity)
        val box = ui.column(18).apply { background = ui.rounded(ui.card, 24) }
        box.addView(ui.label("选择要测试的 App", 18f, ui.text, bold = true), ui.lp(bottom = 12))
        val search = ui.input("搜索名称或包名")
        box.addView(search, ui.lp(bottom = 8))
        val adapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(position: Int) = shown[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val r = (convertView as? LinearLayout) ?: ui.row().apply {
                    setPadding(ui.dp(6), ui.dp(10), ui.dp(6), ui.dp(10))
                    addView(ImageView(context), LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)))
                    val t = ui.column()
                    t.addView(ui.label("", 15f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                    t.addView(ui.label("", 12f, ui.muted).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
                    addView(t, ui.weighted(start = 14))
                }
                val (name, pkg, info) = shown[position]
                (r.getChildAt(0) as ImageView).setImageDrawable(icons.getOrPut(pkg) { info.loadIcon(activity.packageManager) })
                val t = r.getChildAt(1) as LinearLayout
                (t.getChildAt(0) as TextView).text = if (pkg == AppConfig.DEMO) "内置离线沙盒（推荐先用它试跑）" else name
                (t.getChildAt(1) as TextView).text = pkg
                return r
            }
        }
        val list = ListView(activity).apply {
            this.adapter = adapter; divider = ColorDrawable(ui.line); dividerHeight = 1; selector = ColorDrawable(ui.soft(ui.primary, 0x18))
            setOnItemClickListener { _, _, position, _ -> onPick(shown[position].second); d.dismiss() }
        }
        box.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (activity.resources.displayMetrics.heightPixels * 0.55).toInt()))
        search.addTextChangedListener(afterChange {
            val q = search.text.toString().trim().lowercase()
            shown = if (q.isEmpty()) all else all.filter { it.first.lowercase().contains(q) || it.second.lowercase().contains(q) }
            adapter.notifyDataSetChanged()
        })
        box.addView(ui.button("取消", Ui.Style.GHOST) { d.dismiss() }, ui.lp(top = 6))
        d.setContentView(box)
        d.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        d.window?.setLayout((activity.resources.displayMetrics.widthPixels * 0.92).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        d.show()
    }


    /** 本机可启动应用（名称、包名），不含本应用；只在本机用于匹配，不发送给模型。 */
    fun launchable(ctx: Context): List<com.lingshou.ai.core.AppMatcher.App> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION") return runCatching { ctx.packageManager.queryIntentActivities(intent, 0) }.getOrDefault(emptyList())
            .distinctBy { it.activityInfo.packageName }.filter { it.activityInfo.packageName != ctx.packageName && it.activityInfo.packageName != AppConfig.DEMO }
            .map { com.lingshou.ai.core.AppMatcher.App(it.loadLabel(ctx.packageManager)?.toString().orEmpty(), it.activityInfo.packageName) }
    }

    // 界面线程和助手的后台线程都会读，加锁。
    private val cache = HashMap<String, Pair<String, Drawable>?>()
    fun clearCache() = synchronized(cache) { cache.clear() }
    fun info(ctx: Context, pkg: String): Pair<String, Drawable>? {
        if (pkg.isBlank()) return null
        return synchronized(cache) {
            cache.getOrPut(pkg) {
                runCatching {
                    val info = ctx.packageManager.getApplicationInfo(pkg, 0)
                    ctx.packageManager.getApplicationLabel(info).toString() to ctx.packageManager.getApplicationIcon(info)
                }.getOrNull()
            }
        }
    }

    /** 显示用的应用名：离线沙盒、未选择和已卸载的应用都有可读的名字。 */
    fun label(ctx: Context, pkg: String): String = when {
        pkg == AppConfig.DEMO -> "离线沙盒"
        pkg.isBlank() -> "选择应用"
        else -> info(ctx, pkg)?.first ?: pkg
    }
}
