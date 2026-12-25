package com.rigware.controller

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

fun hex(s: String) = s.trim().split(" ").map { it.toInt(16).toByte() }.toByteArray()

class ProtocolTest {
    // Real NanoCore traffic, from livtra-nanocore-editor (MIT).
    private val ble = listOf("f0 7d 4e 43 71 00 02 01 00 63 00 10 44 02 00 20 00 00 00 03 00 30 54 01 03 06 36 73 1d 20 3f 00 00 00 00 6c 51 50 38 3e 29 5c 0f 3d 38 10 1e 05 3e 52 38 1e 3f 00 00 00 03 00 00 00 3f 30 00 00 00 3f 4d 4c 4c 30 3f 01 00 05 1a 19 19 40 3f 00 00 00 3f 1f 05 08 2b 3f 0a 57 63 3f f7",
        "f0 7d 4e 43 71 00 02 01 00 63 00 10 44 62 00 20 00 40 00 4d 4c 60 4c 3f 01 00 02 4d 4c 00 0c 3f 33 33 33 3f 00 4c 00 04 1a 19 19 3e 41 01 4a 21 3f 00 00 00 3f 03 1a 19 19 3f 01 00 02 76 5c 0f 42 3e 4d 4c 4c 00 3e 01 01 05 7b 14 2e 02 3e 6c 51 38 3e 71 3d 0c 4a 3f 4d 4c 4c 3e f7",
        "f0 7d 4e 43 71 00 02 01 00 63 00 11 24 0a 00 20 00 00 00 7b 14 00 2e 3e 00 00 04 00 00 00 00 3f 00 00 00 3f 00 00 00 00 3f 00 00 00 3f 00 08 00 01 02 03 04 05 00 06 07 f7")
    private val usb = "f0 7d 4e 43 71 40 02 01 00 63 00 00 18 00 00 03 2e 54 01 03 06 52 12 03 60 3f 7a 7e 2a 02 3e 6c 51 38 3e 29 5c 05 0f 3d 38 1e 05 3e 52 01 38 1e 3f 01 07 01 00 40 00 00 3f 01 00 05 6e 00 7c 3f 3f 00 00 00 3f 22 1f 05 2b 3f 0a 57 63 06 3f 4d 4c 4c 3f 01 00 06 02 4d 4c 0c 3f 33 33 60 33 3f 00 00 04 1a 19 0c 19 3e 41 4a 21 3f 00 18 00 00 3f 1a 19 19 3f 30 01 00 02 5c 0f 42 3e 07 4d 4c 4c 3e 01 01 05 10 7b 14 2e 3e 6c 51 38 60 3e 71 3d 4a 3f 4d 4c 00 4c 3e 7b 14 2e 3e 00 00 00 04 00 00 00 3f 00 00 00 00 3f 00 00 00 3f 00 00 00 00 3f 08 00 01 00 02 03 04 05 06 07 f7"
    private val ping = "f0 7d 4e 43 71 00 02 02 00 68 00 11 08 00 00 04 00 00 00 02 00 01 08 13 f7"
    private val preset = "f0 7d 4e 43 71 02 02 76 01 41 00 11 44 00 00 40 00 00 00 27 00 00 00 09 01 01 02 07 00 00 02 10 42 61 73 73 46 00 75 7a 7a 00 00 00 00 00 32 22 03 40 03 08 00 00 01 02 03 04 05 06 07 00 10 0f 00 07 00 00 02 06 00 4d 4c 4c 3e 01 21 03 30 72 3e 10 14 01 08 30 04 01 03 00 4d 4c f7"

    @Test fun bluetoothStateArrivesInPieces() {
        val r = Protocol.Reader()
        assertNull(r.read(hex(ble[0]))); assertNull(r.read(hex(ble[1])))
        val s = r.read(hex(ble[2])) as Protocol.State
        assertEquals(Nano.stateOrder, s.blocks.keys.toList()); assertEquals(3, s.blocks["fx1"]!!.type)
        assertEquals(0, s.blocks["eq"]!!.type); assertTrue(s.blocks.values.flatMap { it.values.toList() }.all { it in 0f..1f })
    }
    @Test fun usbState() {
        val s = Protocol.Reader().read(hex(usb)) as Protocol.State
        assertEquals(0x2e, s.slot); assertTrue(s.blocks["fx2"]!!.on); assertEquals(7, s.blocks["fx2"]!!.type)
        assertEquals(.877f, s.blocks["fx1"]!!.values[0], .002f); assertEquals(.333f, s.blocks["fx1"]!!.values[1], .002f)
    }
    @Test fun missingPieceIsDropped() { val r = Protocol.Reader(); r.read(hex(ble[0])); assertNull(r.read(hex(ble[2]))) }
    @Test fun pingAndName() {
        assertTrue(Protocol.Reader().read(hex(ping)) is Protocol.Alive)
        val n = Protocol.Reader().read(hex(preset)) as Protocol.PresetName
        assertEquals("BassFuzz", n.name); assertEquals(39, n.slot)
    }
    @Test fun slotPush() = assertEquals(0x2e, (Protocol.Reader().read(hex("f0 7d 4e 43 72 00 02 60 00 01 00 2e f7")) as Protocol.SlotChanged).slot)
    @Test fun knobPushKeepsHighBits() {
        val f = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putFloat(.7f).array().map { it.toInt() and 0xFF }.toIntArray()
        val m = intArrayOf(0xF0, 0x7D, 0x4E, 0x43, 0x72) + Protocol.pack(intArrayOf(2, 9, 0, 6, 0, 2, 1) + f) + intArrayOf(0xF7)
        val e = Protocol.Reader().read(m.map { it.toByte() }.toByteArray()) as Protocol.ParamChanged
        assertEquals("amp", e.block); assertEquals(1, e.index); assertEquals(.7f, e.value, .0001f)
    }
    @Test fun garbageIsIgnored() {
        val r = Protocol.Reader(); val rnd = java.util.Random(1)
        for (i in 0..5000) { val n = rnd.nextInt(90); val b = ByteArray(n) { rnd.nextInt(128).toByte() }; r.read(byteArrayOf(0xF0.toByte(), 0x7D, 0x4E, 0x43, if (i % 2 == 0) 0x71 else 0x72) + b + byteArrayOf(0xF7.toByte())) }
    }
    @Test fun requestsAreValidSysex() { for (i in 0..300) for (m in listOf(Protocol.ping(), Protocol.readState(), Protocol.readPreset(63))) {
        assertEquals(0xF0.toByte(), m.first()); assertEquals(0xF7.toByte(), m.last()); assertTrue(m.drop(1).dropLast(1).all { it >= 0 }) } }
    @Test fun blePacketsRoundTrip() {
        val msgs = listOf(byteArrayOf(0xB0.toByte(), 20, 127), byteArrayOf(0xC0.toByte(), 5), hex(usb), Protocol.readPreset(3))
        for (len in listOf(20, 21, 22, 23, 244)) { val got = ArrayList<ByteArray>(); val d = BleMidi.Decoder { got.add(it) }
            msgs.forEach { m -> BleMidi.encode(m, len, 123456).forEach { assertTrue(it.size <= len); d.feed(it) } }
            assertEquals(msgs.size, got.size); msgs.zip(got).forEach { (a, b) -> assertArrayEquals(a, b) } }
    }
    @Test fun usbStreamSplitAnywhere() {
        val all = byteArrayOf(0xB0.toByte(), 20, 127, 21, 0) + hex(ping) + byteArrayOf(0xC0.toByte(), 5)
        for (cut in 1 until all.size) { val got = ArrayList<ByteArray>(); val p = StreamParser { got.add(it) }; p.feed(all, 0, cut); p.feed(all, cut, all.size - cut); assertEquals(4, got.size) }
    }
}

class EngineTest {
    private val sent = ArrayList<String>(); private var syncs = 0; private var t = 1000L
    private val e = Engine(object : Engine.Out {
        override fun discrete(m: ByteArray) { sent.add(m.joinToString(" ") { (it.toInt() and 0xFF).toString() }) }
        override fun continuous(key: Int, m: ByteArray) { sent.add("~" + m.joinToString(" ") { (it.toInt() and 0xFF).toString() }) }
        override fun resync() { syncs++ }
        override fun page(cmd: String) {}
        override fun question(key: Int, m: () -> ByteArray) { m(); sent.add("q$key") }
        override fun app(cmd: String) { sent.add(cmd) }
    }) { t }
    private fun c(k: Kind, target: String, f: Control.() -> Unit = {}) = Control(Defaults.newId(), k, 0, 0, 4, 4, target = target).apply(f).also { e.layout.pages[0].controls.add(it) }
    private fun took(): List<String> = sent.toList().also { sent.clear() }

    @Test fun latchTurnsOnThenOff() { val b = c(Kind.BUTTON, "block:fx2"); e.press(b); e.release(b); assertTrue(e.isOn(b)); e.press(b); e.release(b); assertFalse(e.isOn(b)); assertEquals(listOf("176 21 127", "176 21 0"), took()) }
    @Test fun momentaryOnlyWhileHeld() { val b = c(Kind.BUTTON, "block:fx1") { mode = Mode.MOMENTARY }; e.press(b); assertTrue(e.isOn(b)); e.release(b); assertFalse(e.isOn(b)); assertEquals(listOf("176 20 127", "176 20 0"), took()) }
    @Test fun latchFollowsThePedal() { val b = c(Kind.BUTTON, "block:del"); e.apply(Protocol.BlockChanged("del", true)); assertTrue(e.isOn(b)); e.press(b); assertEquals(listOf("176 26 0"), took()) }
    @Test fun rawCcLatch() { val b = c(Kind.BUTTON, "cc:102") { hi = 100; lo = 10 }; e.press(b); e.release(b); e.press(b); e.release(b); assertEquals(listOf("176 102 100", "176 102 10"), took()) }
    @Test fun presetsAndTuner() {
        val n = c(Kind.BUTTON, "next"); e.press(n); e.release(n); val p = c(Kind.BUTTON, "pc:5"); e.press(p); e.release(p); assertTrue(e.isOn(p)); val u = c(Kind.BUTTON, "tuner"); e.press(u); e.release(u)
        assertEquals(listOf("176 82 127", "176 82 0", "192 5", "176 80 127"), took()); assertEquals(2, syncs)
    }
    @Test fun delayMixFindsTheRightCc() {
        val k = c(Kind.KNOB, "p:del.mix")
        e.dev.type["del"] = 1; e.set(k, 1f); e.dev.type["del"] = 0; e.set(k, 1f); e.dev.type["del"] = 7; e.set(k, 1f)
        assertEquals(listOf("~176 76 127", "~176 77 127", "~176 78 127"), took()); e.dev.type["del"] = 2; assertFalse(e.available(k.target)); e.set(k, .5f); assertTrue(took().isEmpty())
    }
    @Test fun modKnobsBlockedByFx2Pitch() { e.dev.type["mod"] = 0; e.dev.type["fx2"] = 0; assertTrue(e.available("p:mod.rate")); e.dev.type["fx2"] = 8; assertFalse(e.available("p:mod.rate")); assertTrue(e.available("p:fx2.pitch")) }
    @Test fun sceneSendsOnlyDifferences() { val s = c(Kind.BUTTON, "scene") { scene = linkedMapOf("fx2" to true, "del" to false, "rev" to true) }; e.dev.on["fx2"] = true; e.dev.on["del"] = true; e.press(s); e.release(s); assertEquals(listOf("176 26 0", "176 27 127"), took()); assertTrue(e.isOn(s)) }
    @Test fun wheelSpringsBack() { val w = c(Kind.WHEEL, "p:fx2.pitch") { lo = 64 }; e.dev.type["fx2"] = 8; e.set(w, 1f); e.settle(w); assertEquals(listOf("~176 68 127", "176 68 64"), took()) }
    @Test fun lfoSweepsAndReturns() {
        val f = c(Kind.FADER, "p:amp.level") { lfo = Lfo(false, Wave.SINE, 1f, 1f) }; e.set(f, .5f); took(); e.setLfo(f, true)
        val v = ArrayList<Int>(); repeat(100) { t += 20; e.tick(); took().forEach { v.add(it.split(" ")[2].toInt()) } }
        assertTrue(v.max() >= 125); assertTrue(v.min() <= 2); e.setLfo(f, false); assertEquals("176 64 64", took().last()); assertEquals(.5f, e.value(f)!!, .001f)
    }
    @Test fun movingAKnobUnderAnLfoMovesItsCentre() { val f = c(Kind.FADER, "p:amp.level") { lfo = Lfo(false, Wave.SINE, 1f, .1f) }; e.set(f, .5f); e.setLfo(f, true); e.set(f, .8f); e.setLfo(f, false); assertEquals(.8f, e.value(f)!!, .001f) }
    @Test fun glideArrivesExactly() { val b = c(Kind.BUTTON, "p:rev.mix") { mode = Mode.MOMENTARY; hi = 110; lo = 20; glideMs = 500 }; e.dev.type["rev"] = 0; e.write("p:rev.mix", 20 / 127f, false); took(); e.press(b); repeat(40) { t += 25; e.tick() }; val s = took(); assertTrue(s.size > 5); assertEquals("176 89 110", s.last()) }
    private fun state(slot: Int, level: Float) = Protocol.State(slot, mapOf("amp" to Protocol.BlockState(true, 0, floatArrayOf(.5f, .5f, .5f, .5f, level))))
    @Test fun boostReturnsToWhereItWas() { val b = c(Kind.BUTTON, "p:amp.level") { mode = Mode.MOMENTARY; hi = 110; lo = -1 }; e.apply(state(1, 63 / 127f)); e.press(b); e.release(b); assertEquals(listOf("176 64 110", "176 64 63"), took()) }
    @Test fun quickSecondSwellStillReturnsHome() { val b = c(Kind.BUTTON, "p:amp.level") { mode = Mode.MOMENTARY; hi = 110; lo = -1; glideMs = 500 }; e.apply(state(1, 63 / 127f))
        e.press(b); repeat(9) { t += 25; e.tick() }; e.release(b); repeat(5) { t += 25; e.tick() }; e.press(b); repeat(9) { t += 25; e.tick() }; e.release(b); repeat(40) { t += 25; e.tick() }; assertEquals("176 64 63", took().last()) }
    @Test fun motionPicksUpTheNewPreset() {
        val f = c(Kind.FADER, "p:amp.level") { lfo = Lfo(false, Wave.SINE, 1f, .1f) }; e.apply(state(1, .2f)); e.setLfo(f, true); t += 25; e.tick(); took()
        e.preset(2); took(); t += 25; e.tick(); assertTrue(took().isEmpty()); e.apply(state(2, .8f)); t += 25; e.tick(); e.setLfo(f, false); assertEquals(.8f, e.value(f)!!, .001f)
    }
    @Test fun offlineNothingPretendsToWork() {
        val b = c(Kind.BUTTON, "block:del"); val k = c(Kind.KNOB, "p:amp.gain"); val r = c(Kind.BUTTON, "cc:102"); e.setOnline(false)
        for (x in listOf(b, r)) { e.press(x); assertFalse(e.isOn(x)); e.release(x); assertFalse(e.isOn(x)) }
        e.set(k, .5f); assertNull(e.value(k)); assertTrue(took().isEmpty()); e.setOnline(true); e.press(b); assertEquals(listOf("176 26 127"), took())
    }
    @Test fun tapTempo() { val b = c(Kind.BUTTON, "tap"); repeat(4) { e.press(b); e.release(b); t += 500 }; assertEquals(120f, e.bpm, .5f) }
    @Test fun nothingSticksWhenAppLosesFocus() { val b = c(Kind.BUTTON, "cc:102") { mode = Mode.MOMENTARY }; e.press(b); e.releaseAll(); assertEquals("176 102 0", took().last()); e.release(b); assertTrue(took().isEmpty()) }
    @Test fun wavesStayInRange() { val m = floatArrayOf(-1f, 0f, 0f); for (w in Wave.entries) for (i in 0..2000) assertTrue(Engine.wave(w, i * .013, m) in -1.0001f..1.0001f) }

    @Test fun layoutsSurviveSaving() {
        val a = Defaults.nanocore(); val s = a.json().toString(); assertEquals(s, Layout.from(JSONObject(s)).json().toString())
        assertThrows(IllegalArgumentException::class.java) { Layout.from(JSONObject("{}")) }
        assertEquals(a.all().size, a.all().map { it.id }.toSet().size)
    }
    @Test fun defaultLayoutFitsAndNothingOverlaps() { for (p in Defaults.nanocore().pages + Defaults.board().pages) for (a in p.controls) {
        assertTrue(a.x >= 0 && a.y >= 0 && a.x + a.w <= COLS && a.y + a.h <= ROWS)
        for (b in p.controls) if (a !== b) assertFalse("${p.name}: ${a.label}/${b.label}", a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h) } }
    @Test fun ccNumbersMatchLivtraGuide() {
        assertEquals(listOf(20, 21, 23, 24, 25, 26, 27, 28), Nano.blocks.map { it.onCc }); assertEquals(listOf(40, 41, 43, 44, 45, 46, 47, 48), Nano.blocks.map { it.typeCc })
        fun cc(r: String, k: String, ty: Int) = Nano.find(r, mapOf(k to ty))!!.param.cc
        assertEquals(60, cc("amp.gain", "amp", 0)); assertEquals(89, cc("rev.mix", "rev", 4)); assertEquals(76, cc("del.bit_depth", "del", 5)); assertEquals(33, cc("eq.8_khz", "eq", 2))
    }

    // ---- version 2
    @Test fun oldLayoutsKeepTheirShape() {
        val o = JSONObject("""{"format":"rigware-controller","version":1,"name":"Old","pages":[{"name":"P","controls":[{"id":"a","kind":"KNOB","x":20,"y":7,"w":4,"h":5,"target":"p:del.mix","lfo":{"on":false,"wave":"SQUARE","hz":4,"depth":0.6,"beats":0.5}}]}]}""")
        val c = Layout.from(o).all().single(); assertEquals(listOf(40, 14, 8, 10), listOf(c.x, c.y, c.w, c.h)); assertEquals(Wave.SQUARE, c.lfo.wave); assertEquals(.5f, c.lfo.beats, 0f)
        val again = Layout.from(JSONObject(Layout.from(o).json().toString())).all().single(); assertEquals(listOf(40, 14, 8, 10), listOf(again.x, again.y, again.w, again.h))
    }
    @Test fun everythingNewSurvivesSaving() { val l = Defaults.board(); l.grid = 2; l.snap = 4; val c = l.all().first { it.kind == Kind.MOTION }; c.rot = 3; c.look = 2; c.lfo.steps = floatArrayOf(.1f, .9f); c.lfo.once = true; c.lfo.depth2 = -.5f; c.snap["p:del.mix"] = .25f
        val s = l.json().toString(); assertEquals(s, Layout.from(JSONObject(s)).json().toString()) }
    private fun run(ms: Int) { repeat(ms / 25) { t += 25; e.tick() } }
    @Test fun everyMotionShapeStaysPutAndGoesHome() { for (w in Wave.entries) for (sw in Swing.entries) { val m = c(Kind.MOTION, "p:amp.level") { lfo = Lfo(false, w, 2f, 1f, swing = sw, skew = .2f, smooth = .1f, fadeMs = 200, release = 100) }
        e.level = .9f; e.tilt = .9f; e.apply(state(1, .5f)); e.setLfo(m, true); run(1500); assertTrue("$w", e.read("p:amp.level")!! in 0f..1f); if (w != Wave.STEPS && w != Wave.DRIFT) assertTrue("$w $sw never moved", took().size > 1)
        e.setLfo(m, false); run(300); assertFalse(m.lfo.on); assertEquals("$w", .5f, e.read("p:amp.level")!!, .001f); took() } }
    @Test fun motionSwitchesAnEffectOnlyWhenItChanges() { val m = c(Kind.MOTION, "block:amp") { lfo = Lfo(false, Wave.SQUARE, 1f, .3f) }; e.apply(state(1, .5f)); val before = e.dev.on["amp"]!!; took(); e.setLfo(m, true); run(2000); val n = took().size; assertTrue("$n", n in 3..5); e.setLfo(m, false); assertEquals(before, e.dev.on["amp"]) }
    @Test fun recordedMoveGoesWhereTheFingerWent() { val m = c(Kind.MOTION, "p:amp.level") { lfo = Lfo(false, Wave.GESTURE, 1f, 1f).also { it.steps = floatArrayOf(.1f, .9f, .1f) } }; e.apply(state(1, .5f)); took(); e.setLfo(m, true); run(1000); val v = took().map { it.split(" ")[2].toInt() }; assertTrue("$v", v.max() in 108..116 && v.min() in 12..20); e.setLfo(m, false); assertEquals(.5f, e.read("p:amp.level")!!, .01f) }
    @Test fun pickedNoteStartsTheEnvelope() { val m = c(Kind.MOTION, "p:amp.level") { lfo = Lfo(false, Wave.ADSR, 1f, .4f, attack = 100, decay = 100, sustain = .5f, release = 200, onNote = true) }; e.apply(state(1, .5f)); e.setLfo(m, true); run(500); assertEquals(.5f, e.read("p:amp.level")!!, .02f)
        e.level = .8f; var top = 0f; repeat(10) { run(25); top = maxOf(top, e.read("p:amp.level")!!) }; assertTrue("$top", top > .8f); run(600); assertEquals(.5f, e.read("p:amp.level")!!, .02f); assertTrue(e.needsLevel()) }
    @Test fun tiltMotionFollowsThePhone() { val m = c(Kind.MOTION, "p:amp.level") { lfo = Lfo(false, Wave.TILT, 1f, .4f) }; e.apply(state(1, .5f)); assertFalse(e.needsTilt()); e.setLfo(m, true); assertTrue(e.needsTilt()); e.tilt = 1f; run(100); assertEquals(.9f, e.read("p:amp.level")!!, .02f); e.tilt = 0f; run(100); assertEquals(.5f, e.read("p:amp.level")!!, .02f) }
    @Test fun oneMotionChangesTheSpeedOfAnother() { val m = c(Kind.MOTION, "p:amp.level") { lfo = Lfo(false, Wave.SINE, 1f, .1f) }; val k = c(Kind.MOTION, "rate:${m.id}") { lfo = Lfo(false, Wave.SINE, 2f, .5f) }; e.apply(state(1, .5f)); e.setLfo(m, true); e.setLfo(k, true); val seen = HashSet<Float>(); repeat(20) { run(25); seen.add(m.lfo.hz) }; assertTrue(seen.size > 8); e.setLfo(k, false); assertEquals(1f, m.lfo.hz, .02f) }
    @Test fun buttonCanStartAMotion() { val b = c(Kind.BUTTON, "p:amp.level") { look = 1; mode = Mode.MOMENTARY; lfo = Lfo(false, Wave.SINE, 1f, .5f) }; e.apply(state(1, .5f)); e.press(b); assertTrue(e.isOn(b)); run(300); assertTrue(e.read("p:amp.level")!! > .6f); e.release(b); assertFalse(e.isOn(b)); assertEquals(.5f, e.read("p:amp.level")!!, .01f) }
    @Test fun offPageMotionsAreSavedAndRun() { val m = Control("m1", Kind.MOTION, 0, 0, 12, 8, "x", 0, "p:amp.level").also { it.lfo.onNote = true; it.lfo.wave = Wave.GESTURE; it.lfo.steps = FloatArray(64) { i -> i / 63f } }; val l = Layout("a", mutableListOf(Page("p")), mods = mutableListOf(m)); val q = Layout.from(JSONObject(l.json().toString())).mods.single(); assertEquals(64, q.lfo.steps.size); assertTrue(q.lfo.onNote); assertEquals("p:amp.level", q.target) }
    @Test fun oneMotionMovesTwoTargetsOppositeWays() { val m = c(Kind.MOTION, "p:amp.level") { targetY = "p:amp.gain"; lfo = Lfo(false, Wave.RAMP_UP, 1f, .5f, depth2 = -.5f) }; e.apply(state(1, .5f)); e.setLfo(m, true); run(850)
        val a = e.read("p:amp.level")!!; val b = e.read("p:amp.gain")!!; assertTrue(a > .6f); assertEquals(1f, a + b, .01f); e.setLfo(m, false); assertEquals(.5f, e.read("p:amp.gain")!!, .001f) }
    @Test fun twoMotionsShareAKnobAndItStillGoesHome() { val a = c(Kind.MOTION, "p:amp.level") { lfo = Lfo(false, Wave.SINE, 1f, .3f) }; val b = c(Kind.MOTION, "p:amp.level") { lfo = Lfo(false, Wave.SQUARE, 3f, .3f) }; e.apply(state(1, .4f))
        e.setLfo(a, true); e.setLfo(b, true); run(500); e.setLfo(a, false); run(300); e.setLfo(b, false); assertEquals(.4f, e.read("p:amp.level")!!, .001f) }
    @Test fun envelopeRisesHoldsAndFalls() { val m = c(Kind.MOTION, "p:amp.level") { mode = Mode.MOMENTARY; lfo = Lfo(false, Wave.ADSR, depth = .5f, attack = 200, decay = 200, sustain = .5f, release = 400) }; e.apply(state(1, .2f))
        e.press(m); run(200); assertEquals(.7f, e.read("p:amp.level")!!, .03f); run(600); assertEquals(.45f, e.read("p:amp.level")!!, .02f); e.release(m); assertTrue(m.lfo.on); run(150); assertTrue(e.read("p:amp.level")!! in .21f.. .44f); run(400); assertFalse(m.lfo.on); assertEquals(.2f, e.read("p:amp.level")!!, .001f) }
    @Test fun oneShotStopsByItself() { val m = c(Kind.MOTION, "p:amp.level") { lfo = Lfo(false, Wave.SINE, 2f, .5f, once = true) }; e.apply(state(1, .5f)); e.press(m); e.release(m); run(400); assertTrue(m.lfo.on); run(200); assertFalse(m.lfo.on); assertEquals(.5f, e.read("p:amp.level")!!, .001f) }
    @Test fun buttonOnAMovingKnobMovesItsCentre() { val m = c(Kind.MOTION, "p:amp.level") { lfo = Lfo(false, Wave.SINE, 1f, .1f) }; val b = c(Kind.BUTTON, "p:amp.level") { hi = 100; lo = 0 }; e.apply(state(1, .5f)); e.setLfo(m, true); run(100); e.press(b); run(50); e.setLfo(m, false); assertEquals(100 / 127f, e.read("p:amp.level")!!, .001f) }
    @Test fun savedSoundComesBack() {
        val s = c(Kind.BUTTON, "scene"); e.apply(state(1, .5f)); e.dev.type["del"] = 0; e.dev.on["del"] = true; e.dev.params["del"] = floatArrayOf(.2f, .3f, .4f, .5f); assertTrue(e.capture(s)); assertTrue(e.isOn(s))
        e.dev.type["del"] = 1; e.dev.params["del"] = floatArrayOf(0f, 0f, 0f); e.dev.on["del"] = false; assertFalse(e.isOn(s)); took(); e.press(s); e.release(s); assertEquals(listOf("176 46 0", "176 26 127"), took())
        run(400); val got = took(); assertTrue(got.contains("176 77 64")); assertTrue(got.contains("176 74 25")); assertTrue(e.isOn(s))
    }
    @Test fun ampModelsAndLevelsGoBySysex() { e.apply(Protocol.Globals(0, 100, 100)); e.selectType("cab", 4); assertEquals(4, e.dev.model["cab"]); assertEquals("FdTR212", e.typeName("cab")); e.stepType("cab", -5); assertEquals(29, e.dev.model["cab"]); val g = c(Kind.FADER, "g:in"); e.set(g, .25f); assertEquals(-10, e.dev.gain); assertEquals(listOf("q107", "q107", "q4"), took()) }
    @Test fun modelMessageIsWhatThePedalAccepts() { val m = Protocol.setModel(6, 15).map { it.toInt() and 0xFF }; assertEquals(listOf(0xF0, 0x7D, 0x4E, 0x43, 0x70, 0, 2, m[7], 0, 0x6D, 0, 2, 0, 0, 6, 15, 0xF7), m) }
    @Test fun chosenAmpStaysUntilThePresetChanges() { e.apply(state(1, .5f)); assertEquals(0, e.dev.model["amp"]); e.selectType("amp", 7); e.apply(state(1, .5f)); assertEquals(7, e.dev.model["amp"]); e.apply(state(2, .5f)); assertEquals(0, e.dev.model["amp"])
        e.selectType("amp", 9); e.preset(2); e.apply(state(2, .5f)); assertEquals(0, e.dev.model["amp"]) }
    @Test fun knobsShowRealValues() { fun s(r: String, ty: Map<String, Int>, v: Float) = Nano.range(Nano.find(r, ty)!!, ty).text(v)
        assertEquals("1.50 s", s("del.time", mapOf("del" to 1), .5f)); assertEquals("+5 dB", s("amp.bass", mapOf(), .75f)); assertEquals("0 dB", s("eq.low", mapOf("eq" to 0), .5f)); assertEquals("55 s", s("rev.decay", mapOf("rev" to 5), .5454f)); assertEquals("20.0 kHz", s("cab.high_cut", mapOf(), 1f)); assertEquals("80", s("fx2.level", mapOf("fx2" to 3), .8f)) }
    @Test fun signedGainFitsTheWire() { for (v in -20..20) { val m = Protocol.setGlobal(4, v); assertTrue(m.drop(1).dropLast(1).all { it >= 0 }); val d = Protocol.unpack(m.copyOfRange(5, m.size - 1).map { it.toInt() }.toIntArray()); assertEquals(v, d.last().toByte().toInt()) } }

    // ---- cabs
    private fun wav(bits: Int, float: Boolean, ch: Int, rate: Int, n: Int, f: (Int) -> Double): ByteArray { val by = bits / 8; val b = java.nio.ByteBuffer.allocate(44 + n * ch * by).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + n * ch * by).put("WAVEfmt ".toByteArray()).putInt(16).putShort(if (float) 3 else 1).putShort(ch.toShort()).putInt(rate).putInt(rate * ch * by).putShort((ch * by).toShort()).putShort(bits.toShort()).put("data".toByteArray()).putInt(n * ch * by)
        for (i in 0 until n) for (k in 0 until ch) { val v = f(i); when { float && bits == 32 -> b.putFloat(v.toFloat()); float -> b.putDouble(v); bits == 8 -> b.put((v * 127 + 128).toInt().toByte()); bits == 16 -> b.putShort((v * 32767).toInt().toShort()); bits == 24 -> { val x = (v * 8388607).toInt(); b.put(x.toByte()).put((x shr 8).toByte()).put((x shr 16).toByte()) }; else -> b.putInt((v * 2147483647).toInt()) } }; return b.array() }
    private fun floats(b: ByteArray) = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).asFloatBuffer().let { f -> FloatArray(f.remaining()) { f.get(it) } }
    @Test fun everyWavKindBecomesACab() { for ((bits, fl) in listOf(8 to false, 16 to false, 24 to false, 32 to false, 32 to true, 64 to true)) for (ch in 1..2) { val o = floats(WavIr.convert(wav(bits, fl, ch, 48000, 500) { if (it == 0) -.5 else .25 * Math.exp(-it / 50.0) })); assertEquals(500, o.size); assertEquals(-1f, o[0], .02f); assertEquals(.49f, o[1], .03f) } }
    @Test fun longOrOtherRateWavIsFitted() { assertEquals(1024 * 4, WavIr.convert(wav(16, false, 1, 44100, 9000) { Math.exp(-it / 300.0) }).size); assertEquals(480 * 4, WavIr.convert(wav(24, false, 1, 96000, 960) { Math.exp(-it / 30.0) }).size) }
    @Test fun badWavsAreRefused() { for (b in listOf(ByteArray(0), ByteArray(100), "RIFF....WAVE".toByteArray() + ByteArray(60), wav(16, false, 1, 48000, 100) { 0.0 }, wav(16, false, 1, 48000, 4) { 1.0 })) assertThrows(WavIr.Bad::class.java) { WavIr.convert(b) }
        val good = wav(16, false, 2, 44100, 300) { Math.exp(-it / 30.0) }; val r = java.util.Random(3); repeat(3000) { val x = good.copyOf(r.nextInt(good.size) + 1); repeat(6) { x[r.nextInt(x.size)] = r.nextInt(256).toByte() }; try { WavIr.convert(x) } catch (_: WavIr.Bad) {} } }

    /** Behaves like the pedal's 30 cab slots, including a lost answer now and then. */
    private class FakePedal(val lose: Int = 0) { val slots = Array(30) { ByteArray(400 + it) { i -> (i * 7).toByte() } }; val names = Array(30) { "Cab$it" }; var buf = ByteArray(0); var n = 0; var corrupt = false
        fun u(p: IntArray, at: Int) = (0..3).sumOf { p[at + it].toLong() shl (8 * it) }
        fun le(v: Long) = IntArray(4) { ((v shr (8 * it)) and 0xFF).toInt() }
        fun crc(b: ByteArray) = java.util.zip.CRC32().apply { update(b) }.value
        fun handle(op: Int, p: IntArray, done: (Protocol.Reply?) -> Unit) { n++; if (lose > 0 && n % lose == 0) { if (op != 0x52) return done(null) }
            var st = 0; val body = when (op) { 0x50 -> IntArray(12) + le(4096)
                0x51 -> { buf = ByteArray((u(p, 0) and 0xFFFFFF).toInt()); IntArray(0) }
                0x52 -> { val at = (u(p, 0) and 0xFFFFFF).toInt(); for (i in 4 until p.size) buf[at + i - 4] = p[i].toByte(); IntArray(0) }
                0x53 -> { if (crc(buf) != u(p, 4)) st = 5 else { slots[p[3]] = buf.copyOf().also { if (corrupt) it[3] = 99 } }; IntArray(0) }
                0x55 -> { names[p[0]] = String(CharArray(p.size - 1) { p[it + 1].toChar() }); IntArray(0) }
                0x56 -> intArrayOf(p[0], 1, 0) + le(slots[p[0]].size.toLong()) + le(crc(slots[p[0]])) + intArrayOf(0x1a, 0x1a, 0) + IntArray(16) { names[p[0]].getOrElse(it) { '\u0000' }.code }
                0x59 -> { val at = p[1] or (p[2] shl 8); val s = slots[p[0]]; val k = minOf(p[3], s.size - at); intArrayOf(p[0], p[1], p[2], s.size and 0xFF, s.size shr 8) + IntArray(k) { s[at + it].toInt() and 0xFF } }
                else -> IntArray(0) }
            done(Protocol.Reply(op, st, body)) } }
    private fun tmp() = java.nio.file.Files.createTempDirectory("cabs").toFile()
    @Test fun cabGoesInAndTheOldOneComesBack() { for (lose in listOf(0, 7)) { val p = FakePedal(lose); val cabs = Cabs(p::handle, tmp()); val old = p.slots[5].copyOf(); val new = WavIr.convert(wav(16, false, 1, 48000, 900) { Math.exp(-it / 90.0) })
        cabs.load(5, "My Très long cab name", new, true) { _, _ -> }; assertArrayEquals(new, p.slots[5]); assertEquals("My Tr?s long cab", p.names[5]); assertEquals("Cab5", cabs.original(5)!!.first)
        cabs.load(5, "Second", new.copyOf(800), true) { _, _ -> }; cabs.restore(5) { _, _ -> }; assertArrayEquals(old, p.slots[5]); assertEquals("Cab5", p.names[5]); assertNull(cabs.original(5)) } }
    @Test fun damagedCabIsReported() { val p = FakePedal(); p.corrupt = true; assertThrows(Cabs.Failed::class.java) { Cabs(p::handle, tmp()).load(2, "x", ByteArray(400) { 1 }, true) { _, _ -> } } }

    @Test fun loudnessScale() { assertEquals(0f, Ear.scale(ShortArray(100), 100), 0f); assertEquals(1f, Ear.scale(ShortArray(100) { 32767 }, 100), .01f); assertEquals(.5f, Ear.scale(ShortArray(100) { 1036 }, 100), .02f) }
    @Test fun clicksAreCleanAndShort() { for (k in 0..2) for (f in listOf(true, false)) { val v = (0 until Metronome.RATE / 20).map { Metronome.click(it, f, k) }; assertTrue(v.all { it in -1f..1f }); assertTrue(v.maxOf { kotlin.math.abs(it) } > .3f); assertTrue(kotlin.math.abs(v.first()) < .05f); assertTrue(kotlin.math.abs(v.last()) < .12f) } }
}
