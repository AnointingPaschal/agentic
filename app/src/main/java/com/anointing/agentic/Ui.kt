package com.anointing.agentic

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

object Palette {
    val bg = 0xFF0B0B14.toInt()
    val surface = 0xFF151523.toInt()
    val raised = 0xFF1F1F32.toInt()
    val line = 0xFF2B2B44.toInt()
    val text = 0xFFF4F3FF.toInt()
    val muted = 0xFF9C9AB8.toInt()
    val accent = 0xFF8B7CFF.toInt()
    val accent2 = 0xFF5B8CFF.toInt()
    val danger = 0xFFFF6B81.toInt()
}

const val MATCH = -1
const val WRAP = -2

fun Context.dp(value: Int) = (value * resources.displayMetrics.density).toInt()

fun Context.shape(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radius).toFloat()
    if (stroke != null) setStroke(dp(1), stroke)
}

fun Context.gradient(radius: Int) = GradientDrawable(
    GradientDrawable.Orientation.TL_BR, intArrayOf(Palette.accent, Palette.accent2)
).apply { cornerRadius = dp(radius).toFloat() }

fun ripple(content: GradientDrawable) =
    RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), content, content)

fun lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)

fun Context.row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

fun Context.label(value: String, size: Float = 14f, color: Int = Palette.text, bold: Boolean = false) =
    TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

fun Context.iconButton(icon: Int, description: String, size: Int = 36, onClick: () -> Unit) =
    ImageView(this).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(Palette.text)
        contentDescription = description
        background = ripple(shape(Palette.raised, size / 2))
        val pad = dp(size / 4)
        setPadding(pad, pad, pad, pad)
        layoutParams = lp(dp(size), dp(size)).apply { marginStart = dp(6) }
        setOnClickListener { onClick() }
    }

fun Context.pill(value: String, primary: Boolean, onClick: () -> Unit) =
    label(value, 14f, Palette.text, true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(18), dp(11), dp(18), dp(11))
        background = ripple(if (primary) gradient(24) else shape(Palette.raised, 24, Palette.line))
        setOnClickListener { onClick() }
    }

/** Round coloured badge with the service's first letter. */
fun Context.avatar(service: Service, size: Int) =
    label(service.label.take(1), size / 2.4f, service.color, true).apply {
        gravity = Gravity.CENTER
        background = shape((service.color and 0x00FFFFFF) or 0x33000000, size / 2, service.color)
        layoutParams = lp(dp(size), dp(size))
    }

fun View.margins(l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0): View {
    (layoutParams as? LinearLayout.LayoutParams)?.setMargins(context.dp(l), context.dp(t), context.dp(r), context.dp(b))
    return this
}
