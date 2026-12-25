package com.rigware.controller

import android.annotation.SuppressLint
import android.content.Context
import android.media.*
import kotlin.math.*

/** A click that keeps time by counting audio samples, so it can't drift or stumble when the screen is busy. */
class Metronome(private val bpm: () -> Float, private val onStart: () -> Unit) {
    @Volatile var beats = 4; @Volatile var volume = .8f; @Volatile var sound = 0
    @Volatile var running = false; private set
    /** Beat being heard now (0 = first of the bar) and when it began. */
    @Volatile var beat = -1; private set
    @Volatile var beatAt = 0L; private set
    private var thread: Thread? = null

    fun toggle() = if (running) stop() else start()
    fun stop() { running = false; thread?.join(300); thread = null; beat = -1 }
    fun start() {
        if (running) return
        running = true
        thread = Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            val block = RATE / 100; val size = max(AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), block * 4)
            val track = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY).setBufferSizeInBytes(size).build()
            val buf = ShortArray(block); var written = 0L; var next = 0.0; var n = 0; var since = Int.MAX_VALUE; var first = false; val due = ArrayDeque<Pair<Long, Int>>()
            track.play()
            while (running) {
                for (i in 0 until block) {
                    if (written + i >= next) { val b = n % beats.coerceAtLeast(1); due.add(written + i to b); first = b == 0; since = 0; n++; next += RATE * 60.0 / bpm() }
                    buf[i] = if (since < RATE / 20) (click(since++, first, sound) * volume * 30000).toInt().toShort() else 0
                }
                if (track.write(buf, 0, block) < 0) break
                written += block; val heard = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                while (due.isNotEmpty() && due.first().first <= heard) { val b = due.removeFirst().second; beatAt = android.os.SystemClock.uptimeMillis(); if (beat < 0) onStart(); beat = b }
            }
            runCatching { track.pause(); track.flush() }; track.release(); running = false
        }, "metronome").apply { start() }
    }
    companion object {
        const val RATE = 48000; val sounds = listOf("Click", "Wood", "Beep")
        fun click(i: Int, first: Boolean, kind: Int): Float { val t = i / RATE.toFloat(); val hz = floatArrayOf(1800f, 900f, 1000f)[kind.coerceIn(0, 2)] * if (first) 1.5f else 1f
            val decay = floatArrayOf(160f, 90f, 45f)[kind.coerceIn(0, 2)]; val s = sin(2 * PI * hz * t).toFloat(); return (if (kind == 1) (s + .5f * sin(2 * PI * hz * 2.7 * t).toFloat()) / 1.5f else s) * exp(-t * decay) * min(1f, i / 24f) }
    }
}

/** Listens to how loud you play: through the pedal when it is plugged into the phone by USB, otherwise with the phone's microphone. Nothing is recorded. */
class Ear(private val ctx: Context) {
    @Volatile var level = 0f; private set
    @Volatile var peak = 0f; private set
    @Volatile var source = ""; private set
    @Volatile var running = false; private set
    private var thread: Thread? = null
    @SuppressLint("MissingPermission") fun start() {
        if (running) return
        running = true
        thread = Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
            val size = max(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE / 10)
            val rec = runCatching { AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size) }.getOrNull()
            if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) { rec?.release(); source = "No microphone"; running = false; return@Thread }
            val usb = (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
            if (usb != null) rec.preferredDevice = usb
            val buf = ShortArray(RATE / 100); runCatching { rec.startRecording() }
            source = if (usb != null) "Pedal by USB" else "Phone microphone"
            while (running) {
                val n = rec.read(buf, 0, buf.size); if (n <= 0) break
                val v = scale(buf, n); level = if (v > level) level + (v - level) * .6f else level + (v - level) * .06f; peak = max(v, peak - .004f)
            }
            runCatching { rec.stop() }; rec.release(); level = 0f; peak = 0f; running = false
        }, "ear").apply { start() }
    }
    fun stop() { running = false; thread?.join(200); thread = null }
    companion object {
        const val RATE = 44100
        /** Loudness of a block: -60 dB or less is 0, full scale is 1. */
        fun scale(b: ShortArray, n: Int): Float { var s = 0.0; for (i in 0 until n) s += b[i].toDouble() * b[i]; val db = 20 * log10(sqrt(s / n) / 32768 + 1e-9); return ((db + 60) / 60).toFloat().coerceIn(0f, 1f) }
    }
}
