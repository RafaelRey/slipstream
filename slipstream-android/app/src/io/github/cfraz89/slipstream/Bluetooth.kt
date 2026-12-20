package io.github.cfraz89.slipstream

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.ParcelUuid
import android.os.Parcelable
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** iAP listeners, head unit discovery and paging. */
class Bluetooth(
    private val context: Context,
    private val handler: Handler,
    private val onIap: (BluetoothSocket) -> Unit,
) {
    companion object {
        private const val TAG = "slipstream"

        val IAP_DEVICE: UUID = UUID.fromString("00000000-deca-fade-deca-deafdecacafe")
        val IAP_ACCESSORY: UUID = UUID.fromString("00000000-deca-fade-deca-deafdecacaff")
        /** Advertised only; units check EIR for it while bonding. */
        val CARPLAY_DEVICE: UUID = UUID.fromString("2d8d2466-e14d-451c-88bc-7301abea291a")

        private const val RELISTEN_DELAY_MS = 2000L
        private const val LAST_UNIT = "last_unit"

        /** The last unit to link, kept across restarts. */
        fun lastUnit(context: Context): String? = Profiles.global(context).getString(LAST_UNIT, null)
        private const val RELISTEN_OFF_MS = 100L
        const val DISCOVERY_INTERVAL_MS = 15000L
        private const val PROBE_WAIT_MS = 10000L
        private val CAR_CLASSES = setOf(
            BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO,
            BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE,
        )
        private const val PROBE_RETRY_MS = 60000L
        private const val LE_SCAN_MS = 12000L

        /**
         * Scans only while a screen offers pairing; scanning costs battery and interrupts BT audio.
         * Counted, as a recreated remote starts before the old one stops.
         */
        private val remotesShown = AtomicInteger()
        val scanWanted get() = remotesShown.get() > 0

        fun remoteShown(shown: Boolean) {
            if (shown) remotesShown.incrementAndGet() else remotesShown.updateAndGet { maxOf(0, it - 1) }
        }

        /** A linked disabled Android Auto unit, left to Android Auto with our CarPlay records withdrawn. */
        var pausedFor by mutableStateOf<BluetoothDevice?>(null)
            private set
        /** Paused while Android Auto projects to it. */
        var pausedOnAndroidAuto by mutableStateOf(false)
            private set
        /** Unpaused by the user, until it unlinks. */
        @Volatile private var unpaused: String? = null

        fun unpause() {
            unpaused = pausedFor?.address
            pausedFor = null
            pausedOnAndroidAuto = false
        }

        val ANDROID_AUTO: UUID = UUID.fromString("4de17a00-52cb-11e6-bdf4-0800200c9a66")
        /** How long a unit found by a scan keeps the records up. */
        private const val SIGHTING_MS = 120_000L
        /** How long the pause outlasts its unit's unlink, or Android Auto; seeing our records on relink, it dials CarPlay. */
        private const val HOLD_MS = 60_000L

        fun hostsIap(uuids: Array<out Parcelable>?): Boolean =
            uuids?.any { it is ParcelUuid && it.uuid == IAP_ACCESSORY } == true

        fun closeQuietly(socket: BluetoothSocket) {
            try {
                socket.close()
            } catch (ignored: IOException) {
            }
        }
    }

    /**
     * Pinned to the phone's device: the app's own contexts follow it onto the head unit's virtual
     * device, whose id Bluetooth refuses once that's closed.
     */
    private val adapter: BluetoothAdapter =
        (if (Build.VERSION.SDK_INT >= 34) context.createDeviceContext(Context.DEVICE_ID_DEFAULT) else context)
            .getSystemService(BluetoothManager::class.java).adapter
    @Volatile private var lastLinked: BluetoothDevice? = null
    private var onUnitLinked: (BluetoothDevice) -> Unit = {}

    /** Last SDP probe time per address. */
    private val probed = HashMap<String, Long>()
    private var probeUntil = 0L
    /** SDP waits behind a running inquiry, so devices are probed one at a time after it. */
    private val toProbe = ArrayDeque<BluetoothDevice>()
    private var probing: BluetoothDevice? = null
    private val probeTimeout = Runnable {
        probing?.let { Log.i(TAG, "No services from ${it.address} in time") }
        probing = null
        probeUntil = 0
        probeNext()
    }
    @Volatile private var running = false
    private val dialled = ConcurrentHashMap.newKeySet<BluetoothSocket>()
    /** One dial at a time; [stop] closes its socket to abandon it. */
    private val dialLock = Any()
    private var dialling = false
    private var dialSocket: BluetoothSocket? = null
    /** Closed to stop their threads. */
    private val servers = ConcurrentHashMap.newKeySet<BluetoothServerSocket>()
    /** Car devices with a link up, paired or not. */
    private val links = ConcurrentHashMap.newKeySet<String>()
    /** When a scan last found a CarPlay unit that isn't disabled. */
    @Volatile private var sightedAt = 0L
    @Volatile private var recordUp = true
    /** The hold survives restarts. */
    private val holdPrefs = context.getSharedPreferences("pause", Context.MODE_PRIVATE)
    /** The paused unit that last unlinked, held until [heldUntil], wall clock. */
    @Volatile private var held: String? = holdPrefs.getString("held", null)
    @Volatile private var heldUntil = holdPrefs.getLong("until", 0L)

    private fun hold(address: String?, until: Long) {
        held = address
        heldUntil = until
        holdPrefs.edit().putString("held", address).putLong("until", until).apply()
    }

    val paused get() = !recordUp

    /** Only while no other unit, linked or found, isn't disabled. */
    private fun pauseFor(): BluetoothDevice? {
        val linked = links.map(adapter::getRemoteDevice)
        if (linked.any { !Devices.disabled(context, it.address) }) return null
        if (SystemClock.elapsedRealtime() - sightedAt < SIGHTING_MS) return null
        val now = System.currentTimeMillis()
        held?.let {
            // Projecting over WiFi, the unit drops its link; it relinks once Android Auto ends.
            if (projecting) hold(it, now + HOLD_MS) else if (now >= heldUntil) hold(null, 0L)
        }
        val candidates = linked + listOfNotNull(held?.let(adapter::getRemoteDevice))
        return candidates.firstOrNull {
            it.address != unpaused && (Devices.androidAuto(context, it.address) || advertisesAndroidAuto(it.uuids))
        }
    }

    private fun advertisesAndroidAuto(uuids: Array<out Parcelable>?) =
        uuids?.any { it is ParcelUuid && it.uuid == ANDROID_AUTO } == true

    private fun noteAndroidAuto(device: BluetoothDevice) {
        if (advertisesAndroidAuto(device.uuids)) Devices.sawAndroidAuto(context, device.address, "advertised")
    }

    @Volatile private var projecting = false

    /** Withdraws or restores the records to match [pauseFor]. */
    @Synchronized
    fun refreshRecord() {
        val now = Variant.nativeAndroidAuto(context)
        if (now != projecting) Log.i(TAG, "Android Auto ${if (now) "projecting" else "stopped"}; linked $links")
        projecting = now
        if (projecting) links.forEach { Devices.sawAndroidAuto(context, it, "projected") }
        val unit = pauseFor()
        if (unit?.address != pausedFor?.address) pausedFor = unit
        val onAndroidAuto = unit != null && projecting
        if (onAndroidAuto != pausedOnAndroidAuto) pausedOnAndroidAuto = onAndroidAuto
        val wanted = unit == null
        if (wanted == recordUp) return
        recordUp = wanted
        Log.i(TAG, if (wanted) "Restoring our CarPlay records" else "Pausing for ${unit!!.address}, a disabled Android Auto unit")
        if (!wanted) {
            for (server in servers) {
                try {
                    server.close()
                } catch (ignored: IOException) {
                }
            }
        }
    }

    fun start() {
        running = true
        setLinked(null)
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_PAIRING_REQUEST)
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            addAction(BluetoothDevice.ACTION_UUID)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            priority = IntentFilter.SYSTEM_HIGH_PRIORITY
        }
        context.registerReceiver(receiver, filter, null, handler, Context.RECEIVER_EXPORTED)
        // Listeners retry until the adapter is on.
        listen(IAP_DEVICE, "Wireless iAP", onIap)
        listen(CARPLAY_DEVICE, "CarPlay", ::closeQuietly)
        findConnectedUnit(BluetoothProfile.HEADSET)
        findConnectedUnit(BluetoothProfile.A2DP)
        @Suppress("DEPRECATION")
        if (adapter.isEnabled) Variant.makeDiscoverable(adapter) else adapter.enable()
    }

    /** Whether the phone opened this channel. */
    fun wasDialled(socket: BluetoothSocket) = dialled.remove(socket)

    /** A unit already connected at startup gives no ACL broadcast. */
    private fun findConnectedUnit(profile: Int) {
        adapter.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(which: Int, proxy: BluetoothProfile) {
                try {
                    for (device in proxy.connectedDevices) {
                        if (!isTarget(device)) continue
                        links.add(device.address)
                        noteAndroidAuto(device)
                        if (Devices.disabled(context, device.address)) {
                            onUnitLinked(device)
                        } else if (lastLinked == null) {
                            Log.i(TAG, "Head unit ${device.address} is connected")
                            setLinked(device)
                        }
                    }
                    refreshRecord()
                } catch (e: SecurityException) {
                    Log.w(TAG, "Can't list connected devices: ${e.message}")
                }
                adapter.closeProfileProxy(which, proxy)
            }

            override fun onServiceDisconnected(which: Int) {}
        }, profile)
    }

    fun setOnUnitLinked(listener: (BluetoothDevice) -> Unit) {
        onUnitLinked = listener
    }

    private var onDisabledFound: (BluetoothDevice) -> Unit = {}

    /** A scan found a paired unit that's disabled. */
    fun setOnDisabledFound(listener: (BluetoothDevice) -> Unit) {
        onDisabledFound = listener
    }

    private var onUnitUnlinked: (BluetoothDevice) -> Unit = {}

    fun setOnUnitUnlinked(listener: (BluetoothDevice) -> Unit) {
        onUnitUnlinked = listener
    }

    /** The head unit on the link, enabled or not. */
    fun linked(): BluetoothDevice? = lastLinked

    fun stop() {
        synchronized(dialLock) {
            running = false
            dialSocket?.let(::closeQuietly)
        }
        pausedFor = null
        pausedOnAndroidAuto = false
        try {
            context.unregisterReceiver(receiver)
        } catch (ignored: IllegalArgumentException) {
        }
        for (server in servers) {
            try {
                server.close()
            } catch (ignored: IOException) {
            }
        }
        servers.clear()
    }

    fun name(): String? = adapter.name

    fun address(): String? = Variant.bluetoothAddress(context, adapter)

    /** Re-registers whenever the adapter comes back. */
    private fun listen(uuid: UUID, name: String, onAccept: (BluetoothSocket) -> Unit) {
        val thread = Thread({
            while (running) {
                if (!recordUp) {
                    try {
                        Thread.sleep(RELISTEN_OFF_MS)
                    } catch (e: InterruptedException) {
                        return@Thread
                    }
                    continue
                }
                try {
                    adapter.listenUsingRfcommWithServiceRecord(name, uuid).use { server ->
                        servers.add(server)
                        Log.i(TAG, "Listening for $name")
                        while (running && recordUp) {
                            val socket = server.accept()
                            Log.i(TAG, "$name connection from ${socket.remoteDevice}")
                            onAccept(socket)
                        }
                    }
                } catch (e: IOException) {
                    if (recordUp) Log.w(TAG, "$name listener ended: ${e.message}")
                } catch (e: SecurityException) {
                    Log.w(TAG, "$name listener ended: ${e.message}")
                }
                if (!recordUp) continue
                try {
                    // After a Bluetooth cycle the unit relinks within a second and won't dial in
                    // if our SDP record isn't back yet.
                    Thread.sleep(if (adapter.isEnabled) RELISTEN_DELAY_MS else RELISTEN_OFF_MS)
                } catch (e: InterruptedException) {
                    return@Thread
                }
            }
        }, "slipstream-$name")
        thread.isDaemon = true
        thread.start()
    }

    fun headUnit(): BluetoothDevice? {
        if (!adapter.isEnabled) return null
        // The last to link is the one in range.
        lastLinked?.takeIf(::accepted)?.let { return it }
        val bonded = adapter.bondedDevices.filter(::accepted)
        // A unit drops Bluetooth once CarPlay is on WiFi.
        val last = lastUnit(context)
        return bonded.firstOrNull { it.address == last } ?: bonded.firstOrNull { inProfile(it) } ?:
            bonded.firstOrNull { isTarget(it) }
    }

    private fun accepted(device: BluetoothDevice) = Profiles.accepts(context, device.address)

    private fun inProfile(device: BluetoothDevice) = Profiles.profileOf(context, device.address) != null

    /** Some units hide iAP from SDP and call themselves headphones; once one has dialled us, it's [Devices.known]. */
    private fun isTarget(device: BluetoothDevice): Boolean =
        inProfile(device) || hostsIap(device.uuids) || Devices.known(context, device.address)

    /** For unbonded units. */
    fun discover() {
        if (adapter.isEnabled && !adapter.isDiscovering && probing == null && toProbe.isEmpty() &&
            SystemClock.elapsedRealtime() >= probeUntil
        ) {
            Log.i(TAG, "Scanning for head units")
            adapter.startDiscovery()
            startLeScan()
        }
    }

    fun stopDiscovery() {
        if (adapter.isDiscovering) adapter.cancelDiscovery()
        toProbe.clear()
        stopLeScan()
    }

    // Logs BLE advertisements, to find something a filtered background scan could match.
    private var leScanning = false
    private val leSeen = HashSet<String>()
    private val stopLe = Runnable { stopLeScan() }

    private val leCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val record = result.scanRecord ?: return
            val services = record.serviceUuids.orEmpty().joinToString()
            val data = record.serviceData.orEmpty().entries.joinToString { (k, v) -> "$k=${hex(v)}" }
            val makers = record.manufacturerSpecificData
            val maker = (0 until (makers?.size() ?: 0)).joinToString {
                "0x%04x=%s".format(makers!!.keyAt(it), hex(makers.valueAt(it)))
            }
            // Anonymous manufacturer-only beacons from phones and tags.
            if (services.isEmpty() && data.isEmpty() && record.deviceName == null) return
            // Once per device per scan; payloads rotate.
            if (!leSeen.add(result.device.address)) return
            Log.i(
                TAG,
                "BLE ${result.device.address} (${record.deviceName}) rssi ${result.rssi}, " +
                    "services [$services], service data [$data], manufacturer [$maker]",
            )
        }

        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "BLE scan failed: $errorCode")
            leScanning = false
        }
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    private fun startLeScan() {
        if (leScanning) return
        val scanner = adapter.bluetoothLeScanner ?: return
        leSeen.clear()
        try {
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), leCallback)
            leScanning = true
            handler.postDelayed(stopLe, LE_SCAN_MS)
        } catch (e: SecurityException) {
            Log.w(TAG, "No BLE scan: ${e.message}")
        }
    }

    private fun stopLeScan() {
        handler.removeCallbacks(stopLe)
        if (!leScanning) return
        leScanning = false
        try {
            adapter.bluetoothLeScanner?.stopScan(leCallback)
        } catch (ignored: SecurityException) {
        } catch (ignored: IllegalStateException) {
        }
    }

    /** Audio/video devices go first. */
    private fun queueProbe(device: BluetoothDevice, audioVideo: Boolean) {
        val last = probed[device.address]
        if (last != null && SystemClock.elapsedRealtime() - last < PROBE_RETRY_MS) return
        if (toProbe.any { it.address == device.address } || probing?.address == device.address) return
        if (audioVideo) toProbe.addFirst(device) else toProbe.addLast(device)
    }

    private fun probeNext() {
        if (probing != null || adapter.isDiscovering) return
        val device = toProbe.removeFirstOrNull() ?: return
        val now = SystemClock.elapsedRealtime()
        probed[device.address] = now
        probeUntil = now + PROBE_WAIT_MS
        probing = device
        Log.i(TAG, "Asking ${device.address} (${device.name}) for its services")
        handler.postDelayed(probeTimeout, PROBE_WAIT_MS)
        if (!device.fetchUuidsWithSdp()) probeTimeout.run()
    }

    /** Bonds only on the platform build; on a phone the user pairs, and two bonds fail both. */
    private fun pair(device: BluetoothDevice) {
        if (!Devices.disabled(context, device.address)) {
            sightedAt = SystemClock.elapsedRealtime()
            refreshRecord()
        }
        if (!Variant.canPage()) {
            Log.i(TAG, "Found head unit ${device.address} (${device.name}); offering to pair")
            Variant.carPlayFound(device)
            return
        }
        Log.i(TAG, "Found head unit ${device.address} (${device.name}); pairing")
        adapter.cancelDiscovery()
        device.createBond()
    }

    /** While a [renew] has the unit's link down. */
    @Volatile var renewing = false
        private set

    /** Off the main thread, which it can hold for seconds; [done] runs on it. */
    fun renew(device: BluetoothDevice, done: (Boolean) -> Unit) {
        renewing = true
        Thread({
            val renewed = Variant.renewLink(device)
            handler.post {
                renewing = false
                done(renewed)
            }
        }, "slipstream-renew").start()
    }

    /** So the head unit offers a fresh iAP channel. */
    fun relink(device: BluetoothDevice) {
        Log.i(TAG, "Relinking ${device.address}")
        when {
            !Variant.canPage() -> renew(device) {}
            Variant.isConnected(device) -> {
                Variant.disconnect(device)
                handler.postDelayed({ Variant.connect(device) }, 1000)
            }
            else -> Variant.connect(device)
        }
    }

    /** For units that won't dial in when we can't page them. */
    fun dial(device: BluetoothDevice) {
        synchronized(dialLock) {
            if (!running || dialling) return
            dialling = true
        }
        val thread = Thread({
            Log.i(TAG, "Dialling ${device.address}'s iAP service")
            var socket: BluetoothSocket? = null
            var handed = false
            try {
                adapter.cancelDiscovery()
                val created = device.createRfcommSocketToServiceRecord(IAP_ACCESSORY)
                socket = created
                synchronized(dialLock) {
                    if (!running) return@Thread
                    dialSocket = created
                }
                created.connect()
                synchronized(dialLock) {
                    if (!running) return@Thread
                    Log.i(TAG, "iAP channel dialled to ${device.address}")
                    dialled.add(created)
                    onIap(created)
                    handed = true
                }
            } catch (e: IOException) {
                Log.w(TAG, "Dialling ${device.address} failed: ${e.message}")
            } catch (e: SecurityException) {
                Log.w(TAG, "Dialling ${device.address} failed: ${e.message}")
            } finally {
                // A failed socket holds the channel until collected.
                if (!handed) socket?.let(::closeQuietly)
                synchronized(dialLock) {
                    dialSocket = null
                    dialling = false
                }
            }
        }, "slipstream-dial")
        thread.isDaemon = true
        thread.start()
    }

    private fun setLinked(device: BluetoothDevice?) {
        lastLinked = device
        if (device != null) Profiles.global(context).edit().putString(LAST_UNIT, device.address).apply()
        // A scan slows the unit's SDP lookup and iAP setup.
        if (device != null) stopDiscovery()
        Variant.onLinked(context, device != null)
    }

    fun isLinked(device: BluetoothDevice) = device == lastLinked

    fun page(device: BluetoothDevice) {
        if (!Variant.isConnected(device)) {
            Log.i(TAG, "Paging ${device.address}")
            Variant.connect(device)
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            try {
                handle(intent)
            } catch (e: IllegalArgumentException) {
                // Samsung's stack can reject a device it just reported.
                Log.w(TAG, "Bluetooth ${intent.action} failed", e)
            }
        }

        private fun handle(intent: Intent) {
            // Re-made from the adapter, as one unparcelled from an intent carries the app's device.
            val device = intent.getParcelableExtra(
                BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java,
            )?.let { adapter.getRemoteDevice(it.address) }
            when (intent.action) {
                BluetoothDevice.ACTION_ACL_CONNECTED, BluetoothDevice.ACTION_ACL_DISCONNECTED -> device?.let {
                    if (intent.action == BluetoothDevice.ACTION_ACL_DISCONNECTED) {
                        links.remove(it.address)
                        if (it.address == unpaused) unpaused = null
                        if (it.address == pausedFor?.address) hold(it.address, System.currentTimeMillis() + HOLD_MS)
                    } else if (isTarget(it) || it.bluetoothClass?.deviceClass in CAR_CLASSES) {
                        links.add(it.address)
                        noteAndroidAuto(it)
                    }
                    refreshRecord()
                }
            }
            when (intent.action) {
                // Dialling or cycling Bluetooth mid-pairing breaks it.
                BluetoothDevice.ACTION_ACL_CONNECTED -> if (device != null && isTarget(device) &&
                    device.bondState == BluetoothDevice.BOND_BONDED
                ) {
                    setLinked(device)
                    onUnitLinked(device)
                }
                // Bonded on a link that came up while pairing.
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> if (device != null &&
                    intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1) ==
                    BluetoothDevice.BOND_BONDED && isTarget(device)
                ) {
                    setLinked(device)
                    onUnitLinked(device)
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> if (device != null) {
                    if (device == lastLinked) setLinked(null)
                    onUnitUnlinked(device)
                }
                BluetoothAdapter.ACTION_STATE_CHANGED ->
                    if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) ==
                        BluetoothAdapter.STATE_ON
                    ) {
                        Variant.makeDiscoverable(adapter)
                    }
                BluetoothDevice.ACTION_PAIRING_REQUEST ->
                    if (device != null && Variant.confirmPairing(device, intent) &&
                        isOrderedBroadcast
                    ) {
                        abortBroadcast()
                    }
                // iAP is RFCOMM, and SDP on an LE-only device runs GATT discovery.
                BluetoothDevice.ACTION_FOUND -> {
                    if (device == null) return
                    if (device.bondState == BluetoothDevice.BOND_BONDED) {
                        if (isTarget(device) && Devices.disabled(context, device.address)) onDisabledFound(device)
                        return
                    }
                    if (device.bondState != BluetoothDevice.BOND_NONE ||
                        (device.type != BluetoothDevice.DEVICE_TYPE_CLASSIC && device.type != BluetoothDevice.DEVICE_TYPE_DUAL)
                    ) {
                        return
                    }
                    // EIR UUIDs. Many units leave them empty.
                    val eir = device.uuids
                    val cls = intent.getParcelableExtra(BluetoothDevice.EXTRA_CLASS, BluetoothClass::class.java)
                    Log.i(
                        TAG,
                        "Found ${device.address} (${device.name}), class ${cls?.deviceClass?.let { "0x%04x".format(it) }}, " +
                            "EIR services ${eir?.contentToString() ?: "none"}",
                    )
                    when {
                        // Known units are offered even when SDP comes back empty, as some always do.
                        inProfile(device) || hostsIap(eir) || Devices.known(context, device.address) -> pair(device)
                        cls?.deviceClass in CAR_CLASSES -> {
                            // Likely a head unit: stop the scan to probe it now.
                            queueProbe(device, true)
                            adapter.cancelDiscovery()
                        }
                        else -> queueProbe(device, cls?.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO)
                    }
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> probeNext()
                BluetoothDevice.ACTION_UUID -> {
                    if (device == null) return
                    val uuids = intent.getParcelableArrayExtra(BluetoothDevice.EXTRA_UUID)
                    Log.i(
                        TAG,
                        "Services of ${device.address}: " +
                            (uuids?.contentToString() ?: "none"),
                    )
                    if (advertisesAndroidAuto(uuids)) Devices.sawAndroidAuto(context, device.address, "advertised")
                    if (device.address == probing?.address) {
                        handler.removeCallbacks(probeTimeout)
                        probing = null
                        probeUntil = 0
                    }
                    if (device.bondState == BluetoothDevice.BOND_NONE && hostsIap(uuids)) {
                        pair(device)
                    }
                    probeNext()
                }
            }
        }
    }
}
