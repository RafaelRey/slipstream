package io.github.cfraz89.slipstream

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import io.github.cfraz89.slipstream.aa.AndroidAuto

/** Asked before [SetupStep.onClick], which it replaces. */
class Ask(val title: String, val text: String, val yes: String, val onYes: () -> Unit, val no: String, val onNo: () -> Unit)

class SetupStep(
    val issue: SetupIssue,
    val action: String,
    val help: Help,
    val ask: Ask? = null,
    val busy: Boolean = false,
    val onClick: () -> Unit,
)

object SetupActions {
    const val REQUEST_PERMISSIONS = 1

    /** For the weather and the bar's network type; not setup issues. */
    private val OPTIONAL_PERMISSIONS = arrayOf(
        Manifest.permission.ACCESS_COARSE_LOCATION,
        Manifest.permission.READ_PHONE_STATE,
    )

    @Volatile private var settingUp = false
    @Volatile private var optionalTried = false
    @Volatile var grantTried = false
        private set
    @Volatile private var bluetoothTappedAt = 0L
    private const val BLUETOOTH_MS = 10_000L

    fun steps(activity: Activity): Loadable<List<SetupStep>> = SetupIssue.of(activity).map { issues -> issues.map { step(activity, it) } }

    private fun step(activity: Activity, issue: SetupIssue): SetupStep = when (issue) {
        SetupIssue.DEVELOPER_OPTIONS -> SetupStep(issue, "Open", SetupHelp.developerOptions) {
            open(activity, Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
        }
        SetupIssue.WIRELESS_DEBUGGING -> SetupStep(issue, "Open", SetupHelp.wirelessDebugging) {
            Pairing.openWirelessDebugging(activity)
        }
        SetupIssue.NOT_PAIRED -> SetupStep(
            issue, "Pair", SetupHelp.pair,
            if (PairingReader.on(activity) || PairingReader.canEnable(activity)) null else readCode(activity),
            busy = Pairing.busy,
        ) {
            PairingReader.enable(activity)
            Pairing.begin(activity)
        }
        SetupIssue.SERVER_STOPPED -> SetupStep(issue, "Start", SetupHelp.serverStopped(ServerStarter.lastError)) {
            Thread({ ServerStarter.start(activity.applicationContext) }, "slipstream-server-start").start()
        }
        SetupIssue.ANDROID_AUTO_MISSING -> SetupStep(issue, "Install", SetupHelp.installAndroidAuto) {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${AndroidAuto.PACKAGE}")))
        }
        SetupIssue.ANDROID_AUTO_SERVER -> SetupStep(issue, "Open", SetupHelp.headUnitServer) {
            activity.startActivity(AndroidAuto.settings())
        }
        SetupIssue.PERMISSIONS -> SetupStep(issue, "Allow", SetupHelp.permissions) {
            activity.requestPermissions(SettingsActivity.PERMISSIONS, REQUEST_PERMISSIONS)
        }
        SetupIssue.USB_DEBUGGING -> SetupStep(issue, "Turn on", SetupHelp.usbDebugging) {
            if (!ServerStarter.keepAdb(activity)) {
                open(activity, Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            }
        }
        SetupIssue.INPUT_BLOCKED -> SetupStep(issue, "Open", SetupHelp.inputBlocked) {
            open(activity, Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        }
        SetupIssue.BLOCK_REFUSED -> SetupStep(issue, "Open", SetupHelp.blockRefused) {
            open(activity, Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        }
        SetupIssue.BLUETOOTH_OFF -> SetupStep(
            issue, "Turn on", SetupHelp.bluetooth,
            busy = System.currentTimeMillis() - bluetoothTappedAt < BLUETOOTH_MS,
        ) {
            if (Shell.available()) {
                // Until the list rechecks, which drops the issue once it's on.
                bluetoothTappedAt = System.currentTimeMillis()
                Thread({ Shell.enableBluetooth() }, "slipstream-bluetooth").start()
            } else if (!granted(activity, arrayOf(Manifest.permission.BLUETOOTH_CONNECT))) {
                // The enable prompt needs it.
                activity.requestPermissions(SettingsActivity.PERMISSIONS, REQUEST_PERMISSIONS)
            } else {
                activity.startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            }
        }
        // App exclusion is in the VPN app; Android's VPN page only has on/off.
        SetupIssue.TAILSCALE -> SetupStep(issue, "Tailscale", SetupHelp.tailscale) {
            activity.packageManager.getLaunchIntentForPackage(SetupIssue.TAILSCALE_PACKAGE)?.let(activity::startActivity)
        }
        SetupIssue.VPN -> SetupStep(issue, "VPN", SetupHelp.vpn) {
            open(activity, Intent(Settings.ACTION_VPN_SETTINGS))
        }
    }

    /** Some skins drop the specific settings pages. */
    private fun open(activity: Activity, intent: Intent) {
        try {
            activity.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            activity.startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun readCode(activity: Activity) = Ask(
        "Pair automatically",
        "Automatic pairing opens the pairing dialog and reads the code, so Slipstream's accessibility " +
            "service has to be on. Enable it on the next screen. It turns itself off once paired.\n\n" +
            "If the switch is greyed out, open Slipstream's App info, tap ⋮, and allow restricted settings.",
        "Enable", {
            Pairing.awaitReader()
            PairingReader.open(activity)
        },
        "Pair Manually", { Pairing.begin(activity) },
    )

    /**
     * Grants permissions through the shell server, then calls [done] on the main
     * thread. Optional permissions are tried once per process so a refusal can't loop.
     */
    fun autoSetUp(activity: Activity, done: () -> Unit) {
        val grant = !SetupIssue.permissionsGranted(activity)
        // Now playing needs a notification listener to see media sessions.
        val media = ComponentName(activity, "io.github.cfraz89.slipstream.launcher.MediaListener")
        val listener = !activity.getSystemService(NotificationManager::class.java)
            .isNotificationListenerAccessGranted(media)
        val optional = !optionalTried && (!granted(activity, OPTIONAL_PERMISSIONS) || listener)
        if (settingUp || !(grant || optional) || !Shell.available()) return
        settingUp = true
        optionalTried = true
        Thread({
            Shell.setUp(
                activity.packageName, SettingsActivity.PERMISSIONS + OPTIONAL_PERMISSIONS,
                if (listener) media.flattenToString() else null,
            )
            if (grant) grantTried = true
            activity.runOnUiThread {
                settingUp = false
                done()
            }
        }, "slipstream-setup").start()
    }

    private fun granted(context: Context, permissions: Array<String>) =
        permissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
}
