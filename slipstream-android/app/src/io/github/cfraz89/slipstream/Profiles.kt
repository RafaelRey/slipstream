package io.github.cfraz89.slipstream

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.util.Log
import io.github.cfraz89.slipstream.ui.R
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class DeviceIcon(val res: Int, val title: String) {
    SCREEN(R.drawable.ic_sl_screen, "Screen"),
    CAR(R.drawable.ic_sl_car, "Car"),
    BIKE(R.drawable.ic_sl_bike, "Bike"),
    ;

    companion object {
        /** Makers that build only motorcycles, and words for them. */
        private val BIKE_WORDS = listOf(
            "moto", "bike", "cfmoto", "fa85", "ktm", "ducati", "harley", "triumph", "aprilia", "husqvarna",
            "enfield", "indian", "benelli", "zontes", "voge", "gold wing", "goldwing", "scooter",
        )

        /** From a device's names; any that isn't a bike's is taken for a car's. */
        fun guess(text: String): DeviceIcon {
            val lower = text.lowercase()
            return if (BIKE_WORDS.any { it in lower }) BIKE else CAR
        }
    }
}

data class Profile(val id: String, val name: String)

/** [name] as last seen. */
data class ProfileDevice(val address: String, val name: String, val profile: String)

/** [Profiles.prefs] reads this screen's profile. */
interface ProfileEditor {
    val editingProfile: String?
}

/**
 * Per-profile settings. A device belongs to at most one profile, else the default. [prefs] reads
 * a [ProfileEditor]'s profile, else the session's, else the default's. Global state stays in
 * [global].
 */
object Profiles {
    const val EXTRA_PROFILE = "io.github.cfraz89.slipstream.PROFILE"

    private const val TAG = "slipstream"
    private const val GLOBAL = "slipstream"
    // Stored key names.
    private const val KEY_PROFILES = "vehicles"
    /** Unread, but listed in [GLOBAL_KEYS] so it isn't migrated into a profile. */
    private const val KEY_SELECTED = "vehicle"
    private const val KEY_DEVICES = "profile_devices"
    private const val KEY_DEFAULT = "default_profile"
    private const val KEY_MIGRATED = "profile_devices_migrated"
    /** Written for screens to observe; [activeId] is the source of truth. */
    const val KEY_ACTIVE = "active_profile"
    /** Legacy; read by [legacyAccepted]. */
    private const val KEY_DISABLED = "disabled_profiles"
    /** Legacy per-profile device: an address, a name, "any" or blank. */
    private const val LEGACY_TARGET = "target"
    private val ADDRESS = Regex("([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}")

    /** Everything else in [GLOBAL] migrates into the first profile. */
    private val GLOBAL_KEYS = setOf(
        KEY_PROFILES, KEY_SELECTED, KEY_DEVICES, KEY_DEFAULT, KEY_MIGRATED, KEY_ACTIVE, KEY_DISABLED, "status", "retryable",
        "linked", "bluetooth_address", "aa_server_found", "crash_reports", "profiles_custom", "listening", "devices",
    )

    fun global(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(GLOBAL, Context.MODE_PRIVATE)

    /** Null between sessions. */
    @Volatile private var activeId: String? = null

    fun prefs(context: Context): SharedPreferences = prefsOf(context, currentId(context))

    fun setting(context: Context, key: String, fallback: String): String =
        prefs(context).getString(key, fallback) ?: fallback

    /** Cheap: read for every key. */
    fun currentId(context: Context): String = editorOf(context) ?: activeId ?: default(context).id

    fun accepts(context: Context, address: String): Boolean = Devices.enabled(context, address)

    /** Passes [context]'s edited profile on to the next screen. */
    fun editing(context: Context, intent: Intent): Intent =
        editorOf(context)?.let { intent.putExtra(EXTRA_PROFILE, it) } ?: intent

    fun current(context: Context): Profile {
        val id = currentId(context)
        return all(context).firstOrNull { it.id == id } ?: default(context)
    }

    fun active(context: Context): Profile? = activeId?.let { id -> all(context).firstOrNull { it.id == id } }

    private fun editorOf(context: Context): String? {
        var c: Context? = context
        while (c != null) {
            if (c is ProfileEditor) return c.editingProfile
            c = (c as? ContextWrapper)?.baseContext
        }
        return null
    }

    /** Address and name. */
    @Volatile private var activeDevice: Pair<String, String>? = null

    fun activeDeviceAddress(): String? = activeDevice?.first

    fun activeDeviceName(context: Context): String? = activeDevice?.let { (address, name) -> Devices.title(context, address, name) }

    /** Switches the session's profile and assigns its device to it. */
    fun activate(context: Context, id: String) {
        if (activeId == null) return
        val device = activeDevice
        if (device != null) assign(context, device.first, device.second, id) else switchTo(context, id)
    }

    /** Moves the session along if [address] is its device. */
    private fun follow(context: Context, address: String) {
        if (activeId == null || activeDevice?.first?.equals(address, ignoreCase = true) != true) return
        switchTo(context, profileOf(context, address)?.id ?: default(context).id)
    }

    private fun switchTo(context: Context, id: String) {
        if (id == activeId) return
        activeId = id
        Log.i(TAG, "Profile for ${activeDevice?.second}: ${all(context).firstOrNull { it.id == id }?.name}")
        Session.current?.profileChanged()
        global(context).edit().putString(KEY_ACTIVE, id).apply()
    }

    fun disconnected(context: Context) {
        activeId = null
        activeDevice = null
        global(context).edit().remove(KEY_ACTIVE).apply()
    }

    fun prefsOf(context: Context, id: String): SharedPreferences =
        context.applicationContext.getSharedPreferences("${GLOBAL}_vehicle_$id", Context.MODE_PRIVATE)

    /** The default always shows as [DEFAULT_NAME]. */
    @Synchronized
    fun all(context: Context): List<Profile> {
        val stored = stored(context)
        val defaultId = global(context).getString(KEY_DEFAULT, null)?.takeIf { id -> stored.any { it.id == id } }
            ?: stored.first().id
        return stored.map { if (it.id == defaultId) it.copy(name = DEFAULT_NAME) else it }
    }

    const val DEFAULT_NAME = "Default"

    @Synchronized
    private fun stored(context: Context): List<Profile> {
        val json = global(context).getString(KEY_PROFILES, null) ?: return listOf(firstProfile(context))
        return try {
            val array = JSONArray(json)
            (0 until array.length()).map {
                val o = array.getJSONObject(it)
                Profile(
                    o.getString("id"),
                    if (o.isNull("name")) defaultName(it) else o.getString("name"),
                )
            }.ifEmpty { listOf(firstProfile(context)) }
        } catch (e: Exception) {
            Log.w(TAG, "Profiles unreadable", e)
            listOf(firstProfile(context))
        }
    }

    fun defaultName(index: Int) = "Profile ${index + 1}"

    fun add(context: Context, name: String): Profile {
        val stored = stored(context)
        val profile = Profile(UUID.randomUUID().toString(), name.trim().ifEmpty { defaultName(stored.size) })
        write(context, stored + profile)
        return profile
    }

    /** The default's name is fixed. */
    fun rename(context: Context, id: String, name: String) {
        if (id == default(context).id) return
        write(context, stored(context).map { if (it.id == id) it.copy(name = name.trim().ifEmpty { it.name }) else it })
    }

    /** Their devices, and any session on one, fall back to the default, which can't be removed. */
    fun remove(context: Context, ids: Set<String>) {
        val gone = ids - default(context).id
        if (gone.isEmpty()) return
        write(context, stored(context).filter { it.id !in gone })
        writeDevices(context, devices(context).filter { it.profile !in gone })
        for (id in gone) prefsOf(context, id).edit().clear().apply()
        if (activeId in gone) activate(context, default(context).id)
    }

    /** For devices without a profile. The first unless set. */
    fun default(context: Context): Profile {
        val all = all(context)
        val id = global(context).getString(KEY_DEFAULT, null)
        return all.firstOrNull { it.id == id } ?: all.first()
    }

    /** The default has no devices. */
    @Synchronized
    fun devices(context: Context): List<ProfileDevice> {
        val json = global(context).getString(KEY_DEVICES, null) ?: return emptyList()
        val profiles = all(context).map { it.id }.toSet() - default(context).id
        return try {
            val o = JSONObject(json)
            o.keys().asSequence().map { address ->
                val d = o.getJSONObject(address)
                ProfileDevice(address, d.optString("name").ifEmpty { address }, d.getString("profile"))
            }.filter { it.profile in profiles }.toList()
        } catch (e: Exception) {
            Log.w(TAG, "Devices' profiles unreadable", e)
            emptyList()
        }
    }

    fun devicesOf(context: Context, id: String): List<ProfileDevice> = devices(context).filter { it.profile == id }

    /** Null if it uses the default. */
    fun profileOf(context: Context, address: String): Profile? {
        val device = devices(context).firstOrNull { it.address.equals(address, ignoreCase = true) } ?: return null
        return all(context).firstOrNull { it.id == device.profile }
    }

    /** Assigning to the default removes it from any profile. */
    fun assign(context: Context, address: String, name: String, id: String) {
        val rest = devices(context).filterNot { it.address.equals(address, ignoreCase = true) }
        writeDevices(context, if (id == default(context).id) rest else rest + ProfileDevice(address.uppercase(), name, id))
        follow(context, address)
    }

    fun unassign(context: Context, address: String) {
        writeDevices(context, devices(context).filterNot { it.address.equals(address, ignoreCase = true) })
        follow(context, address)
    }

    /** Call before the session reads any setting. */
    fun connecting(context: Context, address: String, name: String?): Profile {
        migrate(context)
        val known = profileOf(context, address)
        val profile = known ?: default(context)
        val stored = devices(context).firstOrNull { it.address.equals(address, ignoreCase = true) }?.name
        if (known != null && name != null && name != stored) assign(context, address, name, known.id)
        Log.i(TAG, "${name ?: address} connecting with profile ${profile.name}" + if (known == null) " (the default)" else "")
        activeId = profile.id
        activeDevice = address to (name ?: address)
        global(context).edit().putString(KEY_ACTIVE, profile.id).apply()
        return profile
    }

    /**
     * Converts [LEGACY_TARGET]s to device assignments; the first claim wins and "any" becomes the
     * default. Needs Bluetooth on to resolve names against bonded devices.
     */
    fun migrate(context: Context) {
        val global = global(context)
        if (global.getBoolean(KEY_MIGRATED, false)) return
        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return
        if (!adapter.isEnabled) return
        val bonded = adapter.bondedDevices
        val devices = devices(context).toMutableList()
        var default: String? = null
        for (profile in all(context)) {
            val prefs = prefsOf(context, profile.id)
            val target = prefs.getString(LEGACY_TARGET, null)?.trim().orEmpty()
            val found: Pair<String, String>? = when {
                target.equals("any", ignoreCase = true) -> {
                    if (default == null) default = profile.id
                    null
                }
                target.isEmpty() || target.equals("auto", ignoreCase = true) -> null
                else ->
                    bonded.firstOrNull { it.address.equals(target, ignoreCase = true) || it.name == target }
                        ?.let { it.address to (it.name ?: it.address) }
                        ?: target.takeIf { ADDRESS.matches(it) }?.let { it to it }
            }
            if (found != null && devices.none { it.address.equals(found.first, ignoreCase = true) }) {
                devices += ProfileDevice(found.first.uppercase(), found.second, profile.id)
                Log.i(TAG, "Profile ${profile.name} has ${found.second}")
            }
            prefs.edit().remove(LEGACY_TARGET).apply()
        }
        writeDevices(context, devices)
        global.edit().apply {
            default?.let { putString(KEY_DEFAULT, it) }
            putBoolean(KEY_MIGRATED, true)
        }.apply()
    }

    /**
     * The devices accepted before [Devices]: bonded ones hosting iAP or in a profile, unless
     * their profile was disabled. Null while Bluetooth can't be read.
     */
    fun legacyAccepted(context: Context): List<KnownDevice>? {
        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return null
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return null
        if (!adapter.isEnabled) return null
        migrate(context)
        val assigned = devices(context)
        val bonded = adapter.bondedDevices
            .filter { d -> Bluetooth.hostsIap(d.uuids) || assigned.any { it.address.equals(d.address, ignoreCase = true) } }
            .map { it.address.uppercase() to (it.name ?: it.address) }
        val disabled = global(context).getStringSet(KEY_DISABLED, emptySet())!!
        return (bonded + assigned.map { it.address.uppercase() to it.name })
            .distinctBy { it.first }
            .filter { (address, _) -> (profileOf(context, address) ?: default(context)).id !in disabled }
            .map { (address, name) -> KnownDevice(address, name, true) }
    }

    private fun write(context: Context, profiles: List<Profile>) {
        val array = JSONArray()
        for (p in profiles) array.put(json(p))
        global(context).edit().putString(KEY_PROFILES, array.toString()).apply()
    }

    @Synchronized
    private fun writeDevices(context: Context, devices: List<ProfileDevice>) {
        val o = JSONObject()
        for (d in devices) o.put(d.address, JSONObject().put("name", d.name).put("profile", d.profile))
        global(context).edit().putString(KEY_DEVICES, o.toString()).commit()
    }

    private fun json(p: Profile) = JSONObject().put("id", p.id).put("name", p.name)

    /** Migrates pre-profile settings out of [GLOBAL]. */
    @Synchronized
    private fun firstProfile(context: Context): Profile {
        val global = global(context)
        val profile = Profile(UUID.randomUUID().toString(), defaultName(0))
        val moving = global.all.filterKeys { it !in GLOBAL_KEYS }
        prefsOf(context, profile.id).edit().apply {
            for ((key, value) in moving) {
                when (value) {
                    is String -> putString(key, value)
                    is Boolean -> putBoolean(key, value)
                    is Int -> putInt(key, value)
                    is Long -> putLong(key, value)
                    is Float -> putFloat(key, value)
                    is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }
        }.commit()
        global.edit().apply {
            moving.keys.forEach(::remove)
            putString(KEY_PROFILES, JSONArray().put(json(profile)).toString())
        }.commit()
        return profile
    }
}
