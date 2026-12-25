package com.rigware.controller

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The NanoCore's SysEx. Used to read the pedal, set its global levels, pick amp and cab models, and load cabinet IRs.
 * It never saves over a preset.
 * Protocol worked out by Luca Nenni's livtra-nanocore-editor (MIT licence, see NOTICE.md).
 */
object Protocol {
    const val PING = 0x68; const val STATE = 0x63; const val PRESET = 0x41; const val GLOBALS = 0x65; const val SET_GLOBAL = 0x66; const val SET_FIELD = 0x6D
    private val ID = intArrayOf(0x7D, 0x4E, 0x43)
    private var seq = (System.nanoTime() and 0x7F).toInt() // so late replies to an earlier run aren't mistaken for ours

    fun pack(raw: IntArray): IntArray {
        val out = ArrayList<Int>()
        var i = 0
        while (i < raw.size) {
            val end = minOf(i + 7, raw.size); var head = 0
            for (k in i until end) if (raw[k] and 0x80 != 0) head = head or (1 shl (k - i))
            out.add(head); for (k in i until end) out.add(raw[k] and 0x7F)
            i = end
        }
        return out.toIntArray()
    }
    fun unpack(b: IntArray): IntArray {
        val out = ArrayList<Int>(); var p = 0
        while (p < b.size) {
            val head = b[p++]; var i = 0
            while (i < 7 && p < b.size) { out.add(b[p] or (((head shr i) and 1) shl 7)); i++; p++ }
        }
        return out.toIntArray()
    }
    fun request(op: Int, payload: IntArray = IntArray(0)): ByteArray {
        seq = (seq + 1) and 0x7F
        val body = pack(intArrayOf(2, seq, 0, op, 0, payload.size and 0xFF, payload.size shr 8) + payload)
        return (intArrayOf(0xF0) + ID + intArrayOf(0x70) + body + intArrayOf(0xF7)).map { it.toByte() }.toByteArray()
    }
    fun ping() = request(PING)
    fun readState() = request(STATE)
    fun readPreset(slot: Int) = request(PRESET, intArrayOf(slot, 0, 0, 59))

    fun readGlobals() = request(GLOBALS)
    /** Field 4 input gain (dB, -20..20), 8 USB volume, 16 Bluetooth volume (0..100). Negative numbers need their top bit, which pack() keeps. */
    fun setGlobal(field: Int, value: Int) = request(SET_GLOBAL, intArrayOf(field, value and 0xFF))
    /** The amp (6) and cab (7) model can't be chosen by CC. */
    fun setModel(field: Int, id: Int) = request(SET_FIELD, intArrayOf(field, id))

    sealed class In
    class Globals(val gain: Int, val usb: Int, val bt: Int, val wireless: Boolean = false) : In()
    /** Answer to a slot command (0x30..0x5A). status 0 = OK. */
    class Reply(val op: Int, val status: Int, val body: IntArray) : In()
    class BlockState(val on: Boolean, val type: Int, val values: FloatArray)
    class State(val slot: Int, val blocks: Map<String, BlockState>) : In()
    class PresetName(val slot: Int, val name: String) : In()
    class SlotChanged(val slot: Int) : In()
    class BlockChanged(val block: String, val on: Boolean) : In()
    class ParamChanged(val block: String, val index: Int, val value: Float) : In()
    object Alive : In()

    private fun float(b: IntArray, at: Int) =
        ByteBuffer.wrap(ByteArray(4) { b[at + it].toByte() }).order(ByteOrder.LITTLE_ENDIAN).float

    /** Turns incoming SysEx into events. Bluetooth replies come in pieces, so this keeps state. */
    class Reader {
        private class Partial(val total: Int) { val parts = java.util.TreeMap<Int, IntArray>() }
        private val pending = LinkedHashMap<Int, Partial>()
        /** Number of the request that the last reply answered. */
        var answered = -1; private set

        fun read(msg: ByteArray): In? {
            val m = IntArray(msg.size) { msg[it].toInt() and 0xFF }
            if (m.size < 8 || m[0] != 0xF0 || m.last() != 0xF7 || m[1] != ID[0] || m[2] != ID[1] || m[3] != ID[2]) return null
            val u = unpack(m.copyOfRange(5, m.size - 1))
            if (u.size < 6 || u[0] != 2) return null
            val op = u[3] or (u[4] shl 8)
            return when (m[4]) { 0x72 -> push(op, u.copyOfRange(5, u.size)); 0x71 -> reply(op, u); else -> null }
        }
        private fun push(op: Int, d: IntArray): In? = when {
            op == 1 && d.isNotEmpty() -> SlotChanged(d[0] and 0x3F) // 64 is a flag, seen on a real pedal: 83 is slot 19
            op == 2 && d.size >= 2 -> Nano.byWire(d[0])?.let { BlockChanged(it.key, d[1] != 0) }
            op == 7 && d.size >= 6 -> globals(d)
            op == 6 && d.size >= 6 -> { val v = float(d, 2); if (v in -0.001f..1.001f) Nano.byWire(d[0])?.let { ParamChanged(it.key, d[1], v.coerceIn(0f, 1f)) } else null }
            else -> null
        }
        private fun reply(op: Int, u: IntArray): In? {
            if (u.size < 8) return null
            val len = u[6] or (u[7] shl 8)
            var body = u.copyOfRange(8, minOf(8 + len, u.size))
            when (u[5]) {
                0 -> {}
                0x10, 0x11 -> {
                    if (body.size < 4) return null
                    val key = (u[1] or (u[2] shl 8)) * 65536 + op
                    val p = pending.getOrPut(key) { Partial(body[0] or (body[1] shl 8)) }
                    p.parts[body[2] or (body[3] shl 8)] = body.copyOfRange(4, body.size)
                    while (pending.size > 16) pending.remove(pending.keys.first())
                    if (u[5] == 0x10) return null
                    pending.remove(key)
                    var all = IntArray(0)
                    for ((off, part) in p.parts) { if (off != all.size) return null; all += part }
                    if (all.size != p.total) return null
                    body = all
                }
                else -> { answered = u[1]; return if (op != PRESET && op in 0x30..0x5A) Reply(op, u[5], body) else Alive }
            }
            answered = u[1]
            if (op != PRESET && op in 0x30..0x5A) return Reply(op, 0, body)
            return when (op) { GLOBALS, SET_GLOBAL -> globals(body); PING -> Alive; STATE -> state(body); PRESET -> name(body); else -> Alive }
        }
    }

    /** ?, wireless, loopback, gain, usb, bt, channel. */
    private fun globals(d: IntArray): In? = if (d.size < 6) null else Globals(d[3].toByte().toInt().coerceIn(-20, 20), d[4].coerceIn(0, 100), d[5].coerceIn(0, 100), d[1] == 1)

    /** 03 slot ? then per block: on, type, count, count x float32 (0..1). */
    fun state(p: IntArray): State? {
        if (p.size < 6) return null
        val out = LinkedHashMap<String, BlockState>(); var i = 3
        for (key in Nano.stateOrder) {
            if (i + 3 > p.size) break
            val on = p[i] != 0; val raw = p[i + 1]; val n = p[i + 2]; i += 3
            if (n > 9 || i + n * 4 > p.size) break
            val v = FloatArray(n) { k -> float(p, i + k * 4) }; i += n * 4
            val type = when { key == "rev" && raw >= 5 -> raw - 1; key == "eq" -> when (n) { 4 -> 0; 7 -> 1; 9 -> 2; else -> raw }; else -> raw }
            out[key] = BlockState(on, type, v)
        }
        return if (out.isEmpty()) null else State(p[1], out)
    }
    /** slot, offset x2, tag x2, then data; the name follows 02 07 00 02 10. */
    fun name(p: IntArray): PresetName? {
        if (p.size < 12 || p[1] != 0 || p[2] != 0) return null
        for (i in 5..minOf(12, p.size - 6)) if (p[i] == 2 && p[i + 2] == 0 && p[i + 3] == 2 && p[i + 4] == 0x10) {
            val s = StringBuilder(); var k = i + 5
            while (k < p.size && s.length < 16 && p[k] in 32..126) s.append(p[k++].toChar())
            return PresetName(p[0], s.toString().trim())
        }
        return null
    }
}

/** MIDI over Bluetooth LE packet format. */
object BleMidi {
    /** One message per packet; SysEx is split across packets when it doesn't fit. */
    fun encode(msg: ByteArray, maxLen: Int, timeMs: Long): List<ByteArray> {
        val head = (0x80 or ((timeMs shr 7) and 0x3F).toInt()).toByte(); val ts = (0x80 or (timeMs and 0x7F).toInt()).toByte()
        if (msg[0] != 0xF0.toByte()) return listOf(byteArrayOf(head, ts) + msg)
        val out = ArrayList<ByteArray>(); val body = msg.copyOf(msg.size - 1); var i = 0; var cur = byteArrayOf(head, ts)
        while (i < body.size) {
            val n = minOf(maxLen - cur.size, body.size - i)
            cur += body.copyOfRange(i, i + n); i += n
            if (i < body.size) { out.add(cur); cur = byteArrayOf(head) }
        }
        if (cur.size + 2 > maxLen) { out.add(cur); cur = byteArrayOf(head) }
        out.add(cur + byteArrayOf(ts, 0xF7.toByte())); return out
    }
    class Decoder(private val emit: (ByteArray) -> Unit) {
        private var sysex: java.io.ByteArrayOutputStream? = null
        private var running = 0
        fun feed(p: ByteArray) {
            var i = 1
            while (i < p.size) {
                var b = p[i].toInt() and 0xFF
                if (b >= 0x80) { // timestamp, then maybe a status byte
                    if (++i >= p.size) return
                    b = p[i].toInt() and 0xFF
                    if (b >= 0x80) {
                        i++
                        when {
                            b == 0xF0 -> { sysex = java.io.ByteArrayOutputStream().apply { write(0xF0) }; continue }
                            b == 0xF7 -> { sysex?.let { it.write(0xF7); emit(it.toByteArray()) }; sysex = null; continue }
                            b >= 0xF8 -> continue
                            else -> { running = b; sysex = null }
                        }
                    }
                }
                val s = sysex
                if (s != null) { s.write(p[i++].toInt()); continue }
                val n = dataLen(running)
                if (running == 0 || i + n > p.size) return
                emit(byteArrayOf(running.toByte()) + p.copyOfRange(i, i + n)); i += n
                if (n == 0) running = 0
            }
        }
    }
    fun dataLen(status: Int) = when (status and 0xF0) { 0xC0, 0xD0 -> 1; 0xF0 -> when (status) { 0xF1, 0xF3 -> 1; 0xF2 -> 2; else -> 0 }; else -> 2 }
}

/** Plain MIDI byte stream (USB) into messages. */
class StreamParser(private val emit: (ByteArray) -> Unit) {
    private val buf = java.io.ByteArrayOutputStream(); private var need = 0; private var status = 0
    fun feed(b: ByteArray, off: Int, count: Int) {
        for (k in off until off + count) {
            val v = b[k].toInt() and 0xFF
            when {
                v >= 0xF8 -> {}
                v == 0xF0 -> { buf.reset(); buf.write(v); status = v }
                v == 0xF7 -> { if (status == 0xF0) { buf.write(v); emit(buf.toByteArray()) }; buf.reset(); status = 0 }
                v >= 0x80 -> { buf.reset(); status = v; need = BleMidi.dataLen(v); buf.write(v); if (need == 0) { buf.reset(); status = 0 } }
                status == 0xF0 -> buf.write(v)
                status != 0 -> { if (buf.size() == 0) buf.write(status); buf.write(v); if (buf.size() == need + 1) { emit(buf.toByteArray()); buf.reset() } }
            }
        }
    }
}
