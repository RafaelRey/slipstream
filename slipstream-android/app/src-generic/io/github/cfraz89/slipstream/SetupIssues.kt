package io.github.cfraz89.slipstream

import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import android.os.Build
import io.github.cfraz89.slipstream.aa.AndroidAuto

/** Problems that prevent a session. */
enum class SetupIssue(val text: String) {
    DEVELOPER_OPTIONS("Developer options off"),
    WIRELESS_DEBUGGING("Wireless debugging off"),
    NOT_PAIRED("Not paired with wireless debugging"),
    SERVER_STOPPED("Slipstream's service not running"),
    USB_DEBUGGING("USB debugging off"),
    INPUT_BLOCKED("Touch and buttons blocked: USB debugging (Security settings) off"),
    ANDROID_AUTO_MISSING("Android Auto not installed"),
    ANDROID_AUTO_SERVER("Android Auto server not running"),
    PERMISSIONS("Slipstream needs permissions"),
    BLUETOOTH_OFF("Bluetooth is off"),
    TAILSCALE("Tailscale blocks the head unit: exclude Slipstream in split tunneling"),
    VPN("A VPN blocks the head unit: exclude Slipstream, or turn it off"),
    ;

    companion object {
        const val TAILSCALE_PACKAGE = "com.tailscale.ipn"

        /** Blocks briefly. */
        fun of(context: Context): List<SetupIssue> {
            val issues = mutableListOf<SetupIssue>()
            val pm = context.packageManager
            val served = Shell.available()
            // The server starts through wireless debugging, in Developer options.
            if (!served) {
                val debugging = ServerStarter.wirelessDebugging(context)
                val paired = ServerStarter.paired(context)
                // Debugging that's off isn't an issue where Slipstream can turn it on.
                val ready = debugging || ServerStarter.canWriteSettings(context)
                issues += when {
                    paired && ready -> SERVER_STOPPED
                    paired -> WIRELESS_DEBUGGING
                    ready -> NOT_PAIRED
                    developerOptionsOff(context) -> DEVELOPER_OPTIONS
                    else -> WIRELESS_DEBUGGING
                }
                ServerStarter.ensure(context)
            } else if (ServerStarter.usbDebuggingOff(context) == true) {
                issues += USB_DEBUGGING
            }
            if (SlipstreamMode.isOn(context)) {
                if (served && Shell.inputBlocked()) issues += INPUT_BLOCKED
            } else {
                if (!AndroidAuto.installed(context)) {
                    issues += ANDROID_AUTO_MISSING
                } else if (AndroidAuto.serverFound(context) == false) {
                    issues += ANDROID_AUTO_SERVER
                }
            }
            // With the server these are fixed automatically.
            if (!served && !permissionsGranted(context)) issues += PERMISSIONS
            if (!bluetoothOn(context)) issues += BLUETOOTH_OFF
            // Inside a VPN the app can't reach the head unit's WiFi.
            if (inVpn(context)) {
                issues += if (pm.getLaunchIntentForPackage(TAILSCALE_PACKAGE) != null) TAILSCALE else VPN
            }
            return issues
        }

        fun permissionsGranted(context: Context) = SettingsActivity.PERMISSIONS.all {
            context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
        }

        fun bluetoothOn(context: Context): Boolean =
            context.getSystemService(BluetoothManager::class.java).adapter?.isEnabled == true

        /** Android 17 hides the setting from apps, reading 0. */
        private fun developerOptionsOff(context: Context) = Build.VERSION.SDK_INT < 37 &&
            Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 0

        private fun inVpn(context: Context): Boolean {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            return caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
    }
}
