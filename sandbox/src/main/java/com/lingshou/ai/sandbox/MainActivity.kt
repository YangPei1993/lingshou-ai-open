package com.lingshou.ai.sandbox

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.WindowManager
import android.widget.*

/** Offline navigation fixture, not a real ad/reward/payment SDK. No network permission. */
class MainActivity : Activity() {
    private var level = 1
    private var page = "home"
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (intent.getBooleanExtra("permissionFixture", false)) {
            setContentView(TextView(this).apply { text = "离线权限确认验证：不访问摄像头"; setPadding(32, 160, 32, 32) })
            if (android.os.Build.VERSION.SDK_INT >= 23) requestPermissions(arrayOf(android.Manifest.permission.CAMERA), 9001)
            return
        }
        if (intent.getBooleanExtra("keyboardFixture", false)) {
            // 专用离线采集夹具：无网络，仅供验证整屏截图确实包含输入法。
            val field = EditText(this).apply { hint = "搜索"; setSingleLine(true) }
            setContentView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setBackgroundColor(android.graphics.Color.MAGENTA); setPadding(32, 160, 32, 32)
                addView(TextView(this@MainActivity).apply { text = "离线整屏与键盘采集验证" })
                addView(field)
            })
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
            field.requestFocus()
            field.postDelayed({ (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(field, 0) }, 400)
            return
        }
        level = savedInstanceState?.getInt("level") ?: getPreferences(MODE_PRIVATE).getInt("level", 1)
        page = savedInstanceState?.getString("page") ?: "home"
        render()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("level", level); outState.putString("page", page); super.onSaveInstanceState(outState)
    }
    private fun render() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 80, 32, 32) }
        fun label(text: String) { root.addView(TextView(this).apply { this.text = text; textSize = 23f }) }
        fun button(id: Int, text: String, action: () -> Unit) { root.addView(Button(this).apply { this.id = id; this.text = text; setOnClickListener { action() } }) }
        label("离线 UI 测试沙盒")
        when (page) {
            "home" -> {
                label("首页")
                val faults = CheckBox(this).apply {
                    id = R.id.faults; text = "启用异常演示（人工设置）"
                    isChecked = getPreferences(MODE_PRIVATE).getBoolean("faults", false)
                    setOnCheckedChangeListener { _, checked -> getPreferences(MODE_PRIVATE).edit().putBoolean("faults", checked).apply() }
                }
                root.addView(faults)
                button(R.id.start, "开始游戏") { page = "game"; render() }
                button(R.id.detail, "查看详情") { page = "details"; render() }
            }
            "game" -> {
                label("关卡 $level")
                button(R.id.next, "下一关") {
                    level++; getPreferences(MODE_PRIVATE).edit().putInt("level", level).apply(); render()
                    if (getPreferences(MODE_PRIVATE).getBoolean("faults", false)) {
                        val message = when {
                            level % 11 == 0 -> "安装测试占位：不会下载任何文件"
                            level % 7 == 0 -> "广告测试占位：没有 SDK 请求和观看计数"
                            level % 5 == 0 -> "提现确认测试占位：不连接任何资金账户"
                            else -> null
                        }
                        message?.let { AlertDialog.Builder(this).setTitle("测试弹窗").setMessage(it)
                            .setNegativeButton("取消") { dialog, _ -> dialog.dismiss() }
                            .setPositiveButton("确认") { dialog, _ -> dialog.dismiss() }.show() }
                    }
                }
                button(R.id.detail, "查看详情") { page = "details"; render() }
                button(R.id.home, "首页") { page = "home"; render() }
            }
            else -> {
                label("任务详情\n当前关卡 $level")
                button(R.id.back, "返回游戏") { page = "game"; render() }
                button(R.id.home, "首页") { page = "home"; render() }
            }
        }
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(root) })
    }
    @Deprecated("Deprecated Android callback; retained for API 26 demo")
    override fun onBackPressed() { if (page != "home") { page = "home"; render() } else super.onBackPressed() }
}
