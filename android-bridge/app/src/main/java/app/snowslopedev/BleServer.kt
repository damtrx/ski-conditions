package app.snowslopedev

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * The phone acts as a BLE peripheral. The SuuntoPlus app scans for SERVICE,
 * connects, enables notifications on DATA and receives the packets from Packets.
 */
@SuppressLint("MissingPermission")
class BleServer(private val ctx: Context, private val onState: (String) -> Unit) {
    companion object {
        val SERVICE: UUID = UUID.fromString("6b1f0001-5ce5-4c0a-8d2e-a1b2c3d4e5f6")
        val DATA: UUID = UUID.fromString("6b1f0002-5ce5-4c0a-8d2e-a1b2c3d4e5f6")
        val RX: UUID = UUID.fromString("6b1f0003-5ce5-4c0a-8d2e-a1b2c3d4e5f6")    // watch -> phone (write)
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val TAG = "SnowSlopeBle"
    }

    private val manager = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private var server: BluetoothGattServer? = null
    private lateinit var dataChar: BluetoothGattCharacteristic
    private val subscribers = HashSet<BluetoothDevice>()
    private val main = Handler(Looper.getMainLooper())
    private val queue = ConcurrentLinkedQueue<ByteArray>()
    private var sending = false

    private val gattCallback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            Log.i(TAG, "link ${device.address} state=$newState status=$status")
            val up = newState == BluetoothProfile.STATE_CONNECTED
            lastEvent = if (up) "watch linked, waiting for it to subscribe" else "watch link closed"
            log((if (up) "connect " else "disconnect ") + short(device) + " bond=" + bondName(device) + (if (status != 0) " status=$status" else ""))
            if (!up) synchronized(subscribers) { subscribers.remove(device) }
            // The controller stops a connectable advert when a central connects. The watch's search
            // connects, drops and scans again, so turn the SAME advertising set back on. Starting a new
            // advert would give the phone a new random address, and the watch would lose it.
            main.postDelayed({ resumeAdvertising() }, 300)
            main.post { report() }
        }

        override fun onServiceAdded(status: Int, service: BluetoothGattService?) { if (status != 0) log("service add failed $status") }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) { log("mtu $mtu " + short(device)) }

        override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, c: BluetoothGattCharacteristic) {
            log("read char " + short(device))
            server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, byteArrayOf())
        }

        override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, d: BluetoothGattDescriptor) {
            log("read cccd " + short(device))
            val on = synchronized(subscribers) { device in subscribers }
            val v = if (on) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, v)
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, d: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?
        ) {
            if (d.uuid == CCCD) {
                val enable = value != null && value.isNotEmpty() && (value[0].toInt() and 1) == 1
                synchronized(subscribers) { if (enable) subscribers.add(device) else subscribers.remove(device) }
                if (enable) {
                    lastSent.clear()   // a fresh subscriber gets everything once
                    // linked: stop advertising (it runs at the fast, high-power setting); it comes back when the watch drops
                    main.postDelayed({ if (watchCount() > 0) try { advSet?.enableAdvertising(false, 0, 0) } catch (_: Exception) {} }, 1500)
                }
                Log.i(TAG, "notifications ${if (enable) "on" else "off"} for ${device.address}")
                log((if (enable) "subscribe " else "unsubscribe ") + short(device))
                lastEvent = if (enable) "watch subscribed" else "watch unsubscribed"
            }
            if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, value)
            main.post { report() }
            if (watchCount() > 0) main.post { onSubscribed?.invoke() }
        }

        // Watch -> phone writes (Live.tau has the same kind of characteristic); accept and log them.
        override fun onCharacteristicWriteRequest(device: BluetoothDevice, requestId: Int, c: BluetoothGattCharacteristic,
                                                  prepared: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?) {
            if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
            log("watch wrote ${value?.size ?: 0} B " + short(device))
            value?.takeIf { it.isNotEmpty() }?.let { v -> main.post { onWrite?.invoke(v) } }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            main.post { sending = false; pump() }
        }
    }

    var onSubscribed: (() -> Unit)? = null
    /** Packets the watch writes (type 13 = "Meet me here"). */
    var onWrite: ((ByteArray) -> Unit)? = null
    @Volatile var lastEvent = "advertising"

    private var advSet: AdvertisingSet? = null
    private val events = ArrayDeque<String>()
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun note(e: String) = log(e)
    private fun log(e: String) {
        val line = clock.format(Date()) + " " + e
        synchronized(events) { events.addLast(line); while (events.size > 14) events.removeFirst() }
        main.post { report() }
    }

    private fun short(d: BluetoothDevice) = d.address.takeLast(5)
    private fun bondName(d: BluetoothDevice) = when (d.bondState) {
        BluetoothDevice.BOND_BONDED -> "yes"; BluetoothDevice.BOND_BONDING -> "pairing"; else -> "no"
    }

    private val advCallback = object : AdvertisingSetCallback() {
        override fun onAdvertisingSetStarted(set: AdvertisingSet?, txPower: Int, status: Int) {
            if (status == ADVERTISE_SUCCESS) { advSet = set; log("advertising on") }
            else { onState("Advertising failed ($status)"); log("advertising failed $status") }
        }
        override fun onAdvertisingEnabled(set: AdvertisingSet?, enable: Boolean, status: Int) {
            if (status != ADVERTISE_SUCCESS && status != ADVERTISE_FAILED_ALREADY_STARTED) { log("re-advertise failed $status, new advert"); advSet = null; restartAdvertising() }
        }
        override fun onAdvertisingSetStopped(set: AdvertisingSet?) { if (set == advSet) advSet = null }
    }

    fun start() {
        val adapter = manager.adapter ?: run { onState("No Bluetooth"); return }
        if (!adapter.isEnabled) { onState("Bluetooth is off"); return }
        server = manager.openGattServer(ctx, gattCallback)
        val service = BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        dataChar = BluetoothGattCharacteristic(
            DATA,
            // Same shape as Live.tau's main characteristic: read, write, write-no-response, notify (0x1E)
            BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_READ or
                BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_READ or BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        dataChar.addDescriptor(BluetoothGattDescriptor(CCCD,
            BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE))
        service.addCharacteristic(dataChar)
        service.addCharacteristic(BluetoothGattCharacteristic(RX,
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE))
        server?.addService(service)

        startAdvertising()
    }

    private fun startAdvertising() {
        val adapter = manager.adapter ?: return
        // Legacy, connectable, scannable advert at a fast interval (like the ESP32 bridge's).
        val params = AdvertisingSetParameters.Builder()
            .setLegacyMode(true).setConnectable(true).setScannable(true)
            .setInterval(AdvertisingSetParameters.INTERVAL_LOW)
            .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(SERVICE))   // goes out as AD type 0x07, which the watch scans for
            .build()
        // Like Live.tau (its code, 2026-12-07): only the 128-bit service UUID, empty scan response (null made this phone add its name)
        adapter.bluetoothLeAdvertiser?.startAdvertisingSet(params, data, AdvertiseData.Builder().setIncludeDeviceName(false).build(), null, null, 0, 0, advCallback)
            ?: onState("This phone can't advertise BLE")
    }

    /** Turn the existing advertising set back on: same address, so the watch can find the phone again. */
    private fun resumeAdvertising() {
        if (server == null) return
        val set = advSet ?: return restartAdvertising()
        try { set.enableAdvertising(true, 0, 0) } catch (e: Exception) { restartAdvertising() }
    }

    private fun restartAdvertising() {
        if (server == null) return
        try { manager.adapter?.bluetoothLeAdvertiser?.stopAdvertisingSet(advCallback) } catch (_: Exception) {}
        advSet = null
        startAdvertising()
    }

    fun stop() {
        try { manager.adapter?.bluetoothLeAdvertiser?.stopAdvertisingSet(advCallback) } catch (_: Exception) {}
        advSet = null
        server?.close(); server = null
        synchronized(subscribers) { subscribers.clear() }
    }

    fun watchCount(): Int = synchronized(subscribers) { subscribers.size }

    /** Queue packets; they are sent one at a time, each after the previous onNotificationSent. */
    private val lastSent = HashMap<String, Pair<ByteArray, Long>>()
    /**
     * Battery: send only packets whose content changed, plus each one again every 30 s as a keep-alive
     * (the watch drops friend data after 60 s without news). Key = type, and the index for friends.
     */
    fun sendChanged(packets: List<ByteArray>) {
        val now = System.currentTimeMillis()
        val out = packets.filter { p ->
            val key = if (p.isNotEmpty() && p[0].toInt() == 8 && p.size > 1) "8:${p[1]}" else "${p.firstOrNull()}"
            val last = lastSent[key]
            if (last != null && last.first.contentEquals(p) && now - last.second < 30_000) false
            else { lastSent[key] = p to now; true }
        }
        if (out.isNotEmpty()) send(out)
    }

    fun send(packets: List<ByteArray>) {
        Geek.count("ble_packets", packets.size.toLong())
        main.post { queue.addAll(packets); pump() }
    }

    private fun pump() {
        if (sending) return
        val pkt = queue.poll() ?: return
        val targets = synchronized(subscribers) { subscribers.toList() }
        val s = server ?: return
        if (targets.isEmpty()) { queue.clear(); return }
        sending = true
        for (d in targets) {
            if (Build.VERSION.SDK_INT >= 33) {
                s.notifyCharacteristicChanged(d, dataChar, false, pkt)
            } else {
                @Suppress("DEPRECATION")
                dataChar.value = pkt
                @Suppress("DEPRECATION")
                s.notifyCharacteristicChanged(d, dataChar, false)
            }
        }
        // Safety net if a callback never arrives.
        main.postDelayed({ if (sending) { sending = false; pump() } }, 300)
    }

    private fun report() {
        val n = watchCount()
        val log = synchronized(events) { events.joinToString("\n") }
        onState((if (n > 0) "Watch connected" else "Waiting for watch") + " ($lastEvent)" + if (log.isEmpty()) "" else "\n$log")
    }
}
