package io.github.cfraz89.slipstream

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Key codes as the core reports them. */
enum class Input(val code: Int, val title: String) {
    UP(19, "Up"),
    DOWN(20, "Down"),
    LEFT(21, "Left"),
    RIGHT(22, "Right"),
    SELECT(23, "Select"),
    BACK(4, "Back"),
    HOME(3, "Home"),
    VOICE(231, "Voice");

    companion object {
        fun of(code: Int) = entries.firstOrNull { it.code == code }
    }
}

enum class Action(val title: String) {
    NEXT("Next item"),
    PREVIOUS("Previous item"),
    UP("Up"),
    DOWN("Down"),
    LEFT("Left"),
    RIGHT("Right"),
    SELECT("Select"),
    BACK("Back"),
    HOME("Home"),
    VOICE("Voice assistant"),
    /** Moves the d-pad onto the navbar, or back to the app. */
    NAVBAR("Navbar"),
    NONE("Nothing"),
}

/** Physical layout of a device's inputs, for drawing a mapping. */
data class Pad(
    val up: Input,
    val down: Input,
    val left: Input,
    val right: Input,
    val centre: Input,
    val buttons: List<Input>,
) {
    companion object {
        val STANDARD = Pad(Input.UP, Input.DOWN, Input.LEFT, Input.RIGHT, Input.SELECT, listOf(Input.BACK, Input.HOME, Input.VOICE))
    }
}

/** See [Presses]. Media keys always pass through unmapped. */
data class Mapping(
    val id: String,
    val name: String,
    val actions: Map<Input, Action>,
    val builtIn: Boolean,
    val description: String = "",
    val doublePress: Map<Input, Action> = emptyMap(),
    val longPress: Map<Input, Action> = emptyMap(),
    val pad: Pad = Pad.STANDARD,
) {
    fun action(input: Input) = actions[input] ?: Action.NONE
}

/** As the device identified itself. */
data class DeviceIdentity(
    val bluetoothName: String?,
    val name: String?,
    val model: String?,
    val manufacturer: String?,
    val vehicle: String? = null,
    val address: String? = null,
) {
    /** As the user named it, where they did. */
    fun title(context: Context): String? =
        address?.let { Devices.title(context, it, bluetoothName ?: it) } ?: bluetoothName
}

/** Built-in mappings per device model, plus custom ones. Each device defaults to its model's first. */
object Mappings {
    private const val TAG = "slipstream"
    private const val PREF_CUSTOM = "profiles_custom"
    /** Profile prefs, read only by [carryOver]. */
    private const val PREF_CHOSEN = "mapping"
    private const val PREF_DEVICE = "unit"
    private const val PREF_CHOICES = "switchgear_choices"
    private const val PREF_DEVICES = "switchgear_units"
    private const val PREF_LAST = "switchgear_last_unit"
    private const val PREF_CARRIED = "switchgear_per_unit"

    /** Each input as its nearest Android key. */
    val direct = Mapping(
        "direct", "Direct",
        mapOf(
            Input.UP to Action.UP, Input.DOWN to Action.DOWN,
            Input.LEFT to Action.LEFT, Input.RIGHT to Action.RIGHT,
            Input.SELECT to Action.SELECT, Input.BACK to Action.BACK,
            Input.HOME to Action.HOME, Input.VOICE to Action.VOICE,
        ),
        true, "Unmapped: each input as its nearest Android key",
    )

    private class BuiltIn(val mapping: Mapping, val matches: (DeviceIdentity) -> Boolean, val pad: Pad = Pad.STANDARD)

    /** The 1000MT-X dash. */
    private fun cfmoto(device: DeviceIdentity) = device.model.equals("FA85", ignoreCase = true)

    /** Its d-pad sends back for left, select for right and voice for the middle. */
    private val cfmotoPad = Pad(Input.UP, Input.DOWN, Input.BACK, Input.SELECT, Input.VOICE, emptyList())

    /** A device's first match is its default. */
    private val builtIns = listOf(
        BuiltIn(
            Mapping(
                "cfmoto-1000mtx-dpad", "CFMoto 1000MT-X d-pad",
                mapOf(
                    Input.UP to Action.UP, Input.DOWN to Action.DOWN,
                    Input.BACK to Action.LEFT, Input.SELECT to Action.RIGHT,
                    Input.VOICE to Action.SELECT,
                ),
                true, "Arrows move; the middle button selects, hold for the navbar",
                longPress = mapOf(Input.VOICE to Action.NAVBAR),
            ),
            ::cfmoto,
            cfmotoPad,
        ),
        BuiltIn(
            Mapping(
                "cfmoto-1000mtx-standard", "CFMoto 1000MT-X standard",
                mapOf(
                    Input.UP to Action.PREVIOUS, Input.DOWN to Action.NEXT,
                    Input.BACK to Action.BACK, Input.SELECT to Action.SELECT,
                    Input.VOICE to Action.VOICE,
                ),
                true, "Up and down step through items, left is back, right selects",
            ),
            ::cfmoto,
            cfmotoPad,
        ),
    )

    /** Keyed by device address. */
    @Volatile private var cached: Pair<String, Mapping>? = null

    fun identified(context: Context, device: DeviceIdentity) {
        Log.i(TAG, "Device: $device")
        val address = device.address?.uppercase() ?: return
        carryOver(context)
        val devices = readMap(context, PREF_DEVICES)
        devices.put(
            address,
            JSONObject().apply {
                put("bluetooth", device.bluetoothName)
                put("name", device.name)
                put("model", device.model)
                put("manufacturer", device.manufacturer)
                put("vehicle", device.vehicle)
                put("address", address)
            },
        )
        Profiles.global(context).edit().putString(PREF_DEVICES, devices.toString()).putString(PREF_LAST, address).apply()
        cached = null
    }

    /** As [address] last identified itself. */
    private fun identity(context: Context, address: String): DeviceIdentity? {
        carryOver(context)
        val o = readMap(context, PREF_DEVICES).optJSONObject(address.uppercase()) ?: return null
        return DeviceIdentity(
            o.optStringOrNull("bluetooth"), o.optStringOrNull("name"), o.optStringOrNull("model"),
            o.optStringOrNull("manufacturer"), o.optStringOrNull("vehicle"), o.optStringOrNull("address"),
        )
    }

    /** The device connected, or last connected. Cheap: read for every key. */
    fun active(context: Context): Mapping {
        val address = Profiles.activeDeviceAddress()?.uppercase()
            ?: Profiles.global(context).getString(PREF_LAST, null) ?: return direct
        cached?.let { (at, mapping) -> if (at == address) return mapping }
        return of(context, address).also { cached = address to it }
    }

    /** Built-ins for [address]'s model, default first. */
    fun forDevice(context: Context, address: String): List<Mapping> {
        val device = identity(context, address) ?: return emptyList()
        return builtIns.filter { it.matches(device) }.map { it.mapping }
    }

    fun automatic(context: Context, address: String): Mapping = forDevice(context, address).firstOrNull() ?: direct

    /** [address]'s physical controls, independent of the chosen action mapping. */
    fun padFor(context: Context, address: String): Pad {
        val device = identity(context, address) ?: return Pad.STANDARD
        return builtIns.firstOrNull { it.matches(device) }?.pad ?: Pad.STANDARD
    }

    fun of(context: Context, address: String): Mapping {
        val id = chosen(context, address) ?: return automatic(context, address)
        return all(context).firstOrNull { it.id == id } ?: automatic(context, address)
    }

    fun all(context: Context): List<Mapping> = listOf(direct) + builtIns.map { it.mapping } + custom(context)

    /** Null for automatic. */
    fun chosen(context: Context, address: String): String? {
        carryOver(context)
        return readMap(context, PREF_CHOICES).optStringOrNull(address.uppercase())
    }

    fun choose(context: Context, address: String, id: String?) {
        carryOver(context)
        val choices = readMap(context, PREF_CHOICES)
        if (id == null) choices.remove(address.uppercase()) else choices.put(address.uppercase(), id)
        Profiles.global(context).edit().putString(PREF_CHOICES, choices.toString()).apply()
        cached = null
    }

    private fun readMap(context: Context, key: String): JSONObject =
        Profiles.global(context).getString(key, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()

    /** Once: copies each profile's stored choice and device to its devices. */
    @Synchronized
    private fun carryOver(context: Context) {
        val global = Profiles.global(context)
        if (global.getBoolean(PREF_CARRIED, false)) return
        val choices = readMap(context, PREF_CHOICES)
        val devices = readMap(context, PREF_DEVICES)
        val assigned = Profiles.devices(context).map { it.address.uppercase() }.toSet()
        val unassigned = Devices.all(context).map { it.address.uppercase() }.filter { it !in assigned }
        val default = Profiles.default(context).id
        for (profile in Profiles.all(context)) {
            val prefs = Profiles.prefsOf(context, profile.id)
            prefs.getString(PREF_DEVICE, null)?.let { runCatching { JSONObject(it) }.getOrNull() }?.let { device ->
                device.optStringOrNull("address")?.uppercase()?.let { if (!devices.has(it)) devices.put(it, device) }
            }
            val chosen = prefs.getString(PREF_CHOSEN, null) ?: continue
            val addresses = Profiles.devicesOf(context, profile.id).map { it.address.uppercase() } +
                if (profile.id == default) unassigned else emptyList()
            for (address in addresses) if (!choices.has(address)) choices.put(address, chosen)
        }
        global.edit().putString(PREF_CHOICES, choices.toString()).putString(PREF_DEVICES, devices.toString())
            .putBoolean(PREF_CARRIED, true).apply()
    }

    /** Shared by every profile. */
    fun custom(context: Context): List<Mapping> {
        val json = Profiles.global(context).getString(PREF_CUSTOM, null) ?: return emptyList()
        return try {
            val array = JSONArray(json)
            (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                Mapping(
                    o.getString("id"), o.getString("name"), readActions(o.getJSONObject("actions")), false, "Custom",
                    doublePress = o.optJSONObject("double")?.let(::readActions).orEmpty(),
                    longPress = o.optJSONObject("long")?.let(::readActions).orEmpty(),
                    pad = o.optJSONArray("pad")?.let { runCatching { readPad(it) }.getOrNull() } ?: Pad.STANDARD,
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Custom mappings unreadable", e)
            emptyList()
        }
    }

    fun save(context: Context, mapping: Mapping) {
        writeCustom(context, custom(context).filter { it.id != mapping.id } + mapping.copy(builtIn = false))
    }

    fun delete(context: Context, id: String) {
        carryOver(context)
        val choices = readMap(context, PREF_CHOICES)
        choices.keys().asSequence().toList().filter { choices.optString(it) == id }.forEach { choices.remove(it) }
        Profiles.global(context).edit().putString(PREF_CHOICES, choices.toString()).apply()
        writeCustom(context, custom(context).filter { it.id != id })
    }

    fun copyOf(from: Mapping) =
        from.copy(id = UUID.randomUUID().toString(), name = "${from.name} (custom)", builtIn = false, description = "Custom")

    private fun writeCustom(context: Context, mappings: List<Mapping>) {
        val array = JSONArray()
        for (m in mappings) {
            array.put(
                JSONObject().apply {
                    put("id", m.id)
                    put("name", m.name)
                    put("actions", writeActions(m.actions))
                    put("double", writeActions(m.doublePress))
                    put("long", writeActions(m.longPress))
                    put("pad", writePad(m.pad))
                },
            )
        }
        Profiles.global(context).edit().putString(PREF_CUSTOM, array.toString()).apply()
        cached = null
    }

    private fun readActions(map: JSONObject): Map<Input, Action> = Input.entries.mapNotNull { input ->
        map.optStringOrNull(input.name)?.let { a -> runCatching { input to Action.valueOf(a) }.getOrNull() }
    }.toMap()

    /** Order: up, down, left, right, centre, buttons. */
    private fun writePad(pad: Pad) = JSONArray(
        (listOf(pad.up, pad.down, pad.left, pad.right, pad.centre) + pad.buttons).map { it.name },
    )

    private fun readPad(array: JSONArray): Pad? {
        val inputs = (0 until array.length()).map { Input.valueOf(array.getString(it)) }
        if (inputs.size < 5) return null
        return Pad(inputs[0], inputs[1], inputs[2], inputs[3], inputs[4], inputs.drop(5))
    }

    private fun writeActions(actions: Map<Input, Action>) =
        JSONObject().apply { actions.forEach { (input, action) -> put(input.name, action.name) } }

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }
}
