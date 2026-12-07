package app.skibridge

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.util.Log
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
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val TAG = "SkiBridgeBle"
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
            lastEvent = if (newState == BluetoothProfile.STATE_CONNECTED) "watch linked, waiting for it to subscribe" else "watch link closed"
            if (newState == BluetoothProfile.STATE_DISCONNECTED) synchronized(subscribers) { subscribers.remove(device) }
            // Many phones end a connectable advert when a central connects. The watch's pairing step
            // connects, drops and scans again, so keep advertising all the time.
            main.postDelayed({ restartAdvertising() }, 300)
            main.post { report() }
        }

        override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, c: BluetoothGattCharacteristic) {
            server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, byteArrayOf())
        }

        override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, d: BluetoothGattDescriptor) {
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
                Log.i(TAG, "notifications ${if (enable) "on" else "off"} for ${device.address}")
                lastEvent = if (enable) "watch subscribed" else "watch unsubscribed"
            }
            if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, value)
            main.post { report() }
            if (watchCount() > 0) main.post { onSubscribed?.invoke() }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            main.post { sending = false; pump() }
        }
    }

    var onSubscribed: (() -> Unit)? = null
    @Volatile var lastEvent = "advertising"

    private val advCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) { report() }
        override fun onStartFailure(errorCode: Int) { onState("Advertising failed ($errorCode)") }
    }

    fun start() {
        val adapter = manager.adapter ?: run { onState("No Bluetooth"); return }
        if (!adapter.isEnabled) { onState("Bluetooth is off"); return }
        server = manager.openGattServer(ctx, gattCallback)
        val service = BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        dataChar = BluetoothGattCharacteristic(
            DATA,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ
        )
        dataChar.addDescriptor(BluetoothGattDescriptor(CCCD,
            BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE))
        service.addCharacteristic(dataChar)
        server?.addService(service)

        startAdvertising()
    }

    private fun startAdvertising() {
        val adapter = manager.adapter ?: return
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true).setTimeout(0).build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(SERVICE))   // goes out as AD type 0x07, which the watch scans for
            .build()
        // Like the working ESP32 bridge: UUID in the advert, device name in the scan response
        val scan = AdvertiseData.Builder().setIncludeDeviceName(true).build()
        adapter.bluetoothLeAdvertiser?.startAdvertising(settings, data, scan, advCallback)
            ?: onState("This phone can't advertise BLE")
    }

    private fun restartAdvertising() {
        if (server == null) return
        try { manager.adapter?.bluetoothLeAdvertiser?.stopAdvertising(advCallback) } catch (_: Exception) {}
        startAdvertising()
    }

    fun stop() {
        try { manager.adapter?.bluetoothLeAdvertiser?.stopAdvertising(advCallback) } catch (_: Exception) {}
        server?.close(); server = null
        synchronized(subscribers) { subscribers.clear() }
    }

    fun watchCount(): Int = synchronized(subscribers) { subscribers.size }

    /** Queue packets; they are sent one at a time, each after the previous onNotificationSent. */
    fun send(packets: List<ByteArray>) {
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
        onState((if (n > 0) "Watch connected" else "Waiting for watch") + " ($lastEvent)")
    }
}
