package com.rigware.controller

import org.json.JSONArray
import org.json.JSONObject

/** Version 1 layouts used a 24 x 12 grid; they are doubled when loaded. */
const val COLS = 48
const val ROWS = 24

enum class Kind(val title: String) {
    BUTTON("Button"), KNOB("Knob"), FADER("Fader"), WHEEL("Spring wheel"), XY("XY pad"),
    SELECTOR("Type selector"), PRESET("Preset display"), TILT("Tilt control"), LABEL("Text label"),
    EFFECT("Effect pedal"), MOTION("Motion generator"), METRONOME("Metronome"), METER("Level meter"), STATUS("Status"), FRAME("Frame")
}
enum class Mode(val title: String) { LATCH("Latch (stays on)"), MOMENTARY("Momentary (hold)") }
enum class Wave(val title: String) {
    SINE("Sine"), TRIANGLE("Triangle"), RAMP_UP("Ramp up"), RAMP_DOWN("Ramp down"), SQUARE("Square"), STEPS("Random"), DRIFT("Drift"),
    PEAK("Peaks"), BOUNCE("Bounce"), PULSE2("Heartbeat"), PATTERN("Step pattern"), ADSR("Envelope"), FOLLOW("My playing"),
    TILT("Phone tilt"), GESTURE("Recorded");
    /** These start from the knob's position and push away from it, instead of swinging around it. */
    val oneWay get() = this == ADSR || this == FOLLOW || this == TILT
}
enum class Swing(val title: String) { BOTH("Around the knob"), UP("Only up"), DOWN("Only down") }

/** depth2 is for a motion generator's second target; negative moves it the opposite way. Times are in milliseconds. */
class Lfo(
    var on: Boolean = false, var wave: Wave = Wave.SINE, var hz: Float = 0.5f, var depth: Float = 0.5f, var beats: Float = 0f,
    var swing: Swing = Swing.BOTH, var skew: Float = .5f, var phase: Float = 0f, var smooth: Float = 0f, var fadeMs: Int = 0, var once: Boolean = false,
    var depth2: Float = .5f, var steps: FloatArray = floatArrayOf(1f, .2f, .6f, .2f, .9f, .2f, .6f, .4f),
    var attack: Int = 300, var decay: Int = 400, var sustain: Float = .6f, var release: Int = 800, var sens: Float = .5f,
    /** Start again on every note you pick. */
    var onNote: Boolean = false
) {
    fun json(): JSONObject = JSONObject().put("on", on).put("wave", wave.name).put("hz", hz.toDouble()).put("depth", depth.toDouble()).put("beats", beats.toDouble())
        .put("swing", swing.name).put("skew", skew.toDouble()).put("phase", phase.toDouble()).put("smooth", smooth.toDouble()).put("fade", fadeMs).put("once", once).put("depth2", depth2.toDouble())
        .put("steps", JSONArray().also { a -> steps.forEach { a.put(it.toDouble()) } }).put("a", attack).put("d", decay).put("s", sustain.toDouble()).put("r", release).put("sens", sens.toDouble()).put("note", onNote)
    companion object {
        val beats = listOf(0f to "Free", 16f to "4 bars", 8f to "2 bars", 4f to "1 bar", 2f to "1/2", 1f to "1/4", .75f to "1/8 dotted", .5f to "1/8", 1 / 3f to "1/8 triplet", .25f to "1/16")
        fun beatName(b: Float) = beats.firstOrNull { kotlin.math.abs(it.first - b) < .01f }?.second ?: "$b beats"
        fun from(l: JSONObject): Lfo { val n = Lfo()
        fun f(k: String, d: Float, lo: Float, hi: Float) = l.optDouble(k, d.toDouble()).toFloat().let { if (it.isNaN()) d else it.coerceIn(lo, hi) }
        val a = l.optJSONArray("steps")
        return Lfo(l.optBoolean("on"), Control.enumOr(l.optString("wave"), n.wave), f("hz", n.hz, .02f, 12f), f("depth", n.depth, 0f, 1f), f("beats", 0f, 0f, 32f),
            Control.enumOr(l.optString("swing"), n.swing), f("skew", .5f, .05f, .95f), f("phase", 0f, 0f, 1f), f("smooth", 0f, 0f, 1f), l.optInt("fade").coerceIn(0, 20000), l.optBoolean("once"), f("depth2", .5f, -1f, 1f),
            if (a != null && a.length() in 2..128) FloatArray(a.length()) { a.optDouble(it, .5).toFloat().coerceIn(0f, 1f) } else n.steps,
            l.optInt("a", n.attack).coerceIn(0, 20000), l.optInt("d", n.decay).coerceIn(0, 20000), f("s", n.sustain, 0f, 1f), l.optInt("r", n.release).coerceIn(0, 20000), f("sens", .5f, 0f, 1f), l.optBoolean("note")) } }
}

/**
 * One thing on the surface. Targets are short strings:
 * g:in | g:usb | g:bt (the pedal's own levels) | app:tone | metro | fx:del (effect pedal) |
 * rate:<id> | depth:<id> (a motion's own speed and depth) |
 * block:fx1 | p:del.mix | cc:60 | note:60 | pc:5 | sel:rev=4 | type:rev | prev | next | tuner | tap | page:next | page:2 | lfo:<id> | scene | none
 */
class Control(
    var id: String, var kind: Kind, var x: Int, var y: Int, var w: Int, var h: Int,
    var label: String = "", var color: Int = 0, var target: String = "none", var targetY: String = "none",
    /** lo = -1 on a button: go back to whatever the value was before the press. */
    var mode: Mode = Mode.LATCH, var hi: Int = 127, var lo: Int = 0, var glideMs: Int = 0, var key: Int = 0,
    var lfo: Lfo = Lfo(), var scene: MutableMap<String, Boolean> = LinkedHashMap(),
    /** Quarter turns clockwise. x, y, w and h are always the space taken on the grid. */
    var rot: Int = 0,
    /** Knobs: cap shape, 0 automatic. Buttons: 1 = pressing starts the motion in lfo instead of setting a value. */
    var look: Int = 0,
    /** A saved sound: "type:del" to a type number, "p:del.mix" to 0..1. */
    var snap: MutableMap<String, Float> = LinkedHashMap()
) {
    fun json(): JSONObject = JSONObject().put("id", id).put("kind", kind.name).put("x", x).put("y", y).put("w", w).put("h", h)
        .put("label", label).put("color", color).put("target", target).put("targetY", targetY).put("mode", mode.name)
        .put("hi", hi).put("lo", lo).put("glide", glideMs).put("key", key)
        .put("rot", rot).put("look", look).put("lfo", lfo.json()).put("snap", JSONObject().also { o -> snap.forEach { (k, v) -> o.put(k, v.toDouble()) } })
        .put("scene", JSONObject().also { o -> scene.forEach { (k, v) -> o.put(k, v) } })

    companion object {
        fun from(o: JSONObject, scale: Int = 1): Control {
            val sn = o.optJSONObject("snap") ?: JSONObject(); val s = o.optJSONObject("scene") ?: JSONObject()
            val w = (o.getInt("w") * scale).coerceIn(1, COLS); val h = (o.getInt("h") * scale).coerceIn(1, ROWS)
            return Control(o.getString("id"), Kind.valueOf(o.getString("kind")), (o.getInt("x") * scale).coerceIn(0, COLS - w), (o.getInt("y") * scale).coerceIn(0, ROWS - h), w, h,
                o.optString("label"), o.optInt("color"), o.optString("target", "none"), o.optString("targetY", "none"),
                enumOr(o.optString("mode"), Mode.LATCH), o.optInt("hi", 127).coerceIn(0, 127), o.optInt("lo", 0).coerceIn(-1, 127),
                o.optInt("glide").coerceIn(0, 10000), o.optInt("key"),
                Lfo.from(o.optJSONObject("lfo") ?: JSONObject()),
                LinkedHashMap<String, Boolean>().also { m -> s.keys().forEach { k -> m[k] = s.getBoolean(k) } },
                o.optInt("rot").mod(4), o.optInt("look").coerceIn(0, 3), LinkedHashMap<String, Float>().also { m -> sn.keys().forEach { k -> m[k] = sn.getDouble(k).toFloat() } })
        }
        inline fun <reified T : Enum<T>> enumOr(s: String, d: T): T = enumValues<T>().firstOrNull { it.name == s } ?: d
    }
}
class Page(var name: String, val controls: MutableList<Control> = ArrayList())
/** grid: 0 plain, 1 dots, 2 lines. snap: how many grid cells a move or resize jumps by. */
class Layout(var name: String, val pages: MutableList<Page> = ArrayList(), var grid: Int = 0, var snap: Int = 1,
    /** Motions that aren't on any page. */
    val mods: MutableList<Control> = ArrayList()) {
    fun all() = pages.flatMap { it.controls } + mods
    fun json(): JSONObject = JSONObject().put("format", "rigware-controller").put("version", 2).put("name", name).put("grid", grid).put("snap", snap).put("mods", JSONArray().also { a -> mods.forEach { a.put(it.json()) } })
        .put("pages", JSONArray().also { a -> pages.forEach { p -> a.put(JSONObject().put("name", p.name).put("controls", JSONArray().also { c -> p.controls.forEach { c.put(it.json()) } })) } })
    companion object {
        fun from(o: JSONObject): Layout {
            require(o.optString("format") == "rigware-controller") { "Not a Rigware Controller layout" }
            val scale = if (o.optInt("version", 1) < 2) 2 else 1
            val l = Layout(o.optString("name", "Layout"), grid = o.optInt("grid").coerceIn(0, 2), snap = o.optInt("snap", 1).coerceIn(1, 4)); val a = o.getJSONArray("pages")
            for (i in 0 until a.length()) { val p = a.getJSONObject(i); val c = p.getJSONArray("controls")
                l.pages.add(Page(p.optString("name", "Page"), MutableList(c.length()) { Control.from(c.getJSONObject(it), scale) })) }
            o.optJSONArray("mods")?.let { ms -> for (i in 0 until ms.length()) l.mods.add(Control.from(ms.getJSONObject(i))) }
            require(l.pages.isNotEmpty()) { "Layout has no pages" }
            return l
        }
    }
}

object Defaults {
    const val PURPLE = 0; const val LIME = 1; const val PINK = 2; const val CYAN = 3; const val AMBER = 4; const val WHITE = 5; const val ORANGE = 6; const val BLUE = 7
    /** Every effect has one colour wherever it appears. */
    val colorOf = mapOf("fx1" to AMBER, "fx2" to ORANGE, "amp" to LIME, "cab" to WHITE, "mod" to CYAN, "del" to PINK, "rev" to PURPLE, "eq" to BLUE)
    private var n = 0
    fun newId() = "c" + System.currentTimeMillis().toString(36) + (n++).toString(36)
    private fun c(k: Kind, x: Int, y: Int, w: Int, h: Int, label: String, target: String, color: Int = LIME, f: Control.() -> Unit = {}) =
        Control(newId(), k, x, y, w, h, label, color, target).apply(f)
    /** The original pages were drawn on the coarser grid. */
    private fun Layout.doubled() = apply { all().forEach { it.x *= 2; it.y *= 2; it.w *= 2; it.h *= 2 } }

    fun nanocore(): Layout {
        val stomp = Page("Stomp", mutableListOf(
            c(Kind.BUTTON, 0, 0, 4, 2, "Prev", "prev", WHITE), c(Kind.PRESET, 4, 0, 12, 2, "", "none", LIME),
            c(Kind.BUTTON, 16, 0, 4, 2, "Next", "next", WHITE), c(Kind.BUTTON, 20, 0, 4, 2, "Tuner", "tuner", CYAN)))
        listOf("fx1" to AMBER, "fx2" to PINK, "amp" to LIME, "cab" to LIME, "mod" to CYAN, "del" to PINK, "rev" to CYAN, "eq" to AMBER).forEachIndexed { i, (k, col) ->
            stomp.controls.add(c(Kind.BUTTON, (i % 4) * 6, 2 + (i / 4) * 5, 6, 5, Nano.block(k)!!.name, "block:$k", col)) }
        val knobs = Page("Knobs"); val rows = listOf(
            listOf("amp.gain" to "Gain", "amp.bass" to "Bass", "amp.mid" to "Mid", "amp.treble" to "Treble", "amp.level" to "Amp level", "fx2.gain" to "Drive"),
            listOf("del.time" to "Delay time", "del.feedback" to "Repeats", "del.mix" to "Delay mix", "rev.decay" to "Decay", "rev.tone" to "Rev tone", "rev.mix" to "Reverb mix"))
        rows.forEachIndexed { r, row -> row.forEachIndexed { i, (t, l) ->
            knobs.controls.add(c(Kind.KNOB, i * 4, r * 5, 4, 5, l, "p:$t", if (r == 0) (if (i == 5) PINK else LIME) else if (i < 3) PINK else CYAN)) } }
        listOf("mod", "del", "rev").forEachIndexed { i, k -> knobs.controls.add(c(Kind.SELECTOR, i * 8, 10, 8, 2, Nano.block(k)!!.name, "type:$k", CYAN)) }
        val d = c(Kind.FADER, 0, 0, 3, 9, "Delay mix", "p:del.mix", PINK) { lfo = Lfo(false, Wave.SINE, .4f, .5f) }
        val v = c(Kind.FADER, 3, 0, 3, 9, "Reverb mix", "p:rev.mix", CYAN) { lfo = Lfo(false, Wave.TRIANGLE, .2f, .5f) }
        val g = c(Kind.FADER, 6, 0, 3, 9, "Amp level", "p:amp.level", LIME) { lfo = Lfo(false, Wave.SQUARE, 4f, .6f, .5f) }
        val motion = Page("Motion", mutableListOf(d, v, g,
            c(Kind.BUTTON, 0, 9, 3, 3, "Sweep", "lfo:${d.id}", PINK), c(Kind.BUTTON, 3, 9, 3, 3, "Drift", "lfo:${v.id}", CYAN), c(Kind.BUTTON, 6, 9, 3, 3, "Chop", "lfo:${g.id}", LIME),
            c(Kind.XY, 9, 0, 9, 9, "Feedback / reverb", "p:del.feedback", PINK) { targetY = "p:rev.mix" },
            c(Kind.BUTTON, 9, 9, 5, 3, "Tap tempo", "tap", WHITE), c(Kind.TILT, 14, 9, 4, 3, "Tilt: tone", "p:rev.tone", AMBER),
            c(Kind.WHEEL, 18, 0, 3, 12, "Pitch bend", "p:fx2.pitch", AMBER) { lo = 64 },
            c(Kind.BUTTON, 21, 0, 3, 6, "Swell", "p:rev.mix", CYAN) { mode = Mode.MOMENTARY; hi = 110; lo = -1; glideMs = 1200 },
            c(Kind.BUTTON, 21, 6, 3, 6, "Boost", "p:amp.level", LIME) { mode = Mode.MOMENTARY; hi = 110; lo = -1 }))
        fun sc(vararg on: String) = LinkedHashMap<String, Boolean>().also { m -> listOf("fx2", "mod", "del", "rev").forEach { m[it] = it in on } }
        val scenes = Page("Scenes", mutableListOf(
            c(Kind.BUTTON, 0, 0, 12, 4, "Dry", "scene", WHITE) { scene = sc() }, c(Kind.BUTTON, 12, 0, 12, 4, "Crunch", "scene", AMBER) { scene = sc("fx2") },
            c(Kind.BUTTON, 0, 4, 12, 4, "Lead", "scene", PINK) { scene = sc("fx2", "del", "rev") }, c(Kind.BUTTON, 12, 4, 12, 4, "Ambient", "scene", CYAN) { scene = sc("mod", "del", "rev") }))
        for (i in 0..3) scenes.controls.add(c(Kind.BUTTON, i * 6, 8, 6, 4, "Preset ${i + 1}", "pc:$i", LIME))
        return Layout("NanoCore", mutableListOf(stomp, knobs, motion, scenes)).doubled()
    }

    /** Stomps and knobs together: one box per effect, with that effect's own knobs and switch. */
    fun board(): Layout {
        val board = Page("Board", mutableListOf(
            c(Kind.BUTTON, 0, 0, 5, 4, "Prev", "prev", WHITE), c(Kind.PRESET, 5, 0, 18, 4, "", "none", LIME), c(Kind.BUTTON, 23, 0, 5, 4, "Next", "next", WHITE),
            c(Kind.BUTTON, 28, 0, 5, 4, "Tuner", "tuner", CYAN), c(Kind.BUTTON, 33, 0, 5, 4, "Boost", "p:amp.level", LIME) { mode = Mode.MOMENTARY; hi = 110; lo = -1 },
            c(Kind.METRONOME, 38, 0, 10, 4, "Metronome", "metro", WHITE)))
        listOf("fx1", "fx2", "amp", "cab", "mod", "del", "rev", "eq").forEachIndexed { i, k -> board.controls.add(c(Kind.EFFECT, (i % 4) * 12, 4 + (i / 4) * 10, 12, 10, Nano.block(k)!!.name, "fx:$k", colorOf[k]!!)) }

        fun gen(x: Int, y: Int, label: String, t: String, color: Int, f: Lfo.() -> Unit) = c(Kind.MOTION, x, y, 12, 8, label, t, color) { lfo.f() }
        val motion = Page("Motion", mutableListOf(
            gen(0, 0, "Sweep", "p:del.mix", PINK) { wave = Wave.SINE; hz = .4f; depth = .5f }, gen(12, 0, "Drift", "p:rev.mix", PURPLE) { wave = Wave.DRIFT; hz = .5f; depth = .5f },
            gen(24, 0, "Chop", "p:amp.level", LIME) { wave = Wave.SQUARE; beats = .5f; depth = .8f; swing = Swing.DOWN }, gen(36, 0, "Pattern", "p:amp.level", AMBER) { wave = Wave.PATTERN; beats = 4f; depth = .8f; swing = Swing.DOWN; smooth = .05f },
            gen(0, 8, "Bloom", "p:rev.mix", PURPLE) { wave = Wave.ADSR; attack = 1500; decay = 500; sustain = .8f; release = 2500; depth = .6f }.also { it.mode = Mode.MOMENTARY },
            gen(12, 8, "Touch", "p:rev.mix", CYAN) { wave = Wave.FOLLOW; depth = .6f; smooth = .15f }, gen(24, 8, "Heartbeat", "p:amp.treble", ORANGE) { wave = Wave.PULSE2; beats = 1f; depth = .6f },
            gen(36, 8, "Glitch", "p:del.feedback", BLUE) { wave = Wave.STEPS; beats = .5f; depth = .6f },
            c(Kind.METRONOME, 0, 16, 16, 8, "Metronome", "metro", WHITE), c(Kind.BUTTON, 16, 16, 8, 8, "Tap", "tap", WHITE),
            c(Kind.TILT, 24, 16, 8, 8, "Tilt: tone", "p:rev.tone", AMBER), c(Kind.XY, 32, 16, 16, 8, "Repeats / mix", "p:del.feedback", PINK) { targetY = "p:del.mix" }))

        val levels = Page("Levels", mutableListOf(
            c(Kind.METER, 0, 0, 8, 24, "Input", "none", LIME), c(Kind.FADER, 8, 0, 7, 24, "Input gain", "g:in", AMBER), c(Kind.FADER, 15, 0, 7, 24, "Amp level", "p:amp.level", LIME),
            c(Kind.FADER, 22, 0, 7, 24, "USB volume", "g:usb", CYAN), c(Kind.FADER, 29, 0, 7, 24, "Bluetooth volume", "g:bt", BLUE),
            c(Kind.STATUS, 36, 0, 12, 14, "Status", "none", WHITE), c(Kind.BUTTON, 36, 14, 12, 5, "ToneCommand", "app:tone", WHITE), c(Kind.BUTTON, 36, 19, 12, 5, "Tuner", "tuner", CYAN)))

        val scenes = Page("Scenes")
        for (i in 0..7) scenes.controls.add(c(Kind.BUTTON, (i % 4) * 12, (i / 4) * 7, 12, 7, "Scene ${i + 1}", "scene", listOf(LIME, PINK, CYAN, AMBER, PURPLE, ORANGE, BLUE, WHITE)[i]))
        for (i in 0..7) scenes.controls.add(c(Kind.BUTTON, i * 6, 14, 6, 5, "Preset ${i + 1}", "pc:$i", WHITE))
        scenes.controls.add(c(Kind.BUTTON, 0, 19, 8, 5, "Prev", "prev", WHITE)); scenes.controls.add(c(Kind.PRESET, 8, 19, 32, 5, "", "none", LIME)); scenes.controls.add(c(Kind.BUTTON, 40, 19, 8, 5, "Next", "next", WHITE))
        return Layout("Pedalboard", mutableListOf(board, motion, levels, scenes))
    }
}
