package io.github.cfraz89.slipstream

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.provider.Settings
import android.util.Log

/**
 * Pairs with the phone's own wireless debugging. The code from Android's "Pair device with pairing
 * code" dialog comes from [PairingReader] when it's on, else through a notification, as Settings
 * covers Slipstream.
 */
object Pairing {
    private const val CHANNEL = "pairing"
    private const val ID = 7
    private const val KEY_CODE = "code"
    private const val FIND_MS = 10_000L

    enum class Step {
        IDLE,

        /** The user is turning [PairingReader] on; pairing carries on once it's running. */
        AWAITING_READER,
        AWAITING_CODE,
        PAIRING,

        /** Paired; starting the service. */
        STARTING,
    }

    enum class Event { AWAIT_READER, BEGIN, CODE, FAILED, PAIRED, STARTED }

    /** A code while one is being tried is ignored. */
    fun next(step: Step, event: Event): Step = when (event) {
        Event.AWAIT_READER -> Step.AWAITING_READER
        Event.BEGIN -> Step.AWAITING_CODE
        Event.CODE -> if (step == Step.PAIRING || step == Step.STARTING) step else Step.PAIRING
        Event.FAILED -> Step.AWAITING_CODE
        Event.PAIRED -> Step.STARTING
        Event.STARTED -> Step.IDLE
    }

    @Volatile var step = Step.IDLE
        private set

    /** Whether [event] took; only an ignored code doesn't. */
    @Synchronized
    private fun on(event: Event): Boolean {
        val was = step
        step = next(was, event)
        return step != was || event != Event.CODE
    }

    val busy get() = step == Step.PAIRING || step == Step.STARTING

    /** For [PairingReader]: a code is wanted. */
    val waiting get() = step == Step.AWAITING_CODE || step == Step.PAIRING

    val beginWhenReading get() = step == Step.AWAITING_READER

    fun awaitReader() {
        on(Event.AWAIT_READER)
    }

    /** Counts [begin]s, so [PairingReader] drives Settings once for each. */
    @Volatile var attempt = 0
        private set

    /** A wrong code stays on screen; tried once. */
    @Volatile private var tried: String? = null

    fun begin(context: Context) {
        on(Event.BEGIN)
        tried = null
        attempt++
        if (ServerStarter.canWriteSettings(context)) ServerStarter.enableDebugging(context)
        val text = if (PairingReader.on(context)) {
            "Slipstream opens the pairing dialog and reads the code. If it doesn't, enter the code here"
        } else {
            "Tap \"Pair device with pairing code\", then enter the code here"
        }
        show(context, "Pair with wireless debugging", text, true)
        openWirelessDebugging(context)
    }

    fun openWirelessDebugging(context: Context) {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                .putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
                .apply { if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) },
        )
    }

    fun received(context: Context, code: String) {
        if (code == tried || !on(Event.CODE)) return
        tried = code
        Thread({ pair(context, code) }, "slipstream-pair").start()
    }

    private fun show(context: Context, title: String, text: String, askCode: Boolean) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Pairing", NotificationManager.IMPORTANCE_HIGH))
        val builder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_sl_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
        if (askCode) {
            val reply = PendingIntent.getBroadcast(
                context, 0, Intent(context, CodeReceiver::class.java),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val input = RemoteInput.Builder(KEY_CODE).setLabel("Pairing code").build()
            builder.addAction(
                Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_sl_notify), "Enter code", reply)
                    .addRemoteInput(input)
                    .build(),
            ).setOngoing(true)
        } else {
            builder.setAutoCancel(true).setTimeoutAfter(15_000)
        }
        manager.notify(ID, builder.build())
    }

    private fun pair(context: Context, code: String) {
        show(context, "Pairing…", "Looking for wireless debugging", false)
        val port = Adb.discover(context, Adb.PAIRING, FIND_MS)
        val error = when {
            port != null -> Adb.pair(Adb.key(context), port, code, "Slipstream")
            !ServerStarter.wirelessDebugging(context) -> "Wireless debugging is off"
            else -> "Couldn't find wireless debugging's pairing service. Keep the pairing dialog open " +
                "while entering the code, stay on Wi-Fi, and turn off any VPN."
        }
        if (error != null) {
            Log.w("slipstream", "Pairing failed on port $port: $error")
            on(Event.FAILED)
            show(context, "Pairing failed", error, true)
            return
        }
        on(Event.PAIRED)
        ServerStarter.setPaired(context, true)
        show(context, "Paired", "Starting Slipstream's service", false)
        // While the reader is bound, which lets the app start activities from the background.
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        PairingReader.disable()
        val started = ServerStarter.start(context)
        on(Event.STARTED)
        show(
            context,
            if (started) "Slipstream is ready" else "Paired",
            if (started) "Wireless debugging is set up" else (ServerStarter.lastError ?: "Couldn't start the service"),
            false,
        )
    }

    class CodeReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_CODE)?.toString()?.trim()
            if (code.isNullOrEmpty() || busy) return
            // Longer than a receiver may block; replying to a notification keeps the process up meanwhile.
            tried = null
            received(context.applicationContext, code)
        }
    }
}
