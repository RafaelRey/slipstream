package io.github.cfraz89.slipstream

import android.content.Context
import android.util.Log
import org.json.JSONObject

/**
 * A head unit Slipstream has seen, with [name] as last seen and [label] as the user named it. [icon]
 * is the user's pick; [identity] is how it identified itself over iAP2. [screen] is its view's size as
 * last streamed to. [androidAuto] is null until seen or set.
 */
data class KnownDevice(
    val address: String,
    val name: String,
    val enabled: Boolean,
    val label: String? = null,
    val icon: DeviceIcon? = null,
    val identity: String? = null,
    val screen: Pair<Int, Int>? = null,
    val androidAuto: Boolean? = null,
    val suppressAndroidAuto: Boolean = true,
) {
    val title: String get() = label ?: name
    val shownIcon: DeviceIcon get() = icon ?: DeviceIcon.guess(listOfNotNull(name, identity).joinToString(" "))
}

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
        return (stored + assigned).sortedBy { it.title.lowercase() }
    }

    /** As the user named it; else [name]. */
    fun title(context: Context, address: String, name: String): String =
        read(context).firstOrNull { it.address.equals(address, ignoreCase = true) }?.label ?: name

    fun known(context: Context, address: String): Boolean =
        read(context).any { it.address.equals(address, ignoreCase = true) }

    /** Listed and switched off; an unknown device isn't. */
    fun disabled(context: Context, address: String): Boolean =
        Variant.APPROVES_DEVICES && read(context).any { it.address.equals(address, ignoreCase = true) && !it.enabled }

    fun enabled(context: Context, address: String): Boolean =
        !Variant.APPROVES_DEVICES || read(context).any { it.address.equals(address, ignoreCase = true) && it.enabled }

    fun setEnabled(context: Context, address: String, name: String, enabled: Boolean) {
        Log.i(TAG, "$name ${if (enabled) "enabled" else "disabled"}")
        edit(context, address, name) { it.copy(enabled = enabled) }
    }

    /** Lists it, disabled if new; refreshes its name. */
    fun seen(context: Context, address: String, name: String) {
        edit(context, address, name) { it.copy(name = name) }
    }

    fun identified(context: Context, address: String, name: String, identity: String) {
        edit(context, address, name) { it.copy(identity = identity) }
    }

    fun androidAuto(context: Context, address: String): Boolean =
        read(context).any { it.address.equals(address, ignoreCase = true) && it.androidAuto == true }

    /** Marks a listed unit as taking Android Auto, unless the user has said otherwise. */
    fun sawAndroidAuto(context: Context, address: String, how: String) {
        val device = read(context).firstOrNull { it.address.equals(address, ignoreCase = true) } ?: return
        if (device.androidAuto != null) return
        Log.i(TAG, "${device.name} supports Android Auto: $how")
        update(context, address) { it!!.copy(androidAuto = true) }
    }

    /** A unit not yet listed may take Android Auto the moment it pairs. */
    fun suppressesAndroidAuto(context: Context, address: String?): Boolean {
        val device = address?.let { a -> read(context).firstOrNull { it.address.equals(a, ignoreCase = true) } }
            ?: return true
        return device.androidAuto == true && device.suppressAndroidAuto
    }

    fun streamed(context: Context, address: String, name: String, width: Int, height: Int) {
        edit(context, address, name) { it.copy(screen = width to height) }
    }

    /** [name] lists it if it isn't yet. */
    fun edit(context: Context, address: String, name: String, change: (KnownDevice) -> KnownDevice) {
        update(context, address) { change(it ?: KnownDevice(address.uppercase(), name, false)) }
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
                KnownDevice(
                    address,
                    d.optString("name").ifEmpty { address },
                    d.optBoolean("enabled"),
                    d.optString("label").ifEmpty { null },
                    DeviceIcon.entries.firstOrNull { it.name == d.optString("icon") },
                    d.optString("identity").ifEmpty { null },
                    if (d.has("width") && d.has("height")) d.getInt("width") to d.getInt("height") else null,
                    if (d.has("android_auto")) d.getBoolean("android_auto") else null,
                    d.optBoolean("suppress_android_auto", true),
                )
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
        for (d in devices) {
            val json = JSONObject().put("name", d.name).put("enabled", d.enabled).put("label", d.label)
                .put("icon", d.icon?.name).put("identity", d.identity)
                .put("android_auto", d.androidAuto).put("suppress_android_auto", d.suppressAndroidAuto)
            d.screen?.let { (w, h) -> json.put("width", w).put("height", h) }
            o.put(d.address, json)
        }
        Profiles.global(context).edit().putString(KEY, o.toString()).commit()
    }
}
