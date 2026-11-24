package com.lingshou.ai

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*

/** Light/dark palette and small view builders; plain framework widgets, no AndroidX. */
class Ui(val ctx: Context) {
    val dark = ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    val bg = if (dark) 0xFF0F1115.toInt() else 0xFFF3F4F8.toInt()
    val card = if (dark) 0xFF1A1D24.toInt() else Color.WHITE
    val field = if (dark) 0xFF232731.toInt() else 0xFFF5F6FA.toInt()
    val line = if (dark) 0xFF2D323D.toInt() else 0xFFE6E8EF.toInt()
    val text = if (dark) 0xFFF2F3F7.toInt() else 0xFF15171C.toInt()
    val muted = if (dark) 0xFF9AA0AE.toInt() else 0xFF6B7180.toInt()
    val primary = if (dark) 0xFF8B8CFF.toInt() else 0xFF4F46E5.toInt()
    val onPrimary = if (dark) 0xFF101028.toInt() else Color.WHITE
    val primarySoft = if (dark) 0xFF262A4A.toInt() else 0xFFEEEEFF.toInt()
    val green = if (dark) 0xFF4ADE80.toInt() else 0xFF16A34A.toInt()
    val amber = if (dark) 0xFFFBBF24.toInt() else 0xFFD97706.toInt()
    val red = if (dark) 0xFFF87171.toInt() else 0xFFDC2626.toInt()
    val grey = if (dark) 0xFF6B7180.toInt() else 0xFF9AA0AE.toInt()

    fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
    fun soft(color: Int, alpha: Int = 0x22) = (color and 0x00FFFFFF) or (alpha shl 24)

    fun rounded(color: Int, radius: Int, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        if (stroke > 0) setStroke(dp(stroke), strokeColor)
    }
    fun pressable(color: Int, radius: Int, stroke: Int = 0, strokeColor: Int = 0) =
        RippleDrawable(ColorStateList.valueOf(soft(text, 0x1F)), rounded(color, radius, stroke, strokeColor), rounded(Color.WHITE, radius))

    fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(w, h).apply { topMargin = dp(top); bottomMargin = dp(bottom) }
    fun weighted(weight: Float = 1f, start: Int = 0) =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight).apply { marginStart = dp(start) }

    fun column(padding: Int = 0) = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(padding), dp(padding), dp(padding), dp(padding)) }
    fun row() = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    fun label(value: CharSequence, size: Float = 14f, color: Int = text, bold: Boolean = false) = TextView(ctx).apply {
        text = value; textSize = size; setTextColor(color); setLineSpacing(0f, 1.15f)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    /** White rounded card with a title and an optional trailing view. Returns the body to add content to. */
    fun card(parent: LinearLayout, title: String? = null, subtitle: String? = null, trailing: View? = null): LinearLayout {
        val box = column(18).apply { background = rounded(card, 20, if (dark) 0 else 1, line) }
        if (title != null) {
            val head = row()
            val texts = column()
            texts.addView(label(title, 16f, text, bold = true))
            if (subtitle != null) texts.addView(label(subtitle, 12.5f, muted), lp(top = 2))
            head.addView(texts, weighted())
            if (trailing != null) head.addView(trailing)
            box.addView(head, lp(bottom = 12))
        }
        parent.addView(box, lp(bottom = 14))
        return box
    }

    fun button(label: String, style: Style = Style.PRIMARY, action: () -> Unit) = TextView(ctx).apply {
        text = label; textSize = 15f; gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(dp(16), dp(13), dp(16), dp(13)); minHeight = dp(48)
        isClickable = true; isFocusable = true
        restyle(this, style)
        setOnClickListener { action() }
    }
    enum class Style { PRIMARY, SECONDARY, DANGER, GHOST }
    fun restyle(view: TextView, style: Style) {
        when (style) {
            Style.PRIMARY -> { view.background = pressable(primary, 14); view.setTextColor(onPrimary) }
            Style.SECONDARY -> { view.background = pressable(primarySoft, 14); view.setTextColor(primary) }
            Style.DANGER -> { view.background = pressable(soft(red, 0x1E), 14); view.setTextColor(red) }
            Style.GHOST -> { view.background = pressable(Color.TRANSPARENT, 14); view.setTextColor(primary) }
        }
    }

    fun pill(value: String, color: Int) = TextView(ctx).apply {
        text = value; textSize = 12f; setTextColor(color)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(dp(10), dp(4), dp(10), dp(4)); background = rounded(soft(color, 0x24), 99)
    }

    fun dot(color: Int, size: Int = 8) = View(ctx).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    fun input(hint: String, initial: String = "", numeric: Boolean = false, lines: Int = 1) = EditText(ctx).apply {
        this.hint = hint; setText(initial); textSize = 15f
        setTextColor(this@Ui.text); setHintTextColor(grey)
        background = rounded(field, 12)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        if (numeric) inputType = InputType.TYPE_CLASS_NUMBER
        if (lines > 1) {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = lines; maxLines = lines * 2; gravity = Gravity.TOP or Gravity.START
        } else if (!numeric) isSingleLine = true
    }

    /** Label on the left, range hint under it, compact value box on the right. */
    fun numberRow(parent: LinearLayout, title: String, range: String, value: Number, unit: String = ""): EditText {
        val r = row().apply { setPadding(0, dp(8), 0, dp(8)) }
        val texts = column()
        texts.addView(label(title, 14f))
        texts.addView(label(range, 12f, muted), lp(top = 1))
        r.addView(texts, weighted())
        val box = input("", value.toString(), numeric = true).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL; minWidth = dp(92)
            setPadding(dp(12), dp(9), dp(12), dp(9)); tag = title
        }
        r.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(12) })
        if (unit.isNotEmpty()) r.addView(label(unit, 13f, muted).apply { minWidth = dp(30); setPadding(dp(6), 0, 0, 0) })
        parent.addView(r)
        return box
    }

    fun field(parent: LinearLayout, title: String, view: View, help: String? = null) {
        parent.addView(label(title, 13f, muted, bold = true), lp(top = 6, bottom = 6))
        parent.addView(view)
        if (help != null) parent.addView(label(help, 12f, muted), lp(top = 6))
    }

    fun switchRow(parent: LinearLayout, title: String, help: String?, value: Boolean) : Switch {
        val r = row().apply { setPadding(0, dp(6), 0, dp(6)) }
        val texts = column()
        texts.addView(label(title, 15f))
        if (help != null) texts.addView(label(help, 12f, muted), lp(top = 2))
        r.addView(texts, weighted())
        val s = Switch(ctx).apply {
            isChecked = value
            thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(primary, if (dark) 0xFFB8BCC8.toInt() else Color.WHITE))
            trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(soft(primary, 0x77), soft(grey, 0x66)))
        }
        r.addView(s)
        r.setOnClickListener { s.toggle() }
        parent.addView(r)
        return s
    }

    fun check(parent: LinearLayout, title: String, value: Boolean = false) = CheckBox(ctx).apply {
        text = title; isChecked = value; textSize = 13.5f; setTextColor(this@Ui.text); setLineSpacing(0f, 1.15f)
        buttonTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(primary, grey))
        setPadding(dp(6), dp(6), 0, dp(6))
        parent.addView(this, lp(top = 4))
    }

    fun divider(parent: LinearLayout) = parent.addView(View(ctx).apply { setBackgroundColor(line) }, lp(h = 1, top = 8, bottom = 8))

    fun section(parent: LinearLayout, value: String) =
        parent.addView(label(value, 12.5f, muted, bold = true).apply { letterSpacing = 0.04f }, lp(top = 14, bottom = 2))
}
