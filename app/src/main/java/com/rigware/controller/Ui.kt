package com.rigware.controller

import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import kotlin.math.max

/** The shape behind every button: cut at 45 degrees or rounded, as the skin says. edge: outline; bar: solid colour down the left side. */
class Slab(private val color: Int, private val cut: Float, private val edge: Int = 0, private val bar: Int = 0, private val barW: Float = 0f) : Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG); private val path = Path(); private var down = false; private var focus = false
    override fun draw(c: Canvas) { val b = RectF(bounds); val k = cut.coerceAtMost(b.height() / 2); path.rewind(); if (Ink.skin.round) path.addRoundRect(b, k, k, Path.Direction.CW) else { path.moveTo(b.left, b.top); path.lineTo(b.right - k, b.top); path.lineTo(b.right, b.top + k); path.lineTo(b.right, b.bottom); path.lineTo(b.left + k, b.bottom); path.lineTo(b.left, b.bottom - k); path.close() }
        p.style = Paint.Style.FILL; p.color = if (down) Ink.mix(color, Ink.HAZE, .22f) else color; c.drawPath(path, p)
        if (bar != 0) { c.save(); c.clipPath(path); p.color = bar; c.drawRect(b.left, b.top, b.left + barW, b.bottom, p); c.restore() }
        if (edge != 0) { p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = edge; c.drawPath(path, p) }
        if (focus) { p.style = Paint.Style.STROKE; p.strokeWidth = 9f; p.color = Ink.HAZE; c.drawPath(path, p) } }
    override fun isStateful() = true
    override fun onStateChange(s: IntArray): Boolean { val n = android.R.attr.state_pressed in s; val f = android.R.attr.state_focused in s; if (n == down && f == focus) return false; down = n; focus = f; invalidateSelf(); return true }
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: ColorFilter?) {}
    @Deprecated("Required") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Puts children side by side and wraps, so no choice is ever hidden off the edge. */
class Flow(ctx: Context, private val gap: Int) : ViewGroup(ctx) {
    private fun run(full: Int, place: Boolean): Int { val w = full - paddingLeft - paddingRight; val l = paddingLeft; val t = paddingTop; var x = 0; var y = 0; var row = 0
        for (i in 0 until childCount) { val v = getChildAt(i); if (x > 0 && x + v.measuredWidth > w) { x = 0; y += row + gap; row = 0 }; if (place) v.layout(l + x, t + y, l + x + v.measuredWidth, t + y + v.measuredHeight); x += v.measuredWidth + gap; row = max(row, v.measuredHeight) }
        return y + row + paddingTop + paddingBottom }
    override fun onMeasure(ws: Int, hs: Int) { val w = MeasureSpec.getSize(ws); for (i in 0 until childCount) { val v = getChildAt(i); val h = v.layoutParams.height; v.measure(if (v.layoutParams.width > 0) MeasureSpec.makeMeasureSpec(v.layoutParams.width, MeasureSpec.EXACTLY) else MeasureSpec.makeMeasureSpec(w - paddingLeft - paddingRight, MeasureSpec.AT_MOST), if (h > 0) MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY) else MeasureSpec.UNSPECIFIED) }; setMeasuredDimension(w, run(w, false)) }
    override fun onLayout(c: Boolean, l: Int, t: Int, r: Int, b: Int) { run(r - l, true) }
}

/** Anything small that is easier to draw than to build from views. */
class Sketch(ctx: Context, private val f: (Canvas, RectF) -> Unit) : View(ctx) { override fun onDraw(c: Canvas) = f(c, RectF(paddingLeft.toFloat(), paddingTop.toFloat(), (width - paddingRight).toFloat(), (height - paddingBottom).toFloat())) }

/** Draw the pattern with your finger. */
class StepEditor(ctx: Context, private val l: Lfo, private val col: Int, private val start: () -> Unit, private val done: () -> Unit) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) { val n = l.steps.size; val w = width / n.toFloat(); val g = 2 * resources.displayMetrics.density; l.steps.forEachIndexed { i, v -> p.color = Ink.WELL; c.drawRect(i * w + g, 0f, (i + 1) * w - g, height.toFloat(), p); p.color = col; c.drawRect(i * w + g, height * (1 - v) - g, (i + 1) * w - g, height.toFloat(), p) } }
    @android.annotation.SuppressLint("ClickableViewAccessibility") override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { parent.requestDisallowInterceptTouchEvent(true); start() }
        if (e.actionMasked != MotionEvent.ACTION_CANCEL) l.steps[(e.x / width * l.steps.size).toInt().coerceIn(0, l.steps.size - 1)] = (1 - e.y / height).coerceIn(0f, 1f)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) done(); invalidate(); return true }
}
