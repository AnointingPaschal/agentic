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
    val bg = 0xFFF6F5FC.toInt()
    val surface = 0xFFFFFFFF.toInt()
    val raised = 0xFFF0EEFA.toInt()
    val line = 0xFFE8E6F4.toInt()
    val text = 0xFF17152B.toInt()
    val muted = 0xFF77738F.toInt()
    val accent = 0xFF6C5CE7.toInt()
    val accent2 = 0xFF4F8CFF.toInt()
    val tint = 0xFFEDEAFF.toInt()
    val danger = 0xFFE5484D.toInt()
    val success = 0xFF1F9D66.toInt()
    val warning = 0xFFF59E0B.toInt()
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
    RippleDrawable(ColorStateList.valueOf(0x226C5CE7), content, content)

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

/** Soft drop shadow that follows the view's rounded background. */
fun View.lift(level: Int = 2): View {
    elevation = context.dp(level).toFloat()
    if (android.os.Build.VERSION.SDK_INT >= 28) {
        outlineAmbientShadowColor = 0xFF5B4FC4.toInt()
        outlineSpotShadowColor = 0xFF5B4FC4.toInt()
    }
    return this
}

fun Context.pill(value: String, primary: Boolean, onClick: () -> Unit) =
    label(value, 14f, if (primary) Palette.surface else Palette.accent, true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(18), dp(11), dp(18), dp(11))
        background = ripple(if (primary) gradient(24) else shape(Palette.tint, 24))
        setOnClickListener { onClick() }
    }

/** Round coloured badge with the service's first letter. */
fun Context.avatar(service: Service, size: Int) =
    label(service.label.take(1), size / 2.4f, service.color, true).apply {
        gravity = Gravity.CENTER
        background = shape((service.color and 0x00FFFFFF) or 0x1F000000, size / 2)
        layoutParams = lp(dp(size), dp(size))
    }

fun View.margins(l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0): View {
    (layoutParams as? LinearLayout.LayoutParams)?.setMargins(context.dp(l), context.dp(t), context.dp(r), context.dp(b))
    return this
}

/**
 * Each site's own icon, as handed to us by its WebView (onReceivedIcon),
 * cached as a PNG on the phone. No cookies or passwords are ever touched.
 */
object FaviconCache {
    private fun file(context: Context, service: Service) =
        java.io.File(java.io.File(context.filesDir, "favicons").apply { mkdirs() }, service.name + ".png")

    fun load(context: Context, service: Service): android.graphics.Bitmap? {
        val file = file(context, service)
        if (!file.exists()) return null
        return runCatching { android.graphics.BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
    }

    fun save(context: Context, service: Service, icon: android.graphics.Bitmap) {
        runCatching {
            java.io.FileOutputStream(file(context, service)).use {
                icon.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }
}

/**
 * Rounded square with the site's favicon, or its letter until one arrives.
 * The ImageView is the frame's tag so it can be refreshed in place.
 */
fun Context.agentIcon(service: Service, size: Int): android.widget.FrameLayout {
    val frame = android.widget.FrameLayout(this).apply {
        background = shape(Palette.surface, size / 3, Palette.line)
        clipToOutline = true
        layoutParams = lp(dp(size), dp(size))
    }
    val letter = label(service.label.take(1), size / 2.4f, service.color, true).apply {
        gravity = Gravity.CENTER
        background = shape((service.color and 0x00FFFFFF) or 0x1F000000, size / 3)
    }
    val image = ImageView(this).apply {
        val pad = dp(size / 6)
        setPadding(pad, pad, pad, pad)
        scaleType = ImageView.ScaleType.FIT_CENTER
        contentDescription = service.label + " icon"
    }
    frame.addView(letter, android.widget.FrameLayout.LayoutParams(MATCH, MATCH))
    frame.addView(image, android.widget.FrameLayout.LayoutParams(MATCH, MATCH))
    frame.tag = image
    refreshAgentIcon(frame, service)
    return frame
}

fun Context.refreshAgentIcon(frame: android.widget.FrameLayout, service: Service) {
    val image = frame.tag as? ImageView ?: return
    val bitmap = FaviconCache.load(this, service)
    image.setImageBitmap(bitmap)
    image.visibility = if (bitmap == null) View.GONE else View.VISIBLE
    (frame.getChildAt(0) as? View)?.visibility = if (bitmap == null) View.VISIBLE else View.GONE
}
