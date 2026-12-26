package io.github.cfraz89.slipstream

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Handler
import android.util.Log
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Joins the accessory's AP and binds this process to it. Where the shell may switch networks it
 * becomes the primary network, keeping the radio on one channel; other traffic stays on mobile
 * data. Otherwise it's a local-only second network, which Android asks the user to approve.
 */
class AccessoryWifi(context: Context, private val handler: Handler) {
    interface Result {
        fun joined(iface: String, mac: String)

        fun failed(reason: String)
    }

    companion object {
        private const val TAG = "slipstream"
        private const val JOIN_TIMEOUT_MS = 30000
        private const val HIDDEN_MAC = "02:00:00:00:00:00"

        /** Serial, so a leave never lands after the next join. */
        private val SHELL: ExecutorService = Executors.newSingleThreadExecutor()

        fun afterShell(then: Runnable) {
            SHELL.execute(then)
        }

        /** A crashed session may have left network switching locked. */
        fun reset() {
            SHELL.execute { Shell.leavePrimary(null) }
        }

        /** The accessory's AirPlay may be on IPv4 or IPv6 link-local. */
        private fun hasUsableAddress(link: LinkProperties) = link.linkAddresses.any {
            it.address is Inet4Address || it.address.isLinkLocalAddress
        }

        /** Randomised per network. The WiFi service only answers the shell for the phone's main one. */
        private fun mac(iface: String, info: WifiInfo?, ssid: String?, primary: Boolean): String {
            val lookup = MacLookup.through(
                "sysfs" to { sysfsMac(iface) },
                "app" to { info?.macAddress },
                "interface" to { hardwareMac(iface) },
                "service" to { Shell.wifiMac(ssid.takeUnless { primary }) },
                "dump" to { Shell.interfaceMac(iface) },
            )
            Reports.log("Phone's WiFi address, ${if (primary) "primary" else "second"} network: ${lookup.summary()}")
            return lookup.real ?: HIDDEN_MAC
        }

        private fun sysfsMac(iface: String): String? = try {
            File("/sys/class/net/$iface/address").readText(Charsets.US_ASCII).trim()
        } catch (ignored: IOException) {
            null
        } catch (ignored: SecurityException) {
            null
        }

        private fun hardwareMac(iface: String): String? = try {
            NetworkInterface.getByName(iface)?.hardwareAddress?.joinToString(":") { "%02X".format(it) }
        } catch (ignored: SocketException) {
            null
        }
    }

    private val wifi = context.getSystemService(WifiManager::class.java)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var multicast: WifiManager.MulticastLock? = null
    private var locks = emptyList<WifiManager.WifiLock>()
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var pending: Result? = null
    private var joining: String? = null
    private var primarySsid: String? = null

    /** [result] is called once, on the handler. */
    fun join(ssid: String, passphrase: String?, bssid: String?, result: Result) {
        leave()
        pending = result
        joining = ssid
        @Suppress("DEPRECATION")
        if (!wifi.isWifiEnabled) wifi.isWifiEnabled = true
        SHELL.execute {
            val primary = Shell.joinPrimary(ssid, passphrase)
            handler.post {
                if (pending !== result) {
                    if (primary == PrimaryJoin.JOINED) SHELL.execute { Shell.leavePrimary(ssid) }
                    return@post
                }
                when (primary) {
                    PrimaryJoin.JOINED -> {
                        primarySsid = ssid
                        Log.i(TAG, "Switched the phone's WiFi over to $ssid")
                        request(
                            NetworkRequest.Builder()
                                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                                .build(),
                        )
                    }
                    PrimaryJoin.TIMED_OUT -> answer(null, "the accessory's WiFi did not come up")
                    PrimaryJoin.UNAVAILABLE -> joinLocalOnly(ssid, passphrase, bssid)
                }
            }
        }
    }

    private fun joinLocalOnly(ssid: String, passphrase: String?, bssid: String?) {
        val spec = WifiNetworkSpecifier.Builder().setSsid(ssid)
        if (!passphrase.isNullOrEmpty()) spec.setWpa2Passphrase(passphrase)
        if (bssid != null) {
            try {
                val address = MacAddress.fromString(bssid)
                // The CFMOTO sends a multicast BSSID, which Android rejects in a request.
                if (address.addressType == MacAddress.TYPE_UNICAST) {
                    spec.setBssid(address)
                } else {
                    Log.w(TAG, "Ignoring the accessory's BSSID $bssid, which no AP has")
                }
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Ignoring the accessory's BSSID $bssid")
            }
        }
        Log.i(TAG, "Joining $ssid alongside the phone's own WiFi")
        request(
            NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(spec.build())
                .build(),
        )
    }

    /** Held for the session, so the framework doesn't tear down a network without internet. */
    private fun request(request: NetworkRequest) {
        val cb = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                check(network, caps, connectivity.getLinkProperties(network))
            }

            override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) {
                check(network, connectivity.getNetworkCapabilities(network), link)
            }

            override fun onUnavailable() {
                answer(null, "the accessory's WiFi did not come up")
            }

            override fun onLost(network: Network) {
                Log.w(TAG, "Lost the accessory's WiFi")
            }
        }
        callback = cb
        connectivity.requestNetwork(request, cb, handler, JOIN_TIMEOUT_MS)
    }

    private fun check(network: Network, caps: NetworkCapabilities?, link: LinkProperties?) {
        if (pending == null || caps == null || link == null) return
        val iface = link.interfaceName ?: return
        if (!hasUsableAddress(link)) return
        connectivity.bindProcessToNetwork(network)
        multicast = wifi.createMulticastLock("slipstream").also { it.acquire() }
        // No power save while streaming: low latency needs the screen on, high performance doesn't.
        @Suppress("DEPRECATION")
        locks = listOf(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, WifiManager.WIFI_MODE_FULL_HIGH_PERF).map { mode ->
            wifi.createWifiLock(mode, "slipstream").apply { setReferenceCounted(false); acquire() }
        }
        answer(iface, mac(iface, caps.transportInfo as? WifiInfo, joining, primarySsid != null))
    }

    private fun answer(iface: String?, detail: String) {
        val result = pending ?: return
        pending = null
        if (iface != null) {
            Log.i(TAG, "On the accessory's WiFi: $iface $detail")
            result.joined(iface, detail)
        } else {
            Log.w(TAG, "WiFi join failed: $detail")
            result.failed(detail)
        }
    }

    /** Releasing the request drops the connection. */
    fun leave() {
        pending = null
        connectivity.bindProcessToNetwork(null)
        multicast?.release()
        multicast = null
        locks.forEach { it.release() }
        locks = emptyList()
        callback?.let { connectivity.unregisterNetworkCallback(it) }
        callback = null
        primarySsid?.let { ssid ->
            primarySsid = null
            SHELL.execute { Shell.leavePrimary(ssid) }
        }
    }
}
