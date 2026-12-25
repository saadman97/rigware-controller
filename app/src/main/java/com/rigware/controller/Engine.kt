package com.rigware.controller

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/** What we believe the pedal is doing: read from it where possible, updated as we send. */
class Device {
    val on = HashMap<String, Boolean>(); val type = HashMap<String, Int>(); val params = HashMap<String, FloatArray>()
    var slot = -1; var tuner = false; val names = HashMap<Int, String>()
    /** Amp and cab model numbers, and the pedal's own names for them. */
    val model = HashMap<String, Int>(); val ampNames = HashMap<Int, String>(); val cabNames = HashMap<Int, String>()
    var gain: Int? = null; var usb = 0; var bt = 0
}

/** All control behaviour, with no Android in it. Call from one thread only. */
class Engine(private val out: Out, private val now: () -> Long) {
    interface Out {
        fun discrete(m: ByteArray)
        /** Newest value wins if the link is busy. */
        fun continuous(key: Int, m: ByteArray)
        /** Ask the pedal for its state shortly: something just changed that we can't predict. */
        fun resync()
        fun page(cmd: String)
        /** Pedal settings and models that only SysEx can change. key: newest wins. */
        fun question(key: Int, m: () -> ByteArray)
        /** Something outside the pedal: app:tone, metro. */
        fun app(cmd: String)
    }
    var channel = 0
    var layout = Layout("empty", mutableListOf(Page("1")))
    var dev = Device(); private set
    /** Offline, nothing is sent, so nothing may look as if it had worked. */
    var online = true; private set
    fun setOnline(on: Boolean) {
        if (on == online) return
        online = on; dev = Device().also { it.names.putAll(dev.names); it.ampNames.putAll(dev.ampNames); it.cabNames.putAll(dev.cabNames) }
        cc.fill(-1f); latched.clear(); held.clear(); glides.clear(); origin.clear(); base.clear(); tilting.clear(); loadingUntil = 0L; pending = null; mods.clear()
        layout.all().forEach { it.lfo.on = false }
    }
    var bpm = 120f; set(v) { field = v.coerceIn(30f, 300f) }
    /** How loud you are playing, 0..1, fed in by the app when something needs it. */
    var level = 0f
    /** 0 flat .. 1 on edge. */
    var tilt = 0f
    private var slow = 0f; private var noteAt = -1000L
    private val cc = FloatArray(128) { -1f }
    private val latched = HashSet<String>(); private val held = HashSet<String>()
    /** Where each moving target would sit without its motion. Several motions can share one target. */
    private val base = HashMap<String, Float>()
    /** One running motion. */
    private class Mod(val began: Long) { var phase = 0.0; val rnd = floatArrayOf(-1f, 0f, 0f); var out = Float.NaN; var releasedAt = 0L; var releasedFrom = 0f; var hit = 0L }
    fun isMotion(c: Control) = c.kind == Kind.MOTION || c.kind == Kind.BUTTON && c.look == 1
    private val mods = HashMap<String, Mod>()
    private fun targets(c: Control) = if (isMotion(c)) listOf(c.target, c.targetY).filter { it != "none" }.distinct() else listOf(c.target)
    private var pending: Pair<Long, Map<String, Float>>? = null
    private class Glide(val from: Float, val to: Float, val start: Long, val ms: Int)
    private val glides = HashMap<String, Glide>()
    private val origin = HashMap<String, Float>()
    /** While a preset is loading, moving controls wait so they can pick up the new preset's values. */
    private var loadingUntil = 0L; private var slotBefore = -1
    private val taps = ArrayList<Long>(); private var last = 0L
    val tilting = HashSet<String>()

    private fun send(ccNo: Int, v: Int, smooth: Boolean) {
        val m = byteArrayOf((0xB0 or channel).toByte(), ccNo.toByte(), v.toByte())
        if (smooth) out.continuous(ccNo, m) else out.discrete(m)
    }

    fun available(t: String): Boolean = !t.startsWith("p:") || Nano.find(t.substring(2), dev.type).let {
        it != null && it.param.cc >= 0 && !(it.block.key == "mod" && Nano.modBlocked(dev.type)) }

    /** Current value 0..1, or null when unknown. */
    fun read(t: String): Float? = when {
        t.startsWith("block:") -> dev.on[t.substring(6)]?.let { if (it) 1f else 0f }
        t == "tuner" -> if (dev.tuner) 1f else 0f
        t == "g:in" -> dev.gain?.let { (it + 20) / 40f }; t == "g:usb" -> dev.gain?.let { dev.usb / 100f }; t == "g:bt" -> dev.gain?.let { dev.bt / 100f }
        t.startsWith("p:") -> Nano.find(t.substring(2), dev.type)?.let { h -> dev.params[h.block.key]?.getOrNull(h.index) ?: cc.getOrNull(h.param.cc)?.takeIf { it >= 0 } }
        t.startsWith("rate:") -> owner(t)?.let { l -> if (l.beats > 0) SPEEDS.indices.minByOrNull { i -> abs(SPEEDS[i] - l.beats) }!! / (SPEEDS.size - 1f) else kotlin.math.sqrt((l.hz - .02f) / 11.98f) }
        t.startsWith("depth:") -> owner(t)?.depth
        t.startsWith("cc:") -> num(t).let { n -> Nano.byOnCc(n)?.let { read("block:${it.key}") } ?: cc[n].takeIf { it >= 0 } }
        else -> null
    }
    private fun owner(t: String) = t.substringAfter(':').let { id -> layout.all().firstOrNull { it.id == id }?.lfo }
    private fun num(t: String) = (t.substringAfter(':').toIntOrNull() ?: 0).coerceIn(0, 127)

    /** Sends v (0..1). Returns false if the pedal can't take it right now. */
    fun write(t: String, v0: Float, smooth: Boolean): Boolean {
        if (!online) return false
        val v = v0.coerceIn(0f, 1f); val n = (v * 127).roundToInt()
        when {
            t.startsWith("block:") -> { val b = Nano.block(t.substring(6)) ?: return false; if (smooth && dev.on[b.key] == (n >= 64)) return true; dev.on[b.key] = n >= 64; send(b.onCc, if (n >= 64) 127 else 0, false) }
            t == "tuner" -> { dev.tuner = n >= 64; send(80, if (n >= 64) 127 else 0, false) }
            t.startsWith("p:") -> {
                if (!available(t)) return false
                val h = Nano.find(t.substring(2), dev.type)!!
                val same = cc[h.param.cc] >= 0 && (cc[h.param.cc] * 127).roundToInt() == n && smooth && dev.params[h.block.key]?.getOrNull(h.index)?.let { abs(it - v) < .012f } != false
                cc[h.param.cc] = v; dev.params[h.block.key]?.let { if (h.index < it.size) it[h.index] = v }
                if (!same) send(h.param.cc, n, smooth)
            }
            t.startsWith("cc:") -> {
                val k = num(t); val b = Nano.byOnCc(k)
                if (b != null) return write("block:${b.key}", v, smooth)
                val same = smooth && cc[k] >= 0 && (cc[k] * 127).roundToInt() == n
                cc[k] = v; if (!same) send(k, n, smooth)
            }
            t.startsWith("rate:") -> { val l = owner(t) ?: return false; if (l.beats > 0) l.beats = SPEEDS[(v * (SPEEDS.size - 1)).roundToInt()] else l.hz = .02f + 11.98f * v * v }
            t.startsWith("depth:") -> (owner(t) ?: return false).depth = v
            t == "g:in" -> { val g = (v * 40).roundToInt() - 20; if (dev.gain != g) { dev.gain = g; out.question(4) { Protocol.setGlobal(4, g) } } }
            t == "g:usb" -> { val g = (v * 100).roundToInt(); if (dev.usb != g) { dev.usb = g; out.question(8) { Protocol.setGlobal(8, g) } } }
            t == "g:bt" -> { val g = (v * 100).roundToInt(); if (dev.bt != g) { dev.bt = g; out.question(16) { Protocol.setGlobal(16, g) } } }
            else -> return false
        }
        return true
    }
    /** Like write, but a target that is moving gets its centre moved instead. */
    private fun put(t: String, v: Float, smooth: Boolean) { if (t in base) base[t] = v.coerceIn(0f, 1f) else write(t, v, smooth) }
    /** Where a target rests, ignoring motion. */
    fun rest(t: String): Float? = base[t] ?: read(t)

    /** The value as the pedal would show it. */
    fun show(t: String, v: Float): String = when { t == "g:in" -> ((v * 40).roundToInt() - 20).let { if (it > 0) "+$it dB" else "$it dB" }; t.startsWith("cc:") -> "${(v * 127).roundToInt()}"
        t.startsWith("rate:") -> owner(t)?.let { if (it.beats > 0) Lfo.beatName(SPEEDS[(v * (SPEEDS.size - 1)).roundToInt()]) else "%.2f Hz".format(.02f + 11.98f * v * v) } ?: "–"
        t.startsWith("p:") -> Nano.find(t.substring(2), dev.type)?.let { Nano.range(it, dev.type).text(v) } ?: "${(v * 100).roundToInt()}"; else -> "${(v * 100).roundToInt()}" }
    fun bipolar(t: String) = t == "g:in" || t.startsWith("p:") && Nano.find(t.substring(2), dev.type)?.let { Nano.range(it, dev.type).bipolar } == true
    fun modelNames(block: String) = if (block == "amp") Nano.ampNames.mapIndexed { i, n -> dev.ampNames[i] ?: n } else Nano.cabNames.mapIndexed { i, n -> dev.cabNames[i] ?: n }
    fun typeName(block: String): String? = if (block == "amp" || block == "cab") dev.model[block]?.let { modelNames(block).getOrNull(it) ?: "Model ${it + 1}" } else dev.type[block]?.let { id -> Nano.block(block)?.types?.firstOrNull { it.id == id }?.name ?: "Type $id" }

    // ---- buttons
    fun isOn(c: Control): Boolean {
        val t = c.target
        return when {
            c.kind == Kind.TILT -> c.id in tilting
            isMotion(c) -> moving(c)
            t.startsWith("block:") || t == "tuner" -> read(t) == 1f
            t.startsWith("cc:") && Nano.byOnCc(num(t)) != null -> read(t) == 1f
            t.startsWith("pc:") -> dev.slot == num(t)
            t.startsWith("sel:") -> dev.type[t.substring(4).substringBefore('=')] == t.substringAfter('=').toIntOrNull()
            t.startsWith("lfo:") -> layout.all().firstOrNull { it.id == t.substring(4) }?.let { moving(it) } == true
            t == "scene" -> (c.scene.isNotEmpty() || c.snap.isNotEmpty()) && c.scene.all { (k, v) -> dev.on[k] == v } && c.snap.all { (k, v) -> !k.startsWith("type:") || typeOf(k.substring(5)) == v.toInt() }
            else -> c.id in latched || c.id in held
        }
    }
    fun isHeld(c: Control) = c.id in held

    fun press(c: Control) {
        val t = c.target
        if (!online && !t.startsWith("page:") && t != "tap" && !t.startsWith("app:") && t != "metro") return
        held.add(c.id)
        when {
            c.kind == Kind.TILT -> if (!tilting.add(c.id)) tilting.remove(c.id)
            isMotion(c) -> setLfo(c, if (c.mode == Mode.MOMENTARY) true else !moving(c))
            t.startsWith("app:") || t == "metro" -> out.app(t)
            t == "prev" || t == "next" -> { loading(); send(if (t == "prev") 81 else 82, 127, false); if (dev.slot in 0..63) dev.slot = (dev.slot + if (t == "prev") 63 else 1) % 64; out.resync() }
            t.startsWith("pc:") -> preset(num(t))
            t.startsWith("sel:") -> selectType(t.substring(4).substringBefore('='), t.substringAfter('=').toIntOrNull() ?: 0)
            t == "tap" -> tap()
            t.startsWith("page:") -> out.page(t.substring(5))
            t.startsWith("lfo:") -> layout.all().firstOrNull { it.id == t.substring(4) }?.let { setLfo(it, if (c.mode == Mode.MOMENTARY) true else !moving(it)) }
            t == "scene" -> recall(c)
            c.mode == Mode.MOMENTARY -> act(c, true)
            else -> { held.remove(c.id); val turnOn = !isOn(c); held.add(c.id); if (turnOn) latched.add(c.id) else latched.remove(c.id); act(c, turnOn) }
        }
    }
    fun release(c: Control) {
        if (!held.remove(c.id)) return
        val t = c.target
        when {
            t == "prev" -> send(81, 0, false)
            t == "next" -> send(82, 0, false)
            c.mode != Mode.MOMENTARY || c.kind == Kind.TILT -> {}
            isMotion(c) -> setLfo(c, false)
            t.startsWith("lfo:") -> layout.all().firstOrNull { it.id == t.substring(4) }?.let { setLfo(it, false) }
            t == "scene" || t.startsWith("app:") || t == "metro" || t == "tap" -> {}
            else -> act(c, false)
        }
    }
    private fun act(c: Control, on: Boolean) {
        val t = c.target
        if (on && c.lo < 0) (glides[t]?.to ?: rest(t))?.let { origin[c.id] = it }
        val v = if (on) c.hi / 127f else if (c.lo >= 0) c.lo / 127f else origin.remove(c.id) ?: return
        if (t.startsWith("note:")) { out.discrete(byteArrayOf(((if (on) 0x90 else 0x80) or channel).toByte(), num(t).toByte(), (if (on) c.hi else 0).toByte())); return }
        val from = rest(t)
        if (c.glideMs > 0 && from != null && (t.startsWith("p:") || t.startsWith("cc:"))) glides[t] = Glide(from, v, now(), c.glideMs)
        else { glides.remove(t); put(t, v, false) }
    }

    // ---- saved sounds
    fun typeOf(block: String) = dev.type[block] ?: dev.model[block]
    /** Remembers everything the pedal is doing now: what is on, each effect's type and every knob. */
    fun capture(c: Control): Boolean {
        if (!online || dev.on.isEmpty()) return false
        c.scene.clear(); c.snap.clear(); c.scene.putAll(Nano.blocks.mapNotNull { b -> dev.on[b.key]?.let { b.key to it } })
        for (b in Nano.blocks) { typeOf(b.key)?.let { c.snap["type:${b.key}"] = it.toFloat() }
            Nano.type(b, dev.type)?.params?.forEach { p -> if (p.cc >= 0) rest("p:${b.key}.${p.id}")?.let { c.snap["p:${b.key}.${p.id}"] = it } } }
        return true
    }
    private fun recall(c: Control) {
        var changed = false
        c.snap.forEach { (k, v) -> if (k.startsWith("type:") && typeOf(k.substring(5)) != v.toInt()) { selectType(k.substring(5), v.toInt()); changed = true } }
        c.scene.forEach { (k, v) -> if (dev.on[k] != v) write("block:$k", if (v) 1f else 0f, false) }
        val ps = c.snap.filterKeys { it.startsWith("p:") }
        // A new effect type starts with its own defaults, so give the pedal a moment before setting the knobs.
        if (ps.isNotEmpty()) if (changed) pending = now() + 350 to ps else knobs(ps, false)
    }
    private fun knobs(ps: Map<String, Float>, all: Boolean) = ps.forEach { (t, v) -> if (all || rest(t)?.let { abs(it - v) < .006f } != true) put(t, v, false) }
    private fun loading() { slotBefore = dev.slot; loadingUntil = now() + 1500; glides.clear(); origin.clear(); layout.all().forEach { if (it.target.startsWith("p:")) latched.remove(it.id) } }
    /** Amp and cab chosen since the preset was loaded. The pedal keeps reporting the saved ones. */
    private val picked = HashMap<String, Int>()
    fun preset(slot: Int) { if (!online) return; loading(); picked.clear(); out.discrete(byteArrayOf((0xC0 or channel).toByte(), slot.toByte())); dev.slot = slot; out.resync() }
    fun selectType(block: String, id: Int) { val b = Nano.block(block) ?: return; if (!online) return
        if (block == "amp" || block == "cab") { val f = if (block == "amp") 6 else 7; dev.model[block] = id; picked[block] = id; out.question(100 + f) { Protocol.setModel(f, id) }; out.resync(); return }
        send(b.typeCc, id, false); dev.type[block] = id; dev.params.remove(block); out.resync() }
    fun stepType(block: String, dir: Int) {
        if (block == "amp" || block == "cab") { selectType(block, ((dev.model[block] ?: 0) + dir + 30) % 30); return }
        val ts = Nano.block(block)?.types ?: return; val i = ts.indexOfFirst { it.id == dev.type[block] }
        selectType(block, ts[if (i < 0) 0 else (i + dir + ts.size) % ts.size].id)
    }
    fun tap() {
        val t = now(); if (taps.isNotEmpty() && t - taps.last() > 2000) taps.clear()
        taps.add(t); if (taps.size > 5) taps.removeAt(0)
        if (taps.size >= 2) bpm = (60000f * (taps.size - 1) / (taps.last() - taps.first()).coerceAtLeast(1)).coerceIn(30f, 300f)
        restart()
    }

    /** Puts every tempo-synced motion back on the beat. */
    fun restart() = layout.all().forEach { if (it.lfo.beats > 0) mods[it.id]?.phase = 0.0 }

    // ---- continuous controls
    /** Knobs, faders and wheels work inside the control's own lo..hi range, except wheels: lo is where they spring back to. */
    fun value(c: Control, y: Boolean = false): Float? = read(if (y) c.targetY else c.target)
    fun baseOf(c: Control) = base[c.target]
    fun baseOf(t: String) = base[t]
    fun set(c: Control, v: Float, y: Boolean = false) {
        val t = if (y) c.targetY else c.target
        glides.remove(t)
        put(t, v, true)
    }
    /** The final position must always arrive, so it goes out as a discrete message. */
    fun settle(c: Control) {
        if (c.kind == Kind.WHEEL) { put(c.target, c.lo / 127f, false); return }
        for (t in if (c.kind == Kind.XY) listOf(c.target, c.targetY) else listOf(c.target)) if (t !in base) read(t)?.let { write(t, it, false) }
    }
    /** Moving, and not just fading out. */
    fun moving(c: Control) = c.lfo.on && mods[c.id]?.releasedAt == 0L
    /** Last output of a running motion, 0..1, for drawing. */
    fun motionAt(c: Control): Pair<Float, Float>? = mods[c.id]?.takeIf { c.lfo.on }?.let { val p = it.phase + c.lfo.phase; (p - Math.floor(p)).toFloat() to it.out }
    fun setLfo(c: Control, on: Boolean, cut: Boolean = false) {
        if (moving(c) == on && !(c.lfo.on && cut) || (on && !online)) return
        if (on) { targets(c).forEach { t -> if (t !in base) base[t] = read(t) ?: .5f }; mods[c.id] = Mod(now()); c.lfo.on = true; return }
        val m = mods[c.id]
        if (!cut && c.lfo.wave == Wave.ADSR && c.lfo.release > 0 && m != null && online) { m.releasedAt = now(); m.releasedFrom = if (m.out.isNaN()) 0f else m.out; return }
        c.lfo.on = false; mods.remove(c.id)
        val busy = layout.all().filter { it.lfo.on }.flatMap { targets(it) }
        targets(c).forEach { t -> if (t !in busy) base.remove(t)?.let { write(t, it, false) } }
    }
    /** For when a control is deleted or given another job. */
    fun stopMotion(c: Control) = setLfo(c, false, true)
    fun stopAllMotion() { layout.all().forEach { setLfo(it, false, true) }; glides.clear(); tilting.clear() }
    fun motions() = layout.all().count { it.lfo.on }
    fun needsLevel() = layout.all().any { it.lfo.on && (it.lfo.wave == Wave.FOLLOW || it.lfo.onNote) }
    fun needsTilt() = tilting.isNotEmpty() || layout.all().any { it.lfo.on && it.lfo.wave == Wave.TILT }
    /** Button up for everything held: used when the app loses focus so nothing sticks. */
    fun releaseAll() { layout.all().filter { it.id in held }.forEach { release(it) }; held.clear() }

    /** Call about 40 times a second. Returns true if something moved. */
    fun tick(): Boolean {
        val t = now(); val dt = if (last == 0L) 0.0 else (t - last).coerceIn(0, 250) / 1000.0; last = t
        var moved = false
        pending?.let { (at, ps) -> if (t >= at) { pending = null; knobs(ps, true); out.resync() } }
        if (t >= loadingUntil) {
            val push = HashMap<String, Float>(); val still = HashMap<String, Float>(); val finished = ArrayList<Control>(); val note = heard(t)
            for (c in layout.all()) if (c.lfo.on) {
                val m = mods.getOrPut(c.id) { Mod(t) }; if (note && c.lfo.onNote) { m.hit = t; m.phase = 0.0 }; val o = shape(c.lfo, m, t, dt); if (o == null) { finished.add(c); continue }
                targets(c).forEachIndexed { i, k -> if (k !in base) base[k] = read(k) ?: .5f
                    // Switches are on or off, and a recorded move goes where your finger went, so neither swings around a centre.
                    if (k.startsWith("block:")) { still[k] = if (m.out >= .5f) 1f else 0f; return@forEachIndexed }
                    if (c.lfo.wave == Wave.GESTURE) { val dp = if (i == 0) c.lfo.depth else abs(c.lfo.depth2); still[k] = base[k]!! * (1 - dp) + (if (i > 0 && c.lfo.depth2 < 0) 1 - m.out else m.out) * dp; return@forEachIndexed }
                    push[k] = (push[k] ?: 0f) + o * if (i == 0) c.lfo.depth else c.lfo.depth2 }
                moved = true
            }
            still.forEach { (k, v) -> write(k, v + (push.remove(k) ?: 0f), true) }
            push.forEach { (k, v) -> write(k, base[k]!! + v, true) }
            finished.forEach { setLfo(it, false, true); moved = true }
        }
        val it = glides.entries.iterator()
        val done = ArrayList<Pair<String, Float>>()
        while (it.hasNext()) { val (k, g) = it.next(); val f = ((t - g.start).toFloat() / g.ms).coerceIn(0f, 1f)
            if (f >= 1f) { it.remove(); done.add(k to g.to) } else put(k, g.from + (g.to - g.from) * f, true); moved = true }
        done.forEach { (k, v) -> put(k, v, false) }
        return moved
    }
    /** True at the start of each picked note. */
    private fun heard(t: Long): Boolean { val jump = level - slow; slow += (level - slow) * .12f; if (jump > .1f && level > .25f && t - noteAt > 120) { noteAt = t; return true }; return false }
    /** How far to push the target (before depth), or null when a one-shot has finished. */
    private fun shape(l: Lfo, m: Mod, t: Long, dt: Double): Float? {
        val hz = if (l.beats > 0) bpm / 60f / l.beats else l.hz; m.phase += dt * hz
        val age = (t - m.began).toFloat()
        var w = when (l.wave) {
            Wave.ADSR -> if (m.releasedAt > 0) { val f = (t - m.releasedAt).toFloat() / l.release.coerceAtLeast(1); if (f >= 1f) return null; m.releasedFrom * (1 - f) * (1 - f) }
                else if (l.onNote) { val a = (t - m.hit).toFloat(); if (m.hit == 0L) 0f else if (a < l.attack) a / l.attack else if (a < l.attack + l.decay) 1 - (1 - l.sustain) * (a - l.attack) / l.decay
                    else { val f = ((a - l.attack - l.decay) / l.release.coerceAtLeast(1)).coerceAtMost(1f); l.sustain * (1 - f) * (1 - f) } }
                else if (age < l.attack) age / l.attack
                else { val f = ((age - l.attack) / l.decay.coerceAtLeast(1)).coerceAtMost(1f); if (f >= 1f && l.once) { m.releasedAt = t; m.releasedFrom = l.sustain }; 1 - (1 - l.sustain) * f }
            Wave.FOLLOW -> ((level - (1 - l.sens) * .7f) / .4f).coerceIn(0f, 1f)
            Wave.TILT -> tilt
            Wave.GESTURE -> { if (l.once && m.phase >= 1) return null; val p = m.phase + l.phase; val x = (p - Math.floor(p)) * (l.steps.size - 1); val i = x.toInt().coerceIn(0, l.steps.size - 2); (l.steps[i] + (l.steps[i + 1] - l.steps[i]) * (x - i).toFloat()) * 2 - 1 }
            Wave.PATTERN -> { if (l.once && m.phase >= 1) return null; val p = m.phase + l.phase; l.steps[((p - Math.floor(p)) * l.steps.size).toInt().coerceIn(0, l.steps.size - 1)] * 2 - 1 }
            else -> { if (l.once && m.phase >= 1) return null; wave(l.wave, m.phase + l.phase, m.rnd, l.skew) }
        }
        val raw = if (l.wave.oneWay) w else (w + 1) / 2
        if (l.smooth > 0 && m.releasedAt == 0L) { val k = 1 - Math.exp(-dt / (l.smooth * .6)).toFloat(); m.out = if (m.out.isNaN()) raw else m.out + (raw - m.out) * k } else m.out = raw
        val fade = if (l.fadeMs > 0) (age / l.fadeMs).coerceAtMost(1f) else 1f
        w = when { l.swing == Swing.DOWN -> -m.out; l.swing == Swing.UP || l.wave.oneWay -> m.out; else -> m.out - .5f }
        return w * fade
    }

    fun apply(e: Protocol.In) { when (e) {
        is Protocol.State -> { if (e.slot != dev.slot) picked.clear(); dev.slot = e.slot; e.blocks.forEach { (k, b) -> dev.on[k] = b.on; if (Nano.block(k)!!.types.size > 1) dev.type[k] = b.type else dev.model[k] = picked[k] ?: b.type; dev.params[k] = b.values }
            if (now() < loadingUntil) { base.keys.toList().forEach { t -> read(t)?.let { base[t] = it } }; if (e.slot != slotBefore) loadingUntil = 0L } }
        is Protocol.BlockChanged -> dev.on[e.block] = e.on
        is Protocol.ParamChanged -> dev.params[e.block]?.let { if (e.index < it.size) it[e.index] = e.value }
        is Protocol.SlotChanged -> { if (e.slot != dev.slot && now() >= loadingUntil) loading(); out.resync() }
        is Protocol.PresetName -> dev.names[e.slot] = e.name
        is Protocol.Globals -> { dev.gain = e.gain; dev.usb = e.usb; dev.bt = e.bt }
        is Protocol.Reply -> if (e.status == 0 && (e.op == 0x36 || e.op == 0x56) && e.body.size >= 30) { val i = Cabs.info(e.body); if (i.present && i.name.isNotEmpty()) (if (e.op == 0x36) dev.ampNames else dev.cabNames)[e.body[0]] = i.name }
        Protocol.Alive -> {}
    } }

    companion object {
        /** Slow to fast, for a knob that sets a motion's speed. */
        val SPEEDS = floatArrayOf(16f, 8f, 4f, 2f, 1f, .75f, .5f, 1 / 3f, .25f)
        private fun bump(f: Float, at: Float): Float { val x = (f - at) * 14.0; return Math.exp(-x * x).toFloat() }
        /** -1..1. mem holds the last cycle number and the two random values around it. */
        fun wave(w: Wave, p: Double, mem: FloatArray, skew: Float = .5f): Float {
            var f = (p - Math.floor(p)).toFloat(); if (skew != .5f) f = if (f < skew) f / (2 * skew) else .5f + (f - skew) / (2 * (1 - skew)); val cycle = Math.floor(p).toFloat()
            if (mem[0] != cycle) { mem[0] = cycle; mem[1] = mem[2]; mem[2] = (Math.random() * 2 - 1).toFloat() }
            return when (w) {
                Wave.SINE -> sin(2 * PI * f).toFloat()
                Wave.TRIANGLE -> if (f < .25f) 4 * f else if (f < .75f) 2 - 4 * f else 4 * f - 4
                Wave.RAMP_UP -> 2 * f - 1
                Wave.RAMP_DOWN -> 1 - 2 * f
                Wave.SQUARE -> if (f < .5f) 1f else -1f
                Wave.PEAK -> { val s = 1 - abs(2 * f - 1); s * s * s * 2 - 1 }
                Wave.BOUNCE -> abs(sin(PI * f * 2)).toFloat().let { b -> (if (f < .5f) b else b * .5f) * 2 - 1 }
                Wave.PULSE2 -> (bump(f, .12f) + .7f * bump(f, .38f)).coerceAtMost(1f) * 2 - 1
                Wave.PATTERN, Wave.ADSR, Wave.FOLLOW, Wave.TILT, Wave.GESTURE -> 0f
                Wave.STEPS -> mem[2]
                Wave.DRIFT -> { val s = f * f * (3 - 2 * f); mem[1] + (mem[2] - mem[1]) * s }
            }
        }
    }
}
