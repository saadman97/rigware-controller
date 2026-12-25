package com.rigware.controller

/** What the NanoCore understands. CC numbers: Livtra MIDI Control User Guide, plus firmware 1.12/1.2 changes. */
object Nano {
    /** cc = -1: the pedal has this parameter but gives it no CC. List position = position in the pedal's state reply. */
    class Param(val id: String, val name: String, val cc: Int)
    class FxType(val id: Int, val name: String, val params: List<Param>)
    class Block(val key: String, val name: String, val wire: Int, val onCc: Int, val typeCc: Int, val types: List<FxType>)
    class Hit(val block: Block, val index: Int, val param: Param)

    private fun t(id: Int, name: String, spec: String) = FxType(id, name, spec.split(",").filter { it.isNotBlank() }.map {
        val (n, cc) = it.trim().split(":"); Param(n.lowercase().replace(" ", "_"), n, cc.toInt())
    })
    private const val DRIVE = "Gain:57,Tone:58,Level:59"
    private const val AMP = "Gain:60,Bass:61,Mid:62,Treble:63,Level:64"
    private const val CAB = "Low Cut:65,High Cut:66,Level:67"

    val blocks = listOf(
        Block("fx1", "FX1", 0, 20, 40, listOf(
            t(0, "Gate", "Threshold:50,Release:-1"), t(1, "Auto Gate", "Sensitivity:-1,Release:-1"),
            t(2, "Gate + Comp", "Gate Threshold:50,Threshold:51,Ratio:52,Knee:53,Attack:54,Release:55,Makeup:56"),
            t(3, "Compressor", "Threshold:51,Ratio:52,Knee:53,Attack:54,Release:55,Makeup:56"),
            t(4, "Env Wah", ""), t(5, "Wah", ""), t(6, "Motion Wah", ""), t(7, "Peak Comp", ""), t(8, "Parallel Comp", ""),
            t(9, "Classic Wah", "Position:51"), t(10, "Retro Wah", "Position:51"), t(11, "Bass Wah", ""))),
        Block("fx2", "FX2", 1, 21, 41, listOf(
            t(0, "Scream", DRIVE), t(1, "Klone", DRIVE), t(2, "OCD", DRIVE), t(3, "DS2", DRIVE), t(4, "Pi Fuzz", DRIVE),
            t(5, "Range", DRIVE), t(6, "XAC", DRIVE), t(7, "Fiman", DRIVE),
            t(8, "Pitch", "Pitch:68,Fine:69,Mix:70"), t(9, "Envelope Wah", "Freq:68,Env:69,Q:70,Mix:71"),
            t(10, "Wah", "Freq:68,Sweep:69,Rate:70,Shape:71,Mix:72"), t(11, "Motion Wah", "Rate:68,Voice:69"),
            t(12, "Gate", "Threshold:68,Release:69"), t(13, "Auto Gate", "Sensitivity:68,Release:69"),
            t(14, "Gate + Comp", "Gate Threshold:68,Threshold:69,Ratio:70,Knee:71,Attack:72,Release:73"),
            t(15, "Compressor", "Threshold:68,Ratio:69,Knee:70,Attack:71,Release:72,Makeup:73"),
            t(16, "Peak Comp", "Threshold:68,Ratio:69,Attack:70,Release:71,Makeup:72"),
            t(17, "Parallel Comp", "Threshold:68,Attack:69,Release:70,Mix:71,Level:72"),
            t(18, "Classic Wah", "Position:68,Low Freq:69,High Freq:70,Mix:71,Level:72"),
            t(19, "Retro Wah", "Position:68,Low Freq:69,High Freq:70,Mix:71,Level:72"),
            t(20, "Bass Wah", "Position:68,Q Trim:69,Volume Trim:70,Mix:71,Level:72"))),
        Block("amp", "AMP", 2, 23, 43, listOf(t(0, "Amp", AMP))),
        Block("cab", "CAB", 3, 24, 44, listOf(t(0, "Cab", CAB))),
        Block("mod", "MOD", 5, 25, 45, listOf(
            t(0, "Chorus", "Rate:68,Depth:69"), t(1, "Phaser", "Rate:68,Feedback:69,Mix:70"),
            t(2, "Flanger", "Rate:68,Feedback:69,Mix:70"), t(3, "Tremolo", "Rate:68,Depth:69,Wave:70,Smooth:71,Mix:72"),
            t(4, "Vibrato", "Rate:68,Depth:69,Wave:70,Mix:71"),
            t(10, "Velvet Vibrato", "Rate:68,Wave:69,Voice:70,Depth:71,Mix:72"),
            t(11, "Chorus II", "Rate:68,Amount:69,Feedback:70,Mix:71"),
            t(12, "Phaser II", "Depth:-1,Rate:-1,Feedback:-1,Mix:-1"),
            t(17, "Jet Flanger", "Rate:68,Depth:69,Feedback:-1,Phase:-1,Mix:-1"))),
        Block("del", "DELAY", 4, 26, 46, listOf(
            t(0, "BBD", "Time:74,Feedback:75,Age:76,Mix:77"), t(1, "Digital", "Time:74,Feedback:75,Mix:76"),
            t(2, "Duck", "Time:74,Feedback:75,Sensitivity:76,Depth:77,Attack:78,Release:79,Filter:-1,Mix:-1"),
            t(3, "Ice", "Time:74,Feedback:75,Interval:76,Mix:77"), t(4, "Reverse", "Time:74,Feedback:75,Mix:76"),
            t(5, "LoFi", "Time:74,Feedback:75,Bit Depth:76,LoFi Mix:77,Mix:78"),
            t(6, "Smear", "Time:74,Feedback:75,Smear:76,Filter:77,Mix:78"),
            t(7, "Mod Delay", "Time:74,Feedback:75,Mod Depth:76,Mod Rate:77,Mix:78"))),
        Block("rev", "REVERB", 6, 27, 47, listOf(
            t(0, "Room", "Decay:85,Pre Delay:86,Tone:87,Mod:88,Mix:89"), t(1, "Plate", "Decay:85,Pre Delay:86,Tone:87,Mod:88,Mix:89"),
            t(2, "Hall", "Decay:85,Pre Delay:86,Tone:87,LF Damp:88,Mix:89"), t(3, "Concert", "Decay:85,Pre Delay:86,HF Damp:87,Mod:88,Mix:89"),
            t(4, "Shimmer", "Decay:85,Pre Delay:86,Tone:87,Pitch:88,Mix:89"), t(5, "Cloud", "Decay:85,Tone:86,Mod Depth:87,Mod Rate:88,Mix:89"),
            t(6, "Spring", "Decay:85,Pre Delay:86,Crossover:87,Tone:88,Mix:89"))),
        Block("eq", "EQ", 7, 28, 48, listOf(
            t(0, "3-band", "Low:91,Mid:92,High:93"),
            t(1, "6-band", "120 Hz:91,250 Hz:92,500 Hz:93,1 kHz:94,2 kHz:95,4 kHz:96"),
            t(2, "8-band", "60 Hz:91,120 Hz:92,250 Hz:93,500 Hz:94,1 kHz:95,2 kHz:96,4 kHz:97,8 kHz:33"))),
    )
    /** Factory names of the 30 amp and 30 cab slots. A slot you load yourself has its own name, read from the pedal. */
    val ampNames = listOf("BogXTC1", "BogXTC2", "ENGP1", "ENGP2", "Fd59Bm", "Fd65Dk", "Hiw103", "MarDSL1", "MarDSL2", "Mar8001", "Mar8002", "MesR1", "MesR2", "MesR3", "OgG120", "Pey51501", "Pey51502", "Pey6505", "RanT21", "RanT22", "RoJC120", "SLO1001", "SLO1002", "SLO1003", "VXAC30", "ApSVTVR", "ApSVTCL", "Adn900", "Hiw320", "MarSup")
    val cabNames = listOf("Bog412A", "Bog412B", "Eng412A", "Eng412B", "FdTR212", "Fd59BM410", "Hiw412", "Mar412A", "Mar412B", "Mar96412A", "Mar96412B", "Mes412A", "Mes412B", "Mes412C", "Og412", "Pey412A", "Pey412B", "PeyVk412", "Ran112A", "Ran112B", "Ran112C", "SLO412A", "SLO412B", "SLO412C", "AC30212", "AP810", "Ap410", "Adn410", "HiwB410", "Mar412")
    /** Real-world range of a knob: block:type:cc=min,max,unit,decimals,e for a frequency-style curve. From the MIT livtra-nanocore-editor. */
    class Range(val min: Float, val max: Float, val unit: String, val decimals: Int, val exp: Boolean) {
        val bipolar get() = min < 0 && max > 0 && max == -min
        fun at(v: Float) = if (exp) min * Math.pow((max / min).toDouble(), v.toDouble()).toFloat() else min + (max - min) * v
        fun text(v: Float): String { val x = at(v)
            fun f(n: Int, y: Float) = "%.${n}f".format(java.util.Locale.US, y).let { if (it.toFloat() == 0f) it.removePrefix("-") else it }
            return when { unit == "Hz" && max > 1000 -> if (x >= 1000) f(1, x / 1000) + " kHz" else f(0, x) + " Hz"; unit == "ms" && x >= 1000 -> f(2, x / 1000) + " s"; unit == ":1" -> f(1, x) + ":1"
                else -> f(decimals, x).let { if (bipolar && it.toFloat() > 0) "+$it" else it } + if (unit.isEmpty()) "" else " $unit" } }
    }
    private val ranges: Map<String, Range> = ("fx2:0:57=0,1,,2,;fx2:0:58=0,100,,0,;fx2:0:59=0,100,,0,;fx1:0:50=-100,0,dB,0,;fx1:2:50=-100,0,dB,0,;fx1:2:51=-60,0,dB,0,;fx1:2:52=1,20,:1,1,;fx1:2:53=0,24,dB,0,;" +
        "fx1:2:54=0,200,ms,0,;fx1:2:55=0,1000,ms,0,;fx1:2:56=-24,24,dB,0,;fx1:3:51=-60,0,dB,0,;fx1:3:52=1,20,:1,1,;fx1:3:53=0,24,dB,0,;fx1:3:54=0,200,ms,0,;fx1:3:55=0,1000,ms,0,;" +
        "fx1:3:56=-24,24,dB,0,;fx2:8:68=-24,24,st,0,;fx2:8:69=-1,1,,2,;fx2:8:70=0,100,,0,;fx2:9:68=10,20000,Hz,0,e;fx2:9:69=0,20000,Hz,0,;fx2:9:70=0.1,20,,1,;fx2:9:71=0,100,,0,;" +
        "fx2:10:68=163,3500,Hz,0,e;fx2:10:69=0,100,,0,;fx2:10:70=0,8,Hz,2,;fx2:10:71=0,100,,0,;fx2:10:72=0,100,,0,;fx2:11:68=0,15,Hz,1,;fx2:11:69=0,100,,0,;fx2:12:68=-100,0,dB,0,;" +
        "fx2:12:69=5,100,ms,1,;fx2:13:68=-6,60,dB,1,;fx2:13:69=20,300,ms,1,;fx2:14:68=-100,0,dB,0,;fx2:14:69=-60,0,dB,0,;fx2:14:70=1,20,:1,1,;fx2:14:71=0,24,dB,0,;" +
        "fx2:14:72=0,200,ms,0,;fx2:14:73=0,1000,ms,0,;fx2:15:68=-60,0,dB,0,;fx2:15:69=1,20,:1,1,;fx2:15:70=0,24,dB,0,;fx2:15:71=0,200,ms,0,;fx2:15:72=0,1000,ms,0,;" +
        "fx2:15:73=-24,24,dB,0,;fx2:16:68=-60,0,dB,0,;fx2:16:69=1,20,:1,1,;fx2:16:70=0,32,ms,1,;fx2:16:71=0,56,ms,1,;fx2:16:72=-24,24,dB,0,;fx2:17:68=-60,0,dB,0,;" +
        "fx2:17:69=0.01,250,ms,2,;fx2:17:70=10,2500,ms,1,;fx2:17:71=0,200,,0,;fx2:17:72=-24,24,dB,0,;fx2:18:68=0,100,,0,;fx2:18:69=20,500,Hz,0,;fx2:18:70=500,5000,Hz,0,;" +
        "fx2:18:71=0,100,,0,;fx2:18:72=-60,6,dB,0,;fx2:19:68=0,100,,0,;fx2:19:69=20,500,Hz,0,;fx2:19:70=500,5000,Hz,0,;fx2:19:71=0,100,,0,;fx2:19:72=-60,6,dB,0,;" +
        "fx2:20:68=0,100,,0,;fx2:20:69=0,100,,0,;fx2:20:70=0,100,,0,;fx2:20:71=0,100,,0,;fx2:20:72=-60,6,dB,0,;mod:0:68=0.1,3.74,Hz,2,;mod:0:69=0,1,ms,2,;mod:1:68=0.05,5,Hz,2,;" +
        "mod:1:69=-95,95,,0,;mod:1:70=0,100,,0,;mod:2:68=0.05,5,Hz,2,;mod:2:69=-95,95,,0,;mod:2:70=0,100,,0,;mod:3:68=0.01,20,Hz,2,;mod:3:69=0,100,,0,;mod:3:71=0,40,Hz,2,;" +
        "mod:3:72=0,100,,0,;mod:4:68=0.01,20,Hz,2,;mod:4:69=0,20,ms,1,;mod:4:71=0,100,,0,;mod:10:68=0.45,10,Hz,2,e;mod:10:69=0,100,,0,;mod:10:70=0,100,,0,;mod:10:71=0,100,,0,;" +
        "mod:10:72=0,100,,0,;mod:11:68=0,1,,2,;mod:11:69=0,1,,2,;mod:11:70=0,1,,2,;mod:11:71=0,1,,2,;mod:17:68=0.05,5,Hz,2,;mod:17:69=0,100,,0,;del:0:74=1,2000,ms,0,;" +
        "del:0:75=0,95,,0,;del:0:76=0,100,,0,;del:0:77=0,100,,0,;del:1:74=0.1,3000,ms,0,;del:1:75=0,95,,0,;del:1:76=0,100,,0,;del:2:74=0.1,3000,ms,0,;del:2:75=0,95,,0,;" +
        "del:2:76=0,100,,0,;del:2:77=0,100,,0,;del:2:78=0.1,100,ms,1,;del:2:79=10,2000,ms,0,;del:3:74=0.1,3000,ms,0,;del:3:75=0,95,,0,;del:3:76=-12,12,st,0,;del:3:77=0,100,,0,;" +
        "del:4:74=0.1,3000,ms,0,;del:4:75=0,95,,0,;del:4:76=0,100,,0,;del:5:74=2,3000,ms,0,;del:5:75=0,95,,0,;del:5:76=4,16,bit,0,;del:5:77=0,100,,0,;del:5:78=0,100,,0,;" +
        "del:6:74=0.1,3000,ms,0,;del:6:75=0,95,,0,;del:6:76=0,100,,0,;del:6:77=0,100,,0,;del:6:78=0,100,,0,;del:7:74=0.1,3000,ms,0,;del:7:75=0,95,,0,;del:7:76=0,20,ms,0,;" +
        "del:7:77=0.05,5,Hz,2,;del:7:78=0,100,,0,;rev:0:85=0.5,12,s,1,;rev:0:86=0,80,ms,0,;rev:0:87=0,100,,0,;rev:0:88=0,100,,0,;rev:0:89=0,100,,0,;rev:1:85=0.5,12,s,1,;" +
        "rev:1:86=0,80,ms,0,;rev:1:87=0,100,,0,;rev:1:88=0,100,,0,;rev:1:89=0,100,,0,;rev:2:85=0.5,12,s,1,;rev:2:86=0,80,ms,0,;rev:2:87=0,100,,0,;rev:2:88=0,100,,0,;" +
        "rev:2:89=0,100,,0,;rev:3:85=0.5,12,s,1,;rev:3:86=0,80,ms,0,;rev:3:87=0,100,,0,;rev:3:88=0,100,,0,;rev:3:89=0,100,,0,;rev:4:85=0,12,s,1,;rev:4:86=5,120,ms,0,;" +
        "rev:4:87=0,100,,0,;rev:4:88=-24,24,st,0,;rev:4:89=0,100,,0,;rev:5:85=1,100,s,0,;rev:5:86=0,100,,0,;rev:5:87=0,100,,0,;rev:5:88=0.02,0.25,Hz,2,;rev:5:89=0,100,,0,;" +
        "rev:6:85=0,12,s,1,;rev:6:86=5,80,ms,0,;rev:6:87=800,8000,Hz,0,;rev:6:88=0,100,,0,;rev:6:89=0,100,,0,;eq:0:91=-15,15,dB,0,;eq:0:92=-15,15,dB,0,;eq:0:93=-15,15,dB,0,;" +
        "amp:0:60=0,1,,2,;amp:0:61=-10,10,dB,0,;amp:0:62=-10,10,dB,0,;amp:0:63=-10,10,dB,0,;amp:0:64=0,100,,0,;cab:0:65=20,500,Hz,0,e;cab:0:66=2000,20000,Hz,0,e;cab:0:67=0,100,,0,;").split(";").filter { it.isNotEmpty() }.associate { r ->
        val (k, v) = r.split("="); val p = v.split(","); k to Range(p[0].toFloat(), p[1].toFloat(), p[2], p[3].toInt(), p[4] == "e") }
    private val band = Range(-15f, 15f, "dB", 0, false); private val pct = Range(0f, 100f, "", 0, false)
    fun range(h: Hit, types: Map<String, Int>): Range = if (h.block.key == "eq") band else {
        val id = if (h.block.types.size == 1) 0 else (types[h.block.key] ?: 0).let { if (h.block.key == "fx2" && it < 8) 0 else it }; ranges["${h.block.key}:$id:${h.param.cc}"] ?: pct }
    fun shortName(key: String) = when (key) { "del" -> "DELAY"; "rev" -> "REVERB"; else -> key.uppercase() }
    /** Order of blocks inside the pedal's live-state reply. */
    val stateOrder = listOf("fx1", "fx2", "amp", "cab", "del", "mod", "rev", "eq")
    private val byKey = blocks.associateBy { it.key }
    fun block(key: String) = byKey[key]
    fun byWire(w: Int) = blocks.firstOrNull { it.wire == w }
    fun byOnCc(cc: Int) = blocks.firstOrNull { it.onCc == cc }

    /** Type in use. AMP and CAB have one parameter set whatever the model. */
    fun type(b: Block, types: Map<String, Int>): FxType? =
        if (b.types.size == 1) b.types[0] else types[b.key]?.let { id -> b.types.firstOrNull { it.id == id } }

    /** "del.mix" -> where that lives for the effect type loaded right now, or null if this type hasn't got it. */
    fun find(ref: String, types: Map<String, Int>): Hit? {
        val b = block(ref.substringBefore('.')) ?: return null
        val id = ref.substringAfter('.')
        val ty = type(b, types) ?: b.types.firstOrNull { x -> x.params.any { it.id == id } } ?: return null
        val i = ty.params.indexOfFirst { it.id == id }
        return if (i < 0) null else Hit(b, i, ty.params[i])
    }
    /** CC 68-73 belong to FX2 instead of MOD while FX2 runs a type numbered 8 or higher. */
    fun modBlocked(types: Map<String, Int>) = (types["fx2"] ?: 0) >= 8

    /** Every parameter name a block can have, across its types. */
    fun allParams(b: Block): List<Param> = b.types.flatMap { it.params }.filter { it.cc >= 0 }.distinctBy { it.id }
}
