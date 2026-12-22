package io.github.cfraz89.slipstream

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** The phone's own adbd, over wireless debugging, through the Rust core. */
object Adb {
    private const val TAG = "slipstream"
    const val PAIRING = "_adb-tls-pairing._tcp"
    const val CONNECT = "_adb-tls-connect._tcp"

    init {
        System.loadLibrary("slipstream_android")
    }

    /** Null once paired, else why not. */
    @JvmStatic
    external fun pair(keyPath: String, port: Int, code: String, name: String): String?

    /** Null once adbd is restarting on [tcpPort] as well, else why not. */
    @JvmStatic
    external fun tcpip(keyPath: String, port: Int, tcpPort: Int): String?

    /** At a wireless debugging port, or the classic one where it knows the key. */
    @JvmStatic
    @Throws(IOException::class)
    external fun shell(keyPath: String, port: Int, command: String): String

    fun key(context: Context) = File(context.filesDir, "adbkey.pem").path

    /** NSD may still deliver after discovery stops. */
    private val callbacksExecutor = Executors.newSingleThreadExecutor()

    /**
     * The port this phone's adbd advertises for [type], or null after [timeoutMs]. Falls back to
     * the only service seen when none resolves to one of this phone's addresses.
     */
    fun discover(context: Context, type: String, timeoutMs: Long): Int? {
        val nsd = context.getSystemService(NsdManager::class.java)
        val ours = ownAddresses()
        val port = AtomicInteger(0)
        val seen = mutableSetOf<Int>()
        val found = CountDownLatch(1)
        val cleanup = mutableListOf<() -> Unit>()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(service: NsdServiceInfo) {
                Log.i(TAG, "Found ${service.serviceName} ($type)")
                val callback = object : NsdManager.ServiceInfoCallback {
                    override fun onServiceUpdated(info: NsdServiceInfo) {
                        Log.i(TAG, "${info.serviceName} at ${info.hostAddresses}:${info.port}")
                        if (info.port != 0) synchronized(seen) { seen += info.port }
                        if (info.hostAddresses.any { it in ours } && port.compareAndSet(0, info.port)) found.countDown()
                    }

                    override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = Unit
                    override fun onServiceLost() = Unit
                    override fun onServiceInfoCallbackUnregistered() = Unit
                }
                synchronized(cleanup) {
                    if (found.count == 0L) return
                    nsd.registerServiceInfoCallback(service, callbacksExecutor, callback)
                    cleanup += { nsd.unregisterServiceInfoCallback(callback) }
                }
            }

            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onServiceLost(service: NsdServiceInfo) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "No $serviceType discovery: $errorCode")
                found.countDown()
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
        try {
            found.await(timeoutMs, TimeUnit.MILLISECONDS)
        } finally {
            found.countDown()
            synchronized(cleanup) {
                cleanup += { nsd.stopServiceDiscovery(listener) }
                cleanup.forEach { stop ->
                    try {
                        stop()
                    } catch (ignored: IllegalArgumentException) {
                    }
                }
            }
        }
        port.get().takeIf { it != 0 }?.let { return it }
        val only = synchronized(seen) { seen.singleOrNull() }
        Log.w(TAG, "No $type on this phone's addresses $ours; candidates $seen")
        return only
    }

    private fun ownAddresses(): Set<InetAddress> = try {
        // Null with no interfaces up.
        (NetworkInterface.getNetworkInterfaces()?.toList() ?: emptyList())
            .flatMap { it.inetAddresses.toList() }
            .toSet()
    } catch (e: IOException) {
        emptySet()
    }
}
