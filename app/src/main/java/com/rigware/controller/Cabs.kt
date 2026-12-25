package com.rigware.controller

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.zip.CRC32
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min

/** Turns a WAV into what the pedal stores for a cab: 48 kHz mono 32-bit float, at most 1024 samples (21 ms), loudest sample at 1. */
object WavIr {
    const val MAX = 1024
    class Bad(msg: String) : Exception(msg)
    fun convert(f: ByteArray): ByteArray {
        val b = ByteBuffer.wrap(f).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(at: Int) = String(f, at, 4, Charsets.ISO_8859_1)
        if (f.size < 44 || tag(0) != "RIFF" || tag(8) != "WAVE") throw Bad("That isn't a WAV file")
        var at = 12; var format = 0; var ch = 0; var rate = 0; var bits = 0; var data = -1; var len = 0
        while (at + 8 <= f.size && data < 0) {
            val n = b.getInt(at + 4).toLong() and 0xFFFFFFFFL
            when (tag(at)) {
                "fmt " -> { if (at + 24 > f.size) throw Bad("This WAV file is damaged")
                    format = b.getShort(at + 8).toInt() and 0xFFFF; ch = b.getShort(at + 10).toInt(); rate = b.getInt(at + 12); bits = b.getShort(at + 22).toInt()
                    if (format == 0xFFFE && n >= 26 && at + 34 <= f.size) format = b.getShort(at + 32).toInt() and 0xFFFF }
                "data" -> { data = at + 8; len = min(n, (f.size - data).toLong()).toInt() }
            }
            at = (at + 8L + n + (n and 1)).coerceAtMost(f.size.toLong()).toInt()
        }
        val okBits = if (format == 1) bits in listOf(8, 16, 24, 32) else format == 3 && bits in listOf(32, 64)
        if (data < 0 || !okBits || ch !in 1..8 || rate !in 8000..384000) throw Bad("This kind of WAV isn't supported")
        val by = bits / 8; val frames = len / (by * ch); if (frames < 16) throw Bad("This WAV is empty")
        fun sample(p: Int): Float = when {
            format == 3 -> if (bits == 64) b.getDouble(p).toFloat() else b.getFloat(p)
            bits == 8 -> ((f[p].toInt() and 0xFF) - 128) / 128f
            bits == 16 -> b.getShort(p) / 32768f
            bits == 24 -> ((f[p].toInt() and 0xFF) or ((f[p + 1].toInt() and 0xFF) shl 8) or (f[p + 2].toInt() shl 16)) / 8388608f
            else -> b.getInt(p) / 2147483648f }
        val need = min(frames, (MAX.toLong() * rate / 48000 + 2).toInt())
        val mono = FloatArray(need) { i -> var s = 0f; for (c in 0 until ch) s += sample(data + (i * ch + c) * by); s / ch }
        val n = min(MAX, (frames.toLong() * 48000 / rate).toInt()).coerceAtLeast(1)
        val out = FloatArray(n) { i -> val x = i * rate / 48000.0; val k = floor(x).toInt().coerceAtMost(need - 1); val fr = (x - k).toFloat(); mono[k] * (1 - fr) + mono[min(k + 1, need - 1)] * fr }
        val cutShort = frames.toLong() * 48000 / rate > MAX
        if (cutShort) for (i in 0 until 64) out[n - 1 - i] *= i / 64f // no click where a long IR is cut
        val peak = out.maxOf { abs(it) }; if (!peak.isFinite() || peak < 1e-6f) throw Bad("This WAV is silent")
        return ByteBuffer.allocate(n * 4).order(ByteOrder.LITTLE_ENDIAN).also { o -> out.forEach { o.putFloat(it / peak) } }.array()
    }
}

/** The pedal's 30 cab slots. Every call waits for the pedal, so use a background thread. */
class Cabs(private val send: (Int, IntArray, (Protocol.Reply?) -> Unit) -> Unit, private val dir: File) {
    class Failed(msg: String) : Exception(msg)
    class Info(val present: Boolean, val bytes: Int, val crc: Long, val name: String)

    private fun ask(op: Int, what: String, vararg p: Int, tries: Int = 3): IntArray {
        repeat(tries) {
            val q = ArrayBlockingQueue<Array<Protocol.Reply?>>(1); send(op, p) { q.offer(arrayOf(it)) }
            val r = q.take()[0]
            if (r != null) { if (r.status != 0) throw Failed("The pedal refused to $what (code ${r.status})"); return r.body }
        }
        throw Failed("The pedal stopped answering while trying to $what")
    }
    private fun u32(v: Long) = IntArray(4) { ((v shr (8 * it)) and 0xFF).toInt() }
    private fun u32(b: IntArray, at: Int) = (0..3).sumOf { b[at + it].toLong() shl (8 * it) }

    fun info(slot: Int): Info = info(ask(0x56, "read the cab", slot))
    fun read(slot: Int): Pair<Info, ByteArray> {
        repeat(3) { // now and then a read comes back damaged; the checksum tells
            val i = info(slot); val out = ByteArray(i.bytes); var at = 0
            while (at < out.size) { val r = ask(0x59, "read the cab", slot, at and 0xFF, at shr 8, min(59, out.size - at)); val n = min(r.size - 5, out.size - at)
                if (n <= 0 || r[0] != slot || (r[1] or (r[2] shl 8)) != at) throw Failed("The pedal sent an unexpected answer"); for (k in 0 until n) out[at + k] = r[5 + k].toByte(); at += n }
            if (CRC32().apply { update(out) }.value == i.crc) return i to out
        }
        throw Failed("Couldn't read this cab cleanly")
    }
    /** Keeps the sound that is in the slot, writes the new one, then reads it back to be sure. */
    fun load(slot: Int, name: String, data: ByteArray, keep: Boolean, progress: (String, Float) -> Unit) {
        if (keep && !backup(slot).exists()) { progress("Keeping a copy of the old cab", 0f); val (i, old) = read(slot); save(slot, i.name, old) }
        val lim = u32(ask(0x50, "open its cab memory"), 12); if (data.size > lim || data.isEmpty()) throw Failed("This cab is too long for the pedal")
        val s = slot.toLong() shl 24; val clean = name.map { if (it in ' '..'~') it else '?' }.joinToString("").trim().take(16).ifEmpty { "My cab" }
        ask(0x51, "start", *u32(s or data.size.toLong()))
        var at = 0
        while (at < data.size) { val n = min(64, data.size - at); ask(0x52, "store the cab", *u32(s or at.toLong()), *IntArray(n) { data[at + it].toInt() and 0xFF }); at += n; progress("Sending the cab", at.toFloat() / data.size) }
        val crc = CRC32().apply { update(data) }.value
        ask(0x53, "finish", *u32(s or data.size.toLong()), *u32(crc)); ask(0x55, "name the cab", slot, *clean.map { it.code }.toIntArray())
        runCatching { ask(0x57, "use the cab", slot) } // the cab is already stored by now
        progress("Checking it", 1f); if (info(slot).crc != crc) throw Failed("The cab didn't arrive intact. Try again.")
    }
    private fun backup(slot: Int) = File(dir, "cab-$slot.bin")
    private fun save(slot: Int, name: String, d: ByteArray) { dir.mkdirs(); val t = File(dir, "cab-$slot.tmp"); t.writeBytes(name.padEnd(16).take(16).toByteArray(Charsets.ISO_8859_1) + d); if (!t.renameTo(backup(slot))) throw Failed("Couldn't keep a copy of the old cab") }
    fun original(slot: Int): Pair<String, ByteArray>? = backup(slot).takeIf { it.exists() }?.readBytes()?.let { String(it, 0, 16, Charsets.ISO_8859_1).trim() to it.copyOfRange(16, it.size) }
    fun restore(slot: Int, progress: (String, Float) -> Unit) { val (n, d) = original(slot) ?: throw Failed("There is no saved copy"); load(slot, n, d, false, progress); backup(slot).delete() }

    companion object {
        /** slot, present, last written, length, checksum, 3 unknown, name. */
        fun info(b: IntArray): Info { if (b.size < 30) throw Failed("The pedal sent an unexpected answer")
            fun n(at: Int) = (0..3).sumOf { b[at + it].toLong() shl (8 * it) }
            return Info(b[1] != 0, n(3).toInt(), n(7), String(CharArray(16) { b[14 + it].toChar() }).substringBefore('\u0000').trim()) }
    }
}
