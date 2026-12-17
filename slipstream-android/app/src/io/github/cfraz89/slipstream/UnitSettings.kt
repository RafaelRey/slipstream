package io.github.cfraz89.slipstream

import android.content.Context
import org.json.JSONObject

/** Settings of a head unit's own screen, by its address. */
object UnitSettings {
    private const val KEY = "unit_settings"
    private const val KEY_CARRIED = "unit_settings_carried"

    /** Copied from each profile's prefs to its units on first read, then removed there. */
    private val CARRIED = listOf(
        ScreenStream.KEY_SCALE, ScreenStream.KEY_DENSITY, VideoInsets.KEY, VideoInsets.KEY_CUSTOM,
    )

    /** The unit connected, else the last to link. */
    fun current(context: Context): String? = Profiles.activeUnitAddress() ?: Bluetooth.lastUnit(context)

    /** [address]'s value, else [Variant.setting]'s. */
    fun get(context: Context, address: String?, key: String, fallback: String): String {
        val stored = address?.let { read(context).optJSONObject(it.uppercase())?.optString(key)?.ifEmpty { null } }
        return stored ?: Variant.setting(context, key, fallback)
    }

    /** Null removes it. */
    @Synchronized
    fun put(context: Context, address: String, key: String, value: String?) {
        val all = read(context)
        val unit = all.optJSONObject(address.uppercase()) ?: JSONObject()
        if (value == null) unit.remove(key) else unit.put(key, value)
        all.put(address.uppercase(), unit)
        Profiles.global(context).edit().putString(KEY, all.toString()).apply()
    }

    @Synchronized
    private fun read(context: Context): JSONObject {
        val global = Profiles.global(context)
        val all = global.getString(KEY, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        if (global.getBoolean(KEY_CARRIED, false)) return all
        val assigned = Profiles.devices(context).map { it.address.uppercase() }.toSet()
        val unassigned = Devices.all(context).map { it.address.uppercase() }.filter { it !in assigned }
        val default = Profiles.default(context).id
        for (profile in Profiles.all(context)) {
            val prefs = Profiles.prefsOf(context, profile.id)
            val values = CARRIED.mapNotNull { key -> prefs.getString(key, null)?.let { key to it } }
            val addresses = Profiles.devicesOf(context, profile.id).map { it.address.uppercase() } +
                if (profile.id == default) unassigned else emptyList()
            for (address in addresses) {
                val unit = all.optJSONObject(address) ?: JSONObject()
                for ((key, value) in values) if (!unit.has(key)) unit.put(key, value)
                all.put(address, unit)
            }
            prefs.edit().apply { CARRIED.forEach(::remove) }.apply()
        }
        global.edit().putString(KEY, all.toString()).putBoolean(KEY_CARRIED, true).apply()
        return all
    }
}
