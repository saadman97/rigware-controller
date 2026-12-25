package com.rigware.controller

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.text.InputType
import android.util.AtomicFile
import android.view.*
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToInt

class MainActivity : Activity(), Surface.Host, SensorEventListener {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var engine: Engine; private lateinit var link: Link; private lateinit var surface: Surface
    private lateinit var bar: LinearLayout; private lateinit var root: FrameLayout; private lateinit var under: LinearLayout; private var cutL = 0; private var cutR = 0; private var panel: View? = null; private val sheets = ArrayList<View>()
    private lateinit var metro: Metronome; private lateinit var ear: Ear; private lateinit var cabs: Cabs
    private var layouts = ArrayList<Layout>(); private var cur = 0; private var pageNo = 0
    private val undo = ArrayDeque<String>(); private val redo = ArrayDeque<String>()
    private var linkState = Link.St.OFF; private var linkText = "Not connected"; private var learning: Control? = null
    private val d get() = resources.displayMetrics.density
    private val head: Typeface by lazy { resources.getFont(R.font.saira_black) }; private val body: Typeface by lazy { resources.getFont(R.font.barlow_semibold) }
    private val layout get() = layouts[cur]
    private val file by lazy { AtomicFile(File(filesDir, "layouts.json")) }

    // ------------------------------------------------------------ lifecycle
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Ink.skin = Skin.all.firstOrNull { it.key == getPreferences(0).getString("skin", "") } ?: Skin.STAGE; load()
        engine = Engine(object : Engine.Out {
            override fun discrete(m: ByteArray) = link.discrete(m).let { }
            override fun continuous(key: Int, m: ByteArray) = link.continuous(key, m)
            override fun resync() = link.resync()
            override fun page(cmd: String) { val n = layout.pages.size; go(when (cmd) { "next" -> (pageNo + 1) % n; "prev" -> (pageNo + n - 1) % n; else -> (cmd.toIntOrNull() ?: 0).coerceIn(0, n - 1) }) }
            override fun question(key: Int, m: () -> ByteArray) = link.question(key, m)
            override fun app(cmd: String) { if (cmd == "metro") metro.toggle() else openToneCommand() }
        }) { SystemClock.uptimeMillis() }
        link = Link(applicationContext, { s, t -> linkState = s; linkText = t; surface.online = s == Link.St.READY; engine.setOnline(s == Link.St.READY); buildBar() }, { engine.apply(it); surface.invalidate() })
        val pr = getPreferences(0)
        metro = Metronome({ engine.bpm }) { ui.post { engine.restart() } }.apply { beats = pr.getInt("beats", 4); sound = pr.getInt("click", 0); volume = pr.getFloat("clickVol", .8f) }
        engine.bpm = pr.getFloat("bpm", 120f); ear = Ear(applicationContext); cabs = Cabs(link::command, File(filesDir, "cabs"))
        surface = Surface(this, engine, metro, ear).also { it.host = this }
        bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(1), 0, dp(1), 0) }
        root = FrameLayout(this)
        under = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false; setPadding(dp(SIDE), 0, dp(SIDE), dp(4)); addView(bar, LinearLayout.LayoutParams(-1, dp(BAR))); addView(surface, LinearLayout.LayoutParams(-1, 0, 1f)) }
        root.addView(under); setContentView(root); dress()
        root.setOnApplyWindowInsetsListener { _, i -> val c = i.displayCutout; val l = c?.safeInsetLeft ?: 0; val r = c?.safeInsetRight ?: 0; if (l != cutL || r != cutR) { cutL = l; cutR = r; under.setPadding(l + dp(SIDE), 0, r + dp(SIDE), dp(4)); closePanel(); sheets.forEach { it.setPadding(l, dp(10), r, dp(10)) } }; i }
        useLayout(cur); if (b == null) wavFrom(intent)
    }
    private fun dress() { root.setBackgroundColor(Ink.STAGE); window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Ink.STAGE)) }
    private fun wear(s: Skin) { Ink.skin = s; getPreferences(0).edit().putString("skin", s.key).apply(); closePanel(); closeSheet(true); dress(); buildBar(); surface.invalidate() }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); wavFrom(i) }
    override fun onStart() { super.onStart(); if (permitted()) link.start() else requestPermissions(needed(), 1); ui.post(ticker) }
    override fun onStop() { surface.cancelTouches(); engine.releaseAll(); engine.stopAllMotion(); setTilt(); metro.stop(); ear.stop(); getPreferences(0).edit().putFloat("bpm", engine.bpm).apply(); ui.removeCallbacks(ticker); save(); link.stop(); super.onStop() }
    override fun onWindowFocusChanged(has: Boolean) { super.onWindowFocusChanged(has); if (has) immersive() else { surface.cancelTouches(); engine.releaseAll() } }
    @Suppress("DEPRECATION") private fun immersive() { window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION }
    private var shownBpm = 0
    private val ticker = object : Runnable { override fun run() {
        engine.level = ear.level; if (engine.needsLevel() && !ear.running && !earAsked) { earAsked = true; listen() }
        if (engine.tick() || surface.alive()) surface.invalidate(); setTilt()
        val b = engine.bpm.roundToInt() * 2 + if (metro.running) 1 else 0; if (b != shownBpm) { shownBpm = b; bar.findViewWithTag<TextView>("tempo")?.let { styleTempo(it) }; surface.invalidate() }
        ui.postDelayed(this, 25) } }

    private fun needed() = if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN) else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    private fun permitted() = needed().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) { if (c == 5) { if (r.firstOrNull() == PackageManager.PERMISSION_GRANTED) ear.start() else toast("Without the microphone the app can't hear how hard you play"); return }; link.start(); if (!permitted()) { linkText = "Bluetooth permission needed"; buildBar() } }

    private var backAt = 0L
    @Deprecated("Fine for one activity") override fun onBackPressed() {
        if (sheets.isNotEmpty()) { if (sheets.last().tag != "busy") closeSheet(); return }
        if (panel != null) { closePanel(); return }
        if (surface.editing) { edit(false); return }
        if (zoomed != null || surface.record != null) { go(pageNo); return }
        val t = SystemClock.uptimeMillis(); if (t - backAt < 2000) finish() else { backAt = t; toast("Press back again to leave") }
    }
    /** Volume buttons, Bluetooth page-turners and USB/Bluetooth keyboards can press any on-screen button. */
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val k = e.keyCode
        learning?.let { c -> if (k == KeyEvent.KEYCODE_BACK) { return super.dispatchKeyEvent(e) }; if (e.action == KeyEvent.ACTION_UP) { change { c.key = k }; learning = null; toast("Linked"); openSettings(c) }; return true }
        if (!surface.editing && k != KeyEvent.KEYCODE_BACK && sheets.isEmpty()) {
            val c = layout.pages[pageNo].controls.firstOrNull { it.key == k && (it.kind == Kind.BUTTON || it.kind == Kind.MOTION) }
            if (c != null) { if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) engine.press(c) else if (e.action == KeyEvent.ACTION_UP) engine.release(c); surface.invalidate(); return true }
        }
        return super.dispatchKeyEvent(e)
    }

    // ------------------------------------------------------------ tilt
    private var tiltOn = false; private var tiltV = 0f
    private fun setTilt() { val want = engine.needsTilt(); if (want == tiltOn) return; tiltOn = want
        val sm = getSystemService(SENSOR_SERVICE) as SensorManager
        if (want) { val s = sm.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER); if (s == null) { toast("This phone has no tilt sensor"); engine.tilting.clear() } else sm.registerListener(this, s, 20000) } else sm.unregisterListener(this) }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    override fun onSensorChanged(e: SensorEvent) { @Suppress("DEPRECATION") val sign = if (windowManager.defaultDisplay.rotation == android.view.Surface.ROTATION_270) -1 else 1
        tiltV += ((e.values[0] * sign / 9.81f).coerceIn(0f, 1f) - tiltV) * .35f; engine.tilt = tiltV
        layout.all().filter { it.id in engine.tilting }.forEach { engine.write(it.target, tiltV, true) }; surface.invalidate() }

    // ------------------------------------------------------------ layouts
    private fun load() {
        runCatching { val o = JSONObject(String(file.readFully())); val a = o.getJSONArray("layouts"); for (i in 0 until a.length()) layouts.add(Layout.from(a.getJSONObject(i))); cur = o.optInt("current"); pageNo = o.optInt("page") }
            .onFailure { if (file.baseFile.exists()) runCatching { file.baseFile.copyTo(File(filesDir, "layouts-unreadable.json"), true) }; layouts.clear() }
        var added = false; val fresh = layouts.isEmpty(); if (fresh) layouts.add(Defaults.nanocore())
        if (!getPreferences(0).getBoolean("board2", false)) { getPreferences(0).edit().putBoolean("board2", true).apply(); layouts.add(Defaults.board()); cur = layouts.size - 1; pageNo = 0; added = true; if (!fresh) ui.postDelayed({ toast("New layout: Pedalboard. Your old one is under its name at the top.") }, 1200) }
        cur = cur.coerceIn(0, layouts.size - 1); layouts.forEach { l -> l.all().forEach { it.lfo.on = false } }; if (added) save()
    }
    private fun save() { val o = JSONObject().put("current", cur).put("page", pageNo).put("layouts", JSONArray().also { a -> layouts.forEach { a.put(it.json()) } })
        val s = file.startWrite(); try { s.write(o.toString().toByteArray()); file.finishWrite(s) } catch (e: java.io.IOException) { file.failWrite(s); toast("Couldn't save: ${e.message}") } }
    private fun useLayout(i: Int) { surface.cancelTouches(); engine.stopAllMotion(); cur = i; engine.layout = layout; surface.layout = layout; engine.channel = getPreferences(0).getInt("ch", 0); undo.clear(); redo.clear(); go(pageNo.coerceIn(0, layout.pages.size - 1)) }
    private var zoomed: String? = null
    private fun go(p: Int) { closePanel(); zoomed = null; surface.record = null; pageNo = p; surface.page = layout.pages[p]; buildBar() }
    override fun beforeEdit() { undo.addLast(layout.json().toString()); if (undo.size > 60) undo.removeFirst(); redo.clear() }
    override fun afterEdit() { save(); buildBar(); surface.invalidate() }
    private fun change(f: () -> Unit) { beforeEdit(); f(); afterEdit() }
    private fun swap(from: ArrayDeque<String>, to: ArrayDeque<String>) { val s = from.removeLastOrNull() ?: return; to.addLast(layout.json().toString()); val was = surface.selected?.id; closePanel(); engine.stopAllMotion(); layouts[cur] = Layout.from(JSONObject(s)).also { l -> l.all().forEach { it.lfo.on = false } }; engine.layout = layout; surface.layout = layout; go(pageNo.coerceIn(0, layout.pages.size - 1)); surface.page.controls.firstOrNull { it.id == was }?.let { surface.selected = it; buildBar() }; save() }
    private fun edit(on: Boolean) { if (zoomed != null) go(pageNo); closePanel(); surface.cancelTouches(); engine.releaseAll(); surface.editing = on; if (!on) save(); buildBar() }

    // ------------------------------------------------------------ top bar
    private fun dp(v: Int) = (v * d).roundToInt()
    private val asButton = object : View.AccessibilityDelegate() { override fun onInitializeAccessibilityNodeInfo(v: View, n: android.view.accessibility.AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(v, n); n.className = "android.widget.Button" } }
    private fun chip(t: String, on: Boolean = false, color: Int = Ink.LIME, enabled: Boolean = true, f: () -> Unit) = TextView(this).apply {
        text = t; textSize = 14f; typeface = body; gravity = Gravity.CENTER; setPadding(dp(12), 0, dp(12), 0); minWidth = dp(48); isSingleLine = true; isSelected = on; accessibilityDelegate = asButton
        setTextColor(if (on) Ink.on(color) else if (enabled) Ink.HAZE else Ink.MUTE); background = Slab(if (on) color else Ink.RAISED, 8 * d); isEnabled = enabled; isClickable = true; isFocusable = true; defaultFocusHighlightEnabled = false; contentDescription = t; setOnClickListener { f() } }
    /** A page tab: big condensed letters, underlined when you're on it. */
    private fun tab(t: String, on: Boolean, f: () -> Unit) = TextView(this).apply { text = t.uppercase(); textSize = 20f; typeface = head; gravity = Gravity.CENTER; setPadding(dp(10), 0, dp(10), 0); isSingleLine = true; setTextColor(if (on) Ink.LIME else Ink.DIM); contentDescription = t; isSelected = on; accessibilityDelegate = asButton; setOnClickListener { f() }
        if (on) background = object : android.graphics.drawable.Drawable() { val q = android.graphics.Paint().apply { color = Ink.LIME }; override fun draw(c: android.graphics.Canvas) { c.drawRect(bounds.left + 10 * d, bounds.bottom - 4 * d, bounds.right - 10 * d, bounds.bottom.toFloat(), q) }; override fun setAlpha(a: Int) {}; override fun setColorFilter(f: android.graphics.ColorFilter?) {}; @Deprecated("Required") override fun getOpacity() = -3 } }
    private fun styleTempo(v: TextView) { v.text = "${engine.bpm.roundToInt()} BPM"; v.contentDescription = v.text; v.setTextColor(if (metro.running) Ink.on(Ink.LIME) else Ink.HAZE); val q = v.paddingLeft; v.background = inset(Slab(if (metro.running) Ink.LIME else Ink.RAISED, 8 * d)); v.setPadding(q, 0, q, 0) }
    /** Bar buttons look 36 high but can be touched over the full 48. */
    private fun inset(b: android.graphics.drawable.Drawable) = android.graphics.drawable.InsetDrawable(b, 0, dp(6), 0, dp(6))
    private val wide get() = resources.displayMetrics.let { it.widthPixels / it.density } >= 760
    private fun LinearLayout.put(v: View, w: Int = -2, weight: Float = 0f, h: Int = dp(48)) = addView(v, LinearLayout.LayoutParams(w, h, weight).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
    private fun buildBar() { fillBar(); trim(bar) }
    private fun trim(g: LinearLayout) { for (i in 0 until g.childCount) g.getChildAt(i).let { v -> v.layoutParams = (v.layoutParams as LinearLayout.LayoutParams).apply { height = -1; topMargin = 0; bottomMargin = 0 }; if (v.background is Slab) v.background = inset(v.background); if (v is TextView) dp(if (wide) 12 else 9).let { v.setPadding(it, 0, it, 0) }; v.isFocusable = false } }
    private var toolsX = 0
    private fun fillBar() {
        bar.removeAllViews()
        if (surface.editing) {
            val s = surface.selected; val tools = LinearLayout(this)
            tools.put(chip("Add", true) { addDialog() })
            tools.put(chip("Settings", enabled = s != null) { surface.selected?.let { openSettings(it) } })
            tools.put(chip("Rotate", enabled = s != null) { surface.selected?.let { c -> closePanel(); change { surface.rotate(c) } } })
            tools.put(chip("Copy", enabled = s != null) { surface.selected?.let { c -> change { val n = Control.from(c.json()); n.id = Defaults.newId(); n.lfo.on = false; place(n); surface.page.controls.add(n); surface.selected = n } } })
            tools.put(chip("Delete", enabled = s != null) { surface.selected?.let { c -> closePanel(); change { engine.stopMotion(c); surface.page.controls.remove(c); surface.selected = null } } })
            tools.put(chip("Undo", enabled = undo.isNotEmpty()) { swap(undo, redo) }); tools.put(chip("Redo", enabled = redo.isNotEmpty()) { swap(redo, undo) })
            tools.put(chip("Grid") { gridSheet() }); tools.put(chip("Page") { pageDialog() })
            trim(tools)
            // The tools scroll on a small phone; Done always stays in reach.
            bar.put(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(dp(24)); addView(tools); val x = toolsX; post { scrollTo(x, 0) }; setOnScrollChangeListener { _, now, _, _, _ -> toolsX = now } }, 0, 1f); bar.put(chip("Done", true) { edit(false) })
            return
        }
        val ok = linkState == Link.St.READY
        bar.put(chip(if (ok) "● $linkText" else if (wide) "Not connected" else "No pedal", ok, Ink.LIME) { linkDialog() }.apply { if (!ok) setTextColor(Ink.PINK) })
        val z = zoomed; if (z != null) bar.put(chip("‹ Back") { go(pageNo) }) else if (wide) bar.put(chip(layout.name + " ▾") { layoutSheet() }.apply { maxWidth = dp(150); ellipsize = android.text.TextUtils.TruncateAt.END })
        val tabs = LinearLayout(this); var here: View? = null
        if (z != null) Nano.blocks.forEach { b -> tabs.addView(tab(b.name, b.key == z) { zoom(b.key) }.also { if (b.key == z) here = it }, LinearLayout.LayoutParams(-2, -1)) }
        else layout.pages.forEachIndexed { i, p -> tabs.addView(tab(p.name, i == pageNo) { go(i) }.also { if (i == pageNo) here = it }, LinearLayout.LayoutParams(-2, -1)) }
        val roll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(dp(24)); addView(tabs) }
        roll.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> here?.let { roll.scrollTo((it.left - (roll.width - it.width) / 2).coerceAtLeast(0), 0) } }
        bar.addView(roll, LinearLayout.LayoutParams(0, -1, 1f))
        if (wide) bar.put(chip("") { openTempo() }.apply { tag = "tempo"; styleTempo(this) }); bar.put(chip("Edit") { edit(true) }); bar.put(chip("Menu") { menu() })
    }

    // ------------------------------------------------------------ dialogs
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun closeSheet(all: Boolean = false) { (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0); do { sheets.removeLastOrNull()?.let { root.removeView(it) } } while (all && sheets.isNotEmpty()); shield(); immersive() }
    /** Screen readers should only find the sheet on top. */
    private fun shield() { for (v in listOf(under, panel) + sheets.dropLast(1)) v?.importantForAccessibility = if (sheets.isEmpty()) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS; sheets.lastOrNull()?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO }
    private fun TextView.heading() { if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true }
    /** A panel over the surface. fill adds the content; buttons go along the bottom. */
    private fun sheet(title: String, wide: Float = .86f, busy: Boolean = false, buttons: List<Pair<String, () -> Unit>> = emptyList(), fill: LinearLayout.() -> Unit): ScrollView {
        surface.cancelTouches(); val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), dp(if (buttons.isEmpty()) 16 else 6)); fill() }
        val scroll = ScrollView(this).apply { addView(list); isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(dp(18)) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = Slab(Ink.SHEET, 16 * d, Ink.EDGE); isClickable = true
            addView(LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(19), dp(8), dp(16), dp(4)); addView(TextView(this@MainActivity).apply { text = title.uppercase(); textSize = 24f; includeFontPadding = false; typeface = head; setTextColor(Ink.HAZE); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; heading() }, LinearLayout.LayoutParams(0, -2, 1f)); if (!busy) put(chip("Close") { closeSheet() }) })
            addView(scroll, LinearLayout.LayoutParams(-1, -2, 1f))
            if (buttons.isNotEmpty()) addView(LinearLayout(this@MainActivity).apply { gravity = Gravity.END; setPadding(dp(16), dp(4), dp(16), dp(12)); buttons.forEachIndexed { i, (t, f) -> put(chip(t, i == buttons.size - 1) { f() }) } }) }
        val back = FrameLayout(this).apply { setBackgroundColor(Ink.skin.scrim); isClickable = true; if (busy) tag = "busy" else setOnClickListener { closeSheet() }; setPadding(cutL, dp(10), cutR, dp(10)); addView(box, FrameLayout.LayoutParams(((root.width - cutL - cutR).coerceAtLeast(dp(480)) * (if (this@MainActivity.wide) wide else wide.coerceAtLeast(.8f) + .08f)).toInt(), -2, Gravity.CENTER)) }
        if (android.os.Build.VERSION.SDK_INT >= 28) box.accessibilityPaneTitle = title; root.addView(back, FrameLayout.LayoutParams(-1, -1)); sheets.add(back); shield(); box.translationY = 14 * d; back.alpha = 0f; back.animate().alpha(1f).setDuration(110).start(); box.animate().translationY(0f).setDuration(140).start(); return scroll
    }
    private fun LinearLayout.note(s: String, col: Int = Ink.DIM, size: Float = 14f) = addView(TextView(this@MainActivity).apply { text = s; textSize = size; typeface = body; setTextColor(col); setLineSpacing(0f, 1.12f); setPadding(dp(3), dp(6), dp(3), dp(10)) })
    private fun LinearLayout.section(s: String) = addView(TextView(this@MainActivity).apply { text = s.uppercase(); textSize = 16f; includeFontPadding = false; typeface = head; setTextColor(Ink.LIME); setPadding(dp(3), dp(12), 0, dp(4)); heading() })
    private fun LinearLayout.flow(vararg v: View, h: Int = 48) = addView(Flow(this@MainActivity, dp(6)).apply { v.forEach { addView(it, ViewGroup.LayoutParams(it.layoutParams?.width ?: -2, dp(h))) }; setPadding(dp(3), dp(3), dp(3), dp(3)) })
    /** Equal columns of big buttons. */
    private fun LinearLayout.grid(most: Int, items: List<View>, h: Int = 52) { val cols = if (wide) most else if (most == 5) 4 else most.coerceAtMost(3); items.chunked(cols).forEach { row -> addView(LinearLayout(this@MainActivity).apply { isBaselineAligned = false; row.forEach { put(it, 0, 1f, dp(h)) }; repeat(cols - row.size) { put(View(this@MainActivity), 0, 1f, dp(h)) } }) } }
    private fun tile(t: String, on: Boolean = false, col: Int = Ink.LIME, f: () -> Unit) = chip(t, on, col, f = f).apply { setLineSpacing(0f, .92f); includeFontPadding = false; isSingleLine = false; maxLines = 2; setAutoSizeTextTypeUniformWithConfiguration(12, 16, 1, android.util.TypedValue.COMPLEX_UNIT_SP); gravity = Gravity.CENTER_VERTICAL or Gravity.START }
    private fun LinearLayout.slider(name: String, min: Float, max: Float, v: Float, curve: Boolean, fmt: (Float) -> String, start: () -> Unit = {}, end: () -> Unit = {}, f: (Float) -> Unit) {
        fun to(i: Int): Float { val x = i / 1000f; return min + (max - min) * (if (curve) x * x else x) }
        val t = TextView(this@MainActivity).apply { typeface = body; textSize = 14f; setTextColor(Ink.HAZE); text = "$name: ${fmt(v)}"; setPadding(dp(3), dp(10), 0, 0) }; addView(t); var begun = false
        addView(SeekBar(this@MainActivity).apply { this.max = 1000; val x = (v - min) / (max - min); progress = ((if (curve) kotlin.math.sqrt(x.coerceAtLeast(0f)) else x) * 1000).roundToInt(); contentDescription = name; progressTintList = ColorStateList.valueOf(Ink.LIME); thumbTintList = progressTintList; progressBackgroundTintList = ColorStateList.valueOf(Ink.DIM)
            fun say(s: String) { if (Build.VERSION.SDK_INT >= 30) stateDescription = s }; say(fmt(v))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener { override fun onStartTrackingTouch(s: SeekBar) { start(); begun = true }; override fun onStopTrackingTouch(s: SeekBar) { end(); begun = false }
                override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) { if (user) { if (!begun) start(); f(to(p)); t.text = "$name: ${fmt(to(p))}"; say(fmt(to(p))); surface.invalidate() } } }) }, LinearLayout.LayoutParams(-1, dp(48))) }
    /** A grid of big buttons, so most lists fit on screen without scrolling. */
    private fun pick(title: String, items: List<String>, mark: Int = -1, f: (Int) -> Unit) {
        val longest = items.maxOfOrNull { it.length } ?: 0; val cols = if (items.size > 12 && longest <= 24 && wide) 4 else if (longest > 24 && items.size < 12) 2 else 3
        val s = sheet(title) { grid(cols, items.mapIndexed { i, t -> tile(t, i == mark) { closeSheet(); f(i) } }) }
        if (mark >= 0) s.post { s.scrollTo(0, (((s.getChildAt(0) as LinearLayout).getChildAt(mark / cols)?.top ?: 0) - dp(60)).coerceAtLeast(0)) }
    }
    private fun ask(title: String, start: String, number: Boolean = false, f: (String) -> Unit) { val e = EditText(this).apply { setText(start); selectAll(); isSingleLine = true; textSize = 20f; typeface = body; setTextColor(Ink.HAZE); backgroundTintList = ColorStateList.valueOf(Ink.LIME); highlightColor = Ink.mix(Ink.LIME, Ink.SHEET, .6f); contentDescription = title; imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI or android.view.inputmethod.EditorInfo.IME_ACTION_DONE; inputType = if (number) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        val go = { val t = e.text.toString().trim(); closeSheet(); f(t) }; e.setOnEditorActionListener { _, _, _ -> go(); true }
        sheet(title, .6f, buttons = listOf("Cancel" to { closeSheet() }, "OK" to go)) { addView(e, LinearLayout.LayoutParams(-1, dp(54))) }; (sheets.last() as FrameLayout).getChildAt(0).layoutParams = ((sheets.last() as FrameLayout).getChildAt(0).layoutParams as FrameLayout.LayoutParams).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }
        e.requestFocus(); e.post { (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(e, 0) } }
    private fun sure(title: String, msg: String, yes: String, f: () -> Unit) = sheet(title, .62f, buttons = listOf("Cancel" to { closeSheet() }, yes to { closeSheet(); f() })) { note(msg, Ink.HAZE, 16f) }
    private fun tell(title: String, msg: String) = sheet(title, .62f, buttons = listOf("OK" to { closeSheet() })) { note(msg, Ink.HAZE, 16f) }
    private fun askNum(title: String, start: Int, min: Int, max: Int, f: (Int) -> Unit) = ask("$title ($min–$max)", "$start", true) { s -> val n = s.toIntOrNull(); if (n == null || n !in min..max) toast("Enter a number from $min to $max") else f(n) }

    private fun linkDialog() {
        if (!permitted()) { if (needed().any { shouldShowRequestPermissionRationale(it) }) requestPermissions(needed(), 1) else startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))); return }
        val ok = linkState == Link.St.READY
        sheet(if (ok) "Connected by $linkText" else linkText, .7f, buttons = listOf("MIDI channel ${engine.channel + 1}" to { closeSheet(); askNum("MIDI channel", engine.channel + 1, 1, 16) { engine.channel = it - 1; getPreferences(0).edit().putInt("ch", it - 1).apply() } }, "Reconnect" to { closeSheet(); link.retry() })) {
            if (ok && linkText == "USB") { note(if (link.standby) "Bluetooth is connected too and waiting, so you can unplug the cable at any time." else "Bluetooth isn't ready to take over yet. If this doesn't change, restart the pedal's Bluetooth. The connection drops for a few seconds.", Ink.HAZE, 16f); if (!link.standby) flow(chip("Restart the pedal's Bluetooth") { closeSheet(); link.wakeBluetooth(); toast("Restarting its Bluetooth. Leave the cable in.") }) }
            note(if (ok) "The app reads your NanoCore, so the lights match the pedal. It last answered in ${link.pingMs} ms." else "1. Turn the NanoCore on and check that its Bluetooth MIDI is on.\n2. Close ToneCommand on every phone and computer. Only one can be connected at a time.\n3. Still nothing? Turn the NanoCore's Bluetooth off and on. It goes quiet when nothing has been connected to it for a while.\n4. Tap Reconnect.\n\nYou can also use a USB-C cable. The app switches to USB when you plug it in, and back to Bluetooth when you unplug it.", Ink.HAZE, 16f) }
    }
    override fun openPresets() = pick("Presets", (0..63).map { "%02d  %s".format(it + 1, engine.dev.names[it].orEmpty()) }, engine.dev.slot.coerceIn(-1, 63)) { engine.preset(it); surface.invalidate() }
    override fun openTypes(block: String) { val b = Nano.block(block) ?: return
        if (block == "amp" || block == "cab") { val names = engine.modelNames(block); pick("${b.name} model", names.mapIndexed { i, n -> "%02d  %s".format(i + 1, n) }, engine.dev.model[block] ?: -1) { engine.selectType(block, it); surface.invalidate() }; return }
        pick("${b.name} type", b.types.map { it.name }, b.types.indexOfFirst { it.id == engine.dev.type[block] }) { engine.selectType(block, b.types[it].id); surface.invalidate() } }

    // ------------------------------------------------------------ one effect, full screen
    override fun zoom(block: String) { closePanel(); engine.releaseAll(); val b = Nano.block(block) ?: return; zoomed = block; surface.page = Page(b.name, mutableListOf(Control("zoom", Kind.EFFECT, 0, 0, COLS, ROWS, b.name, Defaults.colorOf[block]!!, "fx:$block"))); buildBar() }

    // ------------------------------------------------------------ motions on any knob
    /** Everything that moves this target, wherever it lives. */
    private fun movers(t: String) = layout.all().filter { (engine.isMotion(it) || it.lfo.on) && (it.target == t || it.targetY == t) }
    override fun motionsFor(target: String, label: String) { if (target == "none") return
        val col = effectOf(target)?.let { Defaults.colorOf[it] } ?: Defaults.LIME
        sheet("Motion for $label") {
            val ms = movers(target); if (ms.isNotEmpty()) { section("Moving it now or ready to"); ms.forEach { m -> addView(LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER_VERTICAL
                addView(Sketch(this@MainActivity) { cv, a -> a.inset(4f, 8f); surface.wave(cv, m.lfo, a, Ink.of(m), 2 * d) }, LinearLayout.LayoutParams(dp(70), dp(42))); addView(TextView(this@MainActivity).apply { text = "${m.label}: ${m.lfo.wave.title}"; textSize = 16f; typeface = body; setTextColor(Ink.HAZE); setPadding(dp(10), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
                put(chip(if (engine.moving(m)) "On" else "Off", engine.moving(m)) { if (linkState != Link.St.READY) toast("Connect your NanoCore first") else { engine.setLfo(m, !engine.moving(m)); closeSheet(); motionsFor(target, label) } }); put(chip("Change") { closeSheet(true); openSettings(m) })
                if (m in layout.mods) put(chip("Remove") { change { engine.stopMotion(m); layout.mods.remove(m) }; closeSheet(); motionsFor(target, label) }) }) } }
            section("Add a motion"); shapes(null, Ink.palette[col], 80) { w -> closeSheet(true); if (w == Wave.GESTURE) record(target, label) else addMod(target, label, col) { wave = w; if (w == Wave.ADSR) onNote = true } }
            note("Tip: hold any knob to get here. You can stack several motions on one knob, and one motion can change another's speed or depth.") } }
    private fun addMod(t: String, label: String, col: Int, f: Lfo.() -> Unit) { val c = Control(Defaults.newId(), Kind.MOTION, 0, 0, 12, 8, label, col, t).also { it.lfo.f() }; change { layout.mods.add(c) }; engine.setLfo(c, true); openSettings(c) }
    private fun record(t: String, label: String) { closePanel(); if (linkState != Link.St.READY) { toast("Connect your NanoCore first"); return }
        fun shown() = surface.page.controls.any { (it.kind == Kind.KNOB || it.kind == Kind.FADER) && it.target == t || it.kind == Kind.EFFECT && it.w == COLS && t.startsWith("p:${it.target.substring(3)}.") }
        if (!shown()) { if (t.startsWith("p:")) zoom(t.substring(2).substringBefore('.')) else { toast("Put a knob for $label on this page first"); return } }
        layout.all().filter { it.target == t && it.lfo.wave == Wave.GESTURE }.forEach { engine.stopMotion(it) }; surface.record = t; surface.invalidate() }
    private var redoing: Control? = null
    override fun recorded(target: String, steps: FloatArray, ms: Int) { val hz = (1000f / ms).coerceIn(.02f, 12f); val c = redoing?.takeIf { it.target == target && it in layout.all() }; redoing = null
        if (c != null) { change { c.lfo.wave = Wave.GESTURE; c.lfo.steps = steps; c.lfo.hz = hz; c.lfo.beats = 0f; c.lfo.depth = 1f }; engine.setLfo(c, true); openSettings(c) }
        else addMod(target, shortName(target), effectOf(target)?.let { Defaults.colorOf[it] } ?: Defaults.LIME) { wave = Wave.GESTURE; this.steps = steps; this.hz = hz; depth = 1f } }
    private fun LinearLayout.shapes(now: Wave?, tint: Int, w0: Int, f: (Wave) -> Unit) = addView(Flow(this@MainActivity, dp(6)).apply { Wave.entries.forEach { w -> val on = now == w; addView(LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; background = Slab(if (on) tint else Ink.RAISED, 8 * d); setPadding(0, dp(7), 0, dp(2)); isClickable = true; contentDescription = w.title; isFocusable = true; isSelected = on; accessibilityDelegate = asButton; setOnClickListener { f(w) }
        addView(Sketch(this@MainActivity) { cv, a -> a.inset(5 * d, 3f); surface.wave(cv, Lfo(wave = w, attack = 200, decay = 200, release = 500), a, if (on) Ink.on(tint) else tint, 2 * d) }, LinearLayout.LayoutParams(-1, 0, 1f)); addView(TextView(this@MainActivity).apply { text = w.title; textSize = 12f; typeface = body; gravity = Gravity.CENTER; isSingleLine = true; setAutoSizeTextTypeUniformWithConfiguration(10, 12, 1, android.util.TypedValue.COMPLEX_UNIT_SP); setTextColor(if (on) Ink.on(tint) else Ink.HAZE) }, LinearLayout.LayoutParams(-1, dp(20))) }, ViewGroup.LayoutParams(dp(w0), dp(66))) }; setPadding(dp(3), dp(4), dp(3), dp(4)) })

    // ------------------------------------------------------------ tempo, level, status
    override fun openTempo() { closeSheet(true); val n = TextView(this).apply { textSize = 36f; includeFontPadding = false; typeface = head; setTextColor(Ink.LIME); gravity = Gravity.CENTER; text = "${engine.bpm.roundToInt()}" }
        fun by(x: Int) = chip(if (x > 0) "+$x" else "–${-x}") { engine.bpm = engine.bpm.roundToInt() + x.toFloat(); n.text = "${engine.bpm.roundToInt()}" }
        fun save() = getPreferences(0).edit().putInt("beats", metro.beats).putInt("click", metro.sound).putFloat("clickVol", metro.volume).apply()
        sheet("Tempo and metronome", .74f) { val go = chip("") {}; fun look() { go.text = if (metro.running) "Stop" else "Start"; go.contentDescription = go.text; go.setTextColor(if (metro.running) Ink.on(Ink.LIME) else Ink.HAZE); go.background = Slab(if (metro.running) Ink.LIME else Ink.RAISED, 8 * d) }
            addView(LinearLayout(this@MainActivity).apply { isBaselineAligned = false; gravity = Gravity.CENTER_VERTICAL; put(by(-10), 0, 1f, dp(52)); put(by(-1), 0, 1f, dp(52)); put(n, 0, 1.4f, dp(52)); put(by(1), 0, 1f, dp(52)); put(by(10), 0, 1f, dp(52)); put(chip("Tap") { engine.tap(); n.text = "${engine.bpm.roundToInt()}" }, 0, 1.6f, dp(52)); look(); go.setOnClickListener { metro.toggle(); look() }; put(go, 0, 2.2f, dp(52)) })
            fun choices(title: String, items: List<Pair<Int, String>>, now: () -> Int, set: (Int) -> Unit) { section(title); val f = Flow(this@MainActivity, dp(6)).apply { setPadding(dp(3), 0, dp(3), 0) }; fun redo() { f.removeAllViews(); items.forEach { (v, t) -> f.addView(chip(t, now() == v) { set(v); save(); redo() }, ViewGroup.LayoutParams(-2, dp(48))) } }; redo(); addView(f) }
            choices("Beats in a bar", (1..9).map { it to "$it" } + (12 to "12"), { metro.beats }) { metro.beats = it }
            choices("Sound", Metronome.sounds.mapIndexed { i, s -> i to s }, { metro.sound }) { metro.sound = it }
            slider("Click volume", 0f, 1f, metro.volume, false, { "${(it * 100).roundToInt()}%" }, end = { save() }) { metro.volume = it }
            note("Motions set to a note length follow this tempo and restart on the first beat. The click plays from the phone.") } }
    private var earAsked = false
    private fun listen() { if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) ear.start() else requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 5) }
    override fun meterTapped() { if (ear.running && !engine.needsLevel()) ear.stop() else if (!ear.running) listen() }
    override fun status(): List<Pair<String, String>> { val on = linkState == Link.St.READY; val dv = engine.dev; return listOf("Pedal" to (if (on) linkText else "Not connected"), "Answers in" to (if (on && link.pingMs > 0) "${link.pingMs} ms" else "–"),
        "Phone battery" to "${(getSystemService(BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%", "Amp" to (engine.typeName("amp") ?: "–"), "Cab" to (engine.typeName("cab") ?: "–"),
        "Input gain" to (dv.gain?.let { engine.show("g:in", (it + 20) / 40f) } ?: "–"), "Tempo" to "${engine.bpm.roundToInt()} BPM", "Motions running" to "${engine.motions()}") }

    // ------------------------------------------------------------ other apps
    private fun web(u: String) { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }.onFailure { toast("No app can open that link") } }
    private fun openToneCommand() { val i = packageManager.getLaunchIntentForPackage(TONE); if (i != null) startActivity(i) else sure("ToneCommand isn't on this phone", "It's Livtra's own app, with the Resona tone library. Open its page in the Play Store?", "Open Play Store") { web("https://play.google.com/store/apps/details?id=$TONE") } }

    // ------------------------------------------------------------ cabs
    private var wav: Pair<String, ByteArray>? = null
    private fun cabSheet() { if (linkState != Link.St.READY) { toast("Connect your NanoCore first"); return }
        val now = engine.dev.model["cab"] ?: -1; sheet("Cabs on your NanoCore") {
            grid(3, listOf(tile("Load a WAV or ZIP file", true) { pickWav() }, tile("Find cabs on TONE3000") { closeSheet(); toneSheet() }, tile("Find tones in ToneCommand") { openToneCommand() }))
            note("Tap a slot to use it, replace it, or bring back what was there before."); grid(4, engine.modelNames("cab").mapIndexed { i, n -> tile("%02d  %s%s".format(i + 1, n, if (cabs.original(i) != null) " *" else ""), i == now, Ink.HAZE) { closeSheet(); slotSheet(i) } }) } }
    private fun slotSheet(i: Int) { val n = engine.modelNames("cab")[i]; val old = cabs.original(i); sheet("Slot ${i + 1}: $n", .7f) {
        if (old != null) note("You replaced “${old.first}” here. The app still has a copy.")
        grid(if (old == null) 2 else 3, listOfNotNull(tile("Use this cab", true) { closeSheet(); engine.selectType("cab", i); surface.invalidate() }, tile("Replace it with a WAV") { closeSheet(); wavSlot = i; pickWav() }, if (old != null) tile("Put “${old.first}” back") { closeSheet(); sure("Put “${old.first}” back?", "This replaces “$n” in slot ${i + 1} on the pedal.", "Put it back") { work("Putting “${old.first}” back", i) { p -> cabs.restore(i, p) } } } else null)) } }
    private var wavSlot = -1
    private fun pickWav() { closeSheet(true); @Suppress("DEPRECATION") runCatching { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 4) }.onFailure { toast("This phone has no file picker") } }
    private fun toneSheet() = sheet("TONE3000", .74f) { note("TONE3000 has thousands of free cab IRs. Download one there, then come back and load the file. ZIP files work too.\n\nIts amp captures are NAM files. The NanoCore can only take those through ToneCommand, which converts them first.", Ink.HAZE, 16f)
        grid(3, listOf(tile("1. Open TONE3000 cabs", true) { web("https://www.tone3000.com/search?format=ir") }, tile("2. Load the file") { pickWav() }, tile("ToneCommand for amps") { openToneCommand() })) }
    /** Files opened with, or shared to, this app. */
    private fun wavFrom(i: Intent?) { @Suppress("DEPRECATION") val u = when (i?.action) { Intent.ACTION_VIEW -> i.data; Intent.ACTION_SEND -> i.getParcelableExtra(Intent.EXTRA_STREAM); else -> null } ?: return; i?.action = Intent.ACTION_MAIN; if (u.scheme == "content") root.post { openWav(u) } }
    private fun openWav(u: Uri) { val name = runCatching { contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull() ?: "Cab.wav"
        Thread { val r = runCatching { contentResolver.openInputStream(u)!!.use { unpack(name, it) } }; ui.post { if (isDestroyed) return@post; val l = r.getOrElse { emptyList() }; when { l.isEmpty() -> { wavSlot = -1; tell("Can't use that file", "Choose a WAV file, or a ZIP with WAV files in it.") }; l.size == 1 -> useWav(l[0]); else -> pick("Which cab?", l.map { it.first.substringAfterLast('/') }) { useWav(l[it]) } } } }.start() }
    private fun unpack(name: String, s: java.io.InputStream): List<Pair<String, ByteArray>> { fun read(i: java.io.InputStream): ByteArray { val o = java.io.ByteArrayOutputStream(); val b = ByteArray(65536); while (true) { val n = i.read(b); if (n < 0) return o.toByteArray(); o.write(b, 0, n); require(o.size() <= 40_000_000) { "Too big" } } }
        val all = read(s); if (all.size < 4 || all[0] != 'P'.code.toByte() || all[1] != 'K'.code.toByte()) return listOf(name to all)
        val out = ArrayList<Pair<String, ByteArray>>(); var total = 0; java.util.zip.ZipInputStream(all.inputStream()).use { z -> while (out.size < 60 && total < 60_000_000) { val e = z.nextEntry ?: break; if (!e.isDirectory && e.name.endsWith(".wav", true) && !e.name.contains("__MACOSX")) { val b = read(z); total += b.size; out.add(e.name to b) } } }; return out }
    private fun useWav(f: Pair<String, ByteArray>) { val slot = wavSlot; wavSlot = -1; val data = try { WavIr.convert(f.second) } catch (e: WavIr.Bad) { tell("Can't use that file", "${e.message}. Cab IRs are short WAV files."); return }
        if (linkState != Link.St.READY) { tell("Not connected", "Connect your NanoCore, then load the file again."); return }
        ask("Name on the pedal (16 letters)", f.first.substringAfterLast('/').substringBeforeLast('.').take(16)) { n -> val name = n.ifEmpty { "My cab" }.take(16); val names = engine.modelNames("cab")
            fun go(i: Int) = sure("Replace “${names[i]}”?", "“$name” goes into cab slot ${i + 1} on your NanoCore, in place of “${names[i]}”. Presets that use this slot will use the new cab. The app keeps a copy of the old one so you can put it back.", "Replace it") { work("Loading “$name”", i) { p -> cabs.load(i, name, data, true, p) } }
            if (slot >= 0) go(slot) else pick("Which slot should it replace?", names.mapIndexed { i, x -> "%02d  %s".format(i + 1, x) }) { go(it) } } }
    private fun work(title: String, slot: Int, job: ((String, Float) -> Unit) -> Unit) {
        val t = TextView(this).apply { typeface = body; textSize = 16f; setTextColor(Ink.HAZE); setPadding(dp(3), dp(6), 0, dp(10)); text = "Starting" }; val b = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000; progressTintList = ColorStateList.valueOf(Ink.LIME); contentDescription = title }
        sheet(title, .62f, busy = true) { addView(t); addView(b, LinearLayout.LayoutParams(-1, dp(18))); note("Keep the pedal on and stay in this app.") }; val me = sheets.last()
        Thread { val r = runCatching { job { s, f -> ui.post { t.text = s; b.progress = (f * 1000).toInt() } } }; ui.post { if (isDestroyed) return@post; root.removeView(me); sheets.remove(me); shield(); link.readSlots(); link.resync()
            r.onSuccess { runCatching { engine.dev.model["cab"] = slot }; surface.invalidate(); toast("Done. It's playing now.") }.onFailure { tell("That didn't work", "${it.message}. The old cab may be damaged now. To fix slot ${slot + 1}, open Menu, Cabs, tap the slot and put the old cab back.") } } }.start() }

    // ------------------------------------------------------------ about
    private fun aboutSheet() = sheet("Rigware Controller ${packageManager.getPackageInfo(packageName, 0).versionName}", .8f) {
        note("A foot switch and control surface for the Livtra NanoCore, made by Rigware, a guitar gear shop in Bangladesh.", Ink.HAZE, 16f)
        section("Talk to Rigware"); grid(2, listOf(tile("WhatsApp: @rigware", true) { web("https://wa.me/rigware") }, tile("Facebook: rigwarebd") { web("https://www.facebook.com/rigwarebd/") }, tile("Instagram: @rigwarebd") { web("https://www.instagram.com/rigwarebd/") }, tile("rigwarebd@gmail.com") { web("mailto:rigwarebd@gmail.com") }))
        section("Websites"); grid(2, listOf(tile("Rigware shop", true) { web(SHOP) }, tile("Livtra, maker of the NanoCore") { web("https://livtramusic.com/") }))
        section("This app"); grid(2, listOf(tile("Source code on GitHub") { web(REPO) }, tile("Report a problem") { web("$REPO/issues") }))
        section("Thanks"); note("NanoCore MIDI notes: livtra-nanocore-editor (MIT licence). Fonts: Saira Extra Condensed and Barlow (SIL Open Font Licence). Livtra, NanoCore, ToneCommand and TONE3000 belong to their owners. This app is not made by them.") }

    // ------------------------------------------------------------ menu, layouts, scenes
    private fun menu() = sheet("Menu") { fun go(f: () -> Unit): () -> Unit = { closeSheet(); f() }
        section("Sounds"); grid(3, listOf(tile("Save sound as a scene", f = go { scenePick() }), tile("Cabs: load and swap", f = go { cabSheet() }), tile("Get cabs from TONE3000", f = go { toneSheet() })))
        section("Look and layout"); grid(4, listOf(tile("Skins", f = go { skinSheet() }), tile("Open or save layouts", f = go { layoutSheet() }), tile("Background grid", f = go { gridSheet() }), tile("Arrange this page", f = go { edit(true) })))
        section("More"); grid(4, listOf(tile("Tempo and click", f = go { openTempo() }), tile("Stop all motion", f = go { engine.stopAllMotion(); surface.invalidate() }), tile("ToneCommand", f = go { openToneCommand() }), tile("About Rigware", f = go { aboutSheet() }))) }
    private fun skinSheet() = sheet("Skins", .8f) {
        val demo = Page("", mutableListOf(Control("a", Kind.EFFECT, 0, 0, 14, 12, "DELAY", Defaults.PINK, "fx:del"), Control("b", Kind.BUTTON, 14, 0, 10, 6, "DRIVE", Defaults.ORANGE, "none"), Control("c", Kind.KNOB, 14, 6, 10, 6, "LEVEL", Defaults.LIME, "none")))
        grid(3, Skin.all.map { s -> val on = s === Ink.skin; LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; background = Slab(if (on) Ink.LIME else Ink.RAISED, 8 * d); isClickable = true; isFocusable = true; isSelected = on; accessibilityDelegate = asButton; contentDescription = "${s.title} skin"; setPadding(dp(8), dp(8), dp(8), dp(4)); setOnClickListener { wear(s) }
            addView(Sketch(this@MainActivity) { cv, a -> val was = Ink.skin; Ink.skin = s; try { val p = android.graphics.Paint().apply { color = Ink.STAGE }; cv.drawRect(a, p); a.inset(6 * d, 6 * d); val u = a.width() / 24; val v = a.height() / 12; for (c in demo.controls) surface.draw(cv, c, android.graphics.RectF(a.left + c.x * u + 3 * d, a.top + c.y * v + 3 * d, a.left + (c.x + c.w) * u - 3 * d, a.top + (c.y + c.h) * v - 3 * d)) } finally { Ink.skin = was } }, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(TextView(this@MainActivity).apply { text = if (on) "${s.title} (in use)" else s.title; textSize = 16f; typeface = body; gravity = Gravity.CENTER; setTextColor(if (on) Ink.on(Ink.LIME) else Ink.HAZE) }, LinearLayout.LayoutParams(-1, dp(32))) } }, 200)
        note("A skin changes the whole app. Your layouts, colours and sounds stay as they are.") }
    private fun layoutSheet() = sheet("Layouts") {
        fun card(i: Int, l: Layout) = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; background = Slab(if (i == cur) Ink.LIME else Ink.RAISED, 8 * d); isFocusable = true; isSelected = i == cur; accessibilityDelegate = asButton; setPadding(dp(8), dp(8), dp(8), dp(4)); isClickable = true; contentDescription = "Open ${l.name}"; setOnClickListener { closeSheet(); if (i != cur) { pageNo = 0; useLayout(i); save() } }
            addView(Sketch(this@MainActivity) { c, a -> val p = android.graphics.Paint(); p.color = Ink.STAGE; c.drawRect(a, p); for (x in l.pages[0].controls) { p.color = Ink.of(x); val u = a.width() / COLS; val v = a.height() / ROWS; c.drawRect(a.left + x.x * u + 2, a.top + x.y * v + 2, a.left + (x.x + x.w) * u - 2, a.top + (x.y + x.h) * v - 2, p) } }, LinearLayout.LayoutParams(-1, dp(76)))
            addView(TextView(this@MainActivity).apply { text = l.name; textSize = 14f; includeFontPadding = false; typeface = body; isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(if (i == cur) Ink.on(Ink.LIME) else Ink.HAZE); setPadding(0, dp(4), 0, 0) }) }
        grid(4, layouts.mapIndexed { i, l -> card(i, l) }, 116); fun go(f: () -> Unit): () -> Unit = { closeSheet(); f() }
        section("“${layout.name}”"); grid(4, listOf(tile("Rename", f = go { ask("Layout name", layout.name) { s -> if (s.isNotEmpty()) { layout.name = s; save(); buildBar() } } }), tile("Copy", f = go { addLayout(Layout.from(layout.json()).also { l -> l.name += " copy" }) }), tile("Save to a file", f = go { @Suppress("DEPRECATION") startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json").putExtra(Intent.EXTRA_TITLE, layout.name.replace(Regex("[^A-Za-z0-9 _-]"), "") + ".rigware.json"), 2) }),
            tile("Delete", f = go { sure("Delete “${layout.name}”?", "This can't be undone. Save it to a file first if you might want it back.", "Delete") { layouts.removeAt(cur); if (layouts.isEmpty()) layouts.add(Defaults.board()); pageNo = 0; useLayout(0); save() } })))
        section("Add a layout"); grid(4, listOf(tile("Pedalboard", f = go { addLayout(Defaults.board()) }), tile("NanoCore (classic)", f = go { addLayout(Defaults.nanocore()) }), tile("Empty", f = go { addLayout(Layout("New layout", mutableListOf(Page("Page 1")))) }), tile("Load from a file", f = go { @Suppress("DEPRECATION") startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 3) }))) }
    private fun gridSheet() { closeSheet(true); fun now(f: () -> Unit) { change(f); gridSheet() }; sheet("Background and grid", .74f) {
        section("Background when playing"); grid(3, listOf("Plain", "Dots", "Grid lines").mapIndexed { i, t -> tile(t, layout.grid == i) { now { layout.grid = i } } })
        section("Controls snap to"); grid(3, listOf(1 to "Every square", 2 to "Every 2 squares", 4 to "Every 4 squares").map { (n, t) -> tile(t, layout.snap == n) { now { layout.snap = n } } })
        section("Colours"); grid(1, listOf(tile("Give every control on this page its effect's colour") { change { surface.page.controls.forEach { c -> effectOf(c.target)?.let { c.color = Defaults.colorOf[it]!! } } }; closeSheet(); toast("Undo is in Edit") }))
        note("In Edit, drag a control to move it, drag a corner to resize it, and tap Rotate to turn it. A pink outline means two controls overlap.") } }
    private fun effectOf(t: String): String? { val k = when { t.startsWith("block:") -> t.substring(6); t.startsWith("p:") -> t.substring(2).substringBefore('.'); t.startsWith("fx:") -> t.substring(3); t.startsWith("type:") -> t.substring(5); t.startsWith("sel:") -> t.substring(4).substringBefore('='); else -> null }; return k?.takeIf { it in Defaults.colorOf } }
    private fun scenePick() { val ss = layout.all().filter { it.kind == Kind.BUTTON && it.target == "scene" }; if (ss.isEmpty()) { toast("Add a button first and choose Scene for it"); return }; if (linkState != Link.St.READY) { toast("Connect your NanoCore first"); return }
        pick("Save this sound to which scene?", ss.map { it.label + if (it.scene.isEmpty() && it.snap.isEmpty()) " (empty)" else "" }) { i -> val c = ss[i]; if (c.scene.isEmpty() && c.snap.isEmpty()) store(c) else sure("Replace “${c.label}”?", "The sound you hear now takes its place.", "Replace") { store(c) } } }
    private fun store(c: Control) { beforeEdit(); if (engine.capture(c)) { afterEdit(); toast("Saved in “${c.label}”") } else { undo.removeLastOrNull(); toast("Still reading the pedal. Try again.") } }
    override fun emptyScene(c: Control) { sure("Save this sound in “${c.label}”?", "It remembers which effects are on, their types and every knob. Tap the scene later to bring it all back. Your presets on the pedal don't change.", "Save") { store(c) } }
    private fun addLayout(l: Layout) { var n = l.name; var i = 2; while (layouts.any { it.name == n }) n = "${l.name} ${i++}"; l.name = n; layouts.add(l); pageNo = 0; useLayout(layouts.size - 1); save() }
    @Deprecated("Fine here") override fun onActivityResult(q: Int, r: Int, i: Intent?) { val u = i?.data; if (r != RESULT_OK || u == null) { if (q == 4) wavSlot = -1; return }; if (q == 4) { openWav(u); return }
        runCatching { if (q == 2) { contentResolver.openOutputStream(u, "wt")!!.use { it.write(layout.json().toString(1).toByteArray()) }; toast("Layout saved") } else addLayout(Layout.from(JSONObject(String(contentResolver.openInputStream(u)!!.use { it.readBytes() })))) }
            .onFailure { toast(if (q == 2) "Couldn't write that file" else "That isn't a Rigware Controller layout") } }
    private fun pageDialog() = pick("Page “${surface.page.name}”", listOf("Add a page", "Rename", "Copy", "Move left", "Move right", "Delete")) { val ps = layout.pages; val p = surface.page; when (it) {
        0 -> ask("Page name", "Page ${ps.size + 1}") { s -> change { ps.add(Page(s.ifEmpty { "Page" })) }; go(ps.size - 1) }
        1 -> ask("Page name", p.name) { s -> if (s.isNotEmpty()) change { p.name = s } }
        2 -> { change { ps.add(pageNo + 1, Page(p.name + " copy", p.controls.map { c -> Control.from(c.json()).also { n -> n.id = Defaults.newId(); n.lfo.on = false } }.toMutableList())) }; go(pageNo + 1) }
        3 -> if (pageNo > 0) { change { ps.add(pageNo - 1, ps.removeAt(pageNo)) }; go(pageNo - 1) }
        4 -> if (pageNo < ps.size - 1) { change { ps.add(pageNo + 1, ps.removeAt(pageNo)) }; go(pageNo + 1) }
        5 -> if (ps.size == 1) toast("A layout needs at least one page") else { change { ps.remove(p) }; go((pageNo - 1).coerceAtLeast(0)) } } }

    /** First free spot, or the top-left corner if the page is full. */
    private fun place(c: Control) { val s = layout.snap; for (y in 0..ROWS - c.h step s) for (x in 0..COLS - c.w step s) if (surface.page.controls.none { it.kind != Kind.FRAME && x < it.x + it.w && it.x < x + c.w && y < it.y + it.h && it.y < y + c.h }) { c.x = x; c.y = y; return }; c.x = 0; c.y = 0 }
    private fun addDialog() { closePanel(); sheet("Add a control", .9f) {
        val sizes = mapOf(Kind.EFFECT to (12 to 10), Kind.BUTTON to (7 to 6), Kind.KNOB to (7 to 8), Kind.FADER to (6 to 14), Kind.WHEEL to (6 to 14), Kind.XY to (14 to 12), Kind.SELECTOR to (14 to 4), Kind.PRESET to (18 to 4), Kind.TILT to (8 to 6), Kind.LABEL to (12 to 3), Kind.MOTION to (12 to 8), Kind.METRONOME to (12 to 6), Kind.METER to (6 to 14), Kind.STATUS to (12 to 10), Kind.FRAME to (16 to 12))
        fun make(k: Kind) = sizes[k]!!.let { (w, h) -> Control(Defaults.newId(), k, 0, 0, w, h, k.title, Defaults.LIME) }.also { c -> when (k) { Kind.WHEEL -> c.lo = 64; Kind.SELECTOR -> { c.target = "type:del"; c.label = "DELAY"; c.color = Defaults.PINK }; Kind.EFFECT -> { c.target = "fx:del"; c.label = "DELAY"; c.color = Defaults.PINK }; Kind.METRONOME -> { c.target = "metro"; c.color = Defaults.WHITE }; Kind.METER -> c.label = "Input"; Kind.FRAME -> { c.label = "Group"; c.color = Defaults.WHITE }; else -> {} } }
        fun add(k: Kind) { closeSheet(); val c = make(k); change { place(c); surface.page.controls.add(c); surface.selected = c }; if (k in listOf(Kind.PRESET, Kind.LABEL, Kind.METRONOME, Kind.METER, Kind.STATUS, Kind.FRAME)) openSettings(c) else assign(c, false, true) }
        fun card(k: Kind): View { val c = make(k); when (k) { Kind.KNOB, Kind.FADER, Kind.TILT, Kind.MOTION -> { c.target = "p:rev.mix"; c.color = Defaults.PURPLE; c.label = if (k == Kind.TILT) "Tilt" else "Mix" }; Kind.WHEEL -> { c.target = "p:amp.level"; c.label = "Bend"; c.color = Defaults.AMBER }; Kind.BUTTON -> { c.target = "block:fx2"; c.label = "Drive"; c.color = Defaults.ORANGE }; Kind.XY -> { c.label = "X / Y"; c.target = "p:rev.mix"; c.targetY = "p:amp.level"; c.color = Defaults.CYAN }; else -> {} }
            return LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; background = Slab(Ink.RAISED, 8 * d); setPadding(dp(8), dp(8), dp(8), dp(2)); isClickable = true; isFocusable = true; accessibilityDelegate = asButton; contentDescription = k.title; setOnClickListener { add(k) }
                addView(Sketch(this@MainActivity) { cv, a -> val (w, h) = sizes[k]!!; val u = minOf(a.width() / w, a.height() / h * 1.17f); val bw = w * u; val bh = h * u / 1.17f; cv.save(); cv.clipRect(a); val z = .62f; cv.scale(z, z, a.centerX(), a.centerY()); surface.draw(cv, c, android.graphics.RectF(a.centerX() - bw / 2 / z, a.centerY() - bh / 2 / z, a.centerX() + bw / 2 / z, a.centerY() + bh / 2 / z)); cv.restore() }, LinearLayout.LayoutParams(-1, 0, 1f))
                addView(TextView(this@MainActivity).apply { text = k.title; textSize = 12f; typeface = body; setTextColor(Ink.HAZE); gravity = Gravity.CENTER; isSingleLine = true }, LinearLayout.LayoutParams(-1, dp(22))) } }
        grid(5, listOf(Kind.EFFECT, Kind.BUTTON, Kind.KNOB, Kind.FADER, Kind.MOTION, Kind.XY, Kind.METRONOME, Kind.SELECTOR, Kind.PRESET, Kind.METER, Kind.TILT, Kind.WHEEL, Kind.STATUS, Kind.FRAME, Kind.LABEL).map { card(it) }, 108) } }

    // ------------------------------------------------------------ what a control does
    private fun describe(t: String): String = when {
        t.startsWith("block:") -> "${Nano.block(t.substring(6))?.name} on/off"
        t.startsWith("p:") -> Nano.block(t.substring(2).substringBefore('.'))?.let { b -> "${b.name}: ${paramName(b, t.substringAfter('.'))}" } ?: t
        t.startsWith("cc:") -> "MIDI CC ${t.substring(3)}"; t.startsWith("note:") -> "MIDI note ${t.substring(5)}"; t.startsWith("pc:") -> "Preset ${(t.substring(3).toIntOrNull() ?: 0) + 1}"
        t.startsWith("sel:") -> { val b = Nano.block(t.substring(4).substringBefore('=')); val n = t.substringAfter('=').toIntOrNull() ?: 0; "${b?.name}: ${if (b != null && b.types.size == 1) engine.modelNames(b.key).getOrNull(n) else b?.types?.firstOrNull { it.id == n }?.name}" }
        t.startsWith("fx:") -> "${Nano.block(t.substring(3))?.name} pedal"; t.startsWith("rate:") || t.startsWith("depth:") -> "${if (t[0] == 'r') "Speed" else "Depth"} of “${layout.all().firstOrNull { it.id == t.substringAfter(':') }?.label ?: "deleted motion"}”"; t == "g:in" -> "Pedal input gain"; t == "g:usb" -> "USB volume"; t == "g:bt" -> "Bluetooth volume"; t == "app:tone" -> "Open ToneCommand"; t == "metro" -> "Metronome start/stop"
        t.startsWith("type:") -> "${Nano.block(t.substring(5))?.name} type"; t == "prev" -> "Previous preset"; t == "next" -> "Next preset"; t == "tuner" -> "Tuner"; t == "tap" -> "Tap tempo"
        t == "page:next" -> "Next page"; t == "page:prev" -> "Previous page"; t.startsWith("page:") -> "Go to page ${(t.substring(5).toIntOrNull() ?: 0) + 1}"
        t.startsWith("lfo:") -> "Motion on “${layout.all().firstOrNull { it.id == t.substring(4) }?.label ?: "deleted control"}”"; t == "scene" -> "Scene (a saved sound)"; else -> "Nothing yet" }
    private fun movable(t: String) = listOf("p:", "cc:", "block:", "g:", "rate:", "depth:").any { t.startsWith(it) }
    private fun paramName(b: Nano.Block, id: String) = b.types.flatMap { it.params }.firstOrNull { it.id == id }?.name ?: id

    private fun assign(c: Control, y: Boolean, fresh: Boolean = false) {
        fun set(t: String, label: String?) { val old = c.target; change { if (y) { engine.stopMotion(c); c.targetY = t } else { engine.stopMotion(c); if (c.look == 1 && c.kind == Kind.BUTTON && !movable(t)) c.look = 0; c.target = t; if (fresh) effectOf(t)?.let { c.color = Defaults.colorOf[it]!! }; if (label != null && (fresh || c.label.isEmpty() || c.label == c.kind.title || c.label == shortName(old))) c.label = label } }; if (c.kind == Kind.XY && fresh && !y) assign(c, true, true) else openSettings(c) }
        fun knob() = pick("Which effect?", Nano.blocks.map { it.name }) { i -> val b = Nano.blocks[i]; val ps = Nano.allParams(b); pick("${b.name} control", ps.map { it.name }) { if (c.kind == Kind.BUTTON) c.lo = -1; set("p:${b.key}.${ps[it].id}", if (c.kind == Kind.XY) "XY pad" else shortName("p:${b.key}.${ps[it].id}")) } }
        fun cc() = askNum("MIDI CC number", 1, 0, 127) { set("cc:$it", "CC $it") }
        if (c.kind == Kind.SELECTOR) { val bs = Nano.blocks; pick("Which effect?", bs.map { it.name }) { set("type:${bs[it].key}", bs[it].name) }; return }
        if (c.kind == Kind.EFFECT) { val bs = Nano.blocks; pick("Which effect?", bs.map { it.name }) { change { val old = Nano.block(c.target.removePrefix("fx:")); c.target = "fx:${bs[it].key}"; c.color = Defaults.colorOf[bs[it].key]!!; if (c.label.isEmpty() || c.label == old?.name) c.label = bs[it].name }; openSettings(c) }; return }
        if (c.kind != Kind.BUTTON || y) { val o = ArrayList<Pair<String, () -> Unit>>(); fun ids(k: String) { val ms = layout.all().filter { it !== c && (engine.isMotion(it) || it.kind == Kind.KNOB || it.kind == Kind.FADER) }; if (ms.isEmpty()) toast("Add a motion first") else pick("Which motion?", ms.map { "${it.label}: ${it.lfo.wave.title}" }) { set("$k:${ms[it].id}", null) } }
            o.add("A NanoCore knob" to { knob() }); if (engine.isMotion(c)) o.add("An effect's on/off switch" to { pick("Which effect?", Nano.blocks.map { it.name }) { set("block:${Nano.blocks[it].key}", Nano.blocks[it].name) } })
            o.add("Input gain" to { set("g:in", "Input gain") }); o.add("USB volume" to { set("g:usb", "USB volume") }); o.add("Bluetooth volume" to { set("g:bt", "Bluetooth volume") })
            o.add("Speed of a motion" to { ids("rate") }); o.add("Depth of a motion" to { ids("depth") }); o.add("A MIDI CC (any gear)" to { cc() }); if (y && c.kind != Kind.XY) o.add("Nothing" to { set("none", null) })
            pick(if (y && c.kind != Kind.XY) "What else should it move?" else if (y) "Up and down controls" else if (c.kind == Kind.XY) "Left and right controls" else "What should it control?", o.map { it.first }) { o[it].second() }; return }
        pick("What should this button do?", listOf("Turn an effect on/off", "Next preset", "Previous preset", "Go to a preset", "Scene (a saved sound)", "Choose an effect type", "Set a knob to a value", "Tuner", "Tap tempo", "Motion on/off", "Change page", "Send a MIDI CC", "Send a MIDI note", "Metronome", "Open ToneCommand")) { when (it) {
            0 -> pick("Which effect?", Nano.blocks.map { b -> b.name }) { i -> set("block:${Nano.blocks[i].key}", Nano.blocks[i].name) }
            1 -> set("next", "Next"); 2 -> set("prev", "Prev")
            3 -> pick("Which preset?", (0..63).map { i -> "%02d  %s".format(i + 1, engine.dev.names[i].orEmpty()) }) { i -> set("pc:$i", "Preset ${i + 1}") }
            4 -> set("scene", "Scene")
            5 -> pick("Which effect?", Nano.blocks.map { b -> b.name }) { i -> val b = Nano.blocks[i]; val m = b.types.size == 1; val ns = if (m) engine.modelNames(b.key) else b.types.map { t -> t.name }; pick("${b.name} type", ns) { j -> set("sel:${b.key}=${if (m) j else b.types[j].id}", ns[j]) } }
            6 -> knob(); 7 -> set("tuner", "Tuner"); 8 -> set("tap", "Tap tempo")
            9 -> { val cs = layout.all().filter { o -> o.kind == Kind.KNOB || o.kind == Kind.FADER || engine.isMotion(o) }; if (cs.isEmpty()) { toast("Add a knob or fader first"); openSettings(c) } else pick("Move which control?", cs.map { o -> "${o.label} (${describe(o.target)})" }) { i -> set("lfo:${cs[i].id}", "Motion") } }
            10 -> pick("Change page", listOf("Next page", "Previous page") + layout.pages.map { p -> p.name }) { i -> set(when (i) { 0 -> "page:next"; 1 -> "page:prev"; else -> "page:${i - 2}" }, when (i) { 0 -> "Next page"; 1 -> "Prev page"; else -> layout.pages[i - 2].name }) }
            11 -> cc(); 12 -> askNum("MIDI note", 60, 0, 127) { n -> set("note:$n", "Note $n") }; 13 -> set("metro", "Metronome"); 14 -> set("app:tone", "ToneCommand") } }
    }
    private fun shortName(t: String): String = if (!t.startsWith("p:")) describe(t) else { val b = Nano.block(t.substring(2).substringBefore('.')); "${b?.name?.lowercase()?.replaceFirstChar { it.uppercase() }?.let { if (it.length <= 3) it.uppercase() else it }} ${b?.let { paramName(it, t.substringAfter('.')).lowercase() }}" }

    // ------------------------------------------------------------ settings panel
    override fun selected(c: Control?) { closePanel(); buildBar() }
    private fun closePanel() { panel?.let { root.removeView(it) }; panel = null }
    @SuppressLint("ClickableViewAccessibility")
    override fun openSettings(c: Control) {
        val keep = (panel as? LinearLayout)?.findViewWithTag<ScrollView>("scroll")?.scrollY ?: 0; closePanel(); if (surface.editing && c in surface.page.controls) surface.selected = c; buildBar(); val gen = engine.isMotion(c)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, dp(14), dp(24)) }
        fun title(s: String) = list.addView(TextView(this).apply { text = s; textSize = 14f; typeface = body; setTextColor(Ink.DIM); setPadding(dp(3), dp(12), 0, dp(2)) })
        fun row(vararg v: View) = list.flow(*v)
        fun redo(f: () -> Unit) { change(f); openSettings(c) }
        fun slider(name: String, min: Float, max: Float, v: Float, curve: Boolean, fmt: (Float) -> String, f: (Float) -> Unit) = list.slider(name, min, max, v, curve, fmt, { beforeEdit() }, { afterEdit() }, f)
        val tint = Ink.of(c)
        val pct = { v: Float -> "${(v / 127 * 100).roundToInt()}" }

        title("Name"); row(chip(c.label.ifEmpty { "Tap to name" }) { ask("Name", c.label) { s -> redo { c.label = s } } })
        if (c.kind !in listOf(Kind.PRESET, Kind.LABEL, Kind.METRONOME, Kind.METER, Kind.STATUS, Kind.FRAME)) { title(if (c.kind == Kind.XY) "Left and right" else if (c.kind == Kind.MOTION) "Moves" else "Does"); row(chip(describe(c.target)) { assign(c, false) }) }
        if (c.kind == Kind.XY || gen) { title(if (c.kind == Kind.XY) "Up and down" else "Also moves"); row(chip(describe(c.targetY)) { assign(c, true) }) }
        if (c in layout.mods) row(chip("Put a button for it on this page") { redo { layout.mods.remove(c); place(c); layout.pages[pageNo].controls.add(c) }; surface.invalidate() }, chip("Remove") { change { engine.stopMotion(c); layout.mods.remove(c) }; closePanel() })
        if (c.kind == Kind.BUTTON && movable(c.target)) { title("Pressing it"); row(chip(if (c.target.startsWith("block:")) "Switches the effect" else "Sets a value", !gen) { redo { engine.stopMotion(c); c.look = 0 } }, chip("Starts a motion", gen) { redo { c.look = 1 } }) }
        if (c.kind == Kind.METRONOME) { title("Beats, sound and volume"); row(chip("Metronome settings") { openTempo() }) }
        if (c.kind == Kind.METER) list.note("Shows how loud you play. With the NanoCore plugged in by USB it listens to the pedal, otherwise to the phone's microphone. Nothing is recorded. The NanoCore doesn't send its own meter readings.")
        if (c.kind == Kind.STATUS) list.note("The NanoCore doesn't send its battery level, so this shows the phone's battery. The pedal's battery is on the pedal's own screen.")
        val t = c.target; val value = t.startsWith("p:") || t.startsWith("cc:") || t.startsWith("note:")
        if (c.kind == Kind.MOTION || c.kind == Kind.BUTTON && (value || t.startsWith("block:") || t == "tuner" || t.startsWith("lfo:"))) {
            title("When you press it"); row(*Mode.entries.map { m -> chip(m.title, c.mode == m) { redo { c.mode = m } } }.toTypedArray())
            if (!gen && c.kind == Kind.BUTTON && (t.startsWith("block:") || t == "tuner")) { title("Pressed means"); row(chip("On", c.hi >= 64) { redo { c.hi = 127; c.lo = 0 } }, chip("Off", c.hi < 64) { redo { c.hi = 0; c.lo = 127 } }) }
        }
        if (c.kind == Kind.BUTTON && value && !gen) {
            slider(if (t.startsWith("note:")) "Velocity" else "Value when on", 0f, 127f, c.hi.toFloat(), false, { "${pct(it)}  (MIDI ${it.roundToInt()})" }) { c.hi = it.roundToInt() }
            if (!t.startsWith("note:")) { title("When it turns off"); row(chip("Go back to where it was", c.lo < 0) { redo { c.lo = -1 } }, chip("Go to a set value", c.lo >= 0) { redo { if (c.lo < 0) c.lo = 0 } })
                if (c.lo >= 0) slider("Value when off", 0f, 127f, c.lo.toFloat(), false, { "${pct(it)}  (MIDI ${it.roundToInt()})" }) { c.lo = it.roundToInt() }; slider("Glide time", 0f, 8000f, c.glideMs.toFloat(), true, { if (it < 20) "Off" else "%.1f s".format(it / 1000) }) { c.glideMs = if (it < 20) 0 else it.roundToInt() } }
        }
        if (c.kind == Kind.WHEEL) slider("Springs back to", 0f, 127f, c.lo.toFloat(), false, pct) { c.lo = it.roundToInt() }
        if (t == "scene" && c.kind == Kind.BUTTON) { title(if (c.snap.isEmpty()) "Saves which effects are on, their types and every knob" else "This scene holds ${c.snap.keys.count { it.startsWith("p:") }} knobs and ${c.snap.keys.count { it.startsWith("type:") }} effect types")
            row(chip("Save the sound I hear now", true) { if (linkState != Link.St.READY) toast("Connect your NanoCore first") else { store(c); openSettings(c) } }, chip("Effects on/off only", enabled = c.snap.isNotEmpty()) { redo { c.snap.clear() } })
            title("Effects in this scene. Tap to change."); row(*Nano.blocks.map { b -> val s = c.scene[b.key]; chip("${b.name}: ${when (s) { true -> "On"; false -> "Off"; null -> "Leave" }}", s == true, if (s == true) Ink.LIME else Ink.HAZE) { redo { when (s) { null -> c.scene[b.key] = true; true -> c.scene[b.key] = false; false -> c.scene.remove(b.key) } } } }.toTypedArray()) }
        if (c.kind == Kind.KNOB || c.kind == Kind.FADER || gen) {
            val first = list.childCount; val l = c.lfo; val pc = { x: Float -> "${(x * 100).roundToInt()}%" }; val ms = { x: Float -> if (x < 1000) "${x.roundToInt()} ms" else "%.1f s".format(x / 1000) }
            list.section(if (gen) "Shape" else "Motion: moves this for you")
            row(chip(if (engine.moving(c)) "Moving. Tap to stop" else "Try it", engine.moving(c)) { if (linkState != Link.St.READY) toast("Connect your NanoCore first"); engine.setLfo(c, !engine.moving(c)); surface.invalidate(); openSettings(c) })
            fun again() { redoing = c; record(c.target, describe(c.target)) }
            list.shapes(l.wave, tint, 102) { w -> if (w == Wave.GESTURE) again() else redo { engine.stopMotion(c); if (l.steps.size > 32) l.steps = Lfo().steps; l.wave = w } }
            if (l.wave == Wave.GESTURE) row(chip("Record it again") { again() })
            if (l.wave == Wave.TILT) list.note("Lay the phone flat for none, stand it on its edge for all the way.")
            if (t.startsWith("block:")) list.note("The effect is on while the shape is in its top half.")
            if (l.wave == Wave.PATTERN) { title("Draw your pattern"); list.addView(StepEditor(this, l, tint, { beforeEdit() }) { afterEdit() }, LinearLayout.LayoutParams(-1, dp(90)))
                row(*listOf(4, 6, 8, 12, 16).map { n -> chip("$n steps", l.steps.size == n) { redo { l.steps = FloatArray(n) { l.steps[it % l.steps.size] } } } }.toTypedArray(), chip("Shuffle") { redo { l.steps = FloatArray(l.steps.size) { Math.random().toFloat() } } }) }
            if (l.wave == Wave.ADSR) { slider("Rise", 0f, 10000f, l.attack.toFloat(), true, ms) { l.attack = it.roundToInt() }; slider("Settle", 0f, 10000f, l.decay.toFloat(), true, ms) { l.decay = it.roundToInt() }; slider("Hold level", 0f, 1f, l.sustain, false, pc) { l.sustain = it }; slider("Fall", 0f, 10000f, l.release.toFloat(), true, ms) { l.release = it.roundToInt() } }
            else if (l.wave == Wave.FOLLOW) { slider("Sensitivity", 0f, 1f, l.sens, false, pc) { l.sens = it }; list.note("Play harder and the knob moves further. It listens to the pedal by USB, or to the phone's microphone.") }
            else if (l.wave != Wave.TILT) { title("Speed"); row(*Lfo.beats.map { (b, n) -> chip(n, kotlin.math.abs(l.beats - b) < .01f) { redo { l.beats = b } } }.toTypedArray()); if (l.beats == 0f) slider("Rate", .02f, 12f, l.hz, true, { "%.2f Hz".format(it) }) { l.hz = it } else title("Follows the tempo: ${engine.bpm.roundToInt()} BPM") }
            slider("Depth", 0f, 1f, l.depth, false, pc) { l.depth = it }
            if (gen && c.targetY != "none") slider("Depth for ${describe(c.targetY)}", -1f, 1f, l.depth2, false, { "${(it * 100).roundToInt()}%" + if (it < 0) " (opposite way)" else "" }) { l.depth2 = it }
            title("Direction"); row(*Swing.entries.filter { it != Swing.BOTH || !l.wave.oneWay }.map { s -> chip(s.title, l.swing == s || l.wave.oneWay && s == Swing.UP && l.swing == Swing.BOTH) { redo { l.swing = s } } }.toTypedArray())
            slider("Smoothing", 0f, 1f, l.smooth, false, { if (it < .01f) "Off" else pc(it) }) { l.smooth = if (it < .01f) 0f else it }
            if (!l.wave.oneWay) { if (l.wave !in listOf(Wave.PATTERN, Wave.STEPS, Wave.DRIFT, Wave.GESTURE)) slider("Lean", .05f, .95f, l.skew, false, { if (kotlin.math.abs(it - .5f) < .02f) "Even" else if (it < .5f) "Fast then slow" else "Slow then fast" }) { l.skew = if (kotlin.math.abs(it - .5f) < .02f) .5f else it }
                slider("Start point", 0f, 1f, l.phase, false, { "${(it * 360).roundToInt()}°" }) { l.phase = it }; slider("Fade in", 0f, 20000f, l.fadeMs.toFloat(), true, { if (it < 50) "Off" else ms(it) }) { l.fadeMs = if (it < 50) 0 else it.roundToInt() } }
            if (l.wave != Wave.FOLLOW && l.wave != Wave.TILT) { title("Start again on every note I play"); row(chip("No", !l.onNote) { redo { l.onNote = false } }, chip("Yes", l.onNote) { redo { l.onNote = true; earAsked = false } }); title("Runs"); row(chip("Until I stop it", !l.once) { redo { l.once = false } }, chip("Once", l.once) { redo { l.once = true } }) }
            // On a motion the shape matters most, so it goes above the name and the rest.
            if (gen) (first until list.childCount).map { list.getChildAt(it) }.forEachIndexed { i, v -> list.removeView(v); list.addView(v, i) }
        }
        if (c.kind == Kind.KNOB) { title("Knob shape"); row(*listOf("Automatic", "Round", "Fluted", "Pointer").mapIndexed { i, n -> chip(n, c.look == i) { redo { c.look = i } } }.toTypedArray()) }
        title("Colour"); row(*Ink.palette.mapIndexed { i, col -> chip(if (c.color == i) "✓" else "", true, col) { redo { c.color = i } }.apply { contentDescription = Ink.names[i]; isSelected = c.color == i } }.toTypedArray())
        if (c.kind == Kind.BUTTON || c.kind == Kind.MOTION) { title("Press it with a volume key, page-turner or keyboard"); row(chip(if (c.key == 0) "Link a key" else KeyEvent.keyCodeToString(c.key).removePrefix("KEYCODE_").replace('_', ' ').lowercase()) { closePanel(); learning = c; toast("Press the key or pedal now") }, chip("Clear", enabled = c.key != 0) { redo { c.key = 0 } }) }

        val headRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(17), dp(4), dp(11), 0); addView(TextView(this@MainActivity).apply { text = (if (gen) "${c.label} motion" else c.kind.title).uppercase(); textSize = 24f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; typeface = head; setTextColor(tint); heading() }, LinearLayout.LayoutParams(0, -2, 1f)); put(chip("Close") { closePanel() }) }
        val scroll = ScrollView(this).apply { tag = "scroll"; addView(list); post { scrollTo(0, keep) } }
        val p = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = Slab(Ink.SHEET, 0f, Ink.EDGE); addView(headRow); addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f)); setOnTouchListener { _, _ -> true } }
        root.addView(p, FrameLayout.LayoutParams(dp(364).coerceAtMost((root.width * .58f).toInt()), -1, if (c.x + c.w / 2f > COLS / 2f) Gravity.START else Gravity.END).apply { topMargin = dp(BAR); leftMargin = if (gravity == Gravity.START) cutL else 0; rightMargin = if (gravity == Gravity.END) cutR else 0 }); panel = p
    }
    private companion object { const val BAR = 48; const val SIDE = 8; const val TONE = "com.livtra.nanocore"; const val SHOP = "https://saadman97.github.io/rigware-store/"; const val REPO = "https://github.com/saadman97/rigware-controller" }
}
