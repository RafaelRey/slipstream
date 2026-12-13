package io.github.cfraz89.slipstream

import android.content.Context
import android.util.Log
import org.json.JSONObject

/** A head unit Slipstream has seen, with [name] as last seen. */
data class KnownDevice(val address: String, val name: String, val enabled: Boolean)

/**
 * Which head units may connect. Each starts disabled until the user enables it, where
 * [Variant.APPROVES_DEVICES]; elsewhere every one is allowed.
 */
object Devices {
    private const val TAG = "slipstream"
    private const val KEY = "devices"

    @Synchronized
    fun all(context: Context): List<KnownDevice> {
        val stored = read(context)
        val assigned = Profiles.devices(context)
            .filter { d -> stored.none { it.address.equals(d.address, ignoreCase = true) } }
            .map { KnownDevice(it.address, it.name, false) }
        return (stored + assigned).sortedBy { it.name.lowercase() }
    }

    fun enabled(context: Context, address: String): Boolean =
        !Variant.APPROVES_DEVICES || read(context).any { it.address.equals(address, ignoreCase = true) && it.enabled }

    fun setEnabled(context: Context, address: String, name: String, enabled: Boolean) {
        Log.i(TAG, "$name ${if (enabled) "enabled" else "disabled"}")
        update(context, address) { KnownDevice(address.uppercase(), it?.name ?: name, enabled) }
    }

    /** Lists it, disabled if new; refreshes its name. */
    fun seen(context: Context, address: String, name: String) {
        update(context, address) { KnownDevice(address.uppercase(), name, it?.enabled ?: false) }
    }

    @Synchronized
    private fun update(context: Context, address: String, change: (KnownDevice?) -> KnownDevice) {
        val stored = read(context)
        val old = stored.firstOrNull { it.address.equals(address, ignoreCase = true) }
        val new = change(old)
        if (new == old) return
        write(context, stored.filterNot { it.address.equals(address, ignoreCase = true) } + new)
    }

    @Synchronized
    private fun read(context: Context): List<KnownDevice> {
        val json = Profiles.global(context).getString(KEY, null) ?: return carriedOver(context)
        return try {
            val o = JSONObject(json)
            o.keys().asSequence().map { address ->
                val d = o.getJSONObject(address)
                KnownDevice(address, d.optString("name").ifEmpty { address }, d.optBoolean("enabled"))
            }.toList()
        } catch (e: Exception) {
            Log.w(TAG, "Devices unreadable", e)
            emptyList()
        }
    }

    /**
     * Updates start with the head units the app connected to before, enabled. Written once; waits
     * while Bluetooth can't be read.
     */
    private fun carriedOver(context: Context): List<KnownDevice> {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val devices = if (info.firstInstallTime != info.lastUpdateTime) {
            Profiles.legacyAccepted(context) ?: return emptyList()
        } else {
            emptyList()
        }
        devices.forEach { Log.i(TAG, "${it.name} enabled, carried over") }
        write(context, devices)
        return devices
    }

    private fun write(context: Context, devices: List<KnownDevice>) {
        val o = JSONObject()
        for (d in devices) o.put(d.address, JSONObject().put("name", d.name).put("enabled", d.enabled))
        Profiles.global(context).edit().putString(KEY, o.toString()).commit()
    }
}
