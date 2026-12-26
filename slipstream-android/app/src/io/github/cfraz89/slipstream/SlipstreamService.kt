package io.github.cfraz89.slipstream

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.IOException

/** Waits for a device, gets an iAP channel from it, and runs one session at a time. */
class SlipstreamService : Service() {
    companion object {
        private const val TAG = "slipstream"
        const val CHANNEL = "slipstream"
        const val NOTIFICATION_ID = 1
        /** Turns Slipstream off. */
        const val ACTION_STOP = "io.github.cfraz89.slipstream.STOP"
        const val ACTION_RETRY = "io.github.cfraz89.slipstream.RETRY"
        /** Ends the session and holds its device off; see [Disconnected]. */
        const val ACTION_DISCONNECT = "io.github.cfraz89.slipstream.DISCONNECT"
        /** Enables [EXTRA_ADDRESS] and connects to it. */
        const val ACTION_ENABLE = "io.github.cfraz89.slipstream.ENABLE"
        const val EXTRA_ADDRESS = "io.github.cfraz89.slipstream.ADDRESS"
        const val ACTION_RESUME = "io.github.cfraz89.slipstream.RESUME"
        const val WAITING = "Ready to connect"
        const val STARTING = "Starting"
        /** A session's error when we stop it. */
        private const val STOPPED = "Stopped"
        private const val BLOCKED_CHANNEL = "blocked"
        private const val BLOCKED_ID = 4
        private const val OFFER_CHANNEL = "offer"
        private const val OFFER_ID = 5

        /** Wait before renewing a linked device's link. */
        private const val OFFER_WAIT_MS = 20_000L
        private const val OFFER_WAIT_MAX_MS = 60_000L
        /** How long a linked device gets to dial iAP before we dial it. */
        private const val DEVICE_DIAL_GRACE_MS = 8_000L
        /** A session on a channel we dialled yields to the device's own channel within this. */
        private const val DIALLED_SETUP_MS = 6_000L
        /** How long a device disconnected by hand stays unlinked before it may connect again. */
        private const val GONE_MS = 30_000L
        private const val MAX_CYCLES = 2
        /** Per [RELINK_WINDOW_MS]. */
        private const val MAX_RELINKS = 3
        private const val RELINK_WINDOW_MS = 30_000L
        private const val RELINK_SETTLE_MS = 15_000L
        /** Per [FAILURE_WINDOW_MS]: about half the rate a device whose WiFi won't come up fails at. */
        private const val MAX_FAILURES = 3
        private const val FAILURE_WINDOW_MS = 120_000L
        private const val HOLD_MS = 5 * 60_000L
        private const val SCAN_QUIET_MS = 30_000L
        private const val SETUP_CHECK_MS = 5_000L
        private const val EXIT_GRACE_MS = 1_500L

        fun createChannel(context: Context) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Connection", NotificationManager.IMPORTANCE_LOW),
            )
        }

        fun name(device: BluetoothDevice): String = try {
            device.name ?: device.address
        } catch (e: SecurityException) {
            device.address
        }

        private fun now() = SystemClock.elapsedRealtime()

        /** In the foreground; whether devices can reach it is [Listening]. */
        @Volatile var running = false
            private set
    }

    private val thread = HandlerThread("slipstream")
    private lateinit var notification: Notification.Builder
    private lateinit var handler: Handler
    private lateinit var bluetooth: Bluetooth
    private lateinit var wifi: AccessoryWifi
    private var session: Session? = null
    private var sessionDialled = false
    private var sessionStarted = 0L
    /** A device linked at startup gets only the dial grace. */
    private var offerWait = DEVICE_DIAL_GRACE_MS
    private var waitingSince = 0L
    /** 0 when not scanning. */
    private var lastScan = 0L
    private var lastSkipLogged = 0L
    /** Scanning slows a device reconnecting after a session, relink or retry. */
    private var scanQuietUntil = 0L

    private fun holdScanning() {
        scanQuietUntil = now() + SCAN_QUIET_MS
        bluetooth.stopDiscovery()
        lastScan = 0
    }
    /** Bluetooth cycles left before only dialling; refilled by a session that streams. */
    private var cyclesLeft = MAX_CYCLES
    private var gaveUpOn: BluetoothDevice? = null
    /** Relink times within [RELINK_WINDOW_MS], oldest first. */
    private val relinks = ArrayDeque<Long>()
    private var pendingRelink: Runnable? = null
    private lateinit var stopAction: Notification.Action
    private lateinit var retryAction: Notification.Action
    private lateinit var disconnectAction: Notification.Action
    private lateinit var resumeAction: Notification.Action
    /** The session's device. */
    private var sessionDevice: BluetoothDevice? = null
    /** Disabled devices already notified about while linked; they aren't again until they relink. */
    private val offered = HashSet<String>()
    private var disconnected: Disconnected? = null

    private fun disconnected(next: Disconnected?) {
        val before = disconnected
        disconnected = next
        if (before == null || before.address == next?.address) return
        Log.i(TAG, "No longer holding off ${before.address}")
        NearbyDevices.remove(before.address, NearbyDevice.State.DISCONNECTED)
    }

    private fun holdsOff(device: BluetoothDevice) = disconnected?.holdsOff(device.address) == true

    override fun onCreate() {
        super.onCreate()
        Profiles.global(this).edit().putBoolean("linked", false).apply()
        LogFiles.start(this)
        Profiles.migrate(this)
        createChannel(this)
        stopAction = action("Disable", ACTION_STOP, 0)
        retryAction = action("Retry", ACTION_RETRY, 1)
        disconnectAction = action("Disconnect", ACTION_DISCONNECT, 2)
        resumeAction = action("Resume", ACTION_RESUME, 4)
        notification = Notification.Builder(this, CHANNEL)
            .setContentTitle(applicationInfo.loadLabel(packageManager))
            .setContentText(STARTING)
            .setSmallIcon(R.drawable.ic_sl_notify)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(openApp())
            .setActions(stopAction)
        startForeground(NOTIFICATION_ID, notification.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        running = true
        BlockAndroidAutoSwitch.refresh(this)
        storeStatus(WAITING, false)

        Native.init(File(filesDir, "homekit.bin").path, Reports.CORE)
        thread.start()
        handler = Handler(thread.looper)
        wifi = AccessoryWifi(this, handler)
        AccessoryWifi.reset()
        bluetooth = Bluetooth(this, handler) { socket -> handler.post { accept(socket) } }
        // Devices dial iAP only on a fresh link; give it a moment before dialling it ourselves.
        bluetooth.setOnDeviceLinked { device ->
            if (!Profiles.accepts(this, device.address)) {
                offer(device)
                return@setOnDeviceLinked
            }
            if (held()) return@setOnDeviceLinked
            // The watch doesn't run while the phone sleeps, so this may be the first check since it left.
            if (holdsOff(device)) disconnected(disconnected?.next(now(), false, GONE_MS))
            if (holdsOff(device)) return@setOnDeviceLinked
            gaveUpOn = null
            waitingSince = now()
            offerWait = OFFER_WAIT_MS
            if (session == null) status("${shown(device)} connected")
            handler.postDelayed({
                if (session == null && !holdsOff(device) && !blocked(device)) {
                    status("Connecting to ${shown(device)}")
                    bluetooth.dial(device)
                }
            }, DEVICE_DIAL_GRACE_MS)
        }
        bluetooth.setOnDisabledFound { device -> handler.post { offer(device) } }
        bluetooth.setOnDeviceUnlinked { device ->
            val address = device.address.uppercase()
            if (holdsOff(device)) disconnected(disconnected?.next(now(), true, GONE_MS))
            if (offered.remove(address)) {
                NearbyDevices.remove(address, NearbyDevice.State.DISABLED)
                getSystemService(NotificationManager::class.java).cancel(address, OFFER_ID)
            }
            if (session == null && gaveUpOn == null && !bluetooth.renewing && !held()) status(WAITING)
        }
        handler.post {
            bluetooth.start()
            waitingSince = now()
            handler.post(watch)
            handler.post(checkSetup)
        }
    }

    private fun action(title: String, intentAction: String, requestCode: Int): Notification.Action {
        val intent = PendingIntent.getService(
            this, requestCode, Intent(this, SlipstreamService::class.java).setAction(intentAction),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Action.Builder(null, title, intent).build()
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, PhoneRemoteActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun shown(device: BluetoothDevice): String = Devices.title(this, device.address, name(device))

    /** A disabled device wants to connect: shown in the app, and notified once per link. */
    private fun offer(device: BluetoothDevice) {
        val notice = DeviceNotice.of(device.address, shown(device))
        val name = name(device)
        Devices.seen(this, notice.address, name)
        NearbyDevices.put(NearbyDevice(notice.address, shown(device), NearbyDevice.State.DISABLED))
        if (!offered.add(notice.address)) return
        Log.i(TAG, "$name is disabled; offering to enable it")
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(OFFER_CHANNEL, "New devices", NotificationManager.IMPORTANCE_HIGH),
        )
        val enable = PendingIntent.getService(
            this, notice.tag.hashCode(),
            Intent(this, SlipstreamService::class.java).setAction(ACTION_ENABLE).putExtra(EXTRA_ADDRESS, notice.address),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        manager.notify(
            notice.tag,
            OFFER_ID,
            Notification.Builder(this, OFFER_CHANNEL)
                .setSmallIcon(R.drawable.ic_sl_notify)
                .setContentTitle(notice.title)
                .setContentText(notice.text)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setContentIntent(enable)
                .build(),
        )
    }

    private fun enable(address: String) {
        val adapter = getSystemService(android.bluetooth.BluetoothManager::class.java).adapter
        val device = adapter.getRemoteDevice(address)
        Devices.setEnabled(this, address, name(device), true)
        offered.remove(address.uppercase())
        getSystemService(NotificationManager::class.java).cancel(address.uppercase(), OFFER_ID)
        NearbyDevices.remove(address, NearbyDevice.State.DISABLED)
        if (holdsOff(device)) disconnected(null)
        if (session != null) return
        gaveUpOn = null
        cyclesLeft = MAX_CYCLES
        offerWait = OFFER_WAIT_MS
        // A device that offered while disabled won't offer again on this link.
        waitingSince = now() - offerWait
        if (bluetooth.isLinked(device)) renewLink(device) else bluetooth.dial(device)
    }

    private fun disconnect() {
        val stopping = session ?: return
        val device = sessionDevice
        session = null
        sessionDevice = null
        Profiles.disconnected(this)
        if (device != null) {
            Log.i(TAG, "${name(device)} disconnected; holding off until it's been gone ${GONE_MS / 1000} s")
            disconnected(Disconnected(device.address, now()))
            NearbyDevices.put(NearbyDevice(device.address, shown(device), NearbyDevice.State.DISCONNECTED))
        }
        stopping.stop()
        waitingSince = now()
        status(WAITING)
    }

    /** A Live Update while streaming: top of the shade, with a status bar chip. */
    private fun promote(on: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return
        if (Build.VERSION.SDK_INT_FULL < Build.VERSION_CODES_FULL.BAKLAVA_1) return
        synchronized(notification) {
            notification.setRequestPromotedOngoing(on)
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, notification.build())
        }
    }

    /** [retryable] adds a Retry action. */
    fun status(text: String, retryable: Boolean = false) {
        Log.i(TAG, "Status: $text")
        SessionStatus.current = Status(text, retryable)
        storeStatus(text, retryable)
        show()
    }

    private fun storeStatus(text: String, retryable: Boolean) =
        Profiles.global(this).edit().putString("status", text).putBoolean("retryable", retryable).apply()

    /** Shown in place of the status outside a session. */
    private var setupIssues: Loadable<List<String>> = Loadable.Loading

    private var shown: Notice? = null

    /** Outside a session, mirrors the phone remote's headline and hint. */
    private fun show() = synchronized(notification) {
        val status = SessionStatus.current
        val notice = Notice.of(session != null, applicationInfo.loadLabel(packageManager), status) {
            val pausedFor = Bluetooth.pausedFor.takeIf { ::bluetooth.isInitialized && bluetooth.paused }
            Home.state(
                this, status.text, status.retryable, pausedFor, setupIssues, Listening.current, Home.enabledDevices(this),
                disconnected = NearbyDevices.disconnected(NearbyDevices.all)?.name,
            )
        }
        if (notice == shown) return
        shown = notice
        val text = notice.text
        notification.setContentTitle(notice.title).setContentText(text?.substringBefore('\n'))
            .setStyle(text?.takeIf { '\n' in it }?.let { Notification.BigTextStyle().bigText(it) })
            .setActions(
                *notice.actions.map {
                    when (it) {
                        NoticeAction.DISCONNECT -> disconnectAction
                        NoticeAction.RESUME -> resumeAction
                        NoticeAction.RETRY -> retryAction
                        NoticeAction.STOP -> stopAction
                    }
                }.toTypedArray(),
            )
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification.build())
    }

    private val checkSetup = object : Runnable {
        override fun run() {
            handler.postDelayed(this, SETUP_CHECK_MS)
            val found = setupIssues.updatedBy(SetupIssue.of(this@SlipstreamService).map(SetupIssue::blocking))
            if (found != setupIssues) {
                setupIssues = found
                show()
            }
        }
    }

    /** Failed session times within [FAILURE_WINDOW_MS], oldest first. */
    private val failures = ArrayDeque<Long>()
    /** No connecting before this, after [MAX_FAILURES] failures. */
    private var heldUntil = 0L
    private val endHold = Runnable(::retry)

    private fun held() = now() < heldUntil

    /** True when [device] has failed too often, holding off connecting for [HOLD_MS]. */
    private fun failed(device: BluetoothDevice): Boolean {
        failures.addLast(now())
        while (now() - failures.first() >= FAILURE_WINDOW_MS) failures.removeFirst()
        if (failures.size < MAX_FAILURES) return false
        Log.i(TAG, "${failures.size} failed sessions in ${FAILURE_WINDOW_MS / 1000} s; holding off")
        failures.clear()
        heldUntil = now() + HOLD_MS
        handler.removeCallbacks(endHold)
        handler.postDelayed(endHold, HOLD_MS)
        status("Couldn't connect to ${shown(device)}; trying again in ${HOLD_MS / 60_000} min", true)
        return true
    }

    /**
     * Why a session can't start: Slipstream mode needs the shell server for the display, and the CFMOTO
     * won't answer until the real Bluetooth address has been read once.
     */
    private fun blocker(): String? {
        val problem = Shell.problem() ?: return null
        return when {
            // Paired, it can start over the device's WiFi before the display opens.
            SlipstreamMode.isOn(this) -> problem.takeUnless { ServerStarter.paired(this) }
            BluetoothAddress.known(this) -> null
            else -> "$problem, and Slipstream hasn't read the phone's Bluetooth address yet"
        }
    }

    /** Posts an alerting notification when blocked; the connection one is silent. */
    private fun blocked(device: BluetoothDevice): Boolean {
        if (held()) return true
        val manager = getSystemService(NotificationManager::class.java)
        val blocker = blocker()
        if (blocker == null) {
            manager.cancel(BLOCKED_ID)
            return false
        }
        status("$blocker; can't connect to ${shown(device)}", true)
        manager.createNotificationChannel(
            NotificationChannel(BLOCKED_CHANNEL, "Can't connect", NotificationManager.IMPORTANCE_HIGH),
        )
        manager.notify(
            BLOCKED_ID,
            Notification.Builder(this, BLOCKED_CHANNEL)
                .setSmallIcon(R.drawable.ic_sl_notify)
                .setContentTitle("Can't connect to ${shown(device)}")
                .setContentText("$blocker. Start it, then retry.")
                .setOnlyAlertOnce(true)
                .setContentIntent(openApp())
                .setActions(retryAction)
                .build(),
        )
        gaveUpOn = device
        return true
    }

    private fun retry() {
        heldUntil = 0
        handler.removeCallbacks(endHold)
        cyclesLeft = MAX_CYCLES
        val device = gaveUpOn ?: bluetooth.candidate()
        gaveUpOn = null
        if (device != null && holdsOff(device)) disconnected(null)
        if (session != null || device == null) {
            status(if (session != null) "Already in a session" else WAITING)
            return
        }
        status("Trying ${shown(device)} again")
        waitingSince = now()
        pendingRelink?.let(handler::removeCallbacks)
        holdScanning()
        relink(device)
    }

    /** Back to waiting if [device] hasn't come back, as it may be off or out of range. */
    private fun relink(device: BluetoothDevice) {
        bluetooth.renew(device) {}
        handler.postDelayed({
            if (session == null && pendingRelink == null && !bluetooth.renewing && !bluetooth.isLinked(device)) {
                status(WAITING)
            }
        }, RELINK_SETTLE_MS)
    }

    private val watch = object : Runnable {
        override fun run() {
            handler.postDelayed(this, 2000)
            // Picks up devices enabled or disabled since.
            bluetooth.refreshRecord()
            // The phone remote hides the offer while paused.
            if (bluetooth.paused) offered.forEach { getSystemService(NotificationManager::class.java).cancel(it, OFFER_ID) }
            show()
            val device = bluetooth.candidate()
            BlockAndroidAutoSwitch.refresh(this@SlipstreamService)
            if (session != null) return
            disconnected?.let { disconnected(it.next(now(), bluetooth.hasLink(it.address), GONE_MS)) }
            // Linked before the service started, or before it was disabled.
            bluetooth.linked()?.takeUnless { Profiles.accepts(this@SlipstreamService, it.address) }?.let { offer(it) }
            // Wait for the device to link. One given up on waits for a relink or Retry.
            val linked = device != null && bluetooth.isLinked(device)
            if (linked && gaveUpOn == null && !holdsOff(device!!)) renewLink(device)
            if (!linked && !bluetooth.paused && Bluetooth.scanWanted && now() >= scanQuietUntil) {
                if (now() - lastScan >= Bluetooth.DISCOVERY_INTERVAL_MS) {
                    bluetooth.discover()
                    lastScan = now()
                }
            } else {
                if (Bluetooth.scanWanted && now() - lastSkipLogged >= Bluetooth.DISCOVERY_INTERVAL_MS) {
                    Log.i(TAG, "Not scanning: linked $linked, paused ${bluetooth.paused}, quiet ${scanQuietUntil - now()} ms")
                    lastSkipLogged = now()
                }
                if (lastScan != 0L) {
                    bluetooth.stopDiscovery()
                    lastScan = 0
                }
            }
        }
    }

    /**
     * For a linked device that hasn't dialled iAP: renews the link up to [MAX_CYCLES] times, so a
     * non-CarPlay device can't keep it renewing, then only dials.
     */
    private fun renewLink(device: BluetoothDevice) {
        if (now() - waitingSince < offerWait) return
        waitingSince = now()
        if (blocked(device)) return
        holdScanning()
        offerWait = minOf(offerWait * 2, OFFER_WAIT_MAX_MS)
        val dial = {
            status("Connecting to ${shown(device)}")
            bluetooth.dial(device)
        }
        if (cyclesLeft == 0 || bluetooth.renewing) return dial()
        status("Resetting connection to ${shown(device)}")
        bluetooth.renew(device) { renewed ->
            if (session != null) return@renew
            if (!renewed) return@renew dial()
            cyclesLeft--
            status("Connecting to ${shown(device)}")
        }
    }

    private fun accept(socket: BluetoothSocket) {
        val dialled = bluetooth.wasDialled(socket)
        if (!Profiles.accepts(this, socket.remoteDevice.address)) {
            Log.i(TAG, "${socket.remoteDevice} is disabled; refusing it")
            Bluetooth.closeQuietly(socket)
            offer(socket.remoteDevice)
            return
        }
        if (holdsOff(socket.remoteDevice)) {
            Log.i(TAG, "${socket.remoteDevice} was disconnected; refusing it")
            Bluetooth.closeQuietly(socket)
            return
        }
        if (session == null && blocked(socket.remoteDevice)) {
            Bluetooth.closeQuietly(socket)
            return
        }
        session?.let { current ->
            // A device prefers the channel it opened to one we dialled.
            if (sessionDialled && !dialled && now() - sessionStarted < DIALLED_SETUP_MS) {
                Log.i(TAG, "The device dialled in; dropping the channel we dialled")
                session = null
                current.stop()
            } else {
                Log.w(TAG, "Already in a session; refusing ${socket.remoteDevice}")
                Bluetooth.closeQuietly(socket)
                return
            }
        }
        sessionDialled = dialled
        sessionStarted = now()
        offerWait = OFFER_WAIT_MS
        val device = socket.remoteDevice
        holdScanning()
        status("Connecting to ${shown(device)}")
        Profiles.connecting(this, device.address, name(device))
        val address = BluetoothAddress.read(this)
        Reports.log("Phone's Bluetooth address: ${address.summary()}")
        val started = Session(this, handler, socket, wifi, { status(it) }, ::promote) { ended ->
            if (session !== ended) return@Session
            val unauthenticated = when {
                !ended.unauthenticated -> null
                address.real == null -> "${shown(device)} refused CarPlay: couldn't read this phone's Bluetooth address"
                else -> "${shown(device)} failed CarPlay authentication"
            }
            if (!ended.streamed && ended.error != null && ended.error != STOPPED) {
                PhoneRemoteActivity.failed(unauthenticated ?: ended.failure ?: "Couldn't connect to ${shown(device)}")
            }
            session = null
            sessionDevice = null
            Profiles.disconnected(this)
            show()
            waitingSince = now()
            holdScanning()
            if (unauthenticated != null) {
                disconnected(Disconnected(device.address, now()))
                gaveUpOn = device
                status(unauthenticated, true)
                return@Session
            }
            if (ended.streamed) {
                cyclesLeft = MAX_CYCLES
                failures.clear()
            } else if (ended.error != STOPPED && failed(device)) {
                return@Session
            }
            // The device stays linked after a session and only dials iAP on a fresh link.
            if (Profiles.accepts(this, device.address)) relinkAfterSession(device)
        }
        session = started
        sessionDevice = device
        show()
        try {
            started.start(bluetooth.name(), address.real ?: bluetooth.placeholderAddress(), codec())
        } catch (e: IOException) {
            Log.e(TAG, "Could not start a session", e)
            PhoneRemoteActivity.failed("Couldn't connect to ${shown(device)}")
            Bluetooth.closeQuietly(socket)
            session = null
            sessionDevice = null
            Profiles.disconnected(this)
            show()
        }
    }

    /** Rate-limited so fast-failing sessions can't cycle the link nonstop. */
    private fun relinkAfterSession(device: BluetoothDevice) {
        while (relinks.isNotEmpty() && now() - relinks.first() >= RELINK_WINDOW_MS) relinks.removeFirst()
        val delay = if (relinks.size < MAX_RELINKS) 0L else relinks.first() + RELINK_WINDOW_MS - now()
        if (delay > 0) status("Trying ${shown(device)} again in ${(delay + 999) / 1000} s")
        val relink = Runnable {
            pendingRelink = null
            if (session != null) return@Runnable
            relinks.addLast(now())
            status("Resetting connection to ${shown(device)}")
            relink(device)
        }
        pendingRelink = relink
        handler.postDelayed(relink, delay)
    }

    private fun codec() = when (Profiles.setting(this, "codec", "auto")) {
        "h264" -> Native.CODEC_H264
        "hevc" -> Native.CODEC_HEVC
        else -> Native.CODEC_AUTO
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                SlipstreamMode.setListening(this, false)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RETRY -> handler.post(::retry)
            ACTION_DISCONNECT -> {
                PhoneRemoteActivity.home()
                handler.post(::disconnect)
            }
            ACTION_ENABLE -> intent.getStringExtra(EXTRA_ADDRESS)?.let { address -> handler.post { enable(address) } }
            ACTION_RESUME -> handler.post {
                Bluetooth.unpause()
                bluetooth.refreshRecord()
                show()
            }
        }
        // Listens until turned off.
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        Listening.set(this, Loadable.Loading)
        handler.removeCallbacks(watch)
        handler.removeCallbacks(checkSetup)
        pendingRelink?.let(handler::removeCallbacks)
        handler.post {
            disconnected(null)
            // Cleared first so the session's end callback doesn't relink.
            val stopping = session
            session = null
            if (stopping != null) Profiles.disconnected(this)
            stopping?.stop()
            bluetooth.stop()
            BlockAndroidAutoSwitch.refresh(this)
            wifi.leave()
            // After the WiFi is released.
            exitUnlessShown()
            thread.quitSafely()
        }
        super.onDestroy()
    }

    /** Drops the native session, listeners and network requests with the process. */
    private fun exitUnlessShown() {
        PhoneRemoteActivity.close()
        AccessoryWifi.afterShell {
            Shell.unbind()
            Handler(Looper.getMainLooper()).postDelayed({
                // Disabling clears the switch first.
                if (!running && SlipstreamMode.isListening(this)) {
                    Listening.failed(applicationContext, "Slipstream stopped", "Android stopped it")
                }
                val state = ActivityManager.RunningAppProcessInfo()
                ActivityManager.getMyMemoryState(state)
                if (state.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) {
                    return@postDelayed
                }
                LogFiles.stop()
                Process.killProcess(Process.myPid())
            }, EXIT_GRACE_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
