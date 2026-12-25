package com.rigware.controller

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.media.midi.*
import android.os.*
import android.util.Log
import java.util.UUID

/**
 * Connection to the pedal over Bluetooth LE or USB. Everything runs on one high-priority thread.
 * Presses go out in order and are never dropped; for knob movements only the newest value of each control is kept.
 */
@SuppressLint("MissingPermission")
class Link(private val ctx: Context, private val onState: (St, String) -> Unit, private val onEvent: (Protocol.In) -> Unit) {
    enum class St { OFF, SEARCHING, CONNECTING, READY }
    private val thread = HandlerThread("midi-link", Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
    private val h = Handler(thread.looper); private val ui = Handler(Looper.getMainLooper())
    private val prefs = ctx.getSharedPreferences("link", 0)
    private val adapter get() = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    private val midi = ctx.getSystemService(Context.MIDI_SERVICE) as MidiManager?
    private var st = St.OFF; private var wanted = false; private var fails = 0

    private val discrete = ArrayDeque<ByteArray>(); private val smooth = LinkedHashMap<Int, ByteArray>(); private val background = ArrayDeque<ByteArray>()
    private val packets = ArrayDeque<ByteArray>()
    private var busy = false; private var lastSmooth = 0L; private var lastIn = 0L; private var answers = false; private var namesAsked = false; private var slot = -1

    private var gatt: BluetoothGatt? = null; private var chr: BluetoothGattCharacteristic? = null; private var mtu = 23
    private var usbDev: MidiDevice? = null; private var usbIn: MidiInputPort? = null; private var usbOut: MidiOutputPort? = null
    private var reader = Protocol.Reader(); private var bleDec = BleMidi.Decoder(::fromBle)

    // ---- public, any thread
    fun start() = h.post { if (!wanted) { wanted = true; fails = 0; midi?.registerDeviceCallback(usbWatch, h); if (st == St.READY) close(); connect() } }
    fun stop() = h.post { if (wanted) { wanted = false; midi?.unregisterDeviceCallback(usbWatch); flushThenClose() } }
    fun retry() = h.post { if (wanted) { close(); fails = 0; connect() } }
    fun choose(d: BluetoothDevice) { prefs.edit().putString("addr", d.address).apply(); retry() }
    fun discrete(m: ByteArray) { h.post { if (st == St.READY) { if (m.size == 3 && m[0].toInt() and 0xF0 == 0xB0) smooth.remove(m[1].toInt()); discrete.add(m); pump() } } }
    fun continuous(key: Int, m: ByteArray) { h.post { if (st == St.READY) { smooth[key] = m; pump() } } }
    /** A setting only SysEx can change. Only the newest value for each key is sent, one at a time. */
    fun question(key: Int, m: () -> ByteArray) { h.post { if (st == St.READY) { wanted2[key] = m; pump() } } }
    /** Slot command with an answer; null means none came. */
    fun command(op: Int, payload: IntArray, done: (Protocol.Reply?) -> Unit) { h.post { if (st != St.READY) done(null) else { cmds.add(Cmd(op, payload, done)); pump() } } }
    /** Asks again for the pedal's names of its amps and cabs. */
    fun readSlots() { h.post { slotSeen.fill(false); slotRounds = 0 } }
    @Volatile var pingMs = 0; private set
    private class Cmd(val op: Int, val payload: IntArray, val done: (Protocol.Reply?) -> Unit)
    private val wanted2 = LinkedHashMap<Int, () -> ByteArray>(); private val cmds = ArrayDeque<Cmd>(); private var openCmd: Cmd? = null
    /** Slots 0..29 are amps, 30..59 cabs. */
    private val slotSeen = BooleanArray(60); private var slotRounds = 0
    fun resync() { h.post { h.removeCallbacks(ask); h.postDelayed(ask, 200); h.postDelayed(ask, 900) } }

    /**
     * Measured on a real pedal: asking faster than it answers builds a queue inside it that outlives the connection and makes
     * every later answer seconds late. So only one question is open at a time, and it is repeated if no answer comes.
     */
    private val sentAt = LongArray(128); private var openSeq = -1; private var openAt = 0L; private var lastPress = 0L
    private var stateSince = 0L; private var wantPing = false
    private var named = BooleanArray(64); private var nameRounds = 0
    private val ask = Runnable { stateSince = SystemClock.uptimeMillis(); pump() }
    private fun set(s: St, text: String) { st = s; Log.i(TAG, "$s $text"); ui.post { onState(s, text) } }

    // ---- choosing a connection
    private val usbWatch = object : MidiManager.DeviceCallback() {
        override fun onDeviceAdded(d: MidiDeviceInfo) { if (d.type == MidiDeviceInfo.TYPE_USB && usbDev == null) { usbBad = -1; if (bleUp) { h.removeCallbacks(beat); st = St.OFF } else close(); connect() } }
        /** fails = 1 goes straight to listening, see scan(). */
        override fun onDeviceRemoved(d: MidiDeviceInfo) { if (usbDev?.info?.id != d.id) return; Log.i(TAG, "USB unplugged, Bluetooth waiting: $bleUp"); if (bleUp) { closeUsb(); ready("Bluetooth") } else { close(); fails = 1; connect() } }
    }
    /**
     * With nothing connected to it for a while the pedal stops announcing itself, and then nothing can find it until its Bluetooth is
     * switched off and on. So while the cable is in, the Bluetooth link stays open but unused, ready for when the cable comes out.
     */
    private var bleUp = false; private var usbOpening = false; private var usbBad = -1
    private val spare = Runnable { if (wanted && usbDev != null && gatt == null && adapter?.isEnabled == true) runCatching { pedal()?.let { d -> bleDec = BleMidi.Decoder(::fromBle); gatt = d.connectGatt(ctx, true, ble, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, h) } } }
    /**
     * Sometimes the pedal doesn't start announcing itself again, although its Bluetooth is on. Switching that off and on is the only cure.
     * Over the cable the app can do it, but the pedal then drops off USB for about four seconds, between the off and the on. So this only
     * runs when the player asks, and "still has to be switched on" is saved, so it gets finished even if the app is closed in between.
     */
    fun wakeBluetooth() { if (usbDev == null || st != St.READY) return; waking = true; question(-1) { Protocol.setGlobal(1, 0) } }
    private var waking get() = prefs.getBoolean("waking", false); set(v) { prefs.edit().putBoolean("waking", v).apply() }
    /** Bluetooth is connected and waiting behind the cable. */
    val standby get() = bleUp && usbDev != null
    private fun wirelessIs(on: Boolean) { if (!waking) return; if (on) { waking = false; Log.i(TAG, "pedal Bluetooth is back on"); h.removeCallbacks(spare); h.postDelayed(spare, 1500) } else h.postDelayed({ if (waking && st == St.READY) question(-1) { Protocol.setGlobal(1, 1) } }, 400) }
    private fun fromBle(m: ByteArray) { if (usbDev == null) incoming(m) }
    private fun bleFail(why: String) { if (usbDev == null && !usbOpening) { lost(why); return }; Log.i(TAG, "spare Bluetooth link: $why"); gatt?.let { g -> runCatching { g.close() } }; gatt = null; chr = null; bleUp = false; mtu = 23; h.removeCallbacks(spare); h.postDelayed(spare, 4000) }
    private fun bleReady() { bleUp = true; if (usbDev == null && !usbOpening) ready("Bluetooth") else Log.i(TAG, "Bluetooth is waiting behind USB") }
    private fun pedal(): BluetoothDevice? { val a = adapter ?: return null; val saved = prefs.getString("addr", null)
        return a.bondedDevices.firstOrNull { it.address == saved } ?: a.bondedDevices.firstOrNull { it.name.orEmpty().contains("nanocore midi", true) } ?: saved?.let { a.getRemoteDevice(it) } }
    private val reconnect = Runnable { connect() }
    private fun connect() {
        h.removeCallbacks(reconnect); if (!wanted || st == St.CONNECTING || st == St.READY) return
        @Suppress("DEPRECATION") val usb = midi?.devices?.firstOrNull { it.type == MidiDeviceInfo.TYPE_USB && it.inputPortCount > 0 && it.id != usbBad }
        if (usb != null) { openUsb(usb); return }
        val a = adapter
        if (a == null || !a.isEnabled) { set(St.OFF, "Bluetooth is off"); h.postDelayed(reconnect, 3000); return }
        try {
            val d = pedal()
            if (d != null && fails % 2 == 0) openBle(d) else scan(d?.address)
        } catch (e: SecurityException) { set(St.OFF, "Bluetooth permission needed") }
    }
    private fun lost(why: String) {
        close(); if (!wanted) return
        fails++; set(St.SEARCHING, why); h.postDelayed(reconnect, (500L * fails).coerceAtMost(4000))
    }

    // ---- finding a pedal that isn't paired yet
    private var scanning: ScanCallback? = null
    /**
     * After a USB session the pedal announces itself only every few seconds, and blind connection attempts miss it for minutes.
     * Listening for it and connecting the moment it is heard works, so every second attempt does that.
     */
    private val scanEnd = Runnable { if (scanning != null) { Log.i(TAG, "search over, heard $heard devices"); lost("Can't hear your NanoCore") } }
    private var heard = 0
    private fun scan(address: String? = null) {
        if (scanning != null) return
        heard = 0; if (address != null) h.postDelayed(scanEnd, 20000)
        set(St.SEARCHING, "Looking for your NanoCore")
        val cb = object : ScanCallback() {
            override fun onScanResult(t: Int, r: ScanResult) { h.post {
                heard++; if (r.device.address.startsWith("62:71:73") && Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "heard ${r.device.address} ${r.rssi} connectable=${r.isConnectable} ${r.scanRecord?.deviceName}")
                val n = r.scanRecord?.deviceName ?: r.device.name ?: ""
                if (scanning === this && (r.device.address == address || n.contains("nanocore", true))) { stopScan(); prefs.edit().putString("addr", r.device.address).apply(); openBle(r.device) } } }
            override fun onScanFailed(e: Int) { h.post { scanning = null; lost("Bluetooth search failed ($e)") } }
        }
        scanning = cb
        adapter?.bluetoothLeScanner?.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
    }
    private fun stopScan() { h.removeCallbacks(scanEnd); scanning?.let { runCatching { adapter?.bluetoothLeScanner?.stopScan(it) } }; scanning = null }

    // ---- Bluetooth LE
    private val timeout = Runnable { if (st == St.CONNECTING) lost("NanoCore didn't answer. Is it on?") }
    private fun openBle(d: BluetoothDevice) {
        stopScan(); set(St.CONNECTING, d.name ?: "NanoCore"); bleDec = BleMidi.Decoder(::fromBle); reader = Protocol.Reader()
        h.postDelayed(timeout, 5000)
        gatt = d.connectGatt(ctx, false, ble, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, h)
        if (gatt == null) lost("Couldn't open Bluetooth")
    }
    private val ble = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, s: Int) {
            if (g !== gatt) { return }
            Log.i(TAG, "gatt state=$s status=$status")
            if (s == BluetoothProfile.STATE_CONNECTED) { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH); if (!g.requestMtu(247)) g.discoverServices() }
            else if (s == BluetoothProfile.STATE_DISCONNECTED) bleFail("Connection lost, reconnecting")
        }
        override fun onMtuChanged(g: BluetoothGatt, m: Int, status: Int) { if (g !== gatt) return; if (status == 0) mtu = m; if (chr == null) g.discoverServices() }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g !== gatt) return
            if (Log.isLoggable(TAG, Log.DEBUG)) g.services.forEach { s -> Log.d(TAG, "service ${s.uuid} " + s.characteristics.joinToString { "${it.uuid.toString().take(8)}/${it.properties}" }) }
            val c = g.getService(SERVICE)?.getCharacteristic(CHAR) ?: return bleFail("This device has no MIDI")
            chr = c; g.setCharacteristicNotification(c, true)
            val cc = c.getDescriptor(CCCD) ?: return bleReady()
            if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(cc, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            else @Suppress("DEPRECATION") { cc.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(cc) }
        }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (g !== gatt) return
            if (status == 0) bleReady() else bleFail("Couldn't subscribe ($status)")
        }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { if (g === gatt && usbDev == null) { h.removeCallbacks(unstick); busy = false; pump() } }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, v: ByteArray) { if (g === gatt) bleDec.feed(v) }
        @Deprecated("Android 12 and older") override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION") if (Build.VERSION.SDK_INT < 33 && g === gatt) c.value?.let { bleDec.feed(it.clone()) } }
    }
    private val unstick = Runnable { busy = false; pump() }

    // ---- USB
    private fun openUsb(info: MidiDeviceInfo) {
        val name = info.properties.getString(MidiDeviceInfo.PROPERTY_PRODUCT) ?: "USB MIDI"
        stopScan(); usbOpening = true; set(St.CONNECTING, name); reader = Protocol.Reader(); val sp = StreamParser(::incoming)
        h.postDelayed(timeout, 10000)
        midi!!.openDevice(info, { d ->
            usbOpening = false
            if (d == null || !wanted) { d?.close(); if (wanted) { usbBad = info.id; lost("Couldn't open $name") }; return@openDevice }
            usbDev = d; usbIn = d.openInputPort(0)
            if (usbIn == null) { usbBad = info.id; return@openDevice lost("$name is in use by another app") }
            if (info.outputPortCount > 0) usbOut = d.openOutputPort(0)?.also { it.connect(object : MidiReceiver() {
                override fun onSend(m: ByteArray, o: Int, n: Int, t: Long) { val c = m.copyOfRange(o, o + n); h.post { sp.feed(c, 0, c.size) } } }) }
            ready("USB"); h.postDelayed(spare, 1500)
        }, h)
    }

    // ---- shared
    private fun ready(how: String) {
        listOf(timeout, beat, ask, fast, later, unstick).forEach(h::removeCallbacks); reader = Protocol.Reader(); (listOfNotNull(openCmd) + cmds).also { openCmd = null; cmds.clear() }.forEach { it.done(null) }
        fails = 0; busy = false; answers = false; namesAsked = false; named = BooleanArray(64); nameRounds = 0; slot = -1; openSeq = -1; sentAt.fill(0); lastPress = 1; stateSince = 0; wantPing = false; lastIn = SystemClock.uptimeMillis()
        discrete.clear(); smooth.clear(); background.clear(); packets.clear(); wanted2.clear(); slotSeen.fill(false); slotRounds = 0
        wanted2[0] = Protocol::readGlobals
        set(St.READY, how); h.post(beat); for (t in longArrayOf(450, 1000, 2000)) h.postDelayed(fast, t); h.postDelayed(ask, 60); h.postDelayed(ask, 700)
    }
    /** Without this the pedal doesn't report changes made on its own knobs. */
    private val beat = object : Runnable { override fun run() {
        if (st != St.READY) return
        if (answers && SystemClock.uptimeMillis() - lastIn > 10000) return lost("NanoCore stopped answering")
        if (namesAsked && background.isEmpty() && nameRounds < 5 && named.any { !it }) { nameRounds++; for (i in 0..63) if (!named[i]) background.add(Protocol.readPreset(i)) }
        else if (namesAsked && background.isEmpty() && slotRounds < 3 && slotSeen.any { !it }) { slotRounds++; for (i in 0..59) if (!slotSeen[i]) background.add(Protocol.request(if (i < 30) 0x36 else 0x56, intArrayOf(i % 30))) }
        wantPing = true; pump(); h.postDelayed(this, 3000) } }

    private fun incoming(m: ByteArray) {
        lastIn = SystemClock.uptimeMillis()
        val e = reader.read(m) ?: return
        val pushed = e is Protocol.BlockChanged || e is Protocol.ParamChanged || e is Protocol.SlotChanged || (e is Protocol.Globals && m.size > 4 && m[4].toInt() == 0x72)
        val asked = if (pushed) 0 else sentAt[reader.answered and 0x7F]
        if (!pushed && reader.answered == openSeq) { openSeq = -1; openCmd?.let { c -> openCmd = null; if (e is Protocol.Reply && e.op == c.op) { c.done(e); h.post(later); return }; c.done(null) } }
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, describe(e) + if (pushed) "" else " took ${lastIn - asked}")
        h.post(later)
        when (e) {
            is Protocol.Alive -> { answers = true; pingMs = (lastIn - asked).toInt(); if (lastIn - asked in 200..5000) stayFast() }
            is Protocol.Reply -> if (e.status == 0 && (e.op == 0x36 || e.op == 0x56) && e.body.isNotEmpty() && e.body[0] < 30) slotSeen[e.body[0] + if (e.op == 0x36) 0 else 30] = true
            is Protocol.Globals -> wirelessIs(e.wireless)
            is Protocol.PresetName -> if (e.slot in 0..63) named[e.slot] = true
            is Protocol.State -> {
                if (asked <= lastPress) return // describes the pedal before the last press; the question stays open and is asked again
                if (asked >= stateSince) stateSince = 0
                if (e.slot != slot) { slot = e.slot; if (slot in 0..63 && !named[slot]) background.addFirst(Protocol.readPreset(slot)) }
                if (!namesAsked) { namesAsked = true; for (i in 0..63) if (i != slot) background.add(Protocol.readPreset(i)) }
            }
            else -> {}
        }
        ui.post { onEvent(e) }
    }
    /**
     * Just after connecting, the pedal asks for a power-saving mode in which it may sleep through 30 radio slots, so a press can
     * take up to a second. Asking for high priority again undoes that. Repeated whenever a ping comes back slowly.
     */
    private var fastAt = 0L
    private fun stayFast() { val now = SystemClock.uptimeMillis(); if (gatt == null || usbDev != null || now - fastAt < 250) return; fastAt = now
        Log.i(TAG, "asking for the fast link"); gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH); wantPing = true; h.postDelayed(later, 400) }
    private val fast = Runnable { if (st == St.READY) stayFast() }
    private fun describe(e: Protocol.In) = when (e) {
        is Protocol.State -> "state slot=${e.slot} " + e.blocks.map { (k, b) -> "$k:${if (b.on) 1 else 0}/${b.type}${b.values.map { "%.2f".format(it) }}" }
        is Protocol.BlockChanged -> "push ${e.block} ${e.on}"; is Protocol.ParamChanged -> "push ${e.block}.${e.index}=${e.value}"
        is Protocol.SlotChanged -> "push slot ${e.slot}"; is Protocol.PresetName -> "name ${e.slot}"; is Protocol.Reply -> "reply ${e.op.toString(16)} ${e.status}"; is Protocol.Globals -> "levels ${e.gain} ${e.usb} ${e.bt}"; else -> "ping"
    }

    private fun again(ms: Long) { h.removeCallbacks(later); h.postDelayed(later, ms.coerceAtLeast(1)) }
    /** Next message to send: presses, then movements, then questions. Null when there is nothing to do yet. */
    private fun next(now: Long): ByteArray? {
        discrete.removeFirstOrNull()?.let { lastPress = now; return it }
        var wait = Long.MAX_VALUE
        if (smooth.isNotEmpty()) { val left = SMOOTH_GAP - (now - lastSmooth); if (left <= 0) { lastSmooth = now; val k = smooth.keys.first(); return smooth.remove(k) }; wait = left }
        val open = if (openSeq >= 0) 2500 - (now - openAt) else 0
        if (open <= 0) openCmd?.let { openCmd = null; openSeq = -1; it.done(null) }
        val q = when {
            stateSince == 0L && cmds.isEmpty() && wanted2.isEmpty() && !wantPing && background.isEmpty() && openSeq < 0 -> null
            open > 0 -> { wait = minOf(wait, open); null }
            cmds.isNotEmpty() -> cmds.removeFirst().let { openCmd = it; Protocol.request(it.op, it.payload) }
            wanted2.isNotEmpty() -> { val k = wanted2.keys.first(); if (k != 0) lastPress = now; wanted2.remove(k)!!() }
            stateSince > 0 -> Protocol.readState()
            wantPing -> { wantPing = false; Protocol.ping() }
            background.isEmpty() -> { openSeq = -1; null }
            else -> { val busyFor = 800 - (now - maxOf(lastPress, lastSmooth)); if (busyFor > 0) { wait = minOf(wait, busyFor); null } else background.removeFirst() }
        }
        if (q != null) { openSeq = q[7].toInt() and 0x7F; openAt = now; sentAt[openSeq] = now } else if (wait < Long.MAX_VALUE) again(wait)
        return q
    }
    private fun pump() {
        if (st != St.READY || busy) return
        val now = SystemClock.uptimeMillis()
        if (packets.isEmpty()) {
            val m = next(now) ?: return
            if (m[0] != 0xF0.toByte() && Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "send " + m.joinToString(" ") { (it.toInt() and 0xFF).toString() })
            if (usbIn != null) { runCatching { usbIn!!.send(m, 0, m.size) }.onFailure { if (bleUp) { closeUsb(); ready("Bluetooth") } else lost("USB unplugged"); return }; h.post(later); return }
            packets.addAll(BleMidi.encode(m, mtu - 3, now))
        }
        val g = gatt ?: return; val c = chr ?: return; val p = packets.first()
        val ok = if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, p, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == BluetoothStatusCodes.SUCCESS
        else @Suppress("DEPRECATION") { c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE; c.value = p; g.writeCharacteristic(c) }
        if (ok) { packets.removeFirst(); busy = true; h.postDelayed(unstick, 400) } else again(5)
    }
    private val later = Runnable { pump() }

    /** Leaves time for the last button-up messages to go out and for the pedal to finish the answer it is working on. */
    private fun flushThenClose() { val end = SystemClock.uptimeMillis() + 900; background.clear(); wantPing = false; stateSince = 0; listOf(beat, ask, fast).forEach(h::removeCallbacks)
        h.postDelayed(object : Runnable { override fun run() { if (wanted) return
            if (st == St.READY && (openSeq >= 0 || discrete.isNotEmpty() || packets.isNotEmpty()) && SystemClock.uptimeMillis() < end) h.postDelayed(this, 30) else { close(); set(St.OFF, "Not connected") } } }, 150) }
    private fun closeUsb() { runCatching { usbOut?.close() }; runCatching { usbIn?.close() }; runCatching { usbDev?.close() }; usbOut = null; usbIn = null; usbDev = null }
    private fun close() {
        stopScan(); listOf(timeout, beat, ask, fast, later, unstick, spare).forEach(h::removeCallbacks); bleUp = false; usbOpening = false
        gatt?.let { runCatching { it.disconnect() }; runCatching { it.close() } }; gatt = null; chr = null; mtu = 23
        closeUsb()
        busy = false; if (st != St.OFF) st = St.OFF
        (listOfNotNull(openCmd) + cmds).also { openCmd = null; cmds.clear() }.forEach { it.done(null) }
    }
    companion object {
        const val TAG = "RigLink"; const val SMOOTH_GAP = 8L
        val SERVICE: UUID = UUID.fromString("03B80E5A-EDE8-4B33-A751-6CE34EC4C700")
        val CHAR: UUID = UUID.fromString("7772E5DB-3868-4112-A1A9-F2669D106BF3")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
