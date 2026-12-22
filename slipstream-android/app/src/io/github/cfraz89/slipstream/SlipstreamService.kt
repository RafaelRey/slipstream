package io.github.cfraz89.slipstream

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.IOException

/** Waits for a head unit, gets an iAP channel from it, and runs one session at a time. */
class SlipstreamService : Service() {
    companion object {
        private const val TAG = "slipstream"
        const val CHANNEL = "slipstream"
        const val NOTIFICATION_ID = 1
        /** Turns Slipstream off. */
        const val ACTION_STOP = "io.github.cfraz89.slipstream.STOP"
        const val ACTION_RETRY = "io.github.cfraz89.slipstream.RETRY"
        /** Ends the session and disables its head unit. */
        const val ACTION_DISCONNECT = "io.github.cfraz89.slipstream.DISCONNECT"
        /** Enables [EXTRA_ADDRESS] and connects to it. */
        const val ACTION_ENABLE = "io.github.cfraz89.slipstream.ENABLE"
        const val EXTRA_ADDRESS = "io.github.cfraz89.slipstream.ADDRESS"
        const val ACTION_RESUME = "io.github.cfraz89.slipstream.RESUME"
        const val WAITING = "Ready to connect"
        /** A session's error when we stop it. */
        private const val STOPPED = "Stopped"
        private const val BLOCKED_CHANNEL = "blocked"
        private const val BLOCKED_ID = 4
        private const val OFFER_CHANNEL = "offer"
        private const val OFFER_ID = 5

        /** Page interval for an absent unit; wait before cycling a linked one. */
        private const val OFFER_WAIT_MS = 20_000L
        private const val OFFER_WAIT_MAX_MS = 60_000L
        /** How long a linked unit gets to dial iAP before we dial it. */
        private const val UNIT_DIAL_GRACE_MS = 8_000L
        /** A session on a channel we dialled yields to the unit's own channel within this. */
        private const val DIALLED_SETUP_MS = 6_000L
        private const val MAX_CYCLES = 2
        /** Per [RELINK_WINDOW_MS]. */
        private const val MAX_RELINKS = 3
        private const val RELINK_WINDOW_MS = 30_000L
        private const val RELINK_SETTLE_MS = 15_000L
        /** Per [FAILURE_WINDOW_MS]: about half the rate a unit whose WiFi won't come up fails at. */
        private const val MAX_FAILURES = 3
        private const val FAILURE_WINDOW_MS = 120_000L
        private const val HOLD_MS = 5 * 60_000L
        private const val SCAN_QUIET_MS = 30_000L
        private const val SETUP_CHECK_MS = 5_000L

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
    }

    private val thread = HandlerThread("slipstream")
    private lateinit var notification: Notification.Builder
    private lateinit var handler: Handler
    private lateinit var bluetooth: Bluetooth
    private lateinit var wifi: AccessoryWifi
    private var session: Session? = null
    private var sessionDialled = false
    private var sessionStarted = 0L
    /** Without paging, a unit linked at startup gets only the dial grace. */
    private var offerWait = if (Variant.canPage()) OFFER_WAIT_MS else UNIT_DIAL_GRACE_MS
    private var waitingSince = 0L
    /** 0 when not scanning. */
    private var lastScan = 0L
    private var lastSkipLogged = 0L
    /** Scanning slows a unit reconnecting after a session, relink or retry. */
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
    /** The session's head unit. */
    private var sessionUnit: BluetoothDevice? = null
    /** Disabled units already notified about while linked; they aren't again until they relink. */
    private val offered = HashSet<String>()

    override fun onCreate() {
        super.onCreate()
        Variant.prepare(this)
        Profiles.migrate(this)
        createChannel(this)
        stopAction = action("Disable", ACTION_STOP, 0)
        retryAction = action("Retry", ACTION_RETRY, 1)
        disconnectAction = action("Disconnect", ACTION_DISCONNECT, 2)
        resumeAction = action("Resume", ACTION_RESUME, 4)
        notification = Notification.Builder(this, CHANNEL)
            .setContentTitle(applicationInfo.loadLabel(packageManager))
            .setContentText(WAITING)
            .setSmallIcon(Variant.NOTIFICATION_ICON)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(Variant.openApp(this))
            .setActions(stopAction)
        startForeground(NOTIFICATION_ID, notification.build(), Variant.foregroundServiceTypes())
        Variant.onStatus(this, WAITING, false)

        Native.init(File(filesDir, "homekit.bin").path, Variant.REPORTER)
        thread.start()
        handler = Handler(thread.looper)
        wifi = AccessoryWifi(this, handler)
        AccessoryWifi.reset()
        bluetooth = Bluetooth(this, handler) { socket -> handler.post { accept(socket) } }
        if (!Variant.canPage()) {
            // Units dial iAP only on a fresh link; give it a moment before dialling it ourselves.
            bluetooth.setOnUnitLinked { unit ->
                if (!Profiles.accepts(this, unit.address)) {
                    offer(unit)
                    return@setOnUnitLinked
                }
                if (held()) return@setOnUnitLinked
                // Before Android Auto's wireless setup takes a channel to it.
                Variant.carPlayBusy(this, unit.address)
                gaveUpOn = null
                waitingSince = now()
                offerWait = OFFER_WAIT_MS
                if (session == null) status("${shown(unit)} connected")
                handler.postDelayed({
                    if (session == null && !blocked(unit)) {
                        status("Connecting to ${shown(unit)}")
                        bluetooth.dial(unit)
                    }
                }, UNIT_DIAL_GRACE_MS)
            }
        }
        bluetooth.setOnDisabledFound { unit -> handler.post { offer(unit) } }
        bluetooth.setOnUnitUnlinked { unit ->
            val address = unit.address.uppercase()
            if (offered.remove(address)) {
                Variant.deviceWaiting(this, address, null)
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

    private fun shown(unit: BluetoothDevice): String = Devices.title(this, unit.address, name(unit))

    /** A disabled unit wants to connect: shown in the app, and notified once per link. */
    private fun offer(unit: BluetoothDevice, notify: Boolean = true) {
        val notice = UnitNotice.of(unit.address, shown(unit))
        val name = name(unit)
        Devices.seen(this, notice.address, name)
        Variant.deviceWaiting(this, notice.address, shown(unit))
        if (!offered.add(notice.address) || !notify) return
        Log.i(TAG, "$name is disabled; offering to enable it")
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(OFFER_CHANNEL, "New head units", NotificationManager.IMPORTANCE_HIGH),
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
                .setSmallIcon(Variant.NOTIFICATION_ICON)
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
        val unit = adapter.getRemoteDevice(address)
        Devices.setEnabled(this, address, name(unit), true)
        offered.remove(address.uppercase())
        getSystemService(NotificationManager::class.java).cancel(address.uppercase(), OFFER_ID)
        Variant.deviceWaiting(this, address.uppercase(), null)
        if (session != null) return
        gaveUpOn = null
        cyclesLeft = MAX_CYCLES
        offerWait = OFFER_WAIT_MS
        // A unit that offered while disabled won't offer again on this link.
        waitingSince = now() - offerWait
        if (bluetooth.isLinked(unit)) renewLink(unit) else bluetooth.dial(unit)
    }

    private fun disconnect() {
        val stopping = session ?: return
        val unit = sessionUnit
        session = null
        sessionUnit = null
        Profiles.disconnected(this)
        if (unit != null) {
            Devices.setEnabled(this, unit.address, name(unit), false)
            // Just disconnected by hand, so no notification.
            offer(unit, notify = false)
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
        Variant.onStatus(this, text, retryable)
        show()
    }

    /** Shown in place of the status outside a session. */
    private var setupIssues: Loadable<List<String>> = Loadable.Loading

    private var shown: Notice? = null

    /** Outside a session, mirrors the phone remote's headline and hint. */
    private fun show() = synchronized(notification) {
        val status = SessionStatus.current
        val notice = Notice.of(session != null, applicationInfo.loadLabel(packageManager), status) {
            val pausedFor = Bluetooth.pausedFor.takeIf { ::bluetooth.isInitialized && bluetooth.paused }
            Home.state(this, status.text, status.retryable, pausedFor, setupIssues, Home.enabledUnits(this))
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
            val found = setupIssues.updatedBy(Variant.setupIssues(this@SlipstreamService))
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

    /** True when [unit] has failed too often, holding off connecting for [HOLD_MS]. */
    private fun failed(unit: BluetoothDevice): Boolean {
        failures.addLast(now())
        while (now() - failures.first() >= FAILURE_WINDOW_MS) failures.removeFirst()
        if (failures.size < MAX_FAILURES) return false
        Log.i(TAG, "${failures.size} failed sessions in ${FAILURE_WINDOW_MS / 1000} s; holding off")
        failures.clear()
        heldUntil = now() + HOLD_MS
        handler.removeCallbacks(endHold)
        handler.postDelayed(endHold, HOLD_MS)
        status("Couldn't connect to ${shown(unit)}; trying again in ${HOLD_MS / 60_000} min", true)
        return true
    }

    /** Posts an alerting notification when blocked; the connection one is silent. */
    private fun blocked(unit: BluetoothDevice): Boolean {
        if (held()) return true
        val manager = getSystemService(NotificationManager::class.java)
        val blocker = Variant.blocker(this)
        if (blocker == null) {
            manager.cancel(BLOCKED_ID)
            return false
        }
        status("$blocker; can't connect to ${shown(unit)}", true)
        manager.createNotificationChannel(
            NotificationChannel(BLOCKED_CHANNEL, "Can't connect", NotificationManager.IMPORTANCE_HIGH),
        )
        manager.notify(
            BLOCKED_ID,
            Notification.Builder(this, BLOCKED_CHANNEL)
                .setSmallIcon(Variant.NOTIFICATION_ICON)
                .setContentTitle("Can't connect to ${shown(unit)}")
                .setContentText("$blocker. Start it, then retry.")
                .setOnlyAlertOnce(true)
                .setContentIntent(Variant.openApp(this))
                .setActions(retryAction)
                .build(),
        )
        gaveUpOn = unit
        return true
    }

    private fun retry() {
        heldUntil = 0
        handler.removeCallbacks(endHold)
        cyclesLeft = MAX_CYCLES
        val unit = gaveUpOn ?: bluetooth.headUnit()
        gaveUpOn = null
        if (session != null || unit == null) {
            status(if (session != null) "Already in a session" else WAITING)
            return
        }
        status("Trying ${shown(unit)} again")
        waitingSince = now()
        pendingRelink?.let(handler::removeCallbacks)
        holdScanning()
        relink(unit)
    }

    /** Back to waiting if [unit] hasn't come back, as it may be off or out of range. */
    private fun relink(unit: BluetoothDevice) {
        bluetooth.relink(unit)
        handler.postDelayed({
            if (session == null && pendingRelink == null && !bluetooth.renewing && !bluetooth.isLinked(unit)) {
                status(WAITING)
            }
        }, RELINK_SETTLE_MS)
    }

    private val watch = object : Runnable {
        override fun run() {
            handler.postDelayed(this, 2000)
            // Picks up units enabled or disabled since.
            bluetooth.refreshRecord()
            // The phone remote hides the offer while paused.
            if (bluetooth.paused) offered.forEach { getSystemService(NotificationManager::class.java).cancel(it, OFFER_ID) }
            show()
            val unit = bluetooth.headUnit()
            Variant.carPlayBusy(
                this@SlipstreamService,
                unit?.address?.takeIf {
                    session != null || (bluetooth.isLinked(unit) && Profiles.accepts(this@SlipstreamService, it))
                },
            )
            if (session != null) return
            // Linked before the service started, or still linked after a disconnect.
            bluetooth.linked()?.takeUnless { Profiles.accepts(this@SlipstreamService, it.address) }?.let { offer(it) }
            if (!Variant.canPage()) {
                // Wait for the unit to link. One given up on waits for a relink or Retry.
                val linked = unit != null && bluetooth.isLinked(unit)
                if (linked && gaveUpOn == null) renewLink(unit!!)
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
                return
            }
            if (unit == null) {
                if (now() - waitingSince >= Bluetooth.DISCOVERY_INTERVAL_MS) {
                    bluetooth.discover()
                    waitingSince = now()
                }
                return
            }
            // Paging brings up the phone's profiles, which usually prompts the unit to dial iAP.
            if (now() - waitingSince < offerWait) return
            waitingSince = now()
            if (!Variant.isConnected(unit)) {
                bluetooth.page(unit)
            } else if (Variant.setting(this@SlipstreamService, "relink", "false").toBoolean()) {
                Log.i(TAG, "No iAP channel offered in ${offerWait}ms; cycling the link")
                bluetooth.relink(unit)
                offerWait = minOf(offerWait * 2, OFFER_WAIT_MAX_MS)
            }
        }
    }

    /**
     * For a linked unit that hasn't dialled iAP: renews the link up to [MAX_CYCLES] times, so a
     * non-CarPlay unit can't keep it renewing, then only dials.
     */
    private fun renewLink(unit: BluetoothDevice) {
        if (now() - waitingSince < offerWait) return
        waitingSince = now()
        if (blocked(unit)) return
        holdScanning()
        offerWait = minOf(offerWait * 2, OFFER_WAIT_MAX_MS)
        val dial = {
            status("Connecting to ${shown(unit)}")
            bluetooth.dial(unit)
        }
        if (cyclesLeft == 0 || bluetooth.renewing) return dial()
        status("Resetting connection to ${shown(unit)}")
        bluetooth.renew(unit) { renewed ->
            if (session != null) return@renew
            if (!renewed) return@renew dial()
            cyclesLeft--
            status("Connecting to ${shown(unit)}")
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
        if (session == null && blocked(socket.remoteDevice)) {
            Bluetooth.closeQuietly(socket)
            return
        }
        session?.let { current ->
            // A unit prefers the channel it opened to one we dialled.
            if (sessionDialled && !dialled && now() - sessionStarted < DIALLED_SETUP_MS) {
                Log.i(TAG, "The head unit dialled in; dropping the channel we dialled")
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
        val unit = socket.remoteDevice
        holdScanning()
        status("Connecting to ${shown(unit)}")
        Profiles.connecting(this, unit.address, name(unit))
        val started = Session(this, handler, socket, wifi, { status(it) }, ::promote) { ended ->
            if (session !== ended) return@Session
            if (!ended.streamed && ended.error != null && ended.error != STOPPED) {
                Variant.onFailure(this, ended.failure ?: "Couldn't connect to ${shown(unit)}")
            }
            session = null
            sessionUnit = null
            Profiles.disconnected(this)
            show()
            waitingSince = now()
            holdScanning()
            if (ended.streamed) {
                cyclesLeft = MAX_CYCLES
                failures.clear()
            } else if (ended.error != STOPPED && failed(unit)) {
                return@Session
            }
            // The unit stays linked after a session and only dials iAP on a fresh link.
            if (Profiles.accepts(this, unit.address)) relinkAfterSession(unit)
        }
        session = started
        sessionUnit = unit
        show()
        try {
            started.start(bluetooth.name(), bluetooth.address(), codec())
        } catch (e: IOException) {
            Log.e(TAG, "Could not start a session", e)
            Variant.onFailure(this, "Couldn't connect to ${shown(unit)}")
            Bluetooth.closeQuietly(socket)
            session = null
            sessionUnit = null
            Profiles.disconnected(this)
            show()
        }
    }

    /** Rate-limited so fast-failing sessions can't cycle the link nonstop. */
    private fun relinkAfterSession(unit: BluetoothDevice) {
        while (relinks.isNotEmpty() && now() - relinks.first() >= RELINK_WINDOW_MS) relinks.removeFirst()
        val delay = if (relinks.size < MAX_RELINKS) 0L else relinks.first() + RELINK_WINDOW_MS - now()
        if (delay > 0) status("Trying ${shown(unit)} again in ${(delay + 999) / 1000} s")
        val relink = Runnable {
            pendingRelink = null
            if (session != null) return@Runnable
            relinks.addLast(now())
            status("Resetting connection to ${shown(unit)}")
            relink(unit)
        }
        pendingRelink = relink
        handler.postDelayed(relink, delay)
    }

    private fun codec() = when (Variant.setting(this, "codec", "auto")) {
        "h264" -> Native.CODEC_H264
        "hevc" -> Native.CODEC_HEVC
        else -> Native.CODEC_AUTO
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                Variant.onStopRequested(this)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RETRY -> handler.post(::retry)
            ACTION_DISCONNECT -> {
                Variant.onDisconnectRequested(this)
                handler.post(::disconnect)
            }
            ACTION_ENABLE -> intent.getStringExtra(EXTRA_ADDRESS)?.let { address -> handler.post { enable(address) } }
            ACTION_RESUME -> handler.post {
                Bluetooth.unpause()
                bluetooth.refreshRecord()
                show()
            }
        }
        return Variant.onStartCommand(this, intent)
    }

    /** Once consent for the extra types is granted. */
    fun promote(foregroundServiceTypes: Int) {
        startForeground(NOTIFICATION_ID, notification.build(), foregroundServiceTypes)
    }

    fun promoteAudioCapture(active: Boolean) {
        val types = Variant.foregroundServiceTypes() or
            if (active) android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
        promote(types)
    }

    override fun onDestroy() {
        handler.removeCallbacks(watch)
        handler.removeCallbacks(checkSetup)
        pendingRelink?.let(handler::removeCallbacks)
        handler.post {
            // Cleared first so the session's end callback doesn't relink.
            val stopping = session
            session = null
            if (stopping != null) Profiles.disconnected(this)
            stopping?.stop()
            bluetooth.stop()
            Variant.carPlayBusy(this, null)
            wifi.leave()
            // After the WiFi is released.
            Variant.onServiceDestroyed(this)
            thread.quitSafely()
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
