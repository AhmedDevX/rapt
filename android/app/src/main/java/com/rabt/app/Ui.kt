package com.rabt.app

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** "Ember" look: warm dusk gradient, frosted-glass cards, amber glow. */
object C {
    const val BG1 = 0xFF2A1D38.toInt(); const val BG2 = 0xFF17131F.toInt(); const val GLOW = 0x55FF8A5B
    const val GLASS = 0x1FFFFFFF; const val GLASS_HI = 0x33FFFFFF; const val EDGE = 0x3DFFFFFF
    const val FG = 0xFFF6ECE2.toInt(); const val MUTED = 0xFFB3A4B8.toInt(); const val ACC = 0xFFFFB36B.toInt()
    const val CORAL = 0xFFFF7D8E.toInt(); const val OK = 0xFF7EE2C0.toInt(); const val BAD = 0xFFFF6F6F.toInt()
    const val ON_ACC = 0xFF2B1A14.toInt()
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

fun Context.appBackground(): LayerDrawable {
    val dm = resources.displayMetrics
    val base = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(C.BG1, C.BG2))
    val glow = GradientDrawable().apply {
        gradientType = GradientDrawable.RADIAL_GRADIENT
        gradientRadius = dm.widthPixels * 0.9f
        setGradientCenter(0.9f, 0.95f)
        colors = intArrayOf(C.GLOW, 0x00000000)
    }
    val rose = GradientDrawable().apply {
        gradientType = GradientDrawable.RADIAL_GRADIENT
        gradientRadius = dm.widthPixels * 0.7f
        setGradientCenter(0.1f, 0.0f)
        colors = intArrayOf(0x40B05A8C, 0x00000000)
    }
    return LayerDrawable(arrayOf(base, glow, rose))
}

fun Context.glass(r: Int = 20, fill: Int = C.GLASS, stroke: Int = C.EDGE) = GradientDrawable().apply {
    setColor(fill); cornerRadius = dp(r).toFloat(); setStroke(dp(1), stroke)
}

fun Context.rounded(color: Int, r: Int = 12) = GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat() }

fun Context.text(s: String, size: Float = 15f, color: Int = C.FG, bold: Boolean = false) = TextView(this).apply {
    text = s; textSize = size; setTextColor(color); if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
}

/** Primary button: amber with a soft amber glow under it. */
fun Context.btn(label: String, accent: Boolean = false, onClick: () -> Unit) = Button(this).apply {
    text = label; isAllCaps = false; textSize = 14f; stateListAnimator = null
    setTextColor(if (accent) C.ON_ACC else C.FG)
    setTypeface(typeface, android.graphics.Typeface.BOLD)
    background = if (accent) glowPill() else glass(24, C.GLASS_HI, C.EDGE)
    minHeight = dp(46); minimumHeight = dp(46); setPadding(dp(12), 0, dp(12), 0); maxLines = 1
    if (accent) {
        elevation = dp(10).toFloat()
        if (Build.VERSION.SDK_INT >= 28) { outlineSpotShadowColor = C.ACC; outlineAmbientShadowColor = C.ACC }
    }
    setOnClickListener { onClick() }
}

/** Amber pill with a soft halo ring drawn inside its bounds (works without hardware shadows). */
fun Context.glowPill(): LayerDrawable = LayerDrawable(arrayOf(
    GradientDrawable().apply { setColor(0x40FFB36B); cornerRadius = dp(26).toFloat() },
    GradientDrawable().apply { setColor(0x66FFB36B); cornerRadius = dp(24).toFloat() },
    GradientDrawable().apply { setColor(C.ACC); cornerRadius = dp(22).toFloat() }
)).also { it.setLayerInset(1, dp(2), dp(2), dp(2), dp(2)); it.setLayerInset(2, dp(5), dp(5), dp(5), dp(5)) }

fun Context.input(hint: String, value: String = "") = EditText(this).apply {
    setHint(hint); setText(value); setTextColor(C.FG); setHintTextColor(C.MUTED); textSize = 16f
    background = glass(16, 0x26FFFFFF, C.EDGE); setPadding(dp(16), dp(12), dp(16), dp(12))
}

fun Context.row(vararg v: View, weights: Boolean = true) = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false
    v.forEach { x ->
        addView(x, LinearLayout.LayoutParams(if (weights) 0 else ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, if (weights) 1f else 0f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
    }
}

fun Context.col(pad: Int = 12) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL; setPadding(dp(pad), dp(pad), dp(pad), dp(pad)); clipChildren = false; clipToPadding = false
}

fun Context.card(pad: Int = 16) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL; background = glass(); setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
}

fun Context.chip(label: String, color: Int) = TextView(this).apply {
    text = label; textSize = 12f; setTextColor(color); background = glass(16, 0x26FFFFFF, C.EDGE)
    setPadding(dp(12), dp(6), dp(12), dp(6))
}
