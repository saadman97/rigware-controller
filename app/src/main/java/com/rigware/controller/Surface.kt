package com.rigware.controller

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.*

/** The playing surface, and the canvas you rearrange in edit mode. */
@SuppressLint("ViewConstructor")
class Surface(ctx: Context, private val engine: Engine, private val metro: Metronome, private val ear: Ear) : View(ctx) {
    interface Host {
        fun openPresets(); fun openTypes(block: String); fun selected(c: Control?); fun beforeEdit(); fun afterEdit(); fun openSettings(c: Control)
        fun meterTapped(); fun openTempo(); fun zoom(block: String); fun motionsFor(target: String, label: String); fun recorded(target: String, steps: FloatArray, ms: Int); fun emptyScene(c: Control); fun status(): List<Pair<String, String>>
    }
    lateinit var host: Host
    var page: Page = Page(""); set(v) { cancelTouches(); field = v; selected = null; invalidate(); access.changed() }
    /** Grid look and snapping come from here. */
    var layout: Layout = Layout(""); set(v) { field = v; invalidate() }
    var editing = false; set(v) { cancelTouches(); field = v; if (!v) selected = null; invalidate() }
    var selected: Control? = null; set(v) { field = v; invalidate() }
    var online = false; set(v) { field = v; invalidate() }

    private val d = resources.displayMetrics.density
    private val head = resources.getFont(R.font.saira_black); private val body = resources.getFont(R.font.barlow_semibold)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG); private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val path = Path(); private val r = RectF()

    private fun cw() = width / COLS.toFloat(); private fun ch() = height / ROWS.toFloat()
    /** The space a control takes on screen. */
    private fun rect(c: Control, out: RectF = r): RectF { val g = 4 * d; out.set(c.x * cw() + g, c.y * ch() + g, (c.x + c.w) * cw() - g, (c.y + c.h) * ch() - g); return out }
    /** The same space as the control itself sees it, before it is turned. */
    private fun box(c: Control): RectF { val a = RectF(rect(c)); if (c.rot % 2 == 1) { val cx = a.centerX(); val cy = a.centerY(); val w = a.height() / 2; val h = a.width() / 2; a.set(cx - w, cy - h, cx + w, cy + h) }; return a }
    private fun local(c: Control, x: Float, y: Float): PointF { if (c.rot == 0) return PointF(x, y); rect(c); val dx = x - r.centerX(); val dy = y - r.centerY()
        return when (c.rot) { 1 -> PointF(r.centerX() + dy, r.centerY() - dx); 2 -> PointF(r.centerX() - dx, r.centerY() - dy); else -> PointF(r.centerX() - dy, r.centerY() + dx) } }

    // ---------------------------------------------------------------- drawing tools
    private fun fill(c: Int) { p.style = Paint.Style.FILL; p.color = c }
    private fun line(c: Int, w: Float) { p.style = Paint.Style.STROKE; p.color = c; p.strokeWidth = w; p.strokeCap = Paint.Cap.BUTT; p.strokeJoin = Paint.Join.MITER }
    /** The skin's corner: cut or rounded. */
    private fun cut(a: RectF, k: Float, dx: Float = 0f, dy: Float = 0f): Path { path.rewind(); if (Ink.skin.round) { path.addRoundRect(a.left + dx, a.top + dy, a.right + dx, a.bottom + dy, k, k, Path.Direction.CW); return path }
        path.moveTo(a.left + dx, a.top + dy); path.lineTo(a.right - k + dx, a.top + dy); path.lineTo(a.right + dx, a.top + k + dy); path.lineTo(a.right + dx, a.bottom + dy)
        path.lineTo(a.left + k + dx, a.bottom + dy); path.lineTo(a.left + dx, a.bottom - k + dy); path.close(); return path }
    /** One corner size for every control, smaller only when the control is too low for it. */
    private fun corner(a: RectF) = min(12 * d, min(a.width(), a.height()) * .25f)
    private fun drop(cv: Canvas, a: RectF, c: Int = Ink.SHADOW) { val s = Ink.skin; if (s.dropX != 0f || s.dropY != 0f) { fill(c); cv.drawPath(cut(a, corner(a), s.dropX * d, s.dropY * d), p) } }
    private fun rim(cv: Canvas, a: RectF) { if (!Ink.skin.rim) return; line(Ink.EDGE, d); val h = d / 2; cv.drawPath(cut(RectF(a.left + h, a.top + h, a.right - h, a.bottom - h), corner(a) - h), p) }
    /** The plate every control sits on. */
    private fun plate(cv: Canvas, a: RectF) { drop(cv, a); fill(Ink.PANEL); cv.drawPath(cut(a, corner(a)), p); rim(cv, a) }
    /** A small solid block: fader caps, tags. */
    private fun chunk(cv: Canvas, l: Float, t: Float, r: Float, b: Float, c: Int, k: Float = 4 * d) { fill(c); if (Ink.skin.round) cv.drawRoundRect(l, t, r, b, k, k, p) else cv.drawRect(l, t, r, b, p) }
    /** Text on (x, y), shrunk to fit. align: -1 starts at x, 0 centred, 1 ends at x. Returns the width used. */
    private fun text(c: Canvas, s: String, x: Float, y: Float, maxW: Float, size: Float, color: Int, face: Typeface, align: Int = 0): Float {
        if (s.isEmpty() || maxW <= 0) return 0f
        tp.typeface = face; tp.textSize = size; tp.color = color
        val w = tp.measureText(s); if (w > maxW) tp.textSize = max(size * maxW / w * .97f, min(size, 11 * d))
        var t = s; if (tp.measureText(t) > maxW) { while (t.length > 1 && tp.measureText("$t…") > maxW) t = t.dropLast(1); t = "$t…" }
        tp.textAlign = when (align) { -1 -> Paint.Align.LEFT; 1 -> Paint.Align.RIGHT; else -> Paint.Align.CENTER }
        c.drawText(t, x, y - (tp.ascent() + tp.descent()) / 2, tp); return tp.measureText(t)
    }

    override fun onDraw(c: Canvas) {
        fill(Ink.STAGE); c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p); grid(c) // not drawColor: that would also cover the bar above
        for (ctl in page.controls) if (ctl.kind == Kind.FRAME) place(c, ctl)
        for (ctl in page.controls) if (ctl.kind != Kind.FRAME) place(c, ctl)
        if (page.controls.isEmpty()) text(c, if (editing) "Tap Add to place your first control" else "This page is empty. Tap Edit to add controls.", width / 2f, height / 2f, width * .9f, 18 * d, Ink.DIM, body)
        if (editing) handles(c) else grabs.values.forEach { bubble(c, it) }
        if (record != null) { fill(Ink.PINK); c.drawRect(0f, 0f, width.toFloat(), 26 * d, p); text(c, "Recording. Move ${target(record!!).replace("Fx", "FX")}, then let go and it repeats. Back cancels.", width / 2f, 13 * d, width * .95f, 15 * d, Ink.on(Ink.PINK), body) }
    }
    private fun place(cv: Canvas, c: Control) { cv.save(); if (c.rot != 0) { rect(c); cv.rotate(90f * c.rot, r.centerX(), r.centerY()) }; draw(cv, c, box(c)); cv.restore() }
    private fun grid(c: Canvas) {
        val look = if (editing) 2 else layout.grid; if (look == 0) return
        val step = if (editing) layout.snap else 2
        if (look == 1) { fill(Ink.EDGE); for (i in 0..COLS step 2) for (j in 0..ROWS step 2) c.drawCircle(i * cw(), j * ch(), 1.3f * d, p); return }
        for (i in 0..COLS step step) { line(if (i % 12 == 0) Ink.EDGE else Ink.FAINT, if (i % 12 == 0) 1.4f * d else d); c.drawLine(i * cw(), 0f, i * cw(), height.toFloat(), p) }
        for (j in 0..ROWS step step) { line(if (j % 12 == 0) Ink.EDGE else Ink.FAINT, if (j % 12 == 0) 1.4f * d else d); c.drawLine(0f, j * ch(), width.toFloat(), j * ch(), p) }
    }
    private fun clash(a: Control, b: Control) = a !== b && a.kind != Kind.FRAME && b.kind != Kind.FRAME && a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h
    private fun handles(cv: Canvas) {
        for (c in page.controls) if (page.controls.any { clash(c, it) }) { rect(c); line(Ink.PINK, 2 * d); cv.drawRect(r, p) }
        val s = selected ?: return; rect(s); line(Ink.HAZE, 2 * d); cv.drawRect(r, p); fill(Ink.HAZE); val k = 7 * d
        for (x in floatArrayOf(r.left, r.right)) for (y in floatArrayOf(r.top, r.bottom)) cv.drawRect(x - k, y - k, x + k, y + k, p)
        val t = "${s.w} × ${s.h}"; tp.typeface = body; tp.textSize = 12 * d; val w = tp.measureText(t) / 2 + 7 * d
        val cy = if (r.bottom + 24 * d < height) r.bottom + 14 * d else if (r.top > 24 * d) r.top - 14 * d else r.centerY() // outside the box, so it never hides the control
        fill(Ink.HAZE); chunk(cv, r.centerX() - w, cy - 10 * d, r.centerX() + w, cy + 10 * d, Ink.HAZE); text(cv, t, r.centerX(), cy, w * 2, 12 * d, Ink.on(Ink.HAZE), body)
    }
    /** The value under your finger, shown where the finger doesn't hide it. */
    private fun bubble(cv: Canvas, g: Grab) {
        val s = g.sub ?: return; val v = engine.baseOf(s) ?: engine.value(s) ?: return; if (why(s) != null) return
        val a = "${s.label.uppercase()}  ${engine.show(s.target, v)}"; tp.typeface = head; tp.textSize = 26 * d; val w = tp.measureText(a) / 2 + 16 * d
        val x = g.sx.coerceIn(w + 4 * d, max(w + 4 * d, width - w - 4 * d)); val y = if (g.sy > 116 * d) g.sy - 84 * d else g.sy + 74 * d
        val q = RectF(x - w, y - 21 * d, x + w, y + 21 * d); drop(cv, q); fill(Ink.of(s)); cv.drawPath(cut(q, corner(q)), p); text(cv, a, x, y, w * 2, 26 * d, Ink.on(Ink.of(s)), head)
    }

    /** Draws any control into any box: used by the surface and by the previews in the Add list. */
    fun draw(c: Canvas, ctl: Control, a: RectF) { when (ctl.kind) {
        Kind.BUTTON, Kind.TILT -> pad(c, ctl, a); Kind.KNOB -> knob(c, ctl, a); Kind.FADER, Kind.WHEEL -> fader(c, ctl, a); Kind.XY -> xy(c, ctl, a)
        Kind.SELECTOR -> selector(c, ctl, a); Kind.PRESET -> preset(c, ctl, a); Kind.EFFECT -> effect(c, ctl, a); Kind.MOTION -> motion(c, ctl, a)
        Kind.METRONOME -> metronome(c, ctl, a); Kind.METER -> meter(c, ctl, a); Kind.STATUS -> status(c, ctl, a)
        Kind.FRAME -> { line(Ink.of(ctl), 2 * d); c.drawPath(cut(a, corner(a)), p); if (ctl.label.isNotEmpty()) { tp.typeface = head; tp.textSize = 15 * d; val w = min(tp.measureText(ctl.label.uppercase()) + 14 * d, a.width() * .8f); c.save(); c.clipPath(cut(a, corner(a))); fill(Ink.of(ctl)); c.drawRect(a.left, a.top, a.left + w + 6 * d, a.top + 20 * d, p); c.restore(); text(c, ctl.label.uppercase(), a.left + 10 * d, a.top + 10 * d, w - 10 * d, 15 * d, Ink.on(Ink.of(ctl)), head, -1) } }
        Kind.LABEL -> text(c, ctl.label.uppercase(), a.centerX(), a.centerY(), a.width(), a.height() * .7f, Ink.of(ctl), head) } }

    private fun why(c: Control): String? = when {
        !online && c.target != "none" && c.target != "tap" && c.target != "metro" && !c.target.startsWith("app:") && !c.target.startsWith("page:") -> "Not connected"
        !c.target.startsWith("p:") || engine.available(c.target) -> null
        c.target.startsWith("p:mod.") && Nano.modBlocked(engine.dev.type) -> "FX2 is using this"
        else -> Nano.block(c.target.substring(2).substringBefore('.'))?.let { b -> Nano.type(b, engine.dev.type)?.let { "Not on ${it.name}" } } ?: "Not available"
    }

    // ---------------------------------------------------------------- buttons
    private fun pad(cv: Canvas, c: Control, a: RectF) {
        val on = engine.isOn(c) || engine.isHeld(c) || c.target == "metro" && metro.running; val down = engine.isHeld(c); val col = Ink.of(c); val k = corner(a)
        val off = why(c); val empty = c.target == "scene" && c.scene.isEmpty() && c.snap.isEmpty()
        drop(cv, a, if (on) Ink.mix(col, Ink.STAGE, .6f) else Ink.SHADOW)
        if (down) a.offset(Ink.skin.dropX * d * .8f, 2 * d)
        fill(if (on) col else Ink.PANEL); cv.drawPath(cut(a, k), p)
        // Off: the colour stays visible as a solid edge, so pads are easy to tell apart before you press them.
        if (!on) { cv.save(); cv.clipPath(cut(a, k)); fill(if (off != null || empty) Ink.mix(col, Ink.PANEL, .55f) else col); if (a.width() >= a.height()) cv.drawRect(a.left, a.top, a.left + 5 * d, a.bottom, p) else cv.drawRect(a.left, a.top, a.right, a.top + 5 * d, p); cv.restore(); rim(cv, a) }
        val ink = if (on) Ink.on(col) else if (off != null || empty) Ink.DIM else Ink.HAZE; val blk = c.target.takeIf { it.startsWith("block:") }?.substring(6)
        val sub = if (!online) "" else off ?: when {
            blk != null -> listOfNotNull(engine.typeName(blk), engine.dev.on[blk]?.let { if (it) "On" else "Off" }).joinToString(" · ")
            empty -> "Tap to save a sound"
            c.target == "tap" || c.target == "metro" -> "${engine.bpm.roundToInt()} BPM"
            c.target.startsWith("pc:") -> engine.dev.names[c.target.substring(3).toIntOrNull() ?: -1].orEmpty()
            c.kind == Kind.TILT -> if (on) "Following" else "Tap to follow"
            c.target.startsWith("lfo:") || c.target == "tuner" -> if (on) "On" else "Off"
            c.target.startsWith("app:") -> "Open the app"
            c.mode == Mode.MOMENTARY && (c.target.startsWith("p:") || c.target.startsWith("cc:")) -> "Hold"
            else -> "" }
        val x = a.centerX() + if (on || a.width() < a.height()) 0f else 2.5f * d
        if (a.height() > 50 * d && sub.isNotEmpty()) { val z = min(a.height() * .42f, 58 * d); val sz = min(14 * d, a.height() * .2f)
            text(cv, c.label.uppercase(), x, a.centerY() - a.height() * .1f, a.width() - 20 * d, z, ink, head)
            text(cv, sub, x, a.bottom - max(12 * d, a.height() * .17f), a.width() - 22 * d, sz, if (on) Ink.on(col) else Ink.DIM, body)
        } else text(cv, (if (c.target == "tap") "${c.label} ${engine.bpm.roundToInt()}" else c.label).uppercase(), x, a.centerY(), a.width() - 16 * d, min(a.height() * .56f, 40 * d), ink, head)
    }

    // ---------------------------------------------------------------- knobs
    /** 1 round, 2 fluted, 3 pointer. Automatic: levels are round, times and speeds fluted, gain is a pointer, like on real gear. */
    private fun shape(t: String, look: Int) = if (look > 0) look else t.substringAfter('.').let { n -> when {
        n in listOf("gain", "drive", "threshold", "gate_threshold", "sensitivity", "position", "pitch") -> 3
        n in listOf("mix", "level", "makeup", "lofi_mix", "volume_trim", "low", "mid", "high", "bass", "treble") -> 1; else -> 2 } }
    private fun cap(cv: Canvas, x: Float, y: Float, k: Float, shape: Int, v: Float, col: Int) {
        val turn = 135 + 270f * v
        fun form(dx: Float, dy: Float): Path { path.rewind(); when (shape) {
            2 -> for (i in 0 until 72) { val a = Math.toRadians(turn + i * 5.0); val q = k * (1f - .055f * (1 + cos(Math.toRadians(i * 45.0)).toFloat())); val px = x + dx + cos(a).toFloat() * q; val py = y + dy + sin(a).toFloat() * q; if (i == 0) path.moveTo(px, py) else path.lineTo(px, py) }
            3 -> { val a = Math.toRadians(turn.toDouble()); val c = cos(a).toFloat(); val s = sin(a).toFloat(); fun pt(f: Float, w: Float) = PointF(x + dx + k * (c * f - s * w), y + dy + k * (s * f + c * w))
                val o = RectF(x + dx - k * .86f, y + dy - k * .86f, x + dx + k * .86f, y + dy + k * .86f); path.arcTo(o, turn + 32, 296f, true); pt(1.16f, 0f).let { path.lineTo(it.x, it.y) } }
            else -> path.addCircle(x + dx, y + dy, k, Path.Direction.CW) }; path.close(); return path }
        if (Ink.skin.dropY != 0f) { fill(Ink.SHADOW); cv.drawPath(form(if (Ink.skin.round) 0f else -k * .07f, k * .1f), p) }; fill(col); cv.drawPath(form(0f, 0f), p)
        val a = Math.toRadians(turn.toDouble()); line(Ink.on(col), max(2.5f * d, k * .12f)); val e = if (shape == 3) 1.08f else .92f; cv.drawLine(x + cos(a).toFloat() * k * .58f, y + sin(a).toFloat() * k * .58f, x + cos(a).toFloat() * k * e, y + sin(a).toFloat() * k * e, p)
    }
    /** rad is the outer edge, where the 11 ticks end. v null: not available. */
    private fun dial(cv: Canvas, cx: Float, cy: Float, rad: Float, t: String, v: Float?, base: Float?, col: Int, look: Int, showValue: Boolean) {
        val from = if (engine.bipolar(t)) .5f else 0f
        val small = rad < 30 * d; val tick = if (small) .92f else .85f // a small dial needs its room for the knob, not the ring
        for (i in 0..10) { val an = Math.toRadians(135 + 27.0 * i); val q = i / 10f; val lit = v != null && q >= min(from, v) - .02f && q <= max(from, v) + .02f
            line(if (lit) col else Ink.EDGE, max(2f * d, rad * .07f)); cv.drawLine(cx + cos(an).toFloat() * rad * tick, cy + sin(an).toFloat() * rad * tick, cx + cos(an).toFloat() * rad, cy + sin(an).toFloat() * rad, p) }
        val k = rad * if (small) .84f else .74f; if (v == null) { fill(Ink.mix(col, Ink.STAGE, .82f)); cv.drawCircle(cx, cy, k, p); line(Ink.mix(col, Ink.STAGE, .5f), 2 * d); cv.drawCircle(cx, cy, k - d, p); text(cv, "–", cx, cy, k, k * .6f, Ink.DIM, head); return }
        cap(cv, cx, cy, k * if (shape(t, look) == 3) .94f else 1f, shape(t, look), v, col)
        base?.let { b -> val an = Math.toRadians(135 + 270.0 * b); fill(Ink.HAZE); cv.drawCircle(cx + cos(an).toFloat() * rad * 1.02f, cy + sin(an).toFloat() * rad * 1.02f, 3.5f * d, p) }
        if (showValue) { val s = engine.show(t, v); val sp = s.lastIndexOf(' '); val big = if (sp > 0) s.substring(0, sp) else s
            if (sp > 0 && k > 24 * d) { text(cv, big, cx, cy - k * .1f, k * 1.1f, k * .56f, Ink.on(col), head); text(cv, s.substring(sp + 1), cx, cy + k * .33f, k, k * .27f, Ink.on(col), body) } else text(cv, big, cx, cy, k * 1.1f, k * .6f, Ink.on(col), head) }
    }
    private fun blockOf(t: String) = if (t.startsWith("p:")) t.substring(2).substringBefore('.') else null
    /** "Delay mix" under a DELAY tag only needs to say "Mix". */
    private fun shortLabel(c: Control): String { val b = blockOf(c.target) ?: return c.label
        for (w in listOf(Nano.shortName(b), b)) if (c.label.startsWith("$w ", true)) return c.label.substring(w.length + 1).replaceFirstChar { it.uppercase() }; return c.label }
    private fun knob(cv: Canvas, c: Control, a: RectF) {
        val bad = why(c); val col = Ink.of(c); val v = engine.value(c).takeIf { bad == null }; val blk = blockOf(c.target); val tag = blk != null && a.height() > 84 * d
        val lab = min(20 * d, a.height() * .22f); val top = if (tag) 15 * d else 0f
        val rad = min(a.width() / 2, (a.height() - lab - top) / 2) - d; val cy = a.top + top + (a.height() - lab - top) / 2
        if (tag) { val s = Nano.shortName(blk!!); tp.typeface = head; tp.textSize = 12 * d; val w = tp.measureText(s) / 2 + 5 * d; val tc = if (bad != null) Ink.mix(col, Ink.STAGE, .4f) else col; chunk(cv, a.centerX() - w, a.top, a.centerX() + w, a.top + 14 * d, tc, 3 * d); text(cv, s, a.centerX(), a.top + 7 * d, w * 2, 12 * d, Ink.on(tc), head) }
        dial(cv, a.centerX(), cy, rad, c.target, v, engine.baseOf(c), col, c.look, true)
        text(cv, bad?.takeIf { online } ?: (if (tag) shortLabel(c) else c.label).uppercase(), a.centerX(), a.bottom - lab / 2, a.width(), if (bad != null && online) 12 * d else min(17 * d, lab * .85f), if (bad != null) Ink.DIM else Ink.HAZE, if (bad != null && online) body else head)
    }

    private fun fader(cv: Canvas, c: Control, a: RectF) {
        val bad = why(c); val col = if (bad != null) Ink.EDGE else Ink.of(c); val v = engine.value(c).takeIf { bad == null }
        plate(cv, a)
        val vert = a.height() >= a.width(); val t = rail(a); val th = 11 * d
        line(Ink.WELL, 10 * d); if (vert) cv.drawLine(t.centerX(), t.top, t.centerX(), t.bottom, p) else cv.drawLine(t.left, t.centerY(), t.right, t.centerY(), p)
        line(Ink.EDGE, 2 * d); for (i in 0..10) if (vert) { val y = t.bottom - t.height() * i / 10; cv.drawLine(t.centerX() + 10 * d, y, t.centerX() + 18 * d, y, p) } else { val x = t.left + t.width() * i / 10; cv.drawLine(x, t.centerY() + 10 * d, x, t.centerY() + 18 * d, p) }
        engine.baseOf(c)?.let { b -> fill(Ink.HAZE); if (vert) cv.drawCircle(t.centerX() - 24 * d, t.bottom - t.height() * b, 4 * d, p) else cv.drawCircle(t.left + t.width() * b, t.centerY() - 24 * d, 4 * d, p) }
        if (v != null) {
            val o = if (c.kind == Kind.WHEEL) c.lo / 127f else if (engine.bipolar(c.target)) .5f else 0f; line(col, 10 * d)
            if (vert) { val y = t.bottom - t.height() * v; cv.drawLine(t.centerX(), t.bottom - t.height() * o, t.centerX(), y, p); val hw = min(26 * d, a.width() * .38f)
                chunk(cv, t.centerX() - hw + Ink.skin.dropX * d, y - th + Ink.skin.dropY * d, t.centerX() + hw + Ink.skin.dropX * d, y + th + Ink.skin.dropY * d, Ink.SHADOW); chunk(cv, t.centerX() - hw, y - th, t.centerX() + hw, y + th, col); fill(Ink.on(col)); cv.drawRect(t.centerX() - hw, y - 1.5f * d, t.centerX() + hw, y + 1.5f * d, p)
            } else { val x = t.left + t.width() * v; cv.drawLine(t.left + t.width() * o, t.centerY(), x, t.centerY(), p); val hh = min(22 * d, t.height() * .45f)
                chunk(cv, x - th + Ink.skin.dropX * d, t.centerY() - hh + Ink.skin.dropY * d, x + th + Ink.skin.dropX * d, t.centerY() + hh + Ink.skin.dropY * d, Ink.SHADOW); chunk(cv, x - th, t.centerY() - hh, x + th, t.centerY() + hh, col); fill(Ink.on(col)); cv.drawRect(x - 1.5f * d, t.centerY() - hh, x + 1.5f * d, t.centerY() + hh, p) }
        }
        val s = v?.let { engine.show(c.target, it) } ?: "–"
        if (vert) { text(cv, s, a.centerX(), a.top + 18 * d, a.width() - 20 * d, 22 * d, col.takeIf { bad == null } ?: Ink.DIM, head); text(cv, bad?.takeIf { online } ?: c.label.uppercase(), a.centerX(), a.bottom - 14 * d, a.width() - 14 * d, if (bad != null && online) 12 * d else 15 * d, if (bad != null) Ink.DIM else Ink.HAZE, if (bad != null && online) body else head) }
        else { text(cv, bad?.takeIf { online } ?: c.label.uppercase(), a.left + 14 * d, a.bottom - 10 * d, a.width() * .6f, 13 * d, if (bad != null) Ink.DIM else Ink.HAZE, head, -1); text(cv, s, a.right - 10 * d, a.bottom - 10 * d, a.width() * .3f, 14 * d, col, head, 1) }
    }
    private fun rail(a: RectF) = if (a.height() >= a.width()) RectF(a.left, a.top + 46 * d, a.right, a.bottom - 40 * d) else RectF(a.left + 22 * d, a.top + 4 * d, a.right - 22 * d, a.bottom - 22 * d)

    private fun xy(cv: Canvas, c: Control, a: RectF) {
        val col = Ink.of(c); plate(cv, a); cv.save(); cv.clipPath(cut(a, corner(a))); line(Ink.EDGE, d)
        for (i in 1..3) { val x = a.left + a.width() * i / 4; val y = a.top + a.height() * i / 4; cv.drawLine(x, a.top, x, a.bottom, p); cv.drawLine(a.left, y, a.right, y, p) }
        val x = engine.value(c); val y = engine.value(c, true)
        if (x != null || y != null) {
            val px = a.left + a.width() * (x ?: .5f); val py = a.bottom - a.height() * (y ?: .5f); line(col, 2.5f * d); cv.drawLine(px, a.top, px, a.bottom, p); cv.drawLine(a.left, py, a.right, py, p)
            fill(Ink.SHADOW); cv.drawCircle(px + Ink.skin.dropX * d, py + Ink.skin.dropY * d, 20 * d, p); fill(col); cv.drawCircle(px, py, 20 * d, p); fill(Ink.on(col)); cv.drawCircle(px, py, 5 * d, p) }
        cv.restore(); rim(cv, a)
        fun tag(s: String, cx: Float, cy: Float) { tp.typeface = head; tp.textSize = 14 * d; val w = min(tp.measureText(s) / 2 + 6 * d, a.width() * .45f); fill(Ink.PANEL); cv.drawRect(cx - w, cy - 10 * d, cx + w, cy + 10 * d, p); text(cv, s, cx, cy, w * 2 - 8 * d, 14 * d, Ink.HAZE, head) }
        tag((why(c)?.takeIf { online } ?: c.label).uppercase(), a.centerX(), a.top + 14 * d)
    }

    // ---------------------------------------------------------------- effect pedal
    /** The title strip holds the on/off switch (sw), the type and the enlarge mark (zoom), so everything below it is knobs. */
    private class Parts(val head: RectF, val sw: RectF, val type: RectF, val zoom: RectF?, val knobs: RectF, val params: List<Nano.Param>, val bars: Boolean, val more: Int, val lab: Float, val rad: Float, val at: List<PointF>, val zig: Boolean) {
        fun nearest(x: Float, y: Float) = at.indices.minByOrNull { val p = at[it]; if (bars) abs(p.x - x) else (p.x - x) * (p.x - x) + (p.y - y) * (p.y - y) } ?: 0
        fun spot(i: Int): RectF { val p = at[i]; val w = if (bars) knobs.width() / at.size / 2 else rad; return if (bars) RectF(p.x - w, knobs.top, p.x + w, knobs.bottom) else RectF(p.x - w, p.y - w, p.x + w, p.y + w) }
    }
    private fun parts(c: Control, a: RectF): Parts { val k = c.target.removePrefix("fx:"); val b = Nano.block(k); val full = c.w == COLS; val hh = min(if (full) 52 * d else 38 * d, a.height() * .28f)
        // With no pedal there is no type to go by, so show the first one, dimmed, rather than an empty box.
        val ps = b?.let { (Nano.type(it, engine.dev.type) ?: it.types[0].takeIf { !online })?.params?.filter { q -> q.cc >= 0 && (!online || engine.available("p:$k.${q.id}")) } }.orEmpty()
        val bars = k == "eq" || ps.size > 5; val room = max(1, (a.width() / ((if (bars) 24 else 32) * d)).toInt())
        val keep = if (ps.size <= room) ps else ps.sortedBy { MAIN.indexOf(it.id).let { i -> if (i < 0) 99 else i } }.take(room).let { best -> ps.filter { it in best } }
        val m = RectF(a.left + 5 * d, a.top + hh + 3 * d, a.right - 5 * d, a.bottom - 4 * d); val n = keep.size; val cw = m.width() / max(1, n)
        var lab = min(26 * d, max(14 * d, m.height() * .17f)); var rad = min(cw / 2 - d, (m.height() - lab) / 2); var zig = false
        var at = List(n) { PointF(m.left + cw * (it + .5f), m.top + (m.height() - lab) / 2) }
        // A long row leaves small dials with empty space above and below. Staggered, with names on the outside, they can be larger.
        if (!bars && n >= 3) { val l = min(lab, 16 * d); val h = m.height() - 2 * l; var r = rad
            while (r < h / 2) { val t = r + d / 2; val px = (m.width() - 2 * t) / (n - 1); val py = h - 2 * t; if (px * px + py * py < 4 * t * t || px < t) break; r = t }
            if (r > rad * 1.05f) { zig = true; rad = r; lab = l; val px = (m.width() - 2 * r) / (n - 1); at = List(n) { PointF(m.left + r + px * it, if (it % 2 == 0) m.top + l + r else m.bottom - l - r) } } }
        // Too narrow for all three: the type moves to the full screen view, because hidden knobs must stay reachable.
        val slim = !full && a.width() < 160 * d; val zoom = if (!full && a.width() > 80 * d) RectF(a.right - 34 * d, a.top, a.right, a.top + hh) else null; val mid = if (slim) zoom?.left ?: a.right else a.left + a.width() * .5f
        return Parts(RectF(a.left, a.top, a.right, a.top + hh), RectF(a.left, a.top, mid, a.top + hh + 5 * d), RectF(mid, a.top, zoom?.left ?: a.right, a.top + hh), zoom, m, keep, bars, ps.size - n, lab, rad, at, zig) }
    private fun effect(cv: Canvas, c: Control, a: RectF) {
        val k = c.target.removePrefix("fx:"); val col = Ink.of(c); val on = engine.dev.on[k] == true; val q = parts(c, a); val held = grabs.values.any { it.c === c && it.foot }
        plate(cv, a)
        cv.save(); cv.clipPath(cut(a, corner(a))); fill(if (on) col else if (held) Ink.EDGE else Ink.RAISED); cv.drawRect(q.head, p); if (!on) { fill(col); cv.drawRect(a.left, a.top, a.left + 5 * d, q.head.bottom, p) }; cv.restore(); rim(cv, a)
        val ink = if (on) Ink.on(col) else col; val hy = q.head.centerY(); val z = min(36 * d, q.head.height() * .62f)
        // The switch: its dot sits right and filled when on, left and hollow when off, so it doesn't rely on colour.
        val sh = min(20 * d, q.head.height() * .42f); val sl = a.left + 12 * d; val sw = sh * 1.75f; val tone = if (on) ink else Ink.HAZE; val pill = RectF(sl, hy - sh / 2, sl + sw, hy + sh / 2)
        val switch = online && a.width() > 100 * d // narrower than this there's only room for the name
        if (switch) { if (on) { fill(ink); cv.drawRoundRect(pill, sh / 2, sh / 2, p); fill(col); cv.drawCircle(pill.right - sh / 2, hy, sh * .32f, p) } else { line(tone, 1.6f * d); cv.drawRoundRect(pill, sh / 2, sh / 2, p); cv.drawCircle(pill.left + sh / 2, hy, sh * .24f, p) } }
        val nx = if (switch) pill.right + 7 * d else sl; text(cv, c.label.uppercase() + if (q.more > 0 && a.width() > 100 * d) " +${q.more}" else "", nx, hy, q.sw.right - nx - 2 * d, z, ink, head, -1)
        q.zoom?.let { r -> val e = 5 * d; val x = r.centerX(); val y = hy; line(ink, 1.8f * d); path.rewind(); path.moveTo(x, y - e); path.lineTo(x + e, y - e); path.lineTo(x + e, y); path.moveTo(x, y + e); path.lineTo(x - e, y + e); path.lineTo(x - e, y); path.moveTo(x + e, y - e); path.lineTo(x - e, y + e); cv.drawPath(path, p) }
        val tr = q.type.right - (if (q.zoom == null) 12 else 2) * d; if (tr - q.type.left > 30 * d) text(cv, (engine.typeName(k) ?: "–") + " ▾", tr, hy, tr - q.type.left - 2 * d, min(20 * d, q.head.height() * .42f), if (on) Ink.on(col) else Ink.HAZE, body, 1)
        val n = q.params.size; val m = q.knobs; val dim = if (on) col else Ink.off(col)
        if (n == 0) { text(cv, if (!online) "" else if (k == "mod" && Nano.modBlocked(engine.dev.type)) "FX2 is using these knobs" else "No knobs on this type", m.centerX(), m.centerY(), m.width(), 13 * d, Ink.DIM, body); return }
        val cw = m.width() / n; val lab = q.lab; val nw = if (q.zig) 2 * (q.at[1].x - q.at[0].x) - 4 * d else cw - 2 * d; val names = brief(q.params.map { it.name }, if (q.zig) min(nw, 2 * q.rad) else nw)
        q.params.forEachIndexed { i, pr -> val t = "p:$k.${pr.id}"; val o = q.at[i]; val x = o.x; val v = engine.read(t)
            if (q.bars) { val top = m.top + 4 * d; val bot = m.bottom - lab - 2 * d; val bw = min(cw * .5f, 30 * d); fill(Ink.WELL); cv.drawRect(x - bw / 2, top, x + bw / 2, bot, p)
                if (v != null) { val y = bot - (bot - top) * v; val z0 = bot - (bot - top) * if (engine.bipolar(t)) .5f else 0f; fill(dim); cv.drawRect(x - bw / 2, min(y, z0), x + bw / 2, max(y, z0), p); fill(Ink.HAZE); cv.drawRect(x - bw * .8f, y - 2.5f * d, x + bw * .8f, y + 2.5f * d, p) }
            } else dial(cv, x, o.y, q.rad, t, v, engine.baseOf(t), dim, 0, q.rad > 19 * d)
            text(cv, names[i], x, if (q.zig && i % 2 == 0) m.top + lab / 2 else if (q.bars || q.zig) m.bottom - lab / 2 else min(m.bottom - lab / 2, o.y + q.rad + lab / 2 + 8 * d), if (q.zig) 2 * q.rad else nw, lab * .85f, Ink.HAZE, head) }
    }

    /** Knob names that fit. When one has no room at a readable size, the whole row uses short names, so they still match. */
    private fun brief(ns: List<String>, w: Float): List<String> { val all = ns.map { it.removeSuffix(" Hz").uppercase().replace(" KHZ", "K") }; tp.typeface = head; tp.textSize = 11 * d; return if (all.all { tp.measureText(it) <= w }) all else all.map { SHORT[it] ?: it } }

    private fun selector(cv: Canvas, c: Control, a: RectF) {
        val b = Nano.block(c.target.removePrefix("type:")); val col = Ink.of(c); plate(cv, a)
        val k = min(a.height() * .2f, 10 * d); val s = min(a.width() * .22f, 56 * d); fill(col)
        for (dir in intArrayOf(-1, 1)) { val x = if (dir < 0) a.left + s / 2 else a.right - s / 2; path.rewind(); path.moveTo(x + dir * k, a.centerY()); path.lineTo(x - dir * k * .7f, a.centerY() - k * 1.2f); path.lineTo(x - dir * k * .7f, a.centerY() + k * 1.2f); path.close(); cv.drawPath(path, p) }
        val two = a.height() > 40 * d; text(cv, (b?.let { engine.typeName(it.key) } ?: "–").uppercase(), a.centerX(), a.centerY() + if (two) 8 * d else 0f, a.width() - 2 * s, min(a.height() * .5f, 26 * d), Ink.HAZE, head)
        if (two) text(cv, c.label.uppercase(), a.centerX(), a.centerY() - 14 * d, a.width() - 2 * s, 13 * d, col, head)
    }

    private fun preset(cv: Canvas, c: Control, a: RectF) {
        val col = Ink.of(c); val k = corner(a); fill(Ink.WELL); cv.drawPath(cut(a, k), p); line(Ink.EDGE, 2 * d); cv.drawPath(cut(a, k), p)
        val s = engine.dev.slot; if (!online || s < 0) { text(cv, if (online) "READING…" else "NOT CONNECTED", a.centerX(), a.centerY(), a.width() - 28 * d, min(a.height() * .6f, 64 * d), Ink.DIM, head); return }
        val z = min(a.height() * .72f, 64 * d); val nw = min(a.width() * .24f, z * 1.35f); fill(col); cv.save(); cv.clipPath(cut(a, k)); cv.drawRect(a.left, a.top, a.left + nw, a.bottom, p); cv.restore()
        text(cv, "%02d".format(s + 1), a.left + nw / 2, a.centerY(), nw * .8f, z, Ink.on(col), head); text(cv, engine.dev.names[s].orEmpty(), a.left + nw + 12 * d, a.centerY(), a.width() - nw - 26 * d, z, col, head, -1)
    }

    // ---------------------------------------------------------------- motion, metronome, meter, status
    /** One cycle (or the whole envelope) as heights 0..1; x runs 0..1. */
    private fun preview(l: Lfo, x: Float): Float = when (l.wave) {
        Wave.ADSR -> { val hold = 400f; val all = l.attack + l.decay + hold + l.release; val t = x * all; when { t < l.attack -> t / l.attack; t < l.attack + l.decay -> 1 - (1 - l.sustain) * (t - l.attack) / l.decay; t < l.attack + l.decay + hold -> l.sustain
            else -> { val f = ((t - l.attack - l.decay - hold) / l.release.coerceAtLeast(1)).coerceIn(0f, 1f); l.sustain * (1 - f) * (1 - f) } } }
        Wave.FOLLOW -> abs(sin(x * 40.0) * exp(-(x * 2 % 1) * 3.0)).toFloat()
        Wave.TILT -> x * x * (3 - 2 * x); Wave.GESTURE -> { val q = x * (l.steps.size - 1); val i = q.toInt().coerceIn(0, l.steps.size - 2); l.steps[i] + (l.steps[i + 1] - l.steps[i]) * (q - i) }
        Wave.PATTERN -> l.steps[(x * l.steps.size).toInt().coerceIn(0, l.steps.size - 1)]
        Wave.STEPS -> RND[(x * 8).toInt() % 8]
        Wave.DRIFT -> { val i = (x * 7).toInt().coerceIn(0, 6); val f = x * 7 - i; val s = f * f * (3 - 2 * f); RND[i] + (RND[i + 1] - RND[i]) * s }
        else -> { val q = x + l.phase; (Engine.wave(l.wave, q.toDouble(), floatArrayOf(0f, 0f, 0f), l.skew) + 1) / 2 } }
    fun wave(cv: Canvas, l: Lfo, a: RectF, col: Int, w: Float) { val pa = Path(); val n = max(24, (a.width() / (1.5f * d)).toInt()); for (i in 0..n) { val x = a.left + a.width() * i / n; val y = a.bottom - a.height() * preview(l, (i / n.toFloat()).coerceAtMost(.9999f)); if (i == 0) pa.moveTo(x, y) else pa.lineTo(x, y) }
        line(col, w); p.strokeJoin = Paint.Join.ROUND; cv.drawPath(pa, p) }
    private fun speed(l: Lfo) = when { l.wave == Wave.ADSR -> "Envelope"; l.wave == Wave.FOLLOW -> "Your playing"; l.wave == Wave.TILT -> "Tilt"; l.beats > 0 -> Lfo.beatName(l.beats); else -> "%.2f Hz".format(l.hz) }
    private fun motion(cv: Canvas, c: Control, a: RectF) {
        val col = Ink.of(c); val on = engine.moving(c); val l = c.lfo; val bad = why(c); val hh = min(26 * d, a.height() * .28f)
        plate(cv, a)
        cv.save(); cv.clipPath(cut(a, corner(a))); fill(if (on) col else Ink.RAISED); cv.drawRect(a.left, a.top, a.right, a.top + hh, p); if (!on) { fill(col); cv.drawRect(a.left, a.top, a.left + 5 * d, a.top + hh, p) }; cv.restore(); rim(cv, a)
        val w = text(cv, c.label.uppercase(), a.left + 12 * d, a.top + hh / 2, a.width() * .6f, hh * .8f, if (on) Ink.on(col) else col, head, -1); text(cv, if (c.mode == Mode.MOMENTARY) "Hold" else if (on) "On" else "Off", a.right - 14 * d, a.top + hh / 2, a.width() - w - 34 * d, max(11 * d, hh * .52f), if (on) Ink.on(col) else Ink.DIM, body, 1)
        val fh = if (a.height() > 70 * d) 20 * d else 0f; val g = RectF(a.left + 12 * d, a.top + hh + 9 * d, a.right - 12 * d, a.bottom - fh - 8 * d)
        if (g.height() > 8 * d) { val at = engine.motionAt(c)
            if (l.wave == Wave.FOLLOW || l.wave == Wave.TILT) { val n = 20; for (i in 0 until n) { fill(if (at != null && !at.second.isNaN() && i < at.second * n) col else Ink.EDGE); val x = g.left + g.width() * i / n; cv.drawRect(x, g.top + g.height() * .2f, x + g.width() / n - 2 * d, g.bottom - g.height() * .2f, p) } }
            else { wave(cv, l, g, if (on) col else Ink.mix(col, Ink.PANEL, .45f), 3 * d); if (at != null && !at.second.isNaN()) { val y = g.bottom - g.height() * at.second.coerceIn(0f, 1f); if (l.wave == Wave.ADSR) { line(Ink.HAZE, 1.5f * d); cv.drawLine(g.left, y, g.right, y, p) } else { fill(Ink.HAZE); cv.drawCircle(g.left + g.width() * at.first, y, 6 * d, p) } } } }
        if (fh > 0) text(cv, bad?.takeIf { online } ?: "${target(c.target)}${if (c.targetY != "none") " + ${target(c.targetY)}" else ""} · ${speed(l)}", a.centerX(), a.bottom - 12 * d, a.width() - 26 * d, 12.5f * d, if (bad != null) Ink.DIM else Ink.HAZE, body)
    }
    private fun target(t: String): String { val b = blockOf(t) ?: return if (t.startsWith("cc:")) "CC ${t.substring(3)}" else if (t.startsWith("block:")) Nano.block(t.substring(6))?.name + " on/off" else if (t.startsWith("rate:")) "Motion speed" else if (t.startsWith("depth:")) "Motion depth" else if (t == "none") "Nothing yet" else when (t) { "g:in" -> "Input gain"; "g:usb" -> "USB volume"; "g:bt" -> "Bluetooth volume"; else -> t }; val id = t.substringAfter('.'); return Nano.shortName(b).lowercase().replaceFirstChar { it.uppercase() } + " " + id.replace('_', ' ') }

    private fun metronome(cv: Canvas, c: Control, a: RectF) {
        val col = Ink.of(c); val k = corner(a); plate(cv, a); val run = metro.running; val s = a.width() * .22f
        val n = metro.beats.coerceAtLeast(1); val bh = min(8 * d, a.height() * .14f); val gap = 3 * d; val bw = (a.width() - 2 * k - gap * (n - 1)) / n
        for (i in 0 until n) { val hot = run && metro.beat == i && android.os.SystemClock.uptimeMillis() - metro.beatAt < 160; fill(if (hot) (if (i == 0) Ink.HAZE else col) else if (run && metro.beat == i) Ink.mix(col, Ink.PANEL, .4f) else Ink.EDGE); val x = a.left + k + i * (bw + gap); cv.drawRect(x, a.top + 5 * d, x + bw, a.top + 5 * d + bh, p) }
        val cy = a.centerY() + bh * .5f; text(cv, "–", a.left + s / 2, cy, s, min(a.height() * .5f, 40 * d), col, head); text(cv, "+", a.right - s / 2, cy, s, min(a.height() * .5f, 40 * d), col, head)
        val two = a.height() > 46 * d; text(cv, "${engine.bpm.roundToInt()}", a.centerX(), cy - if (two) a.height() * .08f else 0f, a.width() - 2 * s, min(a.height() * .5f, 60 * d), if (run) col else Ink.HAZE, head)
        if (two) text(cv, if (run) "Tap to stop" else "Tap to start", a.centerX(), a.bottom - a.height() * .13f, a.width() - 2 * s, min(13 * d, a.height() * .2f), Ink.DIM, body)
    }

    private fun meter(cv: Canvas, c: Control, a: RectF) {
        plate(cv, a); val vert = a.height() >= a.width(); val g = if (vert) RectF(a.left + a.width() * .24f, a.top + 12 * d, a.right - a.width() * .24f, a.bottom - 44 * d) else RectF(a.left + 12 * d, a.top + 8 * d, a.right - 12 * d, a.bottom - 24 * d)
        val n = 24; for (i in 0 until n) { val q = i / (n - 1f); val lit = ear.running && q <= ear.level + .001f && ear.level > .01f; val pk = ear.running && ear.peak > .02f && i == (ear.peak * (n - 1)).roundToInt(); val base = if (q > .92f) Ink.PINK else if (q > .75f) Ink.palette[4] else Ink.of(c)
            fill(if (lit || pk) base else Ink.EDGE); if (vert) { val h = g.height() / n; val y = g.bottom - h * (i + 1); cv.drawRect(g.left, y, g.right, y + h - 2 * d, p) } else { val w = g.width() / n; val x = g.left + w * i; cv.drawRect(x, g.top, x + w - 2 * d, g.bottom, p) } }
        val sub = if (ear.running) ear.source.ifEmpty { "Listening" } else "Tap to listen"
        if (vert) { text(cv, c.label.uppercase(), a.centerX(), a.bottom - 29 * d, a.width() - 16 * d, 16 * d, Ink.HAZE, head); text(cv, sub, a.centerX() + 2 * d, a.bottom - 12 * d, a.width() - 22 * d, 12 * d, Ink.DIM, body) }
        else { text(cv, c.label.uppercase(), a.left + 14 * d, a.bottom - 12 * d, a.width() * .4f, 14 * d, Ink.HAZE, head, -1); text(cv, sub, a.right - 12 * d, a.bottom - 12 * d, a.width() * .5f, 12 * d, Ink.DIM, body, 1) }
    }

    private fun status(cv: Canvas, c: Control, a: RectF) {
        plate(cv, a); val rows = host.status().take(max(1, (a.height() / (18 * d)).toInt())); val h = min(30 * d, (a.height() - 14 * d) / rows.size); val y0 = a.centerY() - h * rows.size / 2
        rows.forEachIndexed { i, (k, v) -> val y = y0 + h * (i + .5f); val w = text(cv, k, a.left + 14 * d, y, a.width() * .45f, min(14 * d, h * .6f), Ink.DIM, body, -1); text(cv, v, a.right - 14 * d, y, a.width() - w - 38 * d, min(17 * d, h * .72f), Ink.HAZE, head, 1)
            if (i > 0) { line(Ink.EDGE, d); cv.drawLine(a.left + 14 * d, y - h / 2, a.right - 14 * d, y - h / 2, p) } }
    }

    // ---------------------------------------------------------------- playing
    /** sub is the knob being turned: the control itself, or one knob inside an effect pedal. */
    private class Grab(val c: Control, var x: Float, var y: Float) { var v = .5f; var sub: Control? = null; var foot = false; var bar = 0f; var sx = 0f; var sy = 0f; var gone = 0f; var hold: Runnable? = null }
    /** Set to the knob whose next move should be recorded. */
    var record: String? = null; private val track = ArrayList<Pair<Long, Float>>()
    private val grabs = HashMap<Int, Grab>()
    private var dragId = -1; private var ox = 0f; private var oy = 0f; private var o = IntArray(4); private var corner = 0; private var moved = false; private var tapAgain = false
    /** Something on this page changes by itself and needs redrawing. */
    fun alive() = metro.running || ear.running

    private fun hit(x: Float, y: Float): Control? { fun on(c: Control) = x >= c.x * cw() && x < (c.x + c.w) * cw() && y >= c.y * ch() && y < (c.y + c.h) * ch()
        return page.controls.lastOrNull { it.kind != Kind.FRAME && (editing || it.kind != Kind.LABEL) && on(it) } ?: if (editing) page.controls.lastOrNull { it.kind == Kind.FRAME && on(it) } else null }

    fun cancelTouches() { removeCallbacks(repeat); val g = grabs.values.toList(); grabs.clear(); g.forEach { up(it) }; dragId = -1 }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (editing) return edit(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> { val i = e.actionIndex; hit(e.getX(i), e.getY(i))?.let { c -> val q = local(c, e.getX(i), e.getY(i)); val g = Grab(c, q.x, q.y); g.sx = e.getX(i); g.sy = e.getY(i); grabs[e.getPointerId(i)] = g; down(g) } }
            MotionEvent.ACTION_MOVE -> for (i in 0 until e.pointerCount) grabs[e.getPointerId(i)]?.let { val q = local(it.c, e.getX(i), e.getY(i)); it.sx = e.getX(i); it.sy = e.getY(i); move(it, q.x, q.y) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> grabs.remove(e.getPointerId(e.actionIndex))?.let { up(it) }
            MotionEvent.ACTION_CANCEL -> cancelTouches()
        }
        invalidate(); return true
    }
    private fun buzz() { performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY, HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING) }
    private var step = 0; private val repeat = object : Runnable { override fun run() { engine.bpm = engine.bpm.roundToInt() + step.toFloat(); invalidate(); postDelayed(this, 90) } }
    private fun take(g: Grab, c: Control) { track.clear(); g.hold = Runnable { if (g.gone < 8 * d && grabs.containsValue(g) && record == null) { grabs.values.remove(g); buzz(); host.motionsFor(c.target, c.label) } }.also { postDelayed(it, 550) }; g.sub = c; g.v = engine.baseOf(c) ?: engine.value(c) ?: .5f }
    private fun down(g: Grab) { val c = g.c; val a = box(c); when (c.kind) {
        Kind.BUTTON, Kind.TILT, Kind.MOTION -> { buzz(); if (c.target == "scene" && c.scene.isEmpty() && c.snap.isEmpty() && online) host.emptyScene(c) else engine.press(c) }
        Kind.KNOB, Kind.FADER, Kind.WHEEL -> take(g, c)
        Kind.XY -> move(g, g.x, g.y)
        Kind.SELECTOR -> { val s = min(a.width() * .3f, 72 * d); val b = c.target.removePrefix("type:"); if (g.x < a.left + s) engine.stepType(b, -1) else if (g.x > a.right - s) engine.stepType(b, 1) else host.openTypes(b) }
        Kind.PRESET -> host.openPresets()
        Kind.EFFECT -> { val k = c.target.removePrefix("fx:"); val q = parts(c, a); when {
            q.sw.contains(g.x, g.y) || q.params.isEmpty() && g.y > q.head.bottom -> { g.foot = true; buzz(); engine.write("block:$k", if (engine.dev.on[k] == true) 0f else 1f, false) }
            q.zoom?.contains(g.x, g.y) == true -> host.zoom(k)
            g.y < q.head.bottom -> host.openTypes(k)
            else -> { val pr = q.params[q.nearest(g.x, g.y)]; if (q.bars) g.bar = q.knobs.height() - q.lab - 6 * d
                take(g, Control(c.id, Kind.KNOB, 0, 0, 1, 1, pr.name, c.color, "p:$k.${pr.id}")) } } }
        Kind.METRONOME -> { val s = a.width() * .22f; buzz(); if (g.x < a.left + s || g.x > a.right - s) { step = if (g.x < a.left + s) -1 else 1; engine.bpm = engine.bpm.roundToInt() + step.toFloat(); postDelayed(repeat, 450) } else metro.toggle() }
        Kind.METER -> host.meterTapped()
        else -> {} } }
    /** Knobs and faders move by how far you drag, so touching one never makes the sound jump. */
    private fun move(g: Grab, x: Float, y: Float) { val c = g.c; val s = g.sub; when {
        c.kind == Kind.XY -> { val a = box(c); engine.set(c, ((x - a.left) / a.width()).coerceIn(0f, 1f)); engine.set(c, ((a.bottom - y) / a.height()).coerceIn(0f, 1f), true) }
        s == null -> {}
        c.kind == Kind.FADER || c.kind == Kind.WHEEL -> { val a = box(c); val t = rail(a); val dv = if (a.height() >= a.width()) (g.y - y) / t.height() else (x - g.x) / t.width(); g.v = (g.v + dv).coerceIn(0f, 1f); if (dv != 0f) engine.set(s, g.v) }
        x != g.x || y != g.y -> { g.v = (g.v + if (g.bar > 0) (g.y - y) / g.bar else ((x - g.x) - (y - g.y)) / (190 * d)).coerceIn(0f, 1f); engine.set(s, g.v) } }
        if (s != null) { g.gone += abs(x - g.x) + abs(y - g.y); if (record == s.target) track.add(android.os.SystemClock.uptimeMillis() to g.v) }; g.x = x; g.y = y }
    private fun finish(t: String) { val a = track.toList(); track.clear(); if (a.size < 4 || a.last().first - a.first().first < 200) return; record = null; val t0 = a.first().first; val all = a.last().first - t0; var j = 0
        host.recorded(t, FloatArray(64) { i -> val at = t0 + all * i / 63; while (j < a.size - 2 && a[j + 1].first < at) j++; val (p0, v0) = a[j]; val (p1, v1) = a[j + 1]; v0 + (v1 - v0) * ((at - p0).toFloat() / (p1 - p0).coerceAtLeast(1)).coerceIn(0f, 1f) }, all.toInt()) }
    private fun up(g: Grab) { removeCallbacks(repeat); g.hold?.let { removeCallbacks(it) }; g.sub?.takeIf { it.target == record }?.let { s -> engine.settle(s); finish(s.target); return }; val c = g.c; when (c.kind) { Kind.BUTTON, Kind.TILT, Kind.MOTION -> engine.release(c); Kind.XY -> engine.settle(c); else -> g.sub?.let { engine.settle(it) } } }

    // ---------------------------------------------------------------- arranging
    private fun snap(v: Float) = (v / layout.snap).roundToInt() * layout.snap
    fun minSize(c: Control) = when (c.kind) { Kind.EFFECT -> 7 to 7; Kind.METRONOME -> 6 to 3; Kind.MOTION -> 5 to 4; else -> 2 to 2 }
    fun rotate(c: Control) { val cx = c.x + c.w / 2f; val cy = c.y + c.h / 2f; val w = c.h.coerceAtMost(COLS); val h = c.w.coerceAtMost(ROWS); c.rot = (c.rot + 1) % 4; c.w = w; c.h = h; c.x = snap(cx - w / 2f).coerceIn(0, COLS - w); c.y = snap(cy - h / 2f).coerceIn(0, ROWS - h) }
    private fun edit(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                ox = e.x; oy = e.y; moved = false; val s = selected; corner = 0
                if (s != null) { rect(s); val n = 26 * d; val l = abs(e.x - r.left) < n; val rr = abs(e.x - r.right) < n; val t = abs(e.y - r.top) < n; val b = abs(e.y - r.bottom) < n
                    // On something tiny the corners would cover everything, so only the bottom right one is live there.
                    corner = if (rr && b) 4 else if (min(r.width(), r.height()) < 62 * d) 0 else if (l && t) 1 else if (rr && t) 2 else if (l && b) 3 else 0 }
                val c = if (corner > 0) s else hit(e.x, e.y); val again = c != null && c === s && corner == 0
                selected = c; dragId = if (c == null) -1 else e.getPointerId(0); if (!again) host.selected(c)
                c?.let { o = intArrayOf(it.x, it.y, it.w, it.h) }; tapAgain = again
            }
            MotionEvent.ACTION_MOVE -> if (dragId == e.getPointerId(0)) selected?.let { c ->
                val dx = snap((e.x - ox) / cw()); val dy = snap((e.y - oy) / ch())
                if (!moved && (dx != 0 || dy != 0)) { moved = true; host.beforeEdit() }
                if (moved) { val (m0, m1) = minSize(c); val mw = if (c.rot % 2 == 0) m0 else m1; val mh = if (c.rot % 2 == 0) m1 else m0; val right = o[0] + o[2]; val bottom = o[1] + o[3]
                    if (corner == 0) { c.x = (o[0] + dx).coerceIn(0, COLS - c.w); c.y = (o[1] + dy).coerceIn(0, ROWS - c.h) }
                    if (corner == 1 || corner == 3) { c.x = (o[0] + dx).coerceIn(0, max(0, right - mw)); c.w = right - c.x }
                    if (corner == 2 || corner == 4) c.w = (o[2] + dx).coerceIn(min(mw, COLS - o[0]), COLS - o[0])
                    if (corner == 1 || corner == 2) { c.y = (o[1] + dy).coerceIn(0, max(0, bottom - mh)); c.h = bottom - c.y }
                    if (corner == 3 || corner == 4) c.h = (o[3] + dy).coerceIn(min(mh, ROWS - o[1]), ROWS - o[1]) }
            }
            MotionEvent.ACTION_UP -> { if (moved) host.afterEdit() else if (tapAgain) selected?.let { host.openSettings(it) }; dragId = -1 }
            MotionEvent.ACTION_CANCEL -> { if (moved) host.afterEdit(); dragId = -1 }
        }
        invalidate(); return true
    }
    // ---------------------------------------------------------------- screen readers
    private val access = Access(this) { spots() }
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES; contentDescription = "Controls" }
    override fun getAccessibilityNodeProvider() = access
    override fun dispatchHoverEvent(e: MotionEvent) = if ((context.getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager).isTouchExplorationEnabled) access.hover(e.x, e.y, e.actionMasked == MotionEvent.ACTION_HOVER_EXIT) else super.dispatchHoverEvent(e)
    /** A part of a control, given in the control's own space, as it lies on the screen. */
    private fun onScreen(c: Control, q: RectF): RectF { if (c.rot == 0) return RectF(q); val m = Matrix(); val a = rect(c); m.setRotate(90f * c.rot, a.centerX(), a.centerY()); return RectF(q).also { m.mapRect(it) } }
    private fun turn(c: Control, y: Boolean = false): (Int) -> Unit = { n -> (engine.baseOf(c).takeIf { !y } ?: engine.value(c, y))?.let { engine.set(c, (it + n * .05f).coerceIn(0f, 1f), y); engine.settle(c) } }
    private fun tap(c: Control) { if (c.target == "scene" && c.scene.isEmpty() && c.snap.isEmpty() && online) host.emptyScene(c) else { engine.press(c); postDelayed({ engine.release(c); invalidate() }, if (c.mode == Mode.MOMENTARY) 1500 else 60) } }
    private fun spots(): List<Spot> = page.controls.flatMap { c -> val a = box(c); val name = c.label.ifEmpty { c.kind.title }; val bad = why(c)
        fun whole() = RectF(rect(c))
        fun say(t: String, v: Float?) = v?.let { engine.show(t, it) } ?: bad ?: "Not available"
        if (editing) return@flatMap listOf(Spot(c.id, whole(), "$name, ${c.kind.title}", "${c.w} by ${c.h} at ${c.x}, ${c.y}" + if (c === selected) ", selected" else "", click = { if (c === selected) host.openSettings(c) else { selected = c; host.selected(c) } }, more = if (c.kind == Kind.LABEL && c.label.isEmpty()) emptyList() else {
            fun does(f: () -> Unit): () -> Unit = { host.beforeEdit(); f(); selected = c; host.afterEdit() }
            val n = layout.snap; val (mw, mh) = minSize(c).let { if (c.rot % 2 == 0) it else it.second to it.first }
            listOf("Move left" to does { c.x = (c.x - n).coerceAtLeast(0) }, "Move right" to does { c.x = (c.x + n).coerceAtMost(COLS - c.w) }, "Move up" to does { c.y = (c.y - n).coerceAtLeast(0) }, "Move down" to does { c.y = (c.y + n).coerceAtMost(ROWS - c.h) },
                "Make wider" to does { c.w = (c.w + n).coerceAtMost(COLS - c.x) }, "Make narrower" to does { c.w = (c.w - n).coerceAtLeast(min(mw, c.w)) }, "Make taller" to does { c.h = (c.h + n).coerceAtMost(ROWS - c.y) }, "Make shorter" to does { c.h = (c.h - n).coerceAtLeast(min(mh, c.h)) }) }))
        when (c.kind) {
            Kind.BUTTON, Kind.TILT -> { val on = engine.isOn(c) || c.target == "metro" && metro.running; listOf(Spot(c.id, whole(), name, bad ?: if (on) "On" else if (c.target.startsWith("block:") || c.target == "tuner" || c.target == "metro") "Off" else "", on, click = { tap(c) })) }
            Kind.MOTION -> listOf(Spot(c.id, whole(), "$name motion", bad ?: "${c.lfo.wave.title}, moves ${target(c.target)}", engine.moving(c), click = { tap(c) }))
            Kind.KNOB, Kind.FADER, Kind.WHEEL -> listOf(Spot(c.id, whole(), name, say(c.target, engine.value(c)), value = engine.value(c), hold = { host.motionsFor(c.target, c.label) }, step = turn(c)))
            Kind.XY -> { val m = RectF(a.left, a.top, a.right, a.centerY()); val q = RectF(a.left, a.centerY(), a.right, a.bottom); listOf(Spot(c.id, onScreen(c, m), "$name, left and right", say(c.target, engine.value(c)), value = engine.value(c), step = turn(c)), Spot(c.id + "y", onScreen(c, q), "$name, up and down", say(c.targetY, engine.value(c, true)), value = engine.value(c, true), step = turn(c, true))) }
            Kind.SELECTOR -> { val b = c.target.removePrefix("type:"); listOf(Spot(c.id, whole(), "$name type", bad ?: engine.typeName(b).orEmpty(), click = { host.openTypes(b) }, step = { engine.stepType(b, it) })) }
            Kind.PRESET -> listOf(Spot(c.id, whole(), "Preset", if (online && engine.dev.slot >= 0) "${engine.dev.slot + 1}, ${engine.dev.names[engine.dev.slot].orEmpty()}" else "Not connected", click = { host.openPresets() }))
            Kind.EFFECT -> { val k = c.target.removePrefix("fx:"); val q = parts(c, a); val on = engine.dev.on[k] == true; val out = ArrayList<Spot>()
                out.add(Spot(c.id + "f", onScreen(c, q.sw), "$name switch", if (!online) "Not connected" else if (on) "On" else "Off", on, click = { engine.write("block:$k", if (on) 0f else 1f, false) }))
                if (q.type.width() > 0) out.add(Spot(c.id + "t", onScreen(c, q.type), "$name type", engine.typeName(k) ?: "Not connected", click = { host.openTypes(k) }))
                q.zoom?.let { out.add(Spot(c.id + "z", onScreen(c, it), "$name, open full screen", click = { host.zoom(k) })) }
                q.params.forEachIndexed { i, pr -> val t = "p:$k.${pr.id}"; val one = Control(c.id, Kind.KNOB, 0, 0, 1, 1, pr.name, c.color, t); out.add(Spot(c.id + pr.id, onScreen(c, q.spot(i)), "$name ${pr.name}", say(t, engine.read(t)), value = engine.read(t), hold = { host.motionsFor(t, pr.name) }, step = turn(one))) }; out }
            Kind.METRONOME -> { val w = a.width() * .22f; fun bpm(n: Int) { engine.bpm = engine.bpm.roundToInt() + n.toFloat() }; listOf(Spot(c.id + "-", onScreen(c, RectF(a.left, a.top, a.left + w, a.bottom)), "Slower", click = { bpm(-1) }), Spot(c.id, onScreen(c, RectF(a.left + w, a.top, a.right - w, a.bottom)), "Metronome", "${engine.bpm.roundToInt()} BPM", metro.running, click = { metro.toggle() }), Spot(c.id + "+", onScreen(c, RectF(a.right - w, a.top, a.right, a.bottom)), "Faster", click = { bpm(1) })) }
            Kind.METER -> listOf(Spot(c.id, whole(), "$name meter", if (ear.running) "Listening" else "Off", ear.running, click = { host.meterTapped() }))
            Kind.STATUS -> listOf(Spot(c.id, whole(), host.status().joinToString(", ") { "${it.first}: ${it.second}" }))
            Kind.LABEL -> listOf(Spot(c.id, whole(), name)); Kind.FRAME -> emptyList()
        } }
    companion object {
        /** Which knobs matter most when there isn't room for all of them. */
        private val MAIN = listOf("gain", "level", "mix", "time", "decay", "feedback", "rate", "depth", "threshold", "tone", "position", "bass", "treble", "mid", "ratio")
        private val SHORT = mapOf("MOD DEPTH" to "DEPTH", "MOD RATE" to "RATE", "PRE DELAY" to "PRE", "FEEDBACK" to "FDBK", "LOW CUT" to "LO CUT", "HIGH CUT" to "HI CUT", "THRESHOLD" to "THRESH", "CROSSOVER" to "XOVER", "SENSITIVITY" to "SENS", "POSITION" to "POS")
        private val RND = floatArrayOf(.45f, .9f, .2f, .65f, .05f, .8f, .35f, 1f)
    }
}
